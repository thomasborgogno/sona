#ifndef CONV_HPP
#define CONV_HPP

#include "model.hpp"
#include "sona_parallel.hpp"
#include "tensor.hpp"
#include <Eigen/Dense>
#include <cstring>
#include <iostream>
#include <stdexcept>
#include <unsupported/Eigen/CXX11/Tensor>

// SONA PATCH: this file was rewritten for speed and memory (same functions, same signatures, same results up to
// float reassociation). Upstream built a full im2col matrix of shape (positions, taps) followed by a GEMM and a
// cache-hostile scatter into the output tensor, all single-threaded except Eigen's GEMM; transposed convolutions
// used a dense "expanded" im2col that was ~stride x larger than needed (up to ~1 GB per call, the cause of the
// ~2 GB peak RSS) and did stride x more FLOPs; conv1d shuffled its input and output tensors.
// Now everything runs in OpenMP tasks, each doing a single-threaded Eigen GEMM on cache-sized blocks:
// - conv2d (and conv1d on (1, Cin, T) tensors): im2col is built one block of output positions at a time, as
//   (taps*Cin, positions) whose row order matches the memory layout of the weight tensor, and the GEMM writes
//   straight into the output tensor; 1x1 convolutions use the input directly.
// - conv1d on (A, Cin, T) tensors with A > 1 (frequency branch): no shuffles, no im2col: for each output step t,
//   y[:, :, t] (A x Cout) = sum over taps of x[:, :, t_in] (A x Cin) * W_tap^T.
// - conv2d_tr / conv1d_tr: for each block of output rows, one GEMM (KH*Cout x Cin) * (Cin x inputs) followed by
//   a gather of the kernel taps into the output (no scatter races, no expanded im2col).

namespace demucscpp
{

namespace sona_conv
{

// x: (Cin, H, W) column-major; w: (Cout, Cin, KH, KW) column-major, i.e. a (Cout, Cin*KH*KW) matrix whose column
// index is c + Cin*(kh + KH*kw); y: (Cout, OH, OW) output buffer.
template <int KH, int KW, int SH, int SW, int PH, int PW, int DH, int DW,
          bool GELU>
void conv2d_core(const float *x, int Cin, int H, int W, const float *w,
                 const float *b, int Cout, float *y, int OH, int OW)
{
    // im2col output size (same formula as upstream im2col, which accounts for dilation)
    const int HC = static_cast<int>(
        std::ceil((H + 2 * PH - DH * (KH - 1) - 1) / float(SH)) + 1);
    const int WC = static_cast<int>(
        std::ceil((W + 2 * PW - DW * (KW - 1) - 1) / float(SW)) + 1);
    // Upstream copies GEMM row (h * OW + w) to output (h, w), leaving rows h >= HC (dilated convolutions) at zero.
    // Position p = h + HC*w maps to output column h + OH*w: contiguous blocks need HC == OH or a single column.
    if (WC != OW || HC > OH || (HC != OH && WC != 1))
        throw std::runtime_error("demucs conv2d: unsupported geometry");

    const std::ptrdiff_t P = static_cast<std::ptrdiff_t>(HC) * WC;
    const int K = Cin * KH * KW;
    Eigen::Map<const Eigen::MatrixXf> wmat(w, Cout, K);
    constexpr bool pointwise = KH == 1 && KW == 1 && SH == 1 && SW == 1 &&
                               PH == 0 && PW == 0;

    const int nt = omp_get_max_threads();
    auto im2col_block = [&](float *cp, std::ptrdiff_t p0, std::ptrdiff_t n) {
        for (std::ptrdiff_t q = 0; q < n; ++q)
        {
            const std::ptrdiff_t p = p0 + q;
            const int h = static_cast<int>(p % HC);
            const int wo = static_cast<int>(p / HC);
            float *dst = cp + q * K;
            for (int kw = 0; kw < KW; ++kw)
            {
                const int wi = wo * SW + kw * DW - PW;
                for (int kh = 0; kh < KH; ++kh)
                {
                    const int hi = h * SH + kh * DH - PH;
                    float *d = dst + static_cast<std::ptrdiff_t>(Cin) * (kh + KH * kw);
                    if (hi >= 0 && hi < H && wi >= 0 && wi < W)
                        std::memcpy(d,
                                    x + static_cast<std::ptrdiff_t>(Cin) *
                                            (hi + static_cast<std::ptrdiff_t>(H) * wi),
                                    sizeof(float) * Cin);
                    else
                        std::memset(d, 0, sizeof(float) * Cin);
                }
            }
        }
    };
    auto bias_act = [&](float *yb, std::ptrdiff_t n) {
        for (std::ptrdiff_t q = 0; q < n; ++q)
            for (int o = 0; o < Cout; ++o)
                yb[q * Cout + o] += b[o];
        if (GELU)
            sona::gelu_serial(yb, n * Cout);
    };
    // output column of position p is p (HC == OH, or a single output column)
    Eigen::Map<Eigen::MatrixXf> ymat(y, Cout, P);

    const double col_bytes = 4.0 * K * P;
    if (pointwise || (col_bytes <= 64.0 * 1024 * 1024 &&
                      static_cast<double>(Cout) * K >= 256.0 * 1024))
    {
        // Full im2col (or the input itself for 1x1) and one 2D-tiled parallel GEMM: used when the weights are
        // large (packing them once per tile instead of once per position block) and im2col is not too big.
        Eigen::MatrixXf col;
        const float *colp = x;
        if (!pointwise)
        {
            col.resize(K, P);
            const std::ptrdiff_t cb = 256;
#pragma omp parallel for schedule(static)
            for (std::ptrdiff_t p0 = 0; p0 < P; p0 += cb)
                im2col_block(col.data() + p0 * K, p0, std::min(cb, P - p0));
            colp = col.data();
        }
        sona::gemm(ymat, wmat, Eigen::Map<const Eigen::MatrixXf>(colp, K, P));
#pragma omp parallel for schedule(static) if (P * Cout > sona::kParallelMinElems)
        for (std::ptrdiff_t p0 = 0; p0 < P; p0 += 256)
            bias_act(y + p0 * Cout, std::min<std::ptrdiff_t>(256, P - p0));
    }
    else
    {
        // Blocks of output positions, each with its own im2col block and single-threaded GEMM. Blocks have at
        // least max(128, Cout) positions so that packing the weights once per block is amortized.
        std::ptrdiff_t pb = std::max<std::ptrdiff_t>(128, Cout);
        pb = std::min<std::ptrdiff_t>(pb, (P + nt - 1) / nt);
        pb = std::max<std::ptrdiff_t>(16, (pb + 15) / 16 * 16);
        const std::ptrdiff_t nblk = (P + pb - 1) / pb;
        std::vector<float> colbuf(static_cast<size_t>(nt) * K * pb);
#pragma omp parallel for schedule(dynamic, 1) if (nblk > 1 && static_cast<double>(P) * K * Cout > 2.0e6)
        for (std::ptrdiff_t blk = 0; blk < nblk; ++blk)
        {
            const std::ptrdiff_t p0 = blk * pb;
            const std::ptrdiff_t n = std::min(pb, P - p0);
            float *cp = colbuf.data() + static_cast<size_t>(omp_get_thread_num()) * K * pb;
            im2col_block(cp, p0, n);
            ymat.middleCols(p0, n).noalias() =
                wmat * Eigen::Map<const Eigen::MatrixXf>(cp, K, n);
            bias_act(y + p0 * Cout, n);
        }
    }

    if (HC < OH)
    {
        // rows h in [HC, OH) of the single output column stay zero (no bias), as upstream
        std::memset(y + static_cast<std::ptrdiff_t>(HC) * Cout, 0,
                    sizeof(float) * Cout * (OH - HC));
    }
}

// conv1d on x (A, Cin, T) without any shuffle: y (A, Cout, OT) with
// y[:, :, t] = sum_kh x[:, :, t*S + kh*D - P] * W_kh^T + b, W_kh = w[:, :, kh] (Cout x Cin); steps t >= TC (the
// im2col size, smaller than OT for dilated convolutions) are zero, as upstream.
template <int KS, int S, int PAD, int DIL, bool GELU>
void conv1d_batched(const float *x, int A, int Cin, int T, const float *w,
                    const float *b, int Cout, float *y, int OT)
{
    const int TC = static_cast<int>(
        std::ceil((T + 2 * PAD - DIL * (KS - 1) - 1) / float(S)) + 1);
    if (TC > OT)
        throw std::runtime_error("demucs conv1d: unsupported geometry");
    const std::ptrdiff_t xs = static_cast<std::ptrdiff_t>(A) * Cin;
    const std::ptrdiff_t ys = static_cast<std::ptrdiff_t>(A) * Cout;
    Eigen::Map<const Eigen::RowVectorXf> bias(b, Cout);

#pragma omp parallel for schedule(dynamic, 1) if (static_cast<double>(xs) * Cout * OT * KS > 2.0e6)
    for (int t = 0; t < OT; ++t)
    {
        Eigen::Map<Eigen::MatrixXf> yt(y + ys * t, A, Cout);
        if (t >= TC)
        {
            yt.setZero();
            continue;
        }
        bool first = true;
        for (int kh = 0; kh < KS; ++kh)
        {
            const int tin = t * S + kh * DIL - PAD;
            if (tin < 0 || tin >= T)
                continue;
            Eigen::Map<const Eigen::MatrixXf> xt(x + xs * tin, A, Cin);
            Eigen::Map<const Eigen::MatrixXf> wk(
                w + static_cast<std::ptrdiff_t>(Cout) * Cin * kh, Cout, Cin);
            if (first)
                yt.noalias() = xt * wk.transpose();
            else
                yt.noalias() += xt * wk.transpose();
            first = false;
        }
        if (first)
            yt.setZero();
        yt.rowwise() += bias;
        if (GELU)
            sona::gelu_serial(yt.data(), ys);
    }
}

// Transposed convolution along H only (KW == 1, stride_w == 1, no padding, no dilation: the only configuration
// used by the models). x: (Cin, H, W); w: (Cin, Cout, KH) column-major; y: (Cout, OH = (H-1)*SH + KH, W).
// y[:, oh, w] = b + sum over taps kh with oh = hi*SH + kh of W_kh^T x[:, hi, w].
template <int KH, int SH, bool GELU>
void conv2d_tr_core(const float *x, int Cin, int H, int W, const float *w,
                    const float *b, int Cout, float *y)
{
    const int OH = (H - 1) * SH + KH;
    const int M = KH * Cout;
    // Tasks: either groups of whole output columns (short columns, grouped so that each GEMM sees >= 256
    // inputs), or blocks of 1024 output rows of one column (long columns: the time branch, W == 1).
    const bool whole = OH <= 4096;
    const int ob = whole ? OH : 1024;
    const int nob = (OH + ob - 1) / ob;
    const int wg = whole ? std::max(1, std::min(W, 256 / H)) : 1;
    const int ngw = (W + wg - 1) / wg;
    const std::ptrdiff_t ntask = static_cast<std::ptrdiff_t>(ngw) * nob;
    const int nin_max = whole ? wg * H : std::min(H, (ob + KH - 1) / SH + 2);
    const int nt = omp_get_max_threads();
    std::vector<float> tbuf(static_cast<size_t>(nt) * M * nin_max);
    // rows of wall^T are (o + Cout*kh)
    Eigen::Map<const Eigen::MatrixXf> wall(w, Cin, M);

#pragma omp parallel for schedule(dynamic, 1) if (ntask > 1 && static_cast<double>(H) * W * Cin * M > 2.0e6)
    for (std::ptrdiff_t task = 0; task < ntask; ++task)
    {
        const int w0 = static_cast<int>(task / nob) * wg;
        const int w1 = std::min(W, w0 + wg);
        const int o0 = static_cast<int>(task % nob) * ob;
        const int o1 = std::min(OH, o0 + ob);
        const int lo = o0 - KH + 1;
        const int hlo = lo <= 0 ? 0 : (lo + SH - 1) / SH;
        const int hhi = std::min(H - 1, (o1 - 1) / SH);
        // inputs (hlo..hhi) of columns w0..w1-1; contiguous because whole columns are used when w1 - w0 > 1
        const int nin = (w1 - w0 - 1) * H + (hhi - hlo + 1);
        float *tp = tbuf.data() + static_cast<size_t>(omp_get_thread_num()) * M * nin_max;
        Eigen::Map<Eigen::MatrixXf> tm(tp, M, nin);
        tm.noalias() = wall.transpose() *
                       Eigen::Map<const Eigen::MatrixXf>(
                           x + static_cast<std::ptrdiff_t>(Cin) *
                                   (hlo + static_cast<std::ptrdiff_t>(H) * w0),
                           Cin, nin);
        for (int wc = w0; wc < w1; ++wc)
        {
            const float *tw = tp + static_cast<std::ptrdiff_t>(wc - w0) * H * M;
            float *yb = y + static_cast<std::ptrdiff_t>(Cout) *
                                (o0 + static_cast<std::ptrdiff_t>(OH) * wc);
            for (int oh = o0; oh < o1; ++oh)
            {
                float *dst = yb + static_cast<std::ptrdiff_t>(oh - o0) * Cout;
                std::memcpy(dst, b, sizeof(float) * Cout);
                // taps kh = oh - hi*SH in [0, KH)
                for (int kh = oh % SH; kh < KH && kh <= oh; kh += SH)
                {
                    const int hi = (oh - kh) / SH;
                    if (hi < hlo || hi > hhi)
                        continue;
                    const float *src = tw + static_cast<std::ptrdiff_t>(hi - hlo) * M +
                                       static_cast<std::ptrdiff_t>(kh) * Cout;
                    for (int o = 0; o < Cout; ++o)
                        dst[o] += src[o];
                }
            }
            if (GELU)
                sona::gelu_serial(yb, static_cast<std::ptrdiff_t>(o1 - o0) * Cout);
        }
    }
}

template <int kernel_height, int kernel_width, int stride_height,
          int stride_width, int pad_height, int pad_width, int dilation_height,
          int dilation_width, bool GELU>
Eigen::Tensor3dXf conv2d_impl(const Eigen::Tensor3dXf &x,
                              const Eigen::Tensor4dXf &w,
                              const Eigen::Tensor1dXf &b, int in_channels,
                              int out_channels)
{
    int in_height = x.dimension(1);
    int in_width = x.dimension(2);
    if (x.dimension(0) != in_channels)
        throw std::runtime_error("demucs conv2d: channel mismatch");

    // Calculate output dimensions with the correct application of ceil
    int out_height =
        static_cast<int>(std::ceil(
            (float)(in_height + 2 * pad_height - (kernel_height - 1) - 1) /
            stride_height)) +
        1;
    int out_width =
        static_cast<int>(std::ceil(
            (float)(in_width + 2 * pad_width - (kernel_width - 1) - 1) /
            stride_width)) +
        1;

    Eigen::Tensor3dXf y_out(out_channels, out_height, out_width);
    conv2d_core<kernel_height, kernel_width, stride_height, stride_width,
                pad_height, pad_width, dilation_height, dilation_width, GELU>(
        x.data(), in_channels, in_height, in_width, w.data(), b.data(),
        out_channels, y_out.data(), out_height, out_width);
    return y_out;
}

// conv1d on x (A, Cin, T): upstream shuffles x to (Cin, T, A), runs conv2d with a (k, 1) kernel and shuffles the
// (Cout, OT, A) result back to (A, Cout, OT). Both shuffles are 2D transposes, and no-ops when A == 1.
template <int kernel_size, int stride, int pad, int dilation, bool GELU>
Eigen::Tensor3dXf conv1d_run(const Eigen::Tensor3dXf &x,
                             const Eigen::Tensor3dXf &w,
                             const Eigen::Tensor1dXf &b, int in_channels,
                             int out_channels)
{
    // upstream: x (A, Cin, T) -> shuffle (Cin, T, A) -> conv2d with a (k, 1) kernel -> (Cout, OT, A) -> shuffle
    // (A, Cout, OT)
    const int A = x.dimension(0);
    const int T = x.dimension(2);
    if (x.dimension(1) != in_channels)
        throw std::runtime_error("demucs conv1d: channel mismatch");

    const int OT = static_cast<int>(std::ceil(
                       (float)(T + 2 * pad - (kernel_size - 1) - 1) / stride)) +
                   1;
    if (A == 1)
    {
        // (1, Cin, T) has the same memory layout as (Cin, T, 1), and (Cout, OT, 1) as (1, Cout, OT)
        Eigen::Tensor3dXf y(1, out_channels, OT);
        conv2d_core<kernel_size, 1, stride, 1, pad, 0, dilation, 1, GELU>(
            x.data(), in_channels, T, 1, w.data(), b.data(), out_channels,
            y.data(), OT, 1);
        return y;
    }
    Eigen::Tensor3dXf y(A, out_channels, OT);
    conv1d_batched<kernel_size, stride, pad, dilation, GELU>(
        x.data(), A, in_channels, T, w.data(), b.data(), out_channels, y.data(),
        OT);
    return y;
}

template <int kernel_size, int stride, bool GELU>
Eigen::Tensor3dXf conv1d_tr_run(const Eigen::Tensor3dXf &x,
                                const Eigen::Tensor3dXf &w,
                                const Eigen::Tensor1dXf &b, int in_channels,
                                int out_channels)
{
    const int A = x.dimension(0);
    const int T = x.dimension(2);
    if (x.dimension(1) != in_channels)
        throw std::runtime_error("demucs conv1d_tr: channel mismatch");
    const int OT = (T - 1) * stride + kernel_size;

    const float *xin = x.data();
    Eigen::Tensor3dXf x_shuff;
    if (A > 1)
    {
        x_shuff.resize(in_channels, T, A);
        sona::transpose(x.data(), A, static_cast<std::ptrdiff_t>(in_channels) * T,
                        x_shuff.data());
        xin = x_shuff.data();
    }
    Eigen::Tensor3dXf y(A > 1 ? out_channels : 1, A > 1 ? OT : out_channels,
                        A > 1 ? A : OT);
    conv2d_tr_core<kernel_size, stride, GELU>(xin, in_channels, T, A, w.data(),
                                              b.data(), out_channels, y.data());
    if (A == 1)
        return y;
    x_shuff = Eigen::Tensor3dXf();
    Eigen::Tensor3dXf y_shuf(A, out_channels, OT);
    sona::transpose(y.data(), static_cast<std::ptrdiff_t>(out_channels) * OT, A,
                    y_shuf.data());
    return y_shuf;
}

} // namespace sona_conv

template <int in_channels, int out_channels, int kernel_height,
          int kernel_width, int stride_height, int stride_width, int pad_height,
          int pad_width, int dilation_height, int dilation_width>
Eigen::Tensor3dXf conv2d(const Eigen::Tensor3dXf &x, const Eigen::Tensor4dXf &w,
                         const Eigen::Tensor1dXf &b)
{
    return sona_conv::conv2d_impl<kernel_height, kernel_width, stride_height,
                                  stride_width, pad_height, pad_width,
                                  dilation_height, dilation_width, false>(
        x, w, b, in_channels, out_channels);
}

template <int in_channels, int out_channels, int kernel_height,
          int kernel_width, int stride_height, int stride_width, int pad_height,
          int pad_width, int dilation_height, int dilation_width>
Eigen::Tensor3dXf conv2d_fused_gelu(const Eigen::Tensor3dXf &x,
                                    const Eigen::Tensor4dXf &w,
                                    const Eigen::Tensor1dXf &b)
{
    return sona_conv::conv2d_impl<kernel_height, kernel_width, stride_height,
                                  stride_width, pad_height, pad_width,
                                  dilation_height, dilation_width, true>(
        x, w, b, in_channels, out_channels);
}

template <int in_channels, int out_channels, int kernel_size, int stride,
          int pad, int dilation>
Eigen::Tensor3dXf conv1d(const Eigen::Tensor3dXf &x, const Eigen::Tensor3dXf &w,
                         const Eigen::Tensor1dXf &b)
{
    return sona_conv::conv1d_run<kernel_size, stride, pad, dilation, false>(
        x, w, b, in_channels, out_channels);
}

template <int in_channels, int out_channels, int kernel_size, int stride,
          int pad, int dilation>
Eigen::Tensor3dXf conv1d_fused_gelu(const Eigen::Tensor3dXf &x,
                                    const Eigen::Tensor3dXf &w,
                                    const Eigen::Tensor1dXf &b)
{
    return sona_conv::conv1d_run<kernel_size, stride, pad, dilation, true>(
        x, w, b, in_channels, out_channels);
}

template <int in_channels, int out_channels, int kernel_height,
          int kernel_width, int stride_height, int stride_width, int pad_height,
          int pad_width, int dilation_height, int dilation_width>
Eigen::Tensor3dXf conv2d_tr(const Eigen::Tensor3dXf &x,
                            const Eigen::Tensor4dXf &w,
                            const Eigen::Tensor1dXf &b)
{
    static_assert(kernel_width == 1 && stride_width == 1 && pad_height == 0 &&
                      pad_width == 0 && dilation_height == 1 &&
                      dilation_width == 1,
                  "SONA PATCH: unsupported conv2d_tr geometry");
    if (x.dimension(0) != in_channels)
        throw std::runtime_error("demucs conv2d_tr: channel mismatch");
    const int H = x.dimension(1), W = x.dimension(2);
    Eigen::Tensor3dXf y_out(out_channels, (H - 1) * stride_height + kernel_height,
                            W);
    sona_conv::conv2d_tr_core<kernel_height, stride_height, false>(
        x.data(), in_channels, H, W, w.data(), b.data(), out_channels,
        y_out.data());
    return y_out;
}

template <int in_channels, int out_channels, int kernel_height,
          int kernel_width, int stride_height, int stride_width, int pad_height,
          int pad_width, int dilation_height, int dilation_width>
Eigen::Tensor3dXf conv2d_tr_fused_gelu(const Eigen::Tensor3dXf &x,
                                       const Eigen::Tensor4dXf &w,
                                       const Eigen::Tensor1dXf &b)
{
    static_assert(kernel_width == 1 && stride_width == 1 && pad_height == 0 &&
                      pad_width == 0 && dilation_height == 1 &&
                      dilation_width == 1,
                  "SONA PATCH: unsupported conv2d_tr geometry");
    if (x.dimension(0) != in_channels)
        throw std::runtime_error("demucs conv2d_tr: channel mismatch");
    const int H = x.dimension(1), W = x.dimension(2);
    Eigen::Tensor3dXf y_out(out_channels, (H - 1) * stride_height + kernel_height,
                            W);
    sona_conv::conv2d_tr_core<kernel_height, stride_height, true>(
        x.data(), in_channels, H, W, w.data(), b.data(), out_channels,
        y_out.data());
    return y_out;
}

template <int in_channels, int out_channels, int kernel_size, int stride,
          int pad, int dilation>
Eigen::Tensor3dXf conv1d_tr(const Eigen::Tensor3dXf &x,
                            const Eigen::Tensor3dXf &w,
                            const Eigen::Tensor1dXf &b)
{
    static_assert(pad == 0 && dilation == 1,
                  "SONA PATCH: unsupported conv1d_tr geometry");
    return sona_conv::conv1d_tr_run<kernel_size, stride, false>(
        x, w, b, in_channels, out_channels);
}

template <int in_channels, int out_channels, int kernel_size, int stride,
          int pad, int dilation>
Eigen::Tensor3dXf conv1d_tr_fused_gelu(const Eigen::Tensor3dXf &x,
                                       const Eigen::Tensor3dXf &w,
                                       const Eigen::Tensor1dXf &b)
{
    static_assert(pad == 0 && dilation == 1,
                  "SONA PATCH: unsupported conv1d_tr geometry");
    return sona_conv::conv1d_tr_run<kernel_size, stride, true>(
        x, w, b, in_channels, out_channels);
}

} // namespace demucscpp

#endif // CONV_HPP
