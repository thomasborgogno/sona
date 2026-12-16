// Fast in-process Ogg Opus decoder (libopus), for the playback cache.
//
// Why: on some devices (e.g. Pixel 8) the platform decoder (c2.android.opus.decoder) runs in the media.swcodec
// process at only ~9x real time, so decoding the three stems of a 4-5 minute song took ~90 s before it could play.
// libopus in-process decodes the same song in about a second.
//
// The OpusHead pre-skip is dropped at the start, the end is not trimmed (callers trim to the song's frame count), the
// header's output gain is applied. The platform decoder's start offset may differ by device (the encoder's
// calibration compensates for that one), so the caller measures the difference once and passes it as `shift`, which
// keeps the output sample-aligned with what the platform decoder would produce. Only channel mapping family 0 (mono/stereo) is
// handled: anything else returns an error and the caller falls back to MediaCodec.
//
// Output: interleaved 16-bit little-endian PCM at 48 kHz (the PcmFile format), 1 or 2 channels.

#include <jni.h>
#include <android/log.h>
#include <opus.h>

#include <cstdint>
#include <cstdio>
#include <cstring>
#include <memory>
#include <string>
#include <vector>

#define LOG_TAG "SonaOpus"
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

namespace {

constexpr int kRate = 48000;
constexpr int kMaxFrame = 5760;  // 120 ms at 48 kHz, the longest Opus packet

struct FileCloser { void operator()(FILE* f) const { if (f) fclose(f); } };
using File = std::unique_ptr<FILE, FileCloser>;
struct DecoderFree { void operator()(OpusDecoder* d) const { if (d) opus_decoder_destroy(d); } };

/** Reads the packets of the first logical stream of an Ogg file, one at a time. */
class OggPackets {
public:
    explicit OggPackets(FILE* f) : f_(f) {}

    /** Next complete packet into [out]; false at end of file or on a malformed page. */
    bool next(std::vector<uint8_t>& out) {
        out.clear();
        while (true) {
            if (seg_ >= segCount_) {
                if (!readPage()) return false;
                // A packet continued from the previous page is only valid if we were assembling one.
                if ((headerType_ & 0x01) && !assembling_) { skipContinuation_ = true; }
            }
            while (seg_ < segCount_) {
                int len = lacing_[seg_];
                const uint8_t* p = body_.data() + bodyPos_;
                seg_++;
                bodyPos_ += len;
                if (skipContinuation_) {
                    if (len < 255) skipContinuation_ = false;
                    continue;
                }
                out.insert(out.end(), p, p + len);
                assembling_ = len == 255;
                if (!assembling_) return true;
            }
        }
    }

private:
    bool readPage() {
        uint8_t h[27];
        while (true) {
            if (fread(h, 1, 27, f_) != 27) return false;
            if (memcmp(h, "OggS", 4) != 0 || h[4] != 0) return false;
            uint32_t serial = h[14] | (h[15] << 8) | (h[16] << 16) | (uint32_t(h[17]) << 24);
            int n = h[26];
            if (fread(lacing_, 1, n, f_) != size_t(n)) return false;
            size_t bodyLen = 0;
            for (int i = 0; i < n; i++) bodyLen += lacing_[i];
            body_.resize(bodyLen);
            if (bodyLen && fread(body_.data(), 1, bodyLen, f_) != bodyLen) return false;
            if (!haveSerial_) { serial_ = serial; haveSerial_ = true; }
            if (serial != serial_) continue;  // another logical stream: ignore
            headerType_ = h[5];
            segCount_ = n;
            seg_ = 0;
            bodyPos_ = 0;
            return true;
        }
    }

    FILE* f_;
    uint8_t lacing_[255]{};
    std::vector<uint8_t> body_;
    int segCount_ = 0, seg_ = 0;
    size_t bodyPos_ = 0;
    uint8_t headerType_ = 0;
    uint32_t serial_ = 0;
    bool haveSerial_ = false, assembling_ = false, skipContinuation_ = false;
};

}  // namespace

/**
 * Decodes [in] to [out], [shift] frames later/earlier (see below). Returns the frames written, or a negative code: -1 I/O, -2 not Ogg Opus, -3 unsupported
 * channel mapping, -4 decoder error.
 */
int64_t sonaDecodeOggOpus(const char* inPath, const char* outPath, bool forceStereo, int* outChannels, int shift) {
    File in(fopen(inPath, "rb"));
    if (!in) return -1;
    OggPackets packets(in.get());
    std::vector<uint8_t> pkt;

    // OpusHead: magic, version, channels, pre-skip, input rate, output gain, mapping family.
    if (!packets.next(pkt) || pkt.size() < 19 || memcmp(pkt.data(), "OpusHead", 8) != 0) return -2;
    int srcChannels = pkt[9];
    int preSkip = pkt[10] | (pkt[11] << 8);
    int16_t gainQ8 = int16_t(pkt[16] | (pkt[17] << 8));
    int mapping = pkt[18];
    if (mapping != 0 || srcChannels < 1 || srcChannels > 2) return -3;
    // OpusTags.
    if (!packets.next(pkt) || pkt.size() < 8 || memcmp(pkt.data(), "OpusTags", 8) != 0) return -2;

    const int channels = (forceStereo || srcChannels >= 2) ? 2 : 1;
    *outChannels = channels;
    int err = 0;
    std::unique_ptr<OpusDecoder, DecoderFree> dec(opus_decoder_create(kRate, channels, &err));
    if (err != OPUS_OK || !dec) return -4;
    if (gainQ8 != 0) opus_decoder_ctl(dec.get(), OPUS_SET_GAIN(gainQ8));

    File out(fopen(outPath, "wb"));
    if (!out) return -1;
    std::vector<int16_t> pcm(size_t(kMaxFrame) * channels);
    int64_t written = 0;
    // [shift] aligns the output with the platform decoder's: > 0 drops that many more frames, < 0 prepends silence.
    int toSkip = preSkip + (shift > 0 ? shift : 0);
    if (shift < 0) {
        std::vector<int16_t> zeros(size_t(-shift) * channels, 0);
        if (fwrite(zeros.data(), sizeof(int16_t) * channels, size_t(-shift), out.get()) != size_t(-shift)) return -1;
        written += -shift;
    }
    while (packets.next(pkt)) {
        if (pkt.empty()) continue;
        int n = opus_decode(dec.get(), pkt.data(), opus_int32(pkt.size()), pcm.data(), kMaxFrame, 0);
        if (n < 0) {
            LOGW("opus_decode failed: %s", opus_strerror(n));
            return -4;
        }
        int start = 0;
        if (toSkip > 0) {
            start = toSkip < n ? toSkip : n;
            toSkip -= start;
        }
        int frames = n - start;
        if (frames > 0) {
            // Android is little-endian, as is the PcmFile format.
            if (fwrite(pcm.data() + size_t(start) * channels, sizeof(int16_t) * channels, frames, out.get()) != size_t(frames)) return -1;
            written += frames;
        }
    }
    if (fflush(out.get()) != 0) return -1;
    return written;
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_com_bortho_sona_processing_codec_OpusNative_nativeDecodeOggOpus(JNIEnv* env, jobject, jstring jin, jstring jout, jboolean forceStereo, jint shift) {
    const char* in = env->GetStringUTFChars(jin, nullptr);
    const char* out = env->GetStringUTFChars(jout, nullptr);
    int channels = 0;
    int64_t frames = sonaDecodeOggOpus(in, out, forceStereo, &channels, shift);
    env->ReleaseStringUTFChars(jin, in);
    env->ReleaseStringUTFChars(jout, out);
    jlong result[2] = {frames, channels};
    jlongArray arr = env->NewLongArray(2);
    if (arr) env->SetLongArrayRegion(arr, 0, 2, result);
    return arr;
}
