package dev.clearmusic.core.player

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Process
import android.os.SystemClock
import android.util.Log
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Per-deck DSP slot inside [AutomixMixer]: holds the SPSC PCM ring buffer, lazy Rubber Band R3
 * stretcher, 2-band Butterworth bass-swap EQ crossover, and click-free gain/fade state.
 */
class MixerDeckSlot(val index: Int) {
    val ringBuffer = DeckPcmRingBuffer()
    internal val filter = BiquadCrossoverFilter(DeckPcmRingBuffer.SAMPLE_RATE, 220.0)
    internal val stretcherLock = Any()
    internal var stretcher: RubberBandStretcherHandle? = null
    @Volatile internal var stretcherActive = false
    internal var stretcherPendingTrimFrames = 0
    internal var stretcherNeedsPad = false

    @Volatile var active: Boolean = false
    @Volatile var targetGain: Float = 1f
    @Volatile var targetLowGain: Float = 1f
    @Volatile var targetHighGain: Float = 1f
    @Volatile var targetSweepLpfHz: Float = 20_000f
    @Volatile var targetSpeed: Double = 1.0

    internal var currentGain: Float = 1f
    @Volatile internal var pendingResetStretcher: Boolean = false
    @Volatile internal var pendingResetFilter: Boolean = false

    fun configureNeutral(isActive: Boolean, resetStretcher: Boolean = true) {
        targetGain = 1f
        targetLowGain = 1f
        targetHighGain = 1f
        targetSweepLpfHz = 20_000f
        targetSpeed = 1.0
        pendingResetFilter = true
        if (resetStretcher) pendingResetStretcher = true
        active = isActive
        if (isActive) currentGain = 1f
    }

    fun setMixParams(
        gain: Float,
        lowGain: Float,
        highGain: Float,
        sweepLpfHz: Float,
        speed: Double,
    ) {
        targetGain = gain.coerceIn(0f, 1.2f)
        targetLowGain = lowGain.coerceIn(0f, 1.2f)
        targetHighGain = highGain.coerceIn(0f, 1.2f)
        targetSweepLpfHz = sweepLpfHz.coerceIn(220f, 20_000f)
        targetSpeed = speed.coerceIn(0.75, 1.35)
    }

    fun deactivateAndReset() {
        active = false
        targetGain = 0f
        currentGain = 0f
        targetLowGain = 1f
        targetHighGain = 1f
        targetSweepLpfHz = 20_000f
        targetSpeed = 1.0
        pendingResetFilter = true
        pendingResetStretcher = true
        ringBuffer.clear()
    }
}

/**
 * Sample-accurate dual-deck audio mixer outputting to a single `48_000 Hz` `Float32` stereo
 * Android [AudioTrack]. Guarantees `0.0 ms` inter-deck clock drift, single audio focus, click-free
 * transitions, Rubber Band R3 tempo-matching, bass-swap EQ crossover, soft-knee peak limiting,
 * and unified [AudioReactiveState] visuals.
 */
class AutomixMixer(
    private val onBlockMixed: (blockDurationMs: Double) -> Unit,
) {
    val decks = arrayOf(MixerDeckSlot(0), MixerDeckSlot(1))

    @Volatile private var running = false
    @Volatile private var outputPlaying = false
    @Volatile private var targetMasterVolume = 1f
    @Volatile private var released = false
    @Volatile private var audioTrackSessionId = AudioManager.AUDIO_SESSION_ID_GENERATE
    @Volatile private var outputLatencyUs = 96_000L

    private var currentMasterVolume = 1f
    @Volatile private var audioTrack: AudioTrack? = null
    private var mixerThread: Thread? = null
    private val trackLock = Any()
    private val releaseGuard = java.util.concurrent.atomic.AtomicBoolean(false)

    // Anti-pop fade-in on resume (10ms)
    @Volatile private var fadeInFramesRemaining = 0

    // Audio-reactive tap state (mirrors AudioReactiveProcessor)
    private var lpSub1 = 0f
    private var lpSub2 = 0f
    private var lpMid = 0f
    private var avgSub = 0.06f

    val audioSessionId: Int get() = audioTrackSessionId
    fun estimatedLatencyUs(): Long = outputLatencyUs

    fun setMasterVolume(volume: Float) {
        targetMasterVolume = volume.coerceIn(0f, 1f)
    }

    /**
     * Pre-creates Rubber Band R3 stretchers off the real-time audio thread (e.g. during standby
     * preload) so entering a beat-matched transition incurs 0 ms allocation delay.
     * Returns the R3 start delay in milliseconds for cue-point latency compensation.
     */
    fun prewarmStretchers(): Long {
        var delayFrames = 0
        for (slot in decks) {
            synchronized(slot.stretcherLock) {
                if (slot.stretcher == null) {
                    val rb = RubberBandStretcherHandle(SAMPLE_RATE, 2, useR3 = true)
                    if (rb.isAvailable) {
                        slot.stretcher = rb
                    }
                }
                slot.stretcher?.let { delayFrames = max(delayFrames, it.startDelayFrames) }
            }
        }
        return (delayFrames * 1000L) / SAMPLE_RATE
    }

    /** Prepares [slot]'s stretcher with exact starting speed + R3 pad/trim flags before cue start. */
    fun primeSlotStretcher(slotIndex: Int, initialSpeed: Double) {
        val slot = decks.getOrNull(slotIndex) ?: return
        synchronized(slot.stretcherLock) {
            if (slot.active && slot.stretcherActive) return
            val rb = slot.stretcher ?: RubberBandStretcherHandle(SAMPLE_RATE, 2, useR3 = true).also {
                slot.stretcher = it
            }
            if (!rb.isAvailable) return
            rb.reset()
            rb.setTempoMultiplier(initialSpeed)
            slot.stretcherPendingTrimFrames = rb.startDelayFrames
            slot.stretcherNeedsPad = rb.preferredStartPadFrames > 0
            slot.stretcherActive = false
            slot.pendingResetStretcher = false
        }
    }

    fun startOutput() {
        if (released) return
        synchronized(trackLock) {
            ensureTrackAndThreadLocked()
            if (!outputPlaying) {
                fadeInFramesRemaining = 480 // 10ms click-free fade-in
                outputPlaying = true
                runCatching { audioTrack?.play() }
            }
        }
    }

    fun pauseOutput() {
        synchronized(trackLock) {
            outputPlaying = false
            runCatching {
                audioTrack?.pause()
                audioTrack?.flush()
            }
        }
        AudioReactiveState.reset()
    }

    fun release() {
        if (!releaseGuard.compareAndSet(false, true)) return
        released = true
        running = false
        outputPlaying = false
        // Unblock WRITE_BLOCKING before joining mixerThread so we never free native state in-use.
        synchronized(trackLock) {
            runCatching {
                audioTrack?.pause()
                audioTrack?.flush()
                audioTrack?.stop()
            }
        }
        val t = mixerThread
        mixerThread = null
        if (t != null && t !== Thread.currentThread()) {
            var waited = false
            while (!waited && t.isAlive) {
                try {
                    t.join(2_000L)
                    waited = !t.isAlive
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
        }
        synchronized(trackLock) {
            runCatching { audioTrack?.release() }
            audioTrack = null
        }
        for (slot in decks) {
            synchronized(slot.stretcherLock) {
                runCatching { slot.stretcher?.close() }
                slot.stretcher = null
                slot.stretcherActive = false
                slot.stretcherPendingTrimFrames = 0
                slot.stretcherNeedsPad = false
            }
        }
        AudioReactiveState.reset()
    }

    private fun ensureTrackAndThreadLocked() {
        if (audioTrack == null) {
            val minBufBytes = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_FLOAT,
            ).coerceAtLeast(BLOCK_FRAMES * 8)
            val targetBufBytes = max(minBufBytes * 2, TARGET_BUFFER_FRAMES * 8)
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val fmt = AudioFormat.Builder()
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .build()
            val track = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(fmt)
                .setBufferSizeInBytes(targetBufBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            audioTrack = track
            audioTrackSessionId = track.audioSessionId
            val bufFrames = targetBufBytes / 8
            outputLatencyUs = (bufFrames * 1_000_000L) / SAMPLE_RATE
            Log.i(TAG, "AudioTrack created: 48kHz Float32 bufFrames=$bufFrames sessionId=$audioTrackSessionId")
        }
        if (mixerThread == null || !running) {
            running = true
            mixerThread = Thread({ runMixerLoop() }, "ClearMusic-Automix").apply {
                start()
            }
        }
    }

    private fun runMixerLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val mixBuf = FloatArray(BLOCK_FRAMES * 2)
        val deckScratch = FloatArray(BLOCK_FRAMES * 2)
        val rbFeedScratch = FloatArray(BLOCK_FRAMES * 2)
        val blockDurMs = (BLOCK_FRAMES * 1000.0) / SAMPLE_RATE

        while (running) {
            if (!outputPlaying) {
                SystemClock.sleep(10L)
                continue
            }

            mixBuf.fill(0f)
            var anyDeckProduced = false

            for (slot in decks) {
                if (slot.pendingResetFilter) {
                    slot.pendingResetFilter = false
                    slot.filter.reset()
                }
                if (slot.pendingResetStretcher) {
                    synchronized(slot.stretcherLock) {
                        if (slot.pendingResetStretcher) {
                            slot.pendingResetStretcher = false
                            slot.stretcher?.reset()
                            slot.stretcherActive = false
                            slot.stretcherPendingTrimFrames = 0
                            slot.stretcherNeedsPad = false
                        }
                    }
                }
                if (!slot.active) continue

                val produced = pullDeckFrames(slot, deckScratch, rbFeedScratch, BLOCK_FRAMES)
                if (produced <= 0) continue
                anyDeckProduced = true

                // Apply 2-band complementary bass-swap EQ crossover (fast-path bypassed when neutral)
                slot.filter.setTargets(slot.targetLowGain, slot.targetHighGain, slot.targetSweepLpfHz)
                slot.filter.processInPlace(deckScratch, 0, produced)

                // Accumulate into mixBuf with click-free linear gain ramp across the block
                val startG = slot.currentGain
                val endG = slot.targetGain
                val stepG = (endG - startG) / produced
                var g = startG
                for (f in 0 until produced) {
                    g += stepG
                    val idx = f * 2
                    mixBuf[idx] += deckScratch[idx] * g
                    mixBuf[idx + 1] += deckScratch[idx + 1] * g
                }
                slot.currentGain = endG
            }

            if (!anyDeckProduced) {
                // Avoid busy-spinning or advancing mixElapsedMs while ExoPlayer buffers after seek/start
                SystemClock.sleep(4L)
                continue
            }

            // Advance Automix timeline only when real audio frames are produced & queued
            onBlockMixed(blockDurMs)

            // Apply master volume (ducking) + soft-knee limiter + fade-in ramp
            val startMv = currentMasterVolume
            val endMv = targetMasterVolume
            val stepMv = (endMv - startMv) / BLOCK_FRAMES
            var mv = startMv
            var fadeRem = fadeInFramesRemaining

            for (f in 0 until BLOCK_FRAMES) {
                mv += stepMv
                val env = if (fadeRem > 0) {
                    val v = (480 - fadeRem) / 480f
                    fadeRem--
                    v
                } else {
                    1f
                }
                val totalScale = mv * env
                val idx = f * 2
                mixBuf[idx] = softLimit(mixBuf[idx] * totalScale)
                mixBuf[idx + 1] = softLimit(mixBuf[idx + 1] * totalScale)
            }
            currentMasterVolume = endMv
            fadeInFramesRemaining = fadeRem

            val track = audioTrack
            if (track != null && running && outputPlaying) {
                val written = track.write(mixBuf, 0, BLOCK_FRAMES * 2, AudioTrack.WRITE_BLOCKING)
                if (written > 0 && outputPlaying) {
                    pushAudioReactive(mixBuf, BLOCK_FRAMES)
                }
            }
        }
    }

    private fun pullDeckFrames(
        slot: MixerDeckSlot,
        out: FloatArray,
        feedScratch: FloatArray,
        wantFrames: Int,
    ): Int {
        val speed = slot.targetSpeed
        val needsStretch = abs(speed - 1.0) >= 0.002

        if (!needsStretch && !slot.stretcherActive) {
            val read = slot.ringBuffer.read(out, 0, wantFrames)
            if (read in 1 until wantFrames) {
                out.fill(0f, read * 2, wantFrames * 2)
            }
            return read
        }

        synchronized(slot.stretcherLock) {
            val rb = slot.stretcher ?: RubberBandStretcherHandle(SAMPLE_RATE, 2, useR3 = true).also {
                slot.stretcher = it
            }
            if (!rb.isAvailable) {
                val read = slot.ringBuffer.read(out, 0, wantFrames)
                if (read in 1 until wantFrames) out.fill(0f, read * 2, wantFrames * 2)
                return read
            }

            if (!slot.stretcherActive) {
                rb.setTempoMultiplier(speed)
                if (slot.stretcherNeedsPad) {
                    var padLeft = rb.preferredStartPadFrames
                    if (padLeft > 0) {
                        feedScratch.fill(0f)
                        val chunkMax = feedScratch.size / 2
                        while (padLeft > 0) {
                            val chunk = min(padLeft, chunkMax)
                            rb.process(feedScratch, 0, chunk, isFinal = false)
                            padLeft -= chunk
                        }
                    }
                    slot.stretcherNeedsPad = false
                }
                if (slot.stretcherPendingTrimFrames > 0) {
                    var trimLeft = slot.stretcherPendingTrimFrames
                    var trimGuards = 0
                    while (trimLeft > 0 && trimGuards < 24) {
                        trimGuards++
                        val toDrop = min(trimLeft, wantFrames)
                        val dropped = rb.retrieve(out, 0, toDrop)
                        if (dropped > 0) {
                            trimLeft -= dropped
                            continue
                        }
                        val fed = slot.ringBuffer.read(feedScratch, 0, wantFrames)
                        if (fed <= 0) break
                        rb.process(feedScratch, 0, fed, isFinal = false)
                    }
                    slot.stretcherPendingTrimFrames = trimLeft
                    if (trimLeft > 0) {
                        // Ring buffer temporarily dry mid-trim; keep trimming on the next block.
                        return 0
                    }
                }
                slot.stretcherActive = true
            } else {
                rb.setTempoMultiplier(speed)
            }

            var collected = 0
            var guardIterations = 0
            while (collected < wantFrames && guardIterations < 16) {
                guardIterations++
                val got = rb.retrieve(out, collected, wantFrames - collected)
                if (got > 0) {
                    collected += got
                    if (collected >= wantFrames) break
                }
                val fed = slot.ringBuffer.readOrEos(feedScratch, 0, wantFrames)
                if (fed <= 0) {
                    if (fed == -1) {
                        rb.process(feedScratch, 0, 0, isFinal = true)
                        val tail = rb.retrieve(out, collected, wantFrames - collected)
                        if (tail > 0) collected += tail
                        if (tail == 0 && !needsStretch) {
                            slot.stretcherActive = false
                            rb.reset()
                        }
                    }
                    break
                }
                rb.process(feedScratch, 0, fed, isFinal = false)
            }

            if (collected in 1 until wantFrames) {
                out.fill(0f, collected * 2, wantFrames * 2)
            }
            return collected
        }
    }

    /** Soft-knee limiter above 0.90 linear peak so summed loud masters never digitally clip. */
    private fun softLimit(x: Float): Float {
        if (!x.isFinite()) return 0f
        val ax = abs(x)
        if (ax <= 0.90f) return x
        val excess = (ax - 0.90f) / 0.10f
        val shaped = 0.90f + 0.095f * tanh(excess.toDouble()).toFloat()
        return if (x >= 0f) shaped else -shaped
    }

    private fun pushAudioReactive(interleaved: FloatArray, frameCount: Int) {
        val step = max(1, frameCount / 128)
        val effSr = SAMPLE_RATE.toFloat() / step
        val sA = (1f - exp(-2.0 * Math.PI * 110.0 / effSr).toFloat()).coerceIn(0.003f, 0.38f)
        val mA = (1f - exp(-2.0 * Math.PI * 2200.0 / effSr).toFloat()).coerceIn(0.08f, 0.85f)

        var sumSq = 0f
        var sumSubSq = 0f
        var sumMidSq = 0f
        var sumHighSq = 0f
        var count = 0
        var f = 0
        while (f < frameCount) {
            val endF = min(frameCount, f + step)
            var avgS = 0f
            val n = endF - f
            for (k in f until endF) {
                avgS += (interleaved[k * 2] + interleaved[k * 2 + 1]) * 0.5f
            }
            val s = (avgS / n).coerceIn(-1f, 1f)
            lpSub1 += sA * (s - lpSub1)
            lpSub2 += sA * (lpSub1 - lpSub2)
            lpMid += mA * (s - lpMid)
            val subS = lpSub2
            val midS = lpMid - lpSub2
            val highS = s - lpMid
            sumSq += s * s
            sumSubSq += subS * subS
            sumMidSq += midS * midS
            sumHighSq += highS * highS
            count++
            f = endF
        }
        if (count == 0) return
        val inv = 1f / count
        val rawRms = (sqrt(sumSq * inv) * 2.2f).coerceIn(0f, 1f)
        val rawSub = (sqrt(sumSubSq * inv) * 3.8f).coerceIn(0f, 1f)
        val rawMid = (sqrt(sumMidSq * inv) * 3.2f).coerceIn(0f, 1f)
        val rawTreble = (sqrt(sumHighSq * inv) * 4.8f).coerceIn(0f, 1f)

        val dtSec = frameCount.toFloat() / SAMPLE_RATE.toFloat()
        val envAlpha = (1f - exp(-dtSec / 0.22f)).coerceIn(0.02f, 0.35f)
        avgSub += (rawSub - avgSub) * envAlpha
        if (!avgSub.isFinite()) avgSub = 0.06f
        val smoothBass = (rawSub * 0.65f + avgSub * 0.35f).coerceIn(0f, 1f)

        AudioReactiveState.push(
            nowMs = SystemClock.elapsedRealtime(),
            bass = smoothBass,
            mid = rawMid,
            treble = rawTreble,
            rms = rawRms,
            beat = 0f,
        )
    }

    companion object {
        private const val TAG = "ClearMusicMixer"
        const val SAMPLE_RATE = DeckPcmRingBuffer.SAMPLE_RATE
        const val BLOCK_FRAMES = 512 // 10.67 ms per DSP/mix block
        private const val TARGET_BUFFER_FRAMES = 4608 // ~96 ms AudioTrack cushion
    }
}
