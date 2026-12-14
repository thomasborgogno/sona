#pragma once

#include <array>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <type_traits>

namespace sona {

/**
 * Lock-free "latest value" mailbox (seqlock) for one writer and one reader.
 * The writer never blocks; the reader gets either a consistent snapshot or nothing (and retries later).
 * Every write bumps the sequence, so the reader can tell whether a new value was posted.
 */
template <typename T>
class Mailbox {
    static_assert(std::is_trivially_copyable<T>::value, "Mailbox needs a trivially copyable type");
    static constexpr size_t kWords = (sizeof(T) + 7) / 8;

public:
    void write(const T& v) {
        uint64_t buf[kWords] = {};
        std::memcpy(buf, &v, sizeof(T));
        const uint32_t s = seq_.load(std::memory_order_relaxed);
        seq_.store(s + 1, std::memory_order_relaxed);
        std::atomic_thread_fence(std::memory_order_release);
        for (size_t i = 0; i < kWords; ++i) words_[i].store(buf[i], std::memory_order_relaxed);
        seq_.store(s + 2, std::memory_order_release);
    }

    /** Reads if a value newer than [lastSeq] is available and consistent. Updates [lastSeq]. */
    bool readIfNew(uint32_t& lastSeq, T& out) const {
        const uint32_t s1 = seq_.load(std::memory_order_acquire);
        if (s1 == lastSeq || (s1 & 1u)) return false;
        if (!readAt(s1, out)) return false;
        lastSeq = s1;
        return true;
    }

    /** Reads the current value (non-real-time callers; spins a bounded number of times). */
    bool read(T& out) const {
        for (int attempt = 0; attempt < 1000; ++attempt) {
            const uint32_t s1 = seq_.load(std::memory_order_acquire);
            if (s1 & 1u) continue;
            if (readAt(s1, out)) return true;
        }
        return false;
    }

    uint32_t seq() const { return seq_.load(std::memory_order_acquire); }

private:
    bool readAt(uint32_t s1, T& out) const {
        uint64_t buf[kWords];
        for (size_t i = 0; i < kWords; ++i) buf[i] = words_[i].load(std::memory_order_relaxed);
        std::atomic_thread_fence(std::memory_order_acquire);
        if (seq_.load(std::memory_order_relaxed) != s1) return false;
        std::memcpy(&out, buf, sizeof(T));
        return true;
    }

    std::atomic<uint32_t> seq_{0};
    std::array<std::atomic<uint64_t>, kWords> words_{};
};

}  // namespace sona
