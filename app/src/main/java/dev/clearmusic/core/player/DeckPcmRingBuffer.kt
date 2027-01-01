package dev.clearmusic.core.player

import kotlin.math.min

/**
 * Thread-safe stereo `Float32` ring buffer operating at fixed `48_000 Hz`. Tracks exact
 * **source frames consumed** so ExoPlayer seekbars, lyrics, and Automix cue triggers stay
 * sample-locked even while Rubber Band R3 stretches output timing.
 *
 * Uses a fast uncontended monitor lock (~15 ns) so cross-thread [clear] calls during seek,
 * abort, or deck handoff can never corrupt read/write positions or replay stale audio.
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

    private var writePos: Long = 0L
    private var readPos: Long = 0L

    @Volatile var eosSignaled: Boolean = false
        private set

    fun availableToRead(): Int = synchronized(this) {
        (writePos - readPos).toInt().coerceIn(0, cap)
    }

    fun availableToWrite(): Int = synchronized(this) {
        (cap - (writePos - readPos).toInt()).coerceIn(0, cap)
    }

    fun consumedFrames(): Long = synchronized(this) { readPos }

    /**
     * Non-blocking write of interleaved stereo `Float32` frames. Returns number of frames written.
     */
    fun write(src: FloatArray, srcOffsetFrames: Int, frameCount: Int): Int {
        if (frameCount <= 0) return 0
        synchronized(this) {
            val free = (cap - (writePos - readPos)).toInt()
            val toWrite = min(free, frameCount)
            if (toWrite <= 0) return 0

            val startIdx = (writePos and mask.toLong()).toInt()
            val firstPart = min(toWrite, cap - startIdx)
            System.arraycopy(src, srcOffsetFrames * 2, data, startIdx * 2, firstPart * 2)
            val remaining = toWrite - firstPart
            if (remaining > 0) {
                System.arraycopy(src, (srcOffsetFrames + firstPart) * 2, data, 0, remaining * 2)
            }
            writePos += toWrite
            return toWrite
        }
    }

    /** Non-blocking read of up to [maxFrames] interleaved stereo frames. */
    fun read(dst: FloatArray, dstOffsetFrames: Int, maxFrames: Int): Int {
        if (maxFrames <= 0) return 0
        synchronized(this) {
            val avail = (writePos - readPos).toInt()
            val toRead = min(avail, maxFrames)
            if (toRead <= 0) return 0

            val startIdx = (readPos and mask.toLong()).toInt()
            val firstPart = min(toRead, cap - startIdx)
            System.arraycopy(data, startIdx * 2, dst, dstOffsetFrames * 2, firstPart * 2)
            val remaining = toRead - firstPart
            if (remaining > 0) {
                System.arraycopy(data, 0, dst, (dstOffsetFrames + firstPart) * 2, remaining * 2)
            }
            readPos += toRead
            return toRead
        }
    }

    /**
     * Non-blocking read of up to [maxFrames] interleaved stereo frames.
     * Returns `-1` atomically if the buffer is empty AND [eosSignaled] is `true`.
     */
    fun readOrEos(dst: FloatArray, dstOffsetFrames: Int, maxFrames: Int): Int {
        if (maxFrames <= 0) return 0
        synchronized(this) {
            val avail = (writePos - readPos).toInt()
            if (avail <= 0) return if (eosSignaled) -1 else 0
            val toRead = min(avail, maxFrames)
            val startIdx = (readPos and mask.toLong()).toInt()
            val firstPart = min(toRead, cap - startIdx)
            System.arraycopy(data, startIdx * 2, dst, dstOffsetFrames * 2, firstPart * 2)
            val remaining = toRead - firstPart
            if (remaining > 0) {
                System.arraycopy(data, 0, dst, (dstOffsetFrames + firstPart) * 2, remaining * 2)
            }
            readPos += toRead
            return toRead
        }
    }

    fun markEndOfStream() {
        synchronized(this) {
            eosSignaled = true
        }
    }

    fun clear() {
        synchronized(this) {
            readPos = 0L
            writePos = 0L
            eosSignaled = false
        }
    }

    companion object {
        const val SAMPLE_RATE = 48_000
        const val DEFAULT_CAPACITY_FRAMES = 131_072 // ~2.73s @ 48kHz stereo (~1 MB)
    }
}
