// Thread configuration for demucs.cpp on big.LITTLE Android devices (shared by the JNI library and the benchmark).
#pragma once

#include <Eigen/Core>
#include <omp.h>
#include <sched.h>
#include <unistd.h>

#include <cstdio>
#include <algorithm>
#include <vector>

namespace sona {

/** Max frequency (kHz) of [cpu] from sysfs, or 0 if unknown. */
inline long cpuMaxFreqKhz(int cpu) {
    char path[96];
    std::snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", cpu);
    FILE *f = std::fopen(path, "re");
    if (f == nullptr) return 0;
    long khz = 0;
    if (std::fscanf(f, "%ld", &khz) != 1) khz = 0;
    std::fclose(f);
    return khz;
}

/**
 * CPUs of the process affinity mask that do not belong to the slowest cluster (i.e. the "big" cores),
 * or all allowed CPUs when the frequencies are unknown or uniform.
 * The process (main thread) mask is used, not the calling thread's: some ROMs narrow the affinity of
 * background/worker threads, which made several OpenMP threads share one core.
 */
inline cpu_set_t fastCpus(int *count) {
    cpu_set_t allowed;
    CPU_ZERO(&allowed);
    if (sched_getaffinity(getpid(), sizeof(allowed), &allowed) != 0) sched_getaffinity(0, sizeof(allowed), &allowed);
    std::vector<std::pair<int, long>> cpus;
    long minF = 0, maxF = 0;
    for (int c = 0; c < CPU_SETSIZE && c < 64; ++c) {
        if (!CPU_ISSET(c, &allowed)) continue;
        long f = cpuMaxFreqKhz(c);
        cpus.emplace_back(c, f);
        if (f > 0 && (minF == 0 || f < minF)) minF = f;
        if (f > maxF) maxF = f;
    }
    cpu_set_t fast;
    CPU_ZERO(&fast);
    int n = 0;
    for (auto &[c, f] : cpus) {
        if (minF == maxF || f > minF) {
            CPU_SET(c, &fast);
            ++n;
        }
    }
    if (n == 0) {
        fast = allowed;
        n = CPU_COUNT(&allowed);
    }
    *count = n;
    return fast;
}

/**
 * Uses [threads] OpenMP/Eigen threads (<= 0: one per fast core). When [pin] is set, the OpenMP worker threads are
 * restricted to the fast cores so that a thread on a LITTLE core does not hold back the statically scheduled
 * loops. The calling thread is pinned too: callers should save and restore its mask (see AffinityGuard).
 * Returns the number of threads used.
 */
inline int configureThreads(int threads, bool pin) {
    int nFast = 0;
    cpu_set_t fast = fastCpus(&nFast);
    if (threads <= 0) threads = nFast > 0 ? nFast : 1;
    omp_set_num_threads(threads);
    // The patched demucs.cpp parallelizes its large GEMMs itself (sona::gemm); Eigen's built-in OpenMP GEMM
    // busy-waits between threads and is slower than one thread on big.LITTLE, so keep it single-threaded.
    Eigen::setNbThreads(1);
    if (pin) {
        // One distinct fast core per thread (deterministic placement); fall back to the whole fast set when the
        // single core is not allowed (cpuset of the current process state).
        std::vector<int> cores;
        for (int c = 0; c < CPU_SETSIZE && c < 64; ++c)
            if (CPU_ISSET(c, &fast)) cores.push_back(c);
        std::sort(cores.begin(), cores.end(), [](int a, int b) { return cpuMaxFreqKhz(a) > cpuMaxFreqKhz(b); });
#pragma omp parallel num_threads(threads)
        {
            int t = omp_get_thread_num();
            bool done = false;
            if (!cores.empty()) {
                cpu_set_t one;
                CPU_ZERO(&one);
                CPU_SET(cores[t % cores.size()], &one);
                done = sched_setaffinity(0, sizeof(one), &one) == 0;
            }
            if (!done) sched_setaffinity(0, sizeof(fast), &fast);
        }
    }
    return threads;
}

/** Restores the calling thread's CPU affinity on destruction. */
class AffinityGuard {
public:
    AffinityGuard() { ok_ = sched_getaffinity(0, sizeof(saved_), &saved_) == 0; }
    ~AffinityGuard() {
        if (ok_) sched_setaffinity(0, sizeof(saved_), &saved_);
    }
    AffinityGuard(const AffinityGuard &) = delete;
    AffinityGuard &operator=(const AffinityGuard &) = delete;

private:
    cpu_set_t saved_{};
    bool ok_ = false;
};

} // namespace sona
