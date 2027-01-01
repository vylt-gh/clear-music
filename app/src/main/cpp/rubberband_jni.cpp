#include <jni.h>
#include <android/log.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <memory>
#include <vector>

#include "rubberband/RubberBandStretcher.h"

#define LOG_TAG "ClearMusicRB"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

constexpr size_t kMaxScratchFrames = 8192;

struct StretcherSession {
    std::unique_ptr<RubberBand::RubberBandStretcher> stretcher;
    int channels = 2;
    int sampleRate = 48000;
    std::vector<std::vector<float>> inPlanar;
    std::vector<std::vector<float>> outPlanar;
    std::vector<const float*> inPtrs;
    std::vector<float*> outPtrs;

    StretcherSession(int sr, int ch, bool useR3)
        : channels(ch), sampleRate(sr) {
        using RBS = RubberBand::RubberBandStretcher;
        RBS::Options opts =
            RBS::OptionProcessRealTime |
            (useR3 ? RBS::OptionEngineFiner : RBS::OptionEngineFaster) |
            RBS::OptionChannelsTogether |
            RBS::OptionPitchHighConsistency |
            RBS::OptionFormantPreserved;

        stretcher = std::make_unique<RBS>(
            static_cast<size_t>(sr),
            static_cast<size_t>(ch),
            opts,
            1.0,
            1.0
        );
        stretcher->setMaxProcessSize(kMaxScratchFrames);

        inPlanar.resize(static_cast<size_t>(ch));
        outPlanar.resize(static_cast<size_t>(ch));
        inPtrs.resize(static_cast<size_t>(ch));
        outPtrs.resize(static_cast<size_t>(ch));
        for (int c = 0; c < ch; ++c) {
            inPlanar[c].resize(kMaxScratchFrames, 0.0f);
            outPlanar[c].resize(kMaxScratchFrames, 0.0f);
            inPtrs[c] = inPlanar[c].data();
            outPtrs[c] = outPlanar[c].data();
        }
        LOGI("Created RubberBand stretcher: sr=%d ch=%d engine=R%d startDelay=%zu",
             sr, ch, stretcher->getEngineVersion(), stretcher->getStartDelay());
    }
};

inline StretcherSession* fromHandle(jlong handle) {
    return reinterpret_cast<StretcherSession*>(static_cast<intptr_t>(handle));
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_dev_clearmusic_core_player_RubberBandNative_nativeCreate(
    JNIEnv*, jclass, jint sampleRate, jint channels, jboolean useR3
) {
    if (sampleRate < 8000 || sampleRate > 192000 || channels < 1 || channels > 2) {
        LOGE("Invalid stretcher params sr=%d ch=%d", sampleRate, channels);
        return 0L;
    }
    try {
        auto* session = new StretcherSession(sampleRate, channels, useR3 == JNI_TRUE);
        return static_cast<jlong>(reinterpret_cast<intptr_t>(session));
    } catch (...) {
        LOGE("Exception creating RubberBand stretcher");
        return 0L;
    }
}

JNIEXPORT jint JNICALL
Java_dev_clearmusic_core_player_RubberBandNative_nativeGetEngineVersion(
    JNIEnv*, jclass, jlong handle
) {
    auto* s = fromHandle(handle);
    if (!s || !s->stretcher) return 0;
    return static_cast<jint>(s->stretcher->getEngineVersion());
}

JNIEXPORT jint JNICALL
Java_dev_clearmusic_core_player_RubberBandNative_nativeGetStartDelay(
    JNIEnv*, jclass, jlong handle
) {
    auto* s = fromHandle(handle);
    if (!s || !s->stretcher) return 0;
    return static_cast<jint>(s->stretcher->getStartDelay());
}

JNIEXPORT jint JNICALL
Java_dev_clearmusic_core_player_RubberBandNative_nativeGetPreferredStartPad(
    JNIEnv*, jclass, jlong handle
) {
    auto* s = fromHandle(handle);
    if (!s || !s->stretcher) return 0;
    return static_cast<jint>(s->stretcher->getPreferredStartPad());
}

JNIEXPORT void JNICALL
Java_dev_clearmusic_core_player_RubberBandNative_nativeSetTimeRatio(
    JNIEnv*, jclass, jlong handle, jdouble timeRatio
) {
    auto* s = fromHandle(handle);
    if (!s || !s->stretcher) return;
    double safe = std::clamp(static_cast<double>(timeRatio), 0.5, 2.0);
    if (std::isfinite(safe)) {
        s->stretcher->setTimeRatio(safe);
    }
}

JNIEXPORT void JNICALL
Java_dev_clearmusic_core_player_RubberBandNative_nativeSetPitchScale(
    JNIEnv*, jclass, jlong handle, jdouble pitchScale
) {
    auto* s = fromHandle(handle);
    if (!s || !s->stretcher) return;
    double safe = std::clamp(static_cast<double>(pitchScale), 0.5, 2.0);
    if (std::isfinite(safe)) {
        s->stretcher->setPitchScale(safe);
    }
}

JNIEXPORT jint JNICALL
Java_dev_clearmusic_core_player_RubberBandNative_nativeProcess(
    JNIEnv* env,
    jclass,
    jlong handle,
    jfloatArray inputInterleaved,
    jint inOffsetFrames,
    jint inFrames,
    jboolean isFinal
) {
    auto* s = fromHandle(handle);
    if (!s || !s->stretcher || !inputInterleaved || inOffsetFrames < 0 || inFrames < 0) return 0;

    const int64_t ch = static_cast<int64_t>(s->channels);
    const int64_t arrLen = static_cast<int64_t>(env->GetArrayLength(inputInterleaved));
    const int64_t safeFrames64 = std::min<int64_t>(inFrames, static_cast<int64_t>(kMaxScratchFrames));
    const int64_t baseSample64 = static_cast<int64_t>(inOffsetFrames) * ch;
    const int64_t endSample64 = baseSample64 + safeFrames64 * ch;
    if (safeFrames64 > 0 && (baseSample64 < 0 || endSample64 > arrLen)) {
        return 0;
    }

    const int safeFrames = static_cast<int>(safeFrames64);
    try {
        if (safeFrames > 0) {
            jfloat* raw = env->GetFloatArrayElements(inputInterleaved, nullptr);
            if (!raw) return 0;
            const int baseSample = static_cast<int>(baseSample64);
            for (int f = 0; f < safeFrames; ++f) {
                const int idx = baseSample + f * static_cast<int>(ch);
                for (int c = 0; c < s->channels; ++c) {
                    float v = raw[idx + c];
                    s->inPlanar[c][f] = std::isfinite(v) ? v : 0.0f;
                }
            }
            env->ReleaseFloatArrayElements(inputInterleaved, raw, JNI_ABORT);
        }
        s->stretcher->process(s->inPtrs.data(), static_cast<size_t>(safeFrames), isFinal == JNI_TRUE);
        return static_cast<jint>(s->stretcher->available());
    } catch (...) {
        LOGE("Exception in RubberBand nativeProcess");
        return 0;
    }
}

JNIEXPORT jint JNICALL
Java_dev_clearmusic_core_player_RubberBandNative_nativeRetrieve(
    JNIEnv* env,
    jclass,
    jlong handle,
    jfloatArray outputInterleaved,
    jint outOffsetFrames,
    jint maxOutFrames
) {
    auto* s = fromHandle(handle);
    if (!s || !s->stretcher || !outputInterleaved || outOffsetFrames < 0 || maxOutFrames <= 0) return 0;

    const int64_t ch = static_cast<int64_t>(s->channels);
    const int64_t arrLen = static_cast<int64_t>(env->GetArrayLength(outputInterleaved));
    const int64_t baseSample64 = static_cast<int64_t>(outOffsetFrames) * ch;
    if (baseSample64 < 0 || baseSample64 >= arrLen) return 0;
    const int64_t maxFitFrames = (arrLen - baseSample64) / ch;

    try {
        const int avail = s->stretcher->available();
        if (avail <= 0) return 0;

        const int64_t toRead64 = std::min<int64_t>({
            static_cast<int64_t>(avail),
            static_cast<int64_t>(maxOutFrames),
            maxFitFrames,
            static_cast<int64_t>(kMaxScratchFrames),
        });
        if (toRead64 <= 0) return 0;

        const size_t got = s->stretcher->retrieve(s->outPtrs.data(), static_cast<size_t>(toRead64));
        if (got == 0) return 0;

        jfloat* raw = env->GetFloatArrayElements(outputInterleaved, nullptr);
        if (!raw) return 0;
        const int baseSample = static_cast<int>(baseSample64);
        for (size_t f = 0; f < got; ++f) {
            const int idx = baseSample + static_cast<int>(f) * s->channels;
            for (int c = 0; c < s->channels; ++c) {
                float v = s->outPlanar[c][f];
                raw[idx + c] = std::isfinite(v) ? v : 0.0f;
            }
        }
        env->ReleaseFloatArrayElements(outputInterleaved, raw, 0);
        return static_cast<jint>(got);
    } catch (...) {
        LOGE("Exception in RubberBand nativeRetrieve");
        return 0;
    }
}

JNIEXPORT void JNICALL
Java_dev_clearmusic_core_player_RubberBandNative_nativeReset(
    JNIEnv*, jclass, jlong handle
) {
    auto* s = fromHandle(handle);
    if (s && s->stretcher) {
        s->stretcher->reset();
    }
}

JNIEXPORT void JNICALL
Java_dev_clearmusic_core_player_RubberBandNative_nativeDestroy(
    JNIEnv*, jclass, jlong handle
) {
    auto* s = fromHandle(handle);
    delete s;
}

} // extern "C"
