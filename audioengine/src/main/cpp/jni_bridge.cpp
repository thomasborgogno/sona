#include <jni.h>

#include <string>
#include <vector>

#include "engine.h"

using sona::Engine;

namespace {

inline Engine* E(jlong h) { return reinterpret_cast<Engine*>(h); }

std::vector<int64_t> toLongs(JNIEnv* env, jlongArray a) {
    std::vector<int64_t> v;
    if (!a) return v;
    const jsize n = env->GetArrayLength(a);
    v.resize(size_t(n));
    if (n > 0) env->GetLongArrayRegion(a, 0, n, reinterpret_cast<jlong*>(v.data()));
    return v;
}

}  // namespace

#define FN(ret, name) extern "C" JNIEXPORT ret JNICALL Java_com_bortho_sona_audioengine_NativeAudioEngine_##name

FN(jlong, nativeCreate)(JNIEnv*, jobject) {
    return reinterpret_cast<jlong>(new Engine());
}

FN(void, nativeDestroy)(JNIEnv*, jobject, jlong h) {
    delete E(h);
}

FN(jint, nativeLoad)(JNIEnv* env, jobject, jlong h, jintArray ids, jobjectArray paths, jintArray channels,
                     jlongArray offsets, jlong durationFrames) {
    const jsize n = env->GetArrayLength(ids);
    std::vector<jint> idv(static_cast<size_t>(n)), chv(static_cast<size_t>(n));
    std::vector<int64_t> offv = toLongs(env, offsets);
    if (n > 0) {
        env->GetIntArrayRegion(ids, 0, n, idv.data());
        env->GetIntArrayRegion(channels, 0, n, chv.data());
    }
    std::vector<sona::TrackSpec> specs;
    specs.reserve(size_t(n));
    for (jsize i = 0; i < n; ++i) {
        auto js = static_cast<jstring>(env->GetObjectArrayElement(paths, i));
        const char* c = js ? env->GetStringUTFChars(js, nullptr) : nullptr;
        specs.push_back({idv[size_t(i)], c ? std::string(c) : std::string(), chv[size_t(i)],
                         size_t(i) < offv.size() ? offv[size_t(i)] : 0});
        if (c) env->ReleaseStringUTFChars(js, c);
        if (js) env->DeleteLocalRef(js);
    }
    return E(h)->load(specs, durationFrames);
}

FN(void, nativeUnload)(JNIEnv*, jobject, jlong h) { E(h)->unload(); }

FN(void, nativeSetTrackGain)(JNIEnv*, jobject, jlong h, jint id, jfloat gain) { E(h)->setTrackGain(id, gain); }

FN(void, nativeSetTrackAutomation)(JNIEnv* env, jobject, jlong h, jint id, jlongArray starts, jfloatArray gains) {
    std::vector<int64_t> s = toLongs(env, starts);
    std::vector<float> g;
    if (gains) {
        const jsize n = env->GetArrayLength(gains);
        g.resize(size_t(n));
        if (n > 0) env->GetFloatArrayRegion(gains, 0, n, g.data());
    }
    E(h)->setTrackAutomation(id, std::move(s), std::move(g));
}

FN(void, nativeSetAutomationFadeMs)(JNIEnv*, jobject, jlong h, jint ms) { E(h)->setAutomationFadeMs(ms); }

FN(void, nativePlay)(JNIEnv*, jobject, jlong h, jint beats, jlong interval) { E(h)->play(beats, interval); }

FN(void, nativePause)(JNIEnv*, jobject, jlong h) { E(h)->pause(); }

FN(void, nativeSeekTo)(JNIEnv*, jobject, jlong h, jlong frame) { E(h)->seekTo(frame); }

FN(jlong, nativeGetPosition)(JNIEnv*, jobject, jlong h) { return E(h)->positionFrames(); }

FN(jboolean, nativeIsPlaying)(JNIEnv*, jobject, jlong h) { return E(h)->isPlaying() ? JNI_TRUE : JNI_FALSE; }

FN(jboolean, nativeReachedEnd)(JNIEnv*, jobject, jlong h) { return E(h)->reachedEnd() ? JNI_TRUE : JNI_FALSE; }

FN(void, nativeSetSpeed)(JNIEnv*, jobject, jlong h, jfloat r) { E(h)->setSpeed(r); }

FN(void, nativeSetPitch)(JNIEnv*, jobject, jlong h, jfloat s) { E(h)->setPitchSemitones(s); }

FN(void, nativeSetLoop)(JNIEnv*, jobject, jlong h, jlong s, jlong e) { E(h)->setLoop(s, e); }

FN(void, nativeClearLoop)(JNIEnv*, jobject, jlong h) { E(h)->clearLoop(); }

FN(jint, nativeGetLoopCount)(JNIEnv*, jobject, jlong h) { return E(h)->loopCount(); }

FN(void, nativeSetBeatGrid)(JNIEnv* env, jobject, jlong h, jlongArray frames, jintArray beatInBar) {
    std::vector<int64_t> f = toLongs(env, frames);
    std::vector<int32_t> b;
    if (beatInBar) {
        const jsize n = env->GetArrayLength(beatInBar);
        b.resize(size_t(n));
        if (n > 0) env->GetIntArrayRegion(beatInBar, 0, n, reinterpret_cast<jint*>(b.data()));
    }
    E(h)->setBeatGrid(std::move(f), std::move(b));
}

FN(void, nativeSetMetronome)(JNIEnv*, jobject, jlong h, jboolean enabled, jfloat gain) {
    E(h)->setMetronome(enabled == JNI_TRUE, gain);
}

FN(void, nativeFadeMaster)(JNIEnv*, jobject, jlong h, jfloat target, jint ms) { E(h)->fadeMaster(target, ms); }

FN(jfloat, nativeGetMasterGain)(JNIEnv*, jobject, jlong h) { return E(h)->masterGain(); }
