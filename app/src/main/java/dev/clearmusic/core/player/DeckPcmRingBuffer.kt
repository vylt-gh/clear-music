package dev.clearmusic.core.player

import java.util.concurrent.atomic.AtomicLong
import kotlin.math.min

/**
 * Lock-free single-producer / single-consumer (SPSC) stereo `Float32` ring buffer operating at
 * fixed `48_000 Hz`. Tracks exact **source frames consumed** so ExoPlayer seekbars, lyrics, and
 * Automix cue triggers stay sample-locked even while Rubber Band R3 stretches output timing.
 */
class DeckPcmRingBuffer(
    capacityFrames: Int = DEFAULT_CAPACITY_FRAMES,
) {
    init {
        require(capacityFrames > 0 && (capacityFrames and (capacityFrames - 1)) == 0) {
            "capacityFrames must be a power of 2"
        }
    }

    private val cap = capacityFrames
    private val mask = capacityFrames - 1
    private val data = FloatArray(capacityFrames * 2) // interleaved L, R

    private val writePos = AtomicLong(0L)
    private val readPos = AtomicLong(0L)

    @Volatile var eosSignaled: Boolean = false
        private set

    fun availableToRead(): Int = (writePos.get() - readPos.get()).toInt().coerceIn(0, cap)
    fun availableToWrite(): Int = (cap - availableToRead()).coerceIn(0, cap)
    fun consumedFrames(): Long = readPos.get()

    /**
     * Non-blocking write of interleaved stereo `Float32` frames. Returns number of frames written
     * (0 if ring buffer does not have room for the batch).
     */
    fun write(src: FloatArray, srcOffsetFrames: Int, frameCount: Int): Int {
        if (frameCount <= 0) return 0
        val r = readPos.get()
        val w = writePos.get()
        val free = (cap - (w - r)).toInt()
        val toWrite = min(free, frameCount)
        if (toWrite <= 0) return 0

        val startIdx = (w and mask.toLong()).toInt()
        val firstPart = min(toWrite, cap - startIdx)
        System.arraycopy(src, srcOffsetFrames * 2, data, startIdx * 2, firstPart * 2)
        val remaining = toWrite - firstPart
        if (remaining > 0) {
            System.arraycopy(src, (srcOffsetFrames + firstPart) * 2, data, 0, remaining * 2)
        }
        writePos.lazySet(w + toWrite)
        return toWrite
    }

    /** Non-blocking read of up to [maxFrames] interleaved stereo frames. */
    fun read(dst: FloatArray, dstOffsetFrames: Int, maxFrames: Int): Int {
        if (maxFrames <= 0) return 0
        val w = writePos.get()
        val r = readPos.get()
        val avail = (w - r).toInt()
        val toRead = min(avail, maxFrames)
        if (toRead <= 0) return 0

        val startIdx = (r and mask.toLong()).toInt()
        val firstPart = min(toRead, cap - startIdx)
        System.arraycopy(data, startIdx * 2, dst, dstOffsetFrames * 2, firstPart * 2)
        val remaining = toRead - firstPart
        if (remaining > 0) {
            System.arraycopy(data, 0, dst, (dstOffsetFrames + firstPart) * 2, remaining * 2)
        }
        readPos.lazySet(r + toRead)
        return toRead
    }

    fun markEndOfStream() {
        eosSignaled = true
    }

    fun clear() {
        readPos.set(0L)
        writePos.set(0L)
        eosSignaled = false
    }

    companion object {
        const val SAMPLE_RATE = 48_000
        const val DEFAULT_CAPACITY_FRAMES = 131_072 // ~2.73s @ 48kHz stereo (~1 MB)
    }
}
