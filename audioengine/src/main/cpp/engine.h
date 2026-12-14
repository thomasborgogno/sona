#pragma once

#include <oboe/Oboe.h>

#include <atomic>
#include <condition_variable>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "mailbox.h"
#include "signalsmith-stretch/signalsmith-stretch.h"

namespace sona {

constexpr int kSampleRate = 48000;
constexpr int kMaxTracks = 8;
constexpr int kChunk = 256;               // internal render block (output frames)
constexpr int kMaxIn = kChunk * 2 + 16;   // max source frames per block (speed <= 2)
constexpr int kPrimeMax = 32768;          // max stretcher pre-roll input
constexpr int kSegs = 64;                 // position-map ring size
constexpr int kVoices = 4;                // concurrent metronome clicks

/** Immutable piecewise-constant gain curve (source frames). */
struct Automation {
    std::vector<int64_t> starts;
    std::vector<float> gains;
    float at(int64_t frame) const;
};

/** Immutable beat grid (source frames). */
struct BeatGrid {
    std::vector<int64_t> frames;
    std::vector<int32_t> beatInBar;
};

/** A memory-mapped track. Immutable except the atomics. */
struct Track {
    int id = 0;
    int channels = 1;
    int64_t offset = 0;
    int64_t frames = 0;
    const int16_t* data = nullptr;
    void* mapBase = nullptr;
    size_t mapLen = 0;
    std::atomic<float> userGain{1.f};
    std::atomic<const Automation*> automation{nullptr};
    std::shared_ptr<const Automation> automationOwner;  // control side only
    ~Track();
};

struct Song {
    std::vector<std::unique_ptr<Track>> tracks;
    int64_t duration = 0;
};

struct TrackSpec {
    int id;
    std::string path;
    int channels;
    int64_t offset;
};

/**
 * Real-time multi-track player.
 * Threads: control (JNI callers, serialized by ctlMutex_), audio (Oboe callback, lock-free), worker (stream
 * open/start/stop/reopen, garbage collection, page prefetch). The audio thread only reads atomics/mailboxes and
 * raw pointers to immutable objects; replaced objects are retired and freed once no callback can still see them.
 */
class Engine : public oboe::AudioStreamDataCallback, public oboe::AudioStreamErrorCallback {
public:
    Engine();
    ~Engine() override;

    int load(const std::vector<TrackSpec>& specs, int64_t durationFrames);
    void unload();
    void setTrackGain(int id, float gain);
    void setTrackAutomation(int id, std::vector<int64_t> starts, std::vector<float> gains);
    void setAutomationFadeMs(int ms);
    void play(int countInBeats, int64_t countInIntervalFrames);
    void pause();
    void seekTo(int64_t frame);
    int64_t positionFrames();
    bool isPlaying() const { return playingFlag_.load(); }
    bool reachedEnd() const { return reachedEnd_.load(); }
    int loopCount() const { return loopCount_.load(); }
    void setSpeed(float ratio);
    void setPitchSemitones(float semitones);
    void setLoop(int64_t start, int64_t end);
    void clearLoop();
    void setBeatGrid(std::vector<int64_t> frames, std::vector<int32_t> beatInBar);
    void setMetronome(bool enabled, float gain);
    void fadeMaster(float target, int durationMs);
    float masterGain();

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream* stream, void* audioData, int32_t numFrames) override;
    void onErrorAfterClose(oboe::AudioStream* stream, oboe::Result error) override;

private:
    // ---- messages (control -> audio) ----
    struct SeekMsg { int64_t frame; };
    struct LoopMsg { int64_t start; int64_t end; int32_t enabled; int32_t pad; };
    struct TransportMsg { int64_t countInInterval; int32_t play; int32_t countInBeats; };
    struct FadeMsg { float target; int32_t ms; };
    // ---- published state (audio -> control) ----
    struct PubPos { double pos; double rate; int64_t timeNs; uint32_t seekSeq; uint32_t fadeSeq; float master; float pad; };

    struct Seg { int64_t c; int64_t src; uint64_t id; bool wrap; };
    struct MapResult { double pos; uint64_t segId; };
    struct Voice { const float* wave = nullptr; int len = 0; int pos = 0; int delay = 0; float gain = 0; };
    struct Ramps { float user[kMaxTracks]; float autom[kMaxTracks]; };
    enum class State { Stopped, CountIn, Playing };

    // control helpers (ctlMutex_ held)
    void retire(std::shared_ptr<const void> obj);
    void collectGarbage();
    Track* findTrack(int id);
    void prefetch(const Song& song, int64_t frame, int64_t frames, bool advise);

    // worker
    enum Task : uint32_t { kTaskStart = 1, kTaskReopen = 2 };
    void postTask(uint32_t task);
    void workerLoop();
    bool openStream();
    void closeStream();

    // audio thread
    void pollMessages();
    void handlePending();
    void prime();
    void renderChunk(float* L, float* R, int n);
    void renderSong(float* L, float* R, int n, int off);
    void readSource(int n, float* L, float* R);
    void mixTracks(int64_t pos, int n, float* L, float* R, Ramps& ramps);
    void pushSeg(int64_t c, int64_t src, bool wrap);
    MapResult mapIdx(double idx) const;
    void scanBeats(const BeatGrid* grid, double a, double b, double j0, double j1, int off);
    void triggerClick(int offset, bool accent, float gain);
    void renderClicks(float* L, float* R, int n);
    void resetRamps();

    // ---- shared ----
    std::atomic<const Song*> songPtr_{nullptr};
    std::atomic<const BeatGrid*> gridPtr_{nullptr};
    Mailbox<SeekMsg> seekBox_;
    Mailbox<LoopMsg> loopBox_;
    Mailbox<TransportMsg> transportBox_;
    Mailbox<FadeMsg> fadeBox_;
    Mailbox<PubPos> pubBox_;
    std::atomic<float> speed_{1.f};
    std::atomic<float> pitch_{0.f};
    std::atomic<int> autoFadeMs_{30};
    std::atomic<bool> metroOn_{false};
    std::atomic<float> metroGain_{0.8f};
    std::atomic<bool> playingFlag_{false};
    std::atomic<bool> reachedEnd_{false};
    std::atomic<int> loopCount_{0};
    std::atomic<bool> audioIdle_{true};
    std::atomic<int> devLatencyFrames_{0};
    std::atomic<uint64_t> audioEpoch_{0};  // odd while a callback runs

    // ---- control side ----
    std::mutex ctlMutex_;
    std::shared_ptr<Song> songOwner_;
    std::shared_ptr<const BeatGrid> gridOwner_;
    struct Retired { std::shared_ptr<const void> obj; uint64_t epoch; };
    std::vector<Retired> retired_;
    int64_t lastSeekTarget_ = 0;
    float lastFadeTarget_ = 1.f;
    int lastFadeMs_ = 0;
    PubPos lastPub_{};

    // ---- worker ----
    std::mutex wMutex_;
    std::condition_variable wCv_;
    uint32_t tasks_ = 0;
    bool shutdown_ = false;
    std::thread worker_;
    std::shared_ptr<oboe::AudioStream> stream_;  // worker thread only
    bool streamRunning_ = false;                 // worker thread only

    // ---- audio thread only ----
    const Song* song_ = nullptr;
    State state_ = State::Stopped;
    int64_t basePos_ = 0;   // where (re)start begins; position while stopped
    int64_t readPos_ = 0;   // source read cursor
    int64_t C_ = 0;         // total source frames fed (monotonic)
    int64_t resetC_ = 0;
    double outIdx_ = 0;     // input index of the next output frame (C_ - latency)
    double latIn_ = 0;
    double inFrac_ = 0;
    bool stretchMode_ = false;
    bool desiredStretch_ = false;
    bool needPrime_ = true;
    float speedEff_ = 1.f;
    float speedReq_ = 1.f;
    float curPitch_ = 0.f;
    bool pendingSeek_ = false, pendingReprime_ = false, pendingStop_ = false, pendingStart_ = false;
    int64_t pendingSeekFrame_ = 0;
    int ciBeatsReq_ = 0;
    int64_t ciIntervalReq_ = 0;
    float dk_ = 0.f, dkTarget_ = 0.f, dkStep_ = 1.f / 240.f;
    float master_ = 1.f, masterTarget_ = 1.f, masterStep_ = 0.f;
    bool loopOn_ = false;
    int64_t loopStart_ = 0, loopEnd_ = 0;
    int loopXf_ = 0;
    int ciBeats_ = 0, ciNext_ = 0;
    double ciPeriod_ = 0, ciElapsed_ = 0;
    Seg segs_[kSegs]{};
    uint64_t segCount_ = 0, lastCountedSeg_ = 0;
    Ramps ramps_{};
    Voice voices_[kVoices];
    float limEnv_ = 0.f;
    float autoStep_ = 1.f / 1440.f;
    int64_t autoLookahead_ = 720;
    uint32_t seekSeen_ = 0, loopSeen_ = 0, transportSeen_ = 0, fadeSeen_ = 0;

    float songL_[kChunk], songR_[kChunk];
    float mixL_[kChunk], mixR_[kChunk];
    float inL_[kMaxIn], inR_[kMaxIn];
    float tmpL_[kMaxIn], tmpR_[kMaxIn];
    std::vector<float> primeL_, primeR_;
    std::vector<float> clickAccent_, clickNormal_;
    signalsmith::stretch::SignalsmithStretch<float> stretch_;
};

}  // namespace sona
