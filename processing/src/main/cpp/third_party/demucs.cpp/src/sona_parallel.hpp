// SONA PATCH: helpers added by Sona (not part of upstream demucs.cpp).
// Multithreaded (OpenMP) building blocks used by the patched hot paths. Parallel regions only do arithmetic on
// buffers allocated beforehand: no allocation, no exceptions and no callbacks happen inside them.
#ifndef SONA_PARALLEL_HPP
#define SONA_PARALLEL_HPP

#include "tensor.hpp"
#include <Eigen/Dense>
#include <unsupported/Eigen/SpecialFunctions>
#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>
#include <cstring>
#include <omp.h>
#include <vector>

namespace sona
{

// Below this many elements a loop is not worth an OpenMP fork/join.
constexpr std::ptrdiff_t kParallelMinElems = 1 << 15;

// Batched strided transpose: for each batch b, dst_b(c, r) = src_b(r, c) with
// src_b(r, c) = src[b*src_bs + r + c*src_ld] and dst_b(c, r) = dst[b*dst_bs + c + r*dst_ld].
inline void transpose_batched(const float *src, std::ptrdiff_t rows,
                              std::ptrdiff_t cols, std::ptrdiff_t src_ld,
                              std::ptrdiff_t src_bs, float *dst,
                              std::ptrdiff_t dst_ld, std::ptrdiff_t dst_bs,
                              std::ptrdiff_t batch)
{
    constexpr std::ptrdiff_t B = 32;
    const std::ptrdiff_t nbr = (rows + B - 1) / B;
    const std::ptrdiff_t nbc = (cols + B - 1) / B;
    const std::ptrdiff_t ntiles = nbr * nbc;
#pragma omp parallel for schedule(static) if (rows * cols * batch > kParallelMinElems)
    for (std::ptrdiff_t t = 0; t < ntiles * batch; ++t)
    {
        const std::ptrdiff_t bi = t / ntiles;
        const std::ptrdiff_t blk = t % ntiles;
        const std::ptrdiff_t r0 = (blk % nbr) * B;
        const std::ptrdiff_t c0 = (blk / nbr) * B;
        const std::ptrdiff_t r1 = std::min(rows, r0 + B);
        const std::ptrdiff_t c1 = std::min(cols, c0 + B);
        const float *s = src + bi * src_bs;
        float *d = dst + bi * dst_bs;
        for (std::ptrdiff_t r = r0; r < r1; ++r)
            for (std::ptrdiff_t c = c0; c < c1; ++c)
                d[c + r * dst_ld] = s[r + c * src_ld];
    }
}

// dst (cols x rows, column-major) = transpose of src (rows x cols, column-major).
inline void transpose(const float *src, std::ptrdiff_t rows, std::ptrdiff_t cols,
                      float *dst)
{
    transpose_batched(src, rows, cols, rows, 0, dst, cols, 0, 1);
}

// Parallel equivalent of x.shuffle(perm) for a column-major 3D tensor.
inline Eigen::Tensor3dXf shuffle3(const Eigen::Tensor3dXf &x,
                                  const std::array<int, 3> &perm)
{
    const std::ptrdiff_t in_dims[3] = {x.dimension(0), x.dimension(1),
                                       x.dimension(2)};
    const std::ptrdiff_t in_strides[3] = {1, in_dims[0],
                                          in_dims[0] * in_dims[1]};
    std::ptrdiff_t od[3], s[3];
    for (int k = 0; k < 3; ++k)
    {
        od[k] = in_dims[perm[k]];
        s[k] = in_strides[perm[k]]; // input stride of output dim k
    }
    Eigen::Tensor3dXf out(od[0], od[1], od[2]);
    const std::ptrdiff_t os[3] = {1, od[0], od[0] * od[1]};
    const float *src = x.data();
    float *dst = out.data();
    const std::ptrdiff_t n = od[0] * od[1] * od[2];
    if (perm[0] == 0)
    {
        // contiguous runs of od[0] elements
#pragma omp parallel for schedule(static) if (n > kParallelMinElems)
        for (std::ptrdiff_t j = 0; j < od[1] * od[2]; ++j)
        {
            const std::ptrdiff_t o1 = j % od[1], o2 = j / od[1];
            std::memcpy(dst + o1 * os[1] + o2 * os[2], src + o1 * s[1] + o2 * s[2],
                        sizeof(float) * od[0]);
        }
        return out;
    }
    // output dim m is contiguous in the input; transpose (m, 0) planes, batched over the remaining dim r
    const int m = perm[1] == 0 ? 1 : 2;
    const int r = 3 - m;
    transpose_batched(src, od[m], od[0], s[0], s[r], dst, os[m], os[r], od[r]);
    return out;
}

// dst = lhs * rhs, parallelized over a 2D grid of output tiles, each multiplied by an independent
// single-threaded Eigen GEMM (dynamic schedule, so faster cores take more tiles). The grid (~3 tiles per thread)
// minimizes the operand packing each tile repeats, which is proportional to K * (tile rows + tile cols).
// Eigen's own OpenMP GEMM is not used: its threads busy-wait on each other while sharing packed panels, which
// made 4 threads slower than 1 on a big.LITTLE SoC. dst must not alias lhs/rhs.
template <typename Dst, typename Lhs, typename Rhs>
void gemm(Dst &&dst, const Lhs &lhs, const Rhs &rhs)
{
    const std::ptrdiff_t M = lhs.rows(), N = rhs.cols(), K = lhs.cols();
    const int nt = omp_get_max_threads();
    if (nt <= 1 || omp_in_parallel() ||
        static_cast<double>(M) * N * K < 2.0e6)
    {
        dst.noalias() = lhs * rhs;
        return;
    }
    const int target = 3 * nt;
    std::ptrdiff_t best_r = 1, best_c = target;
    double best = -1.0;
    for (int r = 1; r <= target; ++r)
    {
        const int c = (target + r - 1) / r;
        if ((r > 1 && M / r < 16) || (c > 1 && N / c < 16))
            continue;
        const double cost = static_cast<double>(M) / r + static_cast<double>(N) / c;
        if (best < 0 || cost < best)
        {
            best = cost;
            best_r = r;
            best_c = c;
        }
    }
    if (best < 0)
    {
        // tiny dimension(s): split the larger one only
        best_r = M >= N ? std::max<std::ptrdiff_t>(1, std::min<std::ptrdiff_t>(target, M / 16)) : 1;
        best_c = M >= N ? 1 : std::max<std::ptrdiff_t>(1, std::min<std::ptrdiff_t>(target, N / 16));
    }
    const std::ptrdiff_t mb = ((M + best_r - 1) / best_r + 3) / 4 * 4;
    const std::ptrdiff_t nb = ((N + best_c - 1) / best_c + 3) / 4 * 4;
    const std::ptrdiff_t rn = (M + mb - 1) / mb, cn = (N + nb - 1) / nb;
#pragma omp parallel for schedule(dynamic, 1)
    for (std::ptrdiff_t t = 0; t < rn * cn; ++t)
    {
        const std::ptrdiff_t i0 = (t / cn) * mb, j0 = (t % cn) * nb;
        const std::ptrdiff_t m = std::min(mb, M - i0), n = std::min(nb, N - j0);
        dst.block(i0, j0, m, n).noalias() =
            lhs.middleRows(i0, m) * rhs.middleCols(j0, n);
    }
}

// out[i] = a[i] + b[i]
inline void add(const float *a, const float *b, float *out, std::ptrdiff_t n)
{
#pragma omp parallel for schedule(static) if (n > kParallelMinElems)
    for (std::ptrdiff_t i = 0; i < n; ++i)
        out[i] = a[i] + b[i];
}

// y = gelu(y) = 0.5 * y * (1 + erf(y / sqrt(2))), vectorized with Eigen packet math (exact erf form, not the tanh
// approximation)
inline void gelu_serial(float *y, std::ptrdiff_t n)
{
    Eigen::Map<Eigen::ArrayXf> a(y, n);
    a = 0.5f * a * (1.0f + (a * 0.70710678118654752f).erf());
}

inline void gelu_inplace(float *y, std::ptrdiff_t n)
{
    constexpr std::ptrdiff_t B = 4096;
#pragma omp parallel for schedule(static) if (n > kParallelMinElems)
    for (std::ptrdiff_t i0 = 0; i0 < n; i0 += B)
        gelu_serial(y + i0, std::min(B, n - i0));
}

// Per-row mean and unbiased variance (divisor n-1, as upstream calculate_variance) of a column-major
// (rows x cols) matrix. Two passes, double accumulators, columns split across threads.
using stat_t = double;
inline void row_stats(const float *x, std::ptrdiff_t rows, std::ptrdiff_t cols,
                      std::vector<float> &mean, std::vector<float> &var)
{
    const int nt = omp_get_max_threads();
    // per-thread partial sums, padded to whole cache lines to avoid false sharing
    const std::ptrdiff_t ld = (rows + 15) / 16 * 16;
    std::vector<stat_t> part(static_cast<size_t>(nt) * ld);
    mean.assign(rows, 0.0f);
    var.assign(rows, 0.0f);
    const bool par = rows * cols > kParallelMinElems;
    const double n = static_cast<double>(cols);
    for (int pass = 0; pass < 2; ++pass)
    {
        std::fill(part.begin(), part.end(), stat_t(0));
        const float *m = mean.data();
#pragma omp parallel num_threads(nt) if (par)
        {
            stat_t *acc = part.data() + static_cast<size_t>(omp_get_thread_num()) * ld;
            if (rows == 1)
            {
                // a flat array: vectorized reduction over this thread's contiguous chunk
                const int nth = omp_get_num_threads(), tid = omp_get_thread_num();
                const std::ptrdiff_t c0 = cols * tid / nth, c1 = cols * (tid + 1) / nth;
                Eigen::Map<const Eigen::ArrayXf> v(x + c0, c1 - c0);
                if (pass == 0)
                    acc[0] = v.template cast<stat_t>().sum();
                else
                    acc[0] = (v.template cast<stat_t>() - static_cast<stat_t>(m[0]))
                                 .square()
                                 .sum();
            }
            else
            {
#pragma omp for schedule(static)
                for (std::ptrdiff_t c = 0; c < cols; ++c)
                {
                    const float *col = x + c * rows;
                    if (pass == 0)
                        for (std::ptrdiff_t r = 0; r < rows; ++r)
                            acc[r] += col[r];
                    else
                        for (std::ptrdiff_t r = 0; r < rows; ++r)
                        {
                            const stat_t d = static_cast<stat_t>(col[r]) - m[r];
                            acc[r] += d * d;
                        }
                }
            }
        }
        for (std::ptrdiff_t r = 0; r < rows; ++r)
        {
            double s = 0.0;
            for (int t = 0; t < nt; ++t)
                s += part[static_cast<size_t>(t) * ld + r];
            if (pass == 0)
                mean[r] = static_cast<float>(s / n);
            else
                var[r] = static_cast<float>(s / (n - 1.0));
        }
    }
}

} // namespace sona

#endif // SONA_PARALLEL_HPP
