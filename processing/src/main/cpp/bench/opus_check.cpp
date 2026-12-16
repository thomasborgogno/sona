// Checks the libopus decoder against the platform one (AMediaExtractor/AMediaCodec) on a device:
//   opus_check file.ogg   -> timings, sample offset between the two, and the difference after alignment.
// Built only with -DSONA_OPUS_CHECK=ON (not by Gradle).
#include <media/NdkMediaCodec.h>
#include <media/NdkMediaExtractor.h>
#include <media/NdkMediaFormat.h>

#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>

int64_t sonaDecodeOggOpus(const char* inPath, const char* outPath, bool forceStereo, int* outChannels, int shift);

static double now() { return std::chrono::duration<double>(std::chrono::steady_clock::now().time_since_epoch()).count(); }

static std::vector<int16_t> readPcm(const char* path) {
    std::vector<int16_t> v;
    FILE* f = fopen(path, "rb");
    if (!f) return v;
    fseek(f, 0, SEEK_END); long n = ftell(f); fseek(f, 0, SEEK_SET);
    v.resize(n / 2);
    fread(v.data(), 2, v.size(), f);
    fclose(f);
    return v;
}

// Decodes the first [maxSec] seconds (or until [timeoutSec]) with the platform decoder.
static std::vector<int16_t> platformDecode(const char* path, int* channels, double maxSec, double timeoutSec) {
    std::vector<int16_t> out;
    int fd = open(path, O_RDONLY);
    struct stat st{}; fstat(fd, &st);
    AMediaExtractor* ex = AMediaExtractor_new();
    AMediaExtractor_setDataSourceFd(ex, fd, 0, st.st_size);
    AMediaFormat* fmt = AMediaExtractor_getTrackFormat(ex, 0);
    const char* mime = nullptr; AMediaFormat_getString(fmt, AMEDIAFORMAT_KEY_MIME, &mime);
    int32_t ch = 0; AMediaFormat_getInt32(fmt, AMEDIAFORMAT_KEY_CHANNEL_COUNT, &ch);
    *channels = ch;
    AMediaExtractor_selectTrack(ex, 0);
    AMediaCodec* codec = AMediaCodec_createDecoderByType(mime);
    AMediaCodec_configure(codec, fmt, nullptr, nullptr, 0);
    AMediaCodec_start(codec);
    bool inDone = false, outDone = false;
    double t0 = now();
    while (!outDone && now() - t0 < timeoutSec && out.size() / (ch > 0 ? ch : 1) < size_t(maxSec * 48000)) {
        if (!inDone) {
            ssize_t i = AMediaCodec_dequeueInputBuffer(codec, 10000);
            if (i >= 0) {
                size_t cap; uint8_t* buf = AMediaCodec_getInputBuffer(codec, i, &cap);
                ssize_t n = AMediaExtractor_readSampleData(ex, buf, cap);
                if (n < 0) { AMediaCodec_queueInputBuffer(codec, i, 0, 0, 0, AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM); inDone = true; }
                else { AMediaCodec_queueInputBuffer(codec, i, 0, n, AMediaExtractor_getSampleTime(ex), 0); AMediaExtractor_advance(ex); }
            }
        }
        AMediaCodecBufferInfo info;
        ssize_t o = AMediaCodec_dequeueOutputBuffer(codec, &info, 10000);
        if (o >= 0) {
            size_t sz; uint8_t* buf = AMediaCodec_getOutputBuffer(codec, o, &sz);
            const int16_t* s = reinterpret_cast<const int16_t*>(buf + info.offset);
            out.insert(out.end(), s, s + info.size / 2);
            AMediaCodec_releaseOutputBuffer(codec, o, false);
            if (info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM) outDone = true;
        }
    }
    AMediaCodec_stop(codec); AMediaCodec_delete(codec);
    AMediaFormat_delete(fmt); AMediaExtractor_delete(ex); close(fd);
    return out;
}

int main(int argc, char** argv) {
    if (argc < 2) { fprintf(stderr, "usage: opus_check file.ogg [--decode-only out.pcm]\n"); return 2; }
    if (argc >= 4 && strcmp(argv[2], "--decode-only") == 0) {
        int c = 0;
        int64_t fr = sonaDecodeOggOpus(argv[1], argv[3], false, &c, 0);
        printf("%lld frames x %d ch\n", (long long)fr, c);
        return fr < 0;
    }
    const char* tmp = "/data/local/tmp/opus_check.pcm";
    int ch = 0;
    double t0 = now();
    int64_t frames = sonaDecodeOggOpus(argv[1], tmp, false, &ch, 0);
    double t1 = now();
    if (frames < 0) { printf("libopus: error %lld\n", (long long)frames); return 1; }
    std::vector<int16_t> a = readPcm(tmp);
    printf("libopus:  %lld frames x %d ch in %.2f s (%.0fx real time)\n", (long long)frames, ch, t1 - t0, frames / 48000.0 / (t1 - t0));
    fflush(stdout);
    int pch = 0;
    double t2 = now();
    std::vector<int16_t> b = platformDecode(argv[1], &pch, 40, 120);
    double t3 = now();
    size_t fa = a.size() / ch, fb = b.size() / pch;
    printf("platform: %zu frames x %d ch in %.2f s (%.0fx real time)\n", fb, pch, t3 - t2, fb / 48000.0 / (t3 - t2));
    if (ch != pch) { printf("channel mismatch\n"); return 1; }
    // Best offset in +-2000 frames over a 10 s window starting at 5 s (first channel).
    size_t start = 5 * 48000, len = 20 * 48000;
    if (fa < start + len + 4000 || fb < start + len + 4000) { start = 2000; len = std::min(fa, fb) / 2; }
    int best = 0; double bestErr = 1e300;
    for (int d = -2000; d <= 2000; d++) {
        double e = 0;
        for (size_t i = start; i < start + len; i += 7) {
            double x = a[i * ch], y = b[(i + d) * ch];
            e += (x - y) * (x - y);
        }
        if (e < bestErr) { bestErr = e; best = d; }
    }
    double maxDiff = 0, sumSq = 0, sigSq = 0; size_t n = 0;
    size_t lim = std::min(fa, fb - std::max(0, best)) - 1;
    for (size_t i = (best < 0 ? -best : 0); i < lim; i++) {
        for (int c = 0; c < ch; c++) {
            double x = a[i * ch + c], y = b[(i + best) * ch + c];
            maxDiff = std::max(maxDiff, std::fabs(x - y)); sumSq += (x - y) * (x - y); sigSq += x * x; n++;
        }
    }
    printf("offset platform-vs-libopus: %d frames (compared %zu s)\n", best, fb / 48000);
    printf("after alignment: max |diff| %.0f LSB, SNR %.1f dB over %zu samples\n", maxDiff, 10 * std::log10(sigSq / std::max(sumSq, 1.0)), n);
    unlink(tmp);
    return 0;
}
