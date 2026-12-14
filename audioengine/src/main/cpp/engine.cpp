#include "engine.h"

#include <android/log.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <numeric>

#if defined(__x86_64__) || defined(__i386__)
#include <xmmintrin.h>
#endif

#define LOG_TAG "SonaAudio"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

namespace sona {

namespace {

constexpr double kPi = 3.14159265358979323846;
constexpr float kDipStep = 1.f / 240.f;        // 5 ms declick ramp
constexpr float kSongStartStep = 1.f / 48.f;   // 1 ms ramp when the song starts after a count-in
constexpr int kLoopXfFrames = 480;             // 10 ms loop crossfade
constexpr int64_t kMinLoopFrames = 2400;       // 50 ms
constexpr int kClickFrames = 2400;             // 50 ms click
constexpr float kInt16Scale = 1.f / 32768.f;
constexpr float kLimiterThreshold = 0.95f;
constexpr int kAutoBlock = 64;                 // automation target lookup granularity
constexpr int64_t kPrefetchFrames = 6 * kSampleRate;
constexpr int64_t kAdviseFrames = 10 * kSampleRate;

// One-pole smoothing for user gains (~10 ms time constant).
const float kUserCoef = 1.f - std::exp(-1.f / (0.010f * kSampleRate));
// Limiter release (~150 ms).
const float kLimiterRelease = std::exp(-1.f / (0.150f * kSampleRate));

// Flush denormals to zero on the calling thread (cheap; called at every callback).
inline void enableFlushToZero() {
#if defined(__x86_64__) || defined(__i386__)
    _mm_setcsr(_mm_getcsr() | 0x8040u);  // FTZ | DAZ
#elif defined(__aarch64__)
    uint64_t fpcr;
    asm volatile("mrs %0, fpcr" : "=r"(fpcr));
    asm volatile("msr fpcr, %0" : : "r"(fpcr | (uint64_t(1) << 24)));  // FZ
#endif
}

int64_t nowNanos() {
    timespec ts{};
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return int64_t(ts.tv_sec) * 1000000000LL + ts.tv_nsec;
}

std::vector<float> makeClick(double freq, float amp) {
    std::vector<float> w(kClickFrames);
    uint32_t rng = 0x12345678u;
    for (int i = 0; i < kClickFrames; ++i) {
        const double t = double(i) / kSampleRate;
        const double attack = std::min(1.0, i / 24.0);
        const double tone = std::sin(2 * kPi * freq * t) * std::exp(-t / 0.012);
        rng = rng * 1664525u + 1013904223u;
        const double noise = (double(rng >> 8) / double(1u << 24) * 2 - 1) * std::exp(-t / 0.0015);
        w[i] = float(amp * attack * (0.8 * tone + 0.35 * noise));
    }
    return w;
}

}  // namespace

// ------------------------------------------------------------------------------------------------
// Data

float Automation::at(int64_t frame) const {
    auto it = std::upper_bound(starts.begin(), starts.end(), frame);
    if (it == starts.begin()) return 1.f;
    return gains[size_t(it - starts.begin()) - 1];
}

Track::~Track() {
    if (mapBase) munmap(mapBase, mapLen);
}

// ------------------------------------------------------------------------------------------------
// Lifecycle

Engine::Engine() {
    primeL_.assign(kPrimeMax, 0.f);
    primeR_.assign(kPrimeMax, 0.f);
    clickAccent_ = makeClick(1760.0, 0.8f);
    clickNormal_ = makeClick(1175.0, 0.55f);
    stretch_.presetDefault(2, float(kSampleRate), true);
    stretch_.setTransposeSemitones(0.f);
    PubPos init{};
    init.master = 1.f;
    pubBox_.write(init);
    lastPub_ = init;
    worker_ = std::thread(&Engine::workerLoop, this);
}

Engine::~Engine() {
    {
        std::lock_guard<std::mutex> lk(wMutex_);
        shutdown_ = true;
    }
    wCv_.notify_all();
    if (worker_.joinable()) worker_.join();  // closes the stream
    songPtr_.store(nullptr);
    gridPtr_.store(nullptr);
}

// ------------------------------------------------------------------------------------------------
// Control thread

void Engine::retire(std::shared_ptr<const void> obj) {
    if (!obj) return;
    retired_.push_back({std::move(obj), audioEpoch_.load()});
}

void Engine::collectGarbage() {
    if (retired_.empty()) return;
    const uint64_t now = audioEpoch_.load();
    retired_.erase(std::remove_if(retired_.begin(), retired_.end(),
                                  [now](const Retired& r) { return (r.epoch & 1u) == 0 || r.epoch != now; }),
                   retired_.end());
}

Track* Engine::findTrack(int id) {
    if (!songOwner_) return nullptr;
    for (auto& t : songOwner_->tracks)
        if (t->id == id) return t.get();
    return nullptr;
}

void Engine::prefetch(const Song& song, int64_t frame, int64_t frames, bool advise) {
    const size_t page = size_t(sysconf(_SC_PAGESIZE));
    for (const auto& t : song.tracks) {
        const int64_t a = std::clamp<int64_t>(frame - t->offset, 0, t->frames);
        const int64_t b = std::clamp<int64_t>(frame + frames - t->offset, 0, t->frames);
        if (b <= a) continue;
        const size_t bytesPerFrame = size_t(2 * t->channels);
        const uintptr_t base = reinterpret_cast<uintptr_t>(t->mapBase);
        uintptr_t start = base + size_t(a) * bytesPerFrame;
        const uintptr_t end = base + size_t(b) * bytesPerFrame;
        start -= (start - base) % page;
        if (advise) {
            madvise(reinterpret_cast<void*>(start), end - start, MADV_WILLNEED);
        } else {
            volatile uint8_t sink = 0;
            for (uintptr_t p = start; p < end; p += page) sink = sink + *reinterpret_cast<const uint8_t*>(p);
            (void)sink;
        }
    }
}

int Engine::load(const std::vector<TrackSpec>& specs, int64_t durationFrames) {
    auto song = std::make_shared<Song>();
    song->duration = std::max<int64_t>(0, durationFrames);
    for (const auto& spec : specs) {
        if (int(song->tracks.size()) >= kMaxTracks) {
            LOGW("Too many tracks, ignoring %s", spec.path.c_str());
            break;
        }
        const int fd = open(spec.path.c_str(), O_RDONLY | O_CLOEXEC);
        if (fd < 0) {
            LOGW("Cannot open %s", spec.path.c_str());
            continue;
        }
        struct stat st{};
        const int channels = std::clamp(spec.channels, 1, 2);
        if (fstat(fd, &st) != 0 || st.st_size < 2 * channels) {
            close(fd);
            LOGW("Empty or unreadable %s", spec.path.c_str());
            continue;
        }
        const size_t len = size_t(st.st_size);
        void* base = mmap(nullptr, len, PROT_READ, MAP_PRIVATE, fd, 0);
        close(fd);
        if (base == MAP_FAILED) {
            LOGW("mmap failed for %s", spec.path.c_str());
            continue;
        }
        auto t = std::make_unique<Track>();
        t->id = spec.id;
        t->channels = channels;
        t->offset = spec.offset;
        t->frames = int64_t(len / size_t(2 * channels));
        t->data = static_cast<const int16_t*>(base);
        t->mapBase = base;
        t->mapLen = len;
        song->tracks.push_back(std::move(t));
    }
    prefetch(*song, 0, kAdviseFrames, true);
    const int loaded = int(song->tracks.size());

    std::lock_guard<std::mutex> lk(ctlMutex_);
    transportBox_.write({0, 0, 0});
    playingFlag_.store(false);
    seekBox_.write({0});
    lastSeekTarget_ = 0;
    loopBox_.write({0, 0, 0, 0});
    loopCount_.store(0);
    reachedEnd_.store(false);
    std::shared_ptr<Song> old = std::move(songOwner_);
    songOwner_ = std::move(song);
    songPtr_.store(songOwner_.get());
    retire(std::move(old));
    collectGarbage();
    LOGI("Loaded %d/%zu tracks, %lld frames", loaded, specs.size(), (long long)durationFrames);
    return loaded;
}

void Engine::unload() {
    std::lock_guard<std::mutex> lk(ctlMutex_);
    transportBox_.write({0, 0, 0});
    playingFlag_.store(false);
    seekBox_.write({0});
    lastSeekTarget_ = 0;
    loopBox_.write({0, 0, 0, 0});
    loopCount_.store(0);
    reachedEnd_.store(false);
    std::shared_ptr<Song> old = std::move(songOwner_);
    songPtr_.store(nullptr);
    retire(std::move(old));
    std::shared_ptr<const BeatGrid> oldGrid = std::move(gridOwner_);
    gridPtr_.store(nullptr);
    retire(std::move(oldGrid));
    collectGarbage();
}

void Engine::setTrackGain(int id, float gain) {
    std::lock_guard<std::mutex> lk(ctlMutex_);
    if (Track* t = findTrack(id)) t->userGain.store(std::isfinite(gain) ? std::clamp(gain, 0.f, 2.f) : 1.f);
}

void Engine::setTrackAutomation(int id, std::vector<int64_t> starts, std::vector<float> gains) {
    const size_t n = std::min(starts.size(), gains.size());
    auto a = std::make_shared<Automation>();
    std::vector<size_t> order(n);
    std::iota(order.begin(), order.end(), size_t(0));
    std::stable_sort(order.begin(), order.end(), [&](size_t x, size_t y) { return starts[x] < starts[y]; });
    a->starts.reserve(n);
    a->gains.reserve(n);
    for (size_t i : order) {
        a->starts.push_back(starts[i]);
        a->gains.push_back(std::isfinite(gains[i]) ? std::clamp(gains[i], 0.f, 4.f) : 1.f);
    }
    std::lock_guard<std::mutex> lk(ctlMutex_);
    Track* t = findTrack(id);
    if (!t) return;
    std::shared_ptr<const Automation> old = std::move(t->automationOwner);
    t->automationOwner = n > 0 ? std::shared_ptr<const Automation>(std::move(a)) : nullptr;
    t->automation.store(t->automationOwner.get());
    retire(std::move(old));
    collectGarbage();
}

void Engine::setAutomationFadeMs(int ms) { autoFadeMs_.store(std::clamp(ms, 0, 10000)); }

void Engine::play(int countInBeats, int64_t countInIntervalFrames) {
    {
        std::lock_guard<std::mutex> lk(ctlMutex_);
        reachedEnd_.store(false);
        playingFlag_.store(true);
        transportBox_.write({std::max<int64_t>(0, countInIntervalFrames), 1, std::clamp(countInBeats, 0, 64)});
        collectGarbage();
    }
    postTask(kTaskStart);
}

void Engine::pause() {
    std::lock_guard<std::mutex> lk(ctlMutex_);
    playingFlag_.store(false);
    transportBox_.write({0, 0, 0});
    collectGarbage();
}

void Engine::seekTo(int64_t frame) {
    std::lock_guard<std::mutex> lk(ctlMutex_);
    frame = std::max<int64_t>(0, frame);
    if (songOwner_) frame = std::min(frame, songOwner_->duration);
    reachedEnd_.store(false);
    seekBox_.write({frame});
    lastSeekTarget_ = frame;
    if (songOwner_) prefetch(*songOwner_, frame, kAdviseFrames, true);
    collectGarbage();
}

int64_t Engine::positionFrames() {
    std::lock_guard<std::mutex> lk(ctlMutex_);
    PubPos p;
    if (pubBox_.read(p)) lastPub_ = p; else p = lastPub_;
    if (seekBox_.seq() != p.seekSeq) return lastSeekTarget_;
    double pos = p.pos;
    if (p.rate > 0) {
        const double elapsed = std::clamp(double(nowNanos() - p.timeNs) * 1e-9, 0.0, 0.04);
        pos += elapsed * kSampleRate * p.rate;
    }
    const double maxPos = songOwner_ ? double(songOwner_->duration) : pos;
    return int64_t(std::clamp(pos, 0.0, std::max(0.0, maxPos)));
}

void Engine::setSpeed(float ratio) {
    speed_.store(std::isfinite(ratio) ? std::clamp(ratio, 0.25f, 2.f) : 1.f);
}

void Engine::setPitchSemitones(float semitones) {
    pitch_.store(std::isfinite(semitones) ? std::clamp(semitones, -24.f, 24.f) : 0.f);
}

void Engine::setLoop(int64_t start, int64_t end) {
    std::lock_guard<std::mutex> lk(ctlMutex_);
    start = std::max<int64_t>(0, start);
    end = std::max(end, start + kMinLoopFrames);
    loopBox_.write({start, end, 1, 0});
    loopCount_.store(0);
    if (songOwner_) prefetch(*songOwner_, start, kAdviseFrames, true);
    collectGarbage();
}

void Engine::clearLoop() {
    std::lock_guard<std::mutex> lk(ctlMutex_);
    loopBox_.write({0, 0, 0, 0});
    loopCount_.store(0);
}

void Engine::setBeatGrid(std::vector<int64_t> frames, std::vector<int32_t> beatInBar) {
    const size_t n = std::min(frames.size(), beatInBar.size());
    auto g = std::make_shared<BeatGrid>();
    std::vector<size_t> order(n);
    std::iota(order.begin(), order.end(), size_t(0));
    std::stable_sort(order.begin(), order.end(), [&](size_t x, size_t y) { return frames[x] < frames[y]; });
    g->frames.reserve(n);
    g->beatInBar.reserve(n);
    for (size_t i : order) {
        g->frames.push_back(frames[i]);
        g->beatInBar.push_back(beatInBar[i]);
    }
    std::lock_guard<std::mutex> lk(ctlMutex_);
    std::shared_ptr<const BeatGrid> old = std::move(gridOwner_);
    gridOwner_ = n > 0 ? std::shared_ptr<const BeatGrid>(std::move(g)) : nullptr;
    gridPtr_.store(gridOwner_.get());
    retire(std::move(old));
    collectGarbage();
}

void Engine::setMetronome(bool enabled, float gain) {
    metroGain_.store(std::isfinite(gain) ? std::clamp(gain, 0.f, 2.f) : 0.8f);
    metroOn_.store(enabled);
}

void Engine::fadeMaster(float target, int durationMs) {
    std::lock_guard<std::mutex> lk(ctlMutex_);
    target = std::isfinite(target) ? std::clamp(target, 0.f, 2.f) : 1.f;
    durationMs = std::clamp(durationMs, 0, 600000);
    fadeBox_.write({target, durationMs});
    lastFadeTarget_ = target;
    lastFadeMs_ = durationMs;
}

float Engine::masterGain() {
    std::lock_guard<std::mutex> lk(ctlMutex_);
    PubPos p;
    if (pubBox_.read(p)) lastPub_ = p; else p = lastPub_;
    if (fadeBox_.seq() != p.fadeSeq && lastFadeMs_ == 0) return lastFadeTarget_;
    return p.master;
}

// ------------------------------------------------------------------------------------------------
// Worker thread: stream lifecycle, idle stop, latency, prefetch, garbage collection

void Engine::postTask(uint32_t task) {
    {
        std::lock_guard<std::mutex> lk(wMutex_);
        tasks_ |= task;
    }
    wCv_.notify_all();
}

bool Engine::openStream() {
    oboe::AudioStreamBuilder b;
    b.setDirection(oboe::Direction::Output)
        ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
        ->setSharingMode(oboe::SharingMode::Shared)
        ->setFormat(oboe::AudioFormat::Float)
        ->setChannelCount(oboe::ChannelCount::Stereo)
        ->setSampleRate(kSampleRate)
        ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
        ->setFormatConversionAllowed(true)
        ->setChannelConversionAllowed(true)
        ->setUsage(oboe::Usage::Media)
        ->setContentType(oboe::ContentType::Music)
        ->setDataCallback(this)
        ->setErrorCallback(this);
    const oboe::Result r = b.openStream(stream_);
    if (r != oboe::Result::OK || !stream_) {
        LOGW("openStream failed: %s", oboe::convertToText(r));
        stream_.reset();
        return false;
    }
    // A few bursts of headroom: the stretcher's work is bursty.
    const int32_t burst = stream_->getFramesPerBurst();
    if (burst > 0) stream_->setBufferSizeInFrames(std::min(stream_->getBufferCapacityInFrames(), burst * 4));
    LOGI("Stream open: %d Hz, %d ch, burst %d", stream_->getSampleRate(), stream_->getChannelCount(), burst);
    return true;
}

void Engine::closeStream() {
    if (stream_) {
        stream_->stop();
        stream_->close();
        stream_.reset();
    }
    streamRunning_ = false;
}

void Engine::workerLoop() {
    int idleTicks = 0;
    std::unique_lock<std::mutex> lk(wMutex_);
    while (!shutdown_) {
        auto ready = [this] { return tasks_ != 0 || shutdown_; };
        if (streamRunning_) wCv_.wait_for(lk, std::chrono::milliseconds(250), ready);
        else wCv_.wait(lk, ready);
        if (shutdown_) break;
        const uint32_t t = tasks_;
        tasks_ = 0;
        lk.unlock();

        if (t & kTaskReopen) {
            LOGI("Stream disconnected, reopening");
            closeStream();
            if (playingFlag_.load()) {
                if (openStream()) streamRunning_ = stream_->requestStart() == oboe::Result::OK;
            }
        }
        if (t & kTaskStart) {
            idleTicks = 0;
            if (!stream_) openStream();
            if (stream_ && !streamRunning_) {
                oboe::Result r = stream_->requestStart();
                if (r != oboe::Result::OK) {
                    LOGW("requestStart failed (%s), reopening", oboe::convertToText(r));
                    closeStream();
                    if (openStream()) r = stream_->requestStart();
                }
                streamRunning_ = stream_ && r == oboe::Result::OK;
            }
        }
        if (streamRunning_ && stream_) {
            auto lat = stream_->calculateLatencyMillis();
            if (lat) devLatencyFrames_.store(int(std::clamp(lat.value(), 0.0, 500.0) * kSampleRate / 1000.0));
            if (!playingFlag_.load() && audioIdle_.load()) {
                if (++idleTicks >= 3) {  // stop after ~0.5-0.75 s of silence to save battery
                    stream_->stop();  // blocking is fine here
                    streamRunning_ = false;
                    idleTicks = 0;
                }
            } else {
                idleTicks = 0;
            }
        }
        {
            std::shared_ptr<Song> song;
            int64_t pos = 0;
            {
                std::lock_guard<std::mutex> cl(ctlMutex_);
                collectGarbage();
                if (streamRunning_) {
                    song = songOwner_;
                    PubPos p;
                    if (pubBox_.read(p)) pos = int64_t(p.pos);
                }
            }
            if (song) prefetch(*song, pos, kPrefetchFrames, false);
        }
        lk.lock();
    }
    lk.unlock();
    closeStream();
}

void Engine::onErrorAfterClose(oboe::AudioStream*, oboe::Result error) {
    if (error == oboe::Result::ErrorDisconnected) postTask(kTaskReopen);
    else LOGW("Stream error: %s", oboe::convertToText(error));
}

// ------------------------------------------------------------------------------------------------
// Audio thread

oboe::DataCallbackResult Engine::onAudioReady(oboe::AudioStream* stream, void* audioData, int32_t numFrames) {
    audioEpoch_.fetch_add(1);  // odd: in callback
    enableFlushToZero();
    float* out = static_cast<float*>(audioData);
    const int ch = std::max(1, stream->getChannelCount());

    pollMessages();
    int done = 0;
    while (done < numFrames) {
        const int n = std::min(kChunk, numFrames - done);
        std::fill(mixL_, mixL_ + n, 0.f);
        std::fill(mixR_, mixR_ + n, 0.f);
        renderChunk(mixL_, mixR_, n);
        float* o = out + size_t(done) * size_t(ch);
        for (int i = 0; i < n; ++i) {
            float l = mixL_[i], r = mixR_[i];
            // Peak limiter: instant attack, smooth release; then a hard safety clamp.
            const float peak = std::max(std::fabs(l), std::fabs(r));
            limEnv_ = peak > limEnv_ ? peak : peak + (limEnv_ - peak) * kLimiterRelease;
            if (limEnv_ > kLimiterThreshold) {
                const float g = kLimiterThreshold / limEnv_;
                l *= g;
                r *= g;
            }
            if (limEnv_ < 1e-9f) limEnv_ = 0.f;
            l = std::clamp(l, -1.f, 1.f);
            r = std::clamp(r, -1.f, 1.f);
            if (ch == 1) {
                o[i] = 0.5f * (l + r);
            } else {
                o[i * ch] = l;
                o[i * ch + 1] = r;
                for (int c = 2; c < ch; ++c) o[i * ch + c] = 0.f;
            }
        }
        done += n;
    }

    PubPos p{};
    if (state_ == State::Playing) {
        const double idx = outIdx_ - double(devLatencyFrames_.load(std::memory_order_relaxed)) * speedEff_;
        p.pos = std::max(0.0, mapIdx(idx).pos);
        p.rate = dkTarget_ > 0.f ? speedEff_ : 0.0;
    } else {
        p.pos = double(basePos_);
        p.rate = 0.0;
    }
    if (pendingSeek_) {
        p.pos = double(pendingSeekFrame_);
        p.rate = 0.0;
    }
    p.timeNs = nowNanos();
    p.seekSeq = seekSeen_;
    p.fadeSeq = fadeSeen_;
    p.master = master_;
    pubBox_.write(p);

    bool voicesIdle = true;
    for (const Voice& v : voices_) voicesIdle = voicesIdle && v.wave == nullptr;
    audioIdle_.store(state_ == State::Stopped && voicesIdle && !pendingStart_);

    audioEpoch_.fetch_add(1);  // even: out of callback
    return oboe::DataCallbackResult::Continue;
}

void Engine::pollMessages() {
    const Song* s = songPtr_.load();
    if (s != song_) {
        song_ = s;
        state_ = State::Stopped;
        dk_ = 0.f;
        dkTarget_ = 0.f;
        needPrime_ = true;
        pendingSeek_ = pendingReprime_ = pendingStop_ = pendingStart_ = false;
        basePos_ = 0;
        resetRamps();
    }

    SeekMsg sm{};
    if (seekBox_.readIfNew(seekSeen_, sm)) {
        pendingSeek_ = true;
        pendingSeekFrame_ = sm.frame;
    }

    LoopMsg lm{};
    if (loopBox_.readIfNew(loopSeen_, lm)) {
        loopOn_ = lm.enabled != 0 && lm.end > lm.start;
        loopStart_ = lm.start;
        loopEnd_ = lm.end;
        loopXf_ = loopOn_ ? int(std::min<int64_t>(kLoopXfFrames, (lm.end - lm.start) / 4)) : 0;
        if (loopOn_ && state_ == State::Playing && !pendingSeek_) {
            const double heard = mapIdx(outIdx_).pos;
            if (heard >= double(loopEnd_)) {
                pendingSeek_ = true;
                pendingSeekFrame_ = loopStart_;
            } else if (readPos_ >= loopEnd_) {
                pendingReprime_ = true;  // the read cursor already ran past the new loop end
            }
        }
    }

    TransportMsg tm{};
    if (transportBox_.readIfNew(transportSeen_, tm)) {
        if (tm.play) {
            if (state_ == State::Stopped) {
                pendingStart_ = true;
                ciBeatsReq_ = tm.countInBeats;
                ciIntervalReq_ = tm.countInInterval;
            }
            pendingStop_ = false;
        } else {
            pendingStart_ = false;
            if (state_ != State::Stopped) pendingStop_ = true;
        }
    }

    FadeMsg fm{};
    if (fadeBox_.readIfNew(fadeSeen_, fm)) {
        masterTarget_ = fm.target;
        if (fm.ms <= 0) {
            master_ = fm.target;
            masterStep_ = 0.f;
        } else {
            masterStep_ = std::max(1e-7f, std::fabs(fm.target - master_) / float(fm.ms * (kSampleRate / 1000)));
        }
    }

    const int fadeFrames = std::max(1, autoFadeMs_.load(std::memory_order_relaxed) * (kSampleRate / 1000));
    autoStep_ = 1.f / float(fadeFrames);
    autoLookahead_ = fadeFrames / 2;

    const float sp = speed_.load(std::memory_order_relaxed);
    const float pt = pitch_.load(std::memory_order_relaxed);
    if (pt != curPitch_) {
        stretch_.setTransposeSemitones(pt, 8000.f / float(kSampleRate));
        curPitch_ = pt;
    }
    speedReq_ = sp;
    desiredStretch_ = std::fabs(sp - 1.f) > 1e-4f || std::fabs(pt) > 1e-3f;
    if (stretchMode_ && desiredStretch_) speedEff_ = sp;
}

void Engine::handlePending() {
    const bool modeChange = desiredStretch_ != stretchMode_;
    const bool needsDip = pendingSeek_ || pendingReprime_ || pendingStop_ || modeChange;
    if (!needsDip && !pendingStart_) {
        if (state_ == State::Playing && dkTarget_ < 1.f) {
            dkTarget_ = 1.f;
            dkStep_ = kDipStep;
        }
        return;
    }
    if (state_ == State::Playing && needsDip) {
        dkTarget_ = 0.f;
        dkStep_ = kDipStep;
        if (dk_ > 0.f) return;  // wait for the fade-out to finish
    }

    // Silent now: apply everything.
    const int64_t dur = song_ ? song_->duration : 0;
    if (state_ == State::Playing) {
        basePos_ = std::clamp<int64_t>(int64_t(std::llround(mapIdx(outIdx_).pos)), 0, dur);
        needPrime_ = true;
    }
    if (modeChange) {
        stretchMode_ = desiredStretch_;
        needPrime_ = true;
    }
    speedEff_ = stretchMode_ ? speedReq_ : 1.f;
    if (pendingReprime_) needPrime_ = true;
    if (pendingSeek_) {
        basePos_ = std::clamp<int64_t>(pendingSeekFrame_, 0, dur);
        needPrime_ = true;
    }
    if (pendingStop_) state_ = State::Stopped;
    if (pendingStart_ && state_ == State::Stopped) {
        if (!song_) {
            playingFlag_.store(false);
        } else {
            if (loopOn_ && basePos_ >= loopEnd_) basePos_ = loopStart_;
            if (basePos_ >= song_->duration) {
                reachedEnd_.store(true);
                playingFlag_.store(false);
            } else {
                needPrime_ = true;
                if (ciBeatsReq_ > 0 && ciIntervalReq_ > 0) {
                    state_ = State::CountIn;
                    ciBeats_ = ciBeatsReq_;
                    ciPeriod_ = double(ciIntervalReq_) / double(speedEff_);
                    ciElapsed_ = 0;
                    ciNext_ = 0;
                    dk_ = 0.f;
                } else {
                    state_ = State::Playing;
                    dk_ = 0.f;
                    dkStep_ = kDipStep;
                }
            }
        }
    }
    pendingSeek_ = pendingReprime_ = pendingStop_ = pendingStart_ = false;
    if (state_ == State::Playing) dkTarget_ = 1.f;
}

void Engine::resetRamps() {
    if (!song_) return;
    const int nt = std::min<int>(int(song_->tracks.size()), kMaxTracks);
    for (int t = 0; t < nt; ++t) {
        const Track& tr = *song_->tracks[size_t(t)];
        ramps_.user[t] = tr.userGain.load(std::memory_order_relaxed);
        const Automation* au = tr.automation.load(std::memory_order_acquire);
        ramps_.autom[t] = au ? au->at(basePos_) : 1.f;
    }
}

void Engine::prime() {
    needPrime_ = false;
    readPos_ = basePos_;
    inFrac_ = 0;
    resetRamps();
    pushSeg(C_, readPos_, false);
    resetC_ = C_;
    lastCountedSeg_ = segCount_ - 1;
    if (stretchMode_) {
        const int len = std::clamp(stretch_.outputSeekLength(speedEff_), 0, kPrimeMax);
        for (int done = 0; done < len;) {
            const int k = std::min(kMaxIn, len - done);
            readSource(k, primeL_.data() + done, primeR_.data() + done);
            done += k;
        }
        float* in[2] = {primeL_.data(), primeR_.data()};
        stretch_.outputSeek(in, len);
        latIn_ = double(stretch_.inputLatency()) + double(stretch_.outputLatency()) * speedEff_;
    } else {
        latIn_ = 0;
    }
    outIdx_ = double(C_) - latIn_;
}

void Engine::renderChunk(float* L, float* R, int n) {
    handlePending();
    if (state_ != State::Stopped && !song_) state_ = State::Stopped;
    if (needPrime_ && state_ != State::Stopped) prime();

    if (state_ == State::CountIn) {
        const double remain = ciBeats_ * ciPeriod_ - ciElapsed_;
        const int m = remain <= 0 ? 0 : int(std::min<double>(n, std::ceil(remain)));
        const float g = metroGain_.load(std::memory_order_relaxed);
        while (ciNext_ < ciBeats_) {
            const double t = ciNext_ * ciPeriod_ - ciElapsed_;
            if (t >= double(m)) break;
            triggerClick(std::clamp(int(t), 0, n - 1), ciNext_ == 0, g);
            ++ciNext_;
        }
        ciElapsed_ += m;
        if (m < n) {
            state_ = State::Playing;
            dk_ = 0.f;
            dkTarget_ = 1.f;
            dkStep_ = kSongStartStep;
            renderSong(L + m, R + m, n - m, m);
        }
    } else if (state_ == State::Playing) {
        renderSong(L, R, n, 0);
    }
    renderClicks(L, R, n);
}

void Engine::renderSong(float* L, float* R, int n, int off) {
    const double idxA = outIdx_;
    const float sp = speedEff_;
    if (stretchMode_) {
        const double want = n * double(sp) + inFrac_;
        const int inCount = std::clamp(int(want), 0, kMaxIn);
        inFrac_ = want - inCount;
        readSource(inCount, inL_, inR_);
        float* ins[2] = {inL_, inR_};
        float* outs[2] = {songL_, songR_};
        stretch_.process(ins, inCount, outs, n);
        latIn_ = double(stretch_.inputLatency()) + double(stretch_.outputLatency()) * sp;
    } else {
        readSource(n, songL_, songR_);
        latIn_ = 0;
    }
    outIdx_ = double(C_) - latIn_;
    const double idxB = outIdx_;

    for (int i = 0; i < n; ++i) {
        if (dk_ < dkTarget_) dk_ = std::min(dkTarget_, dk_ + dkStep_);
        else if (dk_ > dkTarget_) dk_ = std::max(dkTarget_, dk_ - dkStep_);
        if (master_ < masterTarget_) master_ = std::min(masterTarget_, master_ + masterStep_);
        else if (master_ > masterTarget_) master_ = std::max(masterTarget_, master_ - masterStep_);
        const float g = dk_ * master_;
        L[i] += songL_[i] * g;
        R[i] += songR_[i] * g;
    }

    const MapResult mb = mapIdx(idxB);
    const BeatGrid* grid = gridPtr_.load(std::memory_order_acquire);
    if (grid && metroOn_.load(std::memory_order_relaxed) && dkTarget_ > 0.f && idxB > idxA) {
        const MapResult ma = mapIdx(idxA);
        if (ma.segId == mb.segId) {
            scanBeats(grid, ma.pos, mb.pos, 0, n, off);
        } else {
            const uint64_t nid = ma.segId + 1;
            if (nid < segCount_ && segCount_ - nid <= uint64_t(kSegs) && segCount_ - ma.segId <= uint64_t(kSegs)) {
                const Seg& s0 = segs_[ma.segId % kSegs];
                const Seg& s1 = segs_[nid % kSegs];
                const double endA = double(s0.src) + double(s1.c - s0.c);
                const double jb = std::clamp((double(s1.c) - idxA) / (idxB - idxA) * n, 0.0, double(n));
                scanBeats(grid, ma.pos, endA, 0, jb, off);
                if (mb.segId == nid) scanBeats(grid, double(s1.src), mb.pos, jb, n, off);
            }
        }
    }

    for (uint64_t id = lastCountedSeg_ + 1; id <= mb.segId && id < segCount_; ++id) {
        if (segCount_ - id <= uint64_t(kSegs) && segs_[id % kSegs].wrap) loopCount_.fetch_add(1);
    }
    lastCountedSeg_ = std::max(lastCountedSeg_, mb.segId);

    if (song_ && mb.pos >= double(song_->duration)) {
        state_ = State::Stopped;
        basePos_ = song_->duration;
        needPrime_ = true;
        dk_ = dkTarget_ = 0.f;
        reachedEnd_.store(true);
        playingFlag_.store(false);
    }
}

void Engine::readSource(int n, float* L, float* R) {
    int done = 0;
    while (done < n) {
        const int64_t p = readPos_;
        int k = n - done;
        const bool inLoop = loopOn_ && p < loopEnd_;
        if (inLoop) k = int(std::min<int64_t>(k, loopEnd_ - p));
        mixTracks(p, k, L + done, R + done, ramps_);
        if (inLoop && loopXf_ > 0) {
            // Crossfade the end of the loop with the material just before the loop start.
            const int64_t xs = loopEnd_ - loopXf_;
            const int64_t a = std::max(p, xs);
            const int64_t b = p + k;
            if (a < b) {
                const int m = int(b - a);
                Ramps rc = ramps_;
                mixTracks(loopStart_ - (loopEnd_ - a), m, tmpL_, tmpR_, rc);
                float* l = L + done + (a - p);
                float* r = R + done + (a - p);
                for (int i = 0; i < m; ++i) {
                    const double t = (double(a - xs + i) + 0.5) / loopXf_;
                    const float wo = float(std::cos(t * kPi * 0.5));
                    const float wi = float(std::sin(t * kPi * 0.5));
                    l[i] = l[i] * wo + tmpL_[i] * wi;
                    r[i] = r[i] * wo + tmpR_[i] * wi;
                }
            }
        }
        readPos_ += k;
        C_ += k;
        done += k;
        if (inLoop && readPos_ >= loopEnd_) {
            readPos_ = loopStart_;
            pushSeg(C_, readPos_, true);
        }
    }
}

void Engine::mixTracks(int64_t pos, int n, float* L, float* R, Ramps& rp) {
    std::fill(L, L + n, 0.f);
    std::fill(R, R + n, 0.f);
    if (!song_) return;
    const int64_t dur = song_->duration;
    const int nt = std::min<int>(int(song_->tracks.size()), kMaxTracks);
    for (int t = 0; t < nt; ++t) {
        const Track& tr = *song_->tracks[size_t(t)];
        const float ut = tr.userGain.load(std::memory_order_relaxed);
        const Automation* au = tr.automation.load(std::memory_order_acquire);
        float ug = rp.user[t];
        float ag = rp.autom[t];
        const float step = autoStep_;
        for (int s0 = 0; s0 < n; s0 += kAutoBlock) {
            const int m = std::min(kAutoBlock, n - s0);
            const int64_t sp = pos + s0;
            const float at = au ? au->at(sp + autoLookahead_) : 1.f;
            const int64_t lo = std::max<int64_t>({0, -sp, tr.offset - sp});
            const int64_t hi = std::min<int64_t>({int64_t(m), dur - sp, tr.offset + tr.frames - sp});
            const int64_t tf0 = sp - tr.offset;
            for (int i = 0; i < m; ++i) {
                const float du = ut - ug;
                ug = std::fabs(du) < 1e-6f ? ut : ug + du * kUserCoef;
                const float da = at - ag;
                ag += da > step ? step : (da < -step ? -step : da);
                if (i < lo || i >= hi) continue;
                const float g = ug * ag * kInt16Scale;
                if (tr.channels == 1) {
                    const float v = float(tr.data[tf0 + i]) * g;
                    L[s0 + i] += v;
                    R[s0 + i] += v;
                } else {
                    const int16_t* f = tr.data + (tf0 + i) * 2;
                    L[s0 + i] += float(f[0]) * g;
                    R[s0 + i] += float(f[1]) * g;
                }
            }
        }
        rp.user[t] = ug;
        rp.autom[t] = ag;
    }
}

void Engine::pushSeg(int64_t c, int64_t src, bool wrap) {
    segs_[segCount_ % kSegs] = Seg{c, src, segCount_, wrap};
    ++segCount_;
}

Engine::MapResult Engine::mapIdx(double idx) const {
    if (segCount_ == 0) return {double(basePos_), 0};
    if (idx < double(resetC_)) idx = double(resetC_);
    const uint64_t lo = segCount_ > uint64_t(kSegs) ? segCount_ - kSegs : 0;
    for (uint64_t k = segCount_; k-- > lo;) {
        const Seg& s = segs_[k % kSegs];
        if (double(s.c) <= idx) return {double(s.src) + (idx - double(s.c)), s.id};
    }
    const Seg& s = segs_[lo % kSegs];
    return {double(s.src), s.id};
}

void Engine::scanBeats(const BeatGrid* grid, double a, double b, double j0, double j1, int off) {
    if (b <= a) return;
    const auto& f = grid->frames;
    auto it = std::lower_bound(f.begin(), f.end(), int64_t(std::ceil(a)));
    const float g = metroGain_.load(std::memory_order_relaxed) * master_;
    for (; it != f.end() && double(*it) < b; ++it) {
        const double j = j0 + (double(*it) - a) / (b - a) * (j1 - j0);
        const int offset = off + std::clamp(int(j), 0, kChunk - 1);
        triggerClick(std::min(offset, kChunk - 1), grid->beatInBar[size_t(it - f.begin())] == 1, g);
    }
}

void Engine::triggerClick(int offset, bool accent, float gain) {
    if (gain <= 0.f) return;
    Voice* v = nullptr;
    for (Voice& c : voices_) {
        if (c.wave == nullptr) { v = &c; break; }
    }
    if (!v) {  // steal the most advanced voice
        v = &voices_[0];
        for (Voice& c : voices_) if (c.pos > v->pos) v = &c;
    }
    const std::vector<float>& w = accent ? clickAccent_ : clickNormal_;
    v->wave = w.data();
    v->len = int(w.size());
    v->pos = 0;
    v->delay = offset;
    v->gain = gain;
}

void Engine::renderClicks(float* L, float* R, int n) {
    for (Voice& v : voices_) {
        if (!v.wave) continue;
        int i = std::min(v.delay, n);
        v.delay = std::max(0, v.delay - n);
        for (; i < n && v.pos < v.len; ++i) {
            const float s = v.wave[v.pos++] * v.gain;
            L[i] += s;
            R[i] += s;
        }
        if (v.pos >= v.len) v.wave = nullptr;
    }
}

}  // namespace sona
