// Standalone benchmark:
//   demucs_bench <model.bin> <in.f32 (interleaved stereo 44.1k float32)> <out.f32> [threads] [chunkSecs] [workers]
//                [pin] [stem]
// Mirrors OnDeviceDemucsEngine: processes the input in chunks and keeps one stem (default 4 = guitar; -1 writes
// all stems, stem-major, each interleaved stereo). threads <= 0: one per fast core. pin = 1 (default): pin the
// OpenMP threads to the fast cores (sona::configureThreads). Each worker processes every workers-th chunk
// concurrently on the shared read-only model, with [threads] OpenMP threads of its own.
#include <Eigen/Core>
#include <omp.h>
#include <sys/resource.h>

#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <iostream>
#include <thread>
#include <vector>

#include "model.hpp"
#include "sona_parallel.hpp"
#include "sona_threads.hpp"

static long maxRssKb() {
    rusage ru{};
    getrusage(RUSAGE_SELF, &ru);
    return ru.ru_maxrss;
}

int main(int argc, char **argv) {
    if (argc < 4) {
        std::fprintf(stderr, "usage: %s model.bin in.f32 out.f32 [threads] [chunkSecs] [workers] [pin] [stem]\n",
                     argv[0]);
        return 2;
    }
    int threads = argc > 4 ? std::atoi(argv[4]) : 0;
    float chunkSecs = argc > 5 ? std::atof(argv[5]) : 30.0f;
    int workers = argc > 6 ? std::atoi(argv[6]) : 1;
    bool pin = argc > 7 ? std::atoi(argv[7]) != 0 : true;
    int stem = argc > 8 ? std::atoi(argv[8]) : 4;

    if (std::getenv("SONA_BENCH_GEMM") != nullptr) {
        // micro-benchmark of the block-parallel GEMM used by the patched code
        int used = sona::configureThreads(threads, pin);
        Eigen::MatrixXf a = Eigen::MatrixXf::Random(2688, 384), b = Eigen::MatrixXf::Random(384, 1536);
        Eigen::MatrixXf c(2688, 1536);
        for (int rep = 0; rep < 3; ++rep) {
            auto g0 = std::chrono::steady_clock::now();
            for (int i = 0; i < 10; ++i) sona::gemm(c, a, b);
            double s = std::chrono::duration<double>(std::chrono::steady_clock::now() - g0).count();
            std::printf("gemm threads %d: %.1f GFLOPS\n", used, 10 * 2.0 * 2688 * 384 * 1536 / s / 1e9);
        }
        std::vector<float> big(64 << 20, 1.0f), big2(64 << 20);
        for (int rep = 0; rep < 3; ++rep) {
            auto g0 = std::chrono::steady_clock::now();
            sona::add(big.data(), big.data(), big2.data(), big.size());
            double s = std::chrono::duration<double>(std::chrono::steady_clock::now() - g0).count();
            std::printf("add threads %d: %.1f GB/s\n", used, 3.0 * 4 * big.size() / s / 1e9);
        }
        return 0;
    }

    FILE *f = std::fopen(argv[2], "rb");
    if (!f) return 3;
    std::fseek(f, 0, SEEK_END);
    long bytes = std::ftell(f);
    std::fseek(f, 0, SEEK_SET);
    int frames = static_cast<int>(bytes / 8);
    std::vector<float> in(2 * static_cast<size_t>(frames));
    std::fread(in.data(), 4, in.size(), f);
    std::fclose(f);

    auto t0 = std::chrono::steady_clock::now();
    auto model = std::make_unique<demucscpp::demucs_model>();
    if (!demucscpp::load_demucs_model(argv[1], model.get())) return 4;
    auto t1 = std::chrono::steady_clock::now();
    std::printf("model loaded in %.2f s, maxrss %ld MB\n", std::chrono::duration<double>(t1 - t0).count(),
                maxRssKb() / 1024);

    const int nStems = model->is_4sources ? 4 : 6;
    const int stemFirst = stem < 0 ? 0 : stem;
    const int stemCount = stem < 0 ? nStems : 1;
    std::vector<float> out(in.size() * stemCount, 0.0f);
    int chunk = static_cast<int>(chunkSecs * 44100);
    int nChunks = (frames + chunk - 1) / chunk;
    auto work = [&](int w) {
        // OpenMP settings are per thread: configure them on the thread that runs the inference.
        int used = sona::configureThreads(threads, pin);
        if (w == 0) std::printf("threads %d per worker, pin %d, workers %d\n", used, pin ? 1 : 0, workers);
        for (int k = w; k < nChunks; k += workers) {
            int start = k * chunk;
            int n = std::min(chunk, frames - start);
            Eigen::MatrixXf audio(2, n);
            for (int i = 0; i < n; ++i) {
                audio(0, i) = in[2 * (start + i)];
                audio(1, i) = in[2 * (start + i) + 1];
            }
            auto c0 = std::chrono::steady_clock::now();
            // SONA_BENCH_TRACE=1: print the wall time spent before each progress callback (per inference stage)
            static const bool trace = std::getenv("SONA_BENCH_TRACE") != nullptr;
            auto last = std::chrono::steady_clock::now();
            Eigen::Tensor3dXf res = demucscpp::demucs_inference(
                *model, audio, [&last](float, const std::string &msg) {
                    if (!trace) return;
                    auto now = std::chrono::steady_clock::now();
                    std::printf("  %7.1f ms  %s\n", std::chrono::duration<double, std::milli>(now - last).count(),
                                msg.c_str());
                    last = now;
                });
            auto c1 = std::chrono::steady_clock::now();
            for (int s = 0; s < stemCount; ++s) {
                float *o = out.data() + in.size() * s;
                for (int i = 0; i < n; ++i) {
                    o[2 * (start + i)] = res(stemFirst + s, 0, i);
                    o[2 * (start + i) + 1] = res(stemFirst + s, 1, i);
                }
            }
            double secs = std::chrono::duration<double>(c1 - c0).count();
            std::printf("[w%d] chunk @%.1fs len %.1fs: %.2f s (%.3f s per audio s), maxrss %ld MB\n", w, start / 44100.0,
                        n / 44100.0, secs, secs / (n / 44100.0), maxRssKb() / 1024);
            std::fflush(stdout);
        }
    };
    std::vector<std::thread> pool;
    for (int w = 0; w < workers; ++w) pool.emplace_back(work, w);
    for (auto &t : pool) t.join();
    auto t2 = std::chrono::steady_clock::now();
    double total = std::chrono::duration<double>(t2 - t1).count();
    std::printf("TOTAL inference %.2f s for %.1f s audio: %.3f s per audio s; peak maxrss %ld MB\n", total,
                frames / 44100.0, total / (frames / 44100.0), maxRssKb() / 1024);

    FILE *o = std::fopen(argv[3], "wb");
    if (o) {
        std::fwrite(out.data(), 4, out.size(), o);
        std::fclose(o);
    }
    return 0;
}
