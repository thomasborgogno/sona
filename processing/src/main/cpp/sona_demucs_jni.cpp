// JNI bridge to demucs.cpp (htdemucs 6-source). See com.bortho.sona.processing.demucs.DemucsNative.
#include <jni.h>
#include <android/log.h>

#include <Eigen/Core>
#include <omp.h>

#include <atomic>
#include <iostream>
#include <memory>
#include <streambuf>
#include <string>

#include "model.hpp"
#include "sona_threads.hpp"

namespace {

constexpr const char *kTag = "SonaDemucs";

// Line-buffered streambuf that forwards demucs.cpp's std::cout / std::cerr output to logcat.
class LogcatBuf : public std::streambuf {
public:
    explicit LogcatBuf(int prio) : prio_(prio) {}

protected:
    int overflow(int c) override {
        if (c == traits_type::eof()) return 0;
        if (c == '\n') flushLine();
        else line_.push_back(static_cast<char>(c));
        return c;
    }
    int sync() override {
        flushLine();
        return 0;
    }

private:
    void flushLine() {
        if (!line_.empty()) __android_log_write(prio_, kTag, line_.c_str());
        line_.clear();
    }
    int prio_;
    std::string line_;
};

LogcatBuf gOutBuf(ANDROID_LOG_DEBUG);
LogcatBuf gErrBuf(ANDROID_LOG_WARN);

struct Cancelled {};

// Requested OpenMP thread count (<= 0: one per big core). Applied on the thread that runs nativeSeparate, since
// OpenMP's thread count is a per-thread setting and the JNI calls may come from different threads.
std::atomic<int> gThreads{0};

void throwJava(JNIEnv *env, const char *cls, const char *msg) {
    jclass c = env->FindClass(cls);
    if (c != nullptr) env->ThrowNew(c, msg);
}

} // namespace

extern "C" JNIEXPORT jint JNI_OnLoad(JavaVM *, void *) {
    std::cout.rdbuf(&gOutBuf);
    std::cerr.rdbuf(&gErrBuf);
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_bortho_sona_processing_demucs_DemucsNative_nativeLoadModel(JNIEnv *env, jclass, jstring jpath) {
    const char *cpath = env->GetStringUTFChars(jpath, nullptr);
    std::string path(cpath);
    env->ReleaseStringUTFChars(jpath, cpath);
    try {
        auto model = std::make_unique<demucscpp::demucs_model>();
        if (!demucscpp::load_demucs_model(path, model.get())) return 0;
        return reinterpret_cast<jlong>(model.release());
    } catch (const std::bad_alloc &) {
        throwJava(env, "java/lang/OutOfMemoryError", "demucs: out of memory loading model");
    } catch (const std::exception &e) {
        throwJava(env, "java/lang/RuntimeException", e.what());
    }
    return 0;
}

extern "C" JNIEXPORT void JNICALL
Java_com_bortho_sona_processing_demucs_DemucsNative_nativeFreeModel(JNIEnv *, jclass, jlong handle) {
    delete reinterpret_cast<demucscpp::demucs_model *>(handle);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_bortho_sona_processing_demucs_DemucsNative_nativeSourceCount(JNIEnv *, jclass, jlong handle) {
    return reinterpret_cast<demucscpp::demucs_model *>(handle)->is_4sources ? 4 : 6;
}

extern "C" JNIEXPORT void JNICALL
Java_com_bortho_sona_processing_demucs_DemucsNative_nativeSetThreads(JNIEnv *, jclass, jint threads) {
    gThreads.store(threads);
}

/**
 * Runs demucs on [frames] interleaved stereo samples at 44.1 kHz and returns source [sourceIndex] as interleaved
 * stereo. Returns null when [callback].onProgress returned false (cancelled).
 */
extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_bortho_sona_processing_demucs_DemucsNative_nativeSeparate(JNIEnv *env, jclass, jlong handle,
                                                                   jfloatArray input, jint frames,
                                                                   jint sourceIndex, jobject callback) {
    auto *model = reinterpret_cast<demucscpp::demucs_model *>(handle);
    if (model == nullptr || frames <= 0) {
        throwJava(env, "java/lang/IllegalArgumentException", "demucs: invalid model or input");
        return nullptr;
    }
    const int nbSources = model->is_4sources ? 4 : 6;
    if (sourceIndex < 0 || sourceIndex >= nbSources) {
        throwJava(env, "java/lang/IllegalArgumentException", "demucs: invalid source index");
        return nullptr;
    }

    jclass cbClass = env->GetObjectClass(callback);
    jmethodID onProgress = env->GetMethodID(cbClass, "onProgress", "(F)Z");
    if (onProgress == nullptr) return nullptr;

    // OpenMP workers are pinned to the big cores; the calling thread is too while it takes part in the parallel
    // regions, and gets its original affinity back on return. Progress callbacks (and the Cancelled exception)
    // only happen on this thread, outside the parallel regions.
    sona::AffinityGuard affinityGuard;
    sona::configureThreads(gThreads.load(), true);

    try {
        Eigen::MatrixXf audio(2, frames);
        {
            jfloat *in = env->GetFloatArrayElements(input, nullptr);
            for (int i = 0; i < frames; ++i) {
                audio(0, i) = in[2 * i];
                audio(1, i) = in[2 * i + 1];
            }
            env->ReleaseFloatArrayElements(input, in, JNI_ABORT);
        }

        demucscpp::ProgressCallback cb = [env, callback, onProgress](float p, const std::string &) {
            jboolean keepGoing = env->CallBooleanMethod(callback, onProgress, static_cast<jfloat>(p));
            if (env->ExceptionCheck() || !keepGoing) throw Cancelled();
        };

        Eigen::Tensor3dXf out = demucscpp::demucs_inference(*model, audio, cb);
        audio.resize(0, 0);

        const int outFrames = static_cast<int>(out.dimension(2));
        const int n = outFrames < frames ? outFrames : frames;
        jfloatArray result = env->NewFloatArray(2 * frames);
        if (result == nullptr) return nullptr; // OutOfMemoryError pending
        std::vector<float> buf(2 * static_cast<size_t>(frames), 0.0f);
        for (int i = 0; i < n; ++i) {
            buf[2 * i] = out(sourceIndex, 0, i);
            buf[2 * i + 1] = out(sourceIndex, 1, i);
        }
        env->SetFloatArrayRegion(result, 0, 2 * frames, buf.data());
        return result;
    } catch (const Cancelled &) {
        return nullptr; // a pending Java exception from the callback (if any) propagates
    } catch (const std::bad_alloc &) {
        throwJava(env, "java/lang/OutOfMemoryError", "demucs: out of memory during inference");
    } catch (const std::exception &e) {
        throwJava(env, "java/lang/RuntimeException", e.what());
    }
    return nullptr;
}
