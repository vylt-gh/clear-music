package dev.clearmusic.core.player

import android.util.Log

/**
 * JNI bridge to vendored Rubber Band v4 (R3 Finer engine) for transparent real-time
 * pitch-preserving tempo stretching during Automix transitions.
 */
object RubberBandNative {
    @Volatile
    var isLoaded: Boolean = false
        private set

    init {
        isLoaded = runCatching {
            System.loadLibrary("clearmusic_audio")
            true
        }.onFailure { err ->
            Log.e("ClearMusicRB", "Failed to load libclearmusic_audio.so", err)
        }.getOrDefault(false)
    }

    @JvmStatic external fun nativeCreate(sampleRate: Int, channels: Int, useR3: Boolean): Long
    @JvmStatic external fun nativeGetEngineVersion(handle: Long): Int
    @JvmStatic external fun nativeGetStartDelay(handle: Long): Int
    @JvmStatic external fun nativeGetPreferredStartPad(handle: Long): Int
    @JvmStatic external fun nativeSetTimeRatio(handle: Long, timeRatio: Double)
    @JvmStatic external fun nativeSetPitchScale(handle: Long, pitchScale: Double)
    @JvmStatic external fun nativeProcess(
        handle: Long,
        inputInterleaved: FloatArray,
        inOffsetFrames: Int,
        inFrames: Int,
        isFinal: Boolean,
    ): Int

    @JvmStatic external fun nativeRetrieve(
        handle: Long,
        outputInterleaved: FloatArray,
        outOffsetFrames: Int,
        maxOutFrames: Int,
    ): Int

    @JvmStatic external fun nativeReset(handle: Long)
    @JvmStatic external fun nativeDestroy(handle: Long)
}

/**
 * Managed per-deck Rubber Band R3 stretcher with zero-allocation audio-thread calls and
 * automatic bypass when `|timeRatio - 1.0| < 0.002`.
 */
class RubberBandStretcherHandle(
    val sampleRate: Int,
    val channels: Int = 2,
    useR3: Boolean = true,
) : AutoCloseable {

    private var handle: Long = if (RubberBandNative.isLoaded) {
        RubberBandNative.nativeCreate(sampleRate, channels, useR3)
    } else {
        0L
    }

    val isAvailable: Boolean get() = handle != 0L
    val engineVersion: Int get() = if (handle != 0L) RubberBandNative.nativeGetEngineVersion(handle) else 0
    val startDelayFrames: Int get() = if (handle != 0L) RubberBandNative.nativeGetStartDelay(handle) else 0
    val preferredStartPadFrames: Int get() = if (handle != 0L) RubberBandNative.nativeGetPreferredStartPad(handle) else 0

    private var lastTimeRatio: Double = 1.0

    fun setTempoMultiplier(speedMultiplier: Double) {
        if (handle == 0L) return
        val safeSpeed = speedMultiplier.coerceIn(0.5, 2.0)
        // Rubber Band timeRatio = outputDuration / inputDuration = 1.0 / speedMultiplier
        val ratio = 1.0 / safeSpeed
        if (kotlin.math.abs(ratio - lastTimeRatio) > 1e-4) {
            lastTimeRatio = ratio
            RubberBandNative.nativeSetTimeRatio(handle, ratio)
        }
    }

    fun process(inputInterleaved: FloatArray, offsetFrames: Int, frameCount: Int, isFinal: Boolean = false): Int {
        if (handle == 0L) return 0
        return RubberBandNative.nativeProcess(handle, inputInterleaved, offsetFrames, frameCount, isFinal)
    }

    fun retrieve(outputInterleaved: FloatArray, offsetFrames: Int, maxFrames: Int): Int {
        if (handle == 0L) return 0
        return RubberBandNative.nativeRetrieve(handle, outputInterleaved, offsetFrames, maxFrames)
    }

    fun reset() {
        if (handle != 0L) {
            lastTimeRatio = 1.0
            RubberBandNative.nativeReset(handle)
        }
    }

    override fun close() {
        val h = handle
        handle = 0L
        if (h != 0L) {
            RubberBandNative.nativeDestroy(h)
        }
    }
}
