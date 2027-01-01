package dev.clearmusic.core.player

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Lock-free timestamped ring buffer holding real-time PCM energy bands so visuals can sample
 * at `(nowMs - audioLatencyMs)` to stay tightly aligned with what plays out of the speakers.
 */
object AudioReactiveState {
    private const val CAP = 128
    private const val MASK = CAP - 1

    private val timeMs = LongArray(CAP)
    private val bassBuf = FloatArray(CAP)
    private val midBuf = FloatArray(CAP)
    private val trebleBuf = FloatArray(CAP)
    private val rmsBuf = FloatArray(CAP)
    private val beatBuf = FloatArray(CAP)

    private val writeLock = Any()
    @Volatile private var writeIdx: Int = 0
    @Volatile private var seq: Int = 0 // Odd while writer mutates arrays (seqlock)
    @Volatile var lastUpdateMs: Long = 0L

    // Approximate speaker output latency for DefaultAudioSink's PCM buffer ahead of audio output.
    const val DEFAULT_SYNC_DELAY_MS: Long = 220L

    fun push(
        nowMs: Long,
        bass: Float,
        mid: Float,
        treble: Float,
        rms: Float,
        beat: Float,
    ) {
        synchronized(writeLock) {
            seq++
            try {
                val idx = writeIdx and MASK
                bassBuf[idx] = bass
                midBuf[idx] = mid
                trebleBuf[idx] = treble
                rmsBuf[idx] = rms
                beatBuf[idx] = beat
                timeMs[idx] = nowMs
                writeIdx = idx + 1
                lastUpdateMs = nowMs
            } finally {
                seq++
            }
        }
    }

    /** Writes `[bass, mid, treble, rms, beat]` at `(nowMs - delayMs)` into [out] (length >= 5). */
    fun sampleDelayed(nowMs: Long, delayMs: Long = DEFAULT_SYNC_DELAY_MS, out: FloatArray): Boolean {
        repeat(2) {
            val s1 = seq
            if ((s1 and 1) != 0) return@repeat
            val latest = lastUpdateMs
            if (latest == 0L || nowMs - latest > 1_200L) {
                out[0] = 0f; out[1] = 0f; out[2] = 0f; out[3] = 0f; out[4] = 0f
                return false
            }
            val target = nowMs - delayMs
            val head = (writeIdx - 1) and MASK
            var bestIdx = head
            var bestDiff = Long.MAX_VALUE

            for (step in 0 until CAP) {
                val idx = (head - step) and MASK
                val ts = timeMs[idx]
                if (ts == 0L) break
                val diff = ts - target
                val absDiff = if (diff >= 0L) diff else -diff
                if (absDiff < bestDiff) {
                    bestDiff = absDiff
                    bestIdx = idx
                }
                if (ts <= target) break
            }

            if (bestDiff > 600L) {
                out[0] = 0f; out[1] = 0f; out[2] = 0f; out[3] = 0f; out[4] = 0f
                return false
            }
            val b = bassBuf[bestIdx]
            val m = midBuf[bestIdx]
            val t = trebleBuf[bestIdx]
            val r = rmsBuf[bestIdx]
            val bt = beatBuf[bestIdx]
            if (seq == s1) {
                out[0] = b; out[1] = m; out[2] = t; out[3] = r; out[4] = bt
                return true
            }
        }
        out[0] = 0f; out[1] = 0f; out[2] = 0f; out[3] = 0f; out[4] = 0f
        return false
    }

    fun reset() {
        synchronized(writeLock) {
            seq++
            try {
                lastUpdateMs = 0L
                writeIdx = 0
                for (i in 0 until CAP) {
                    timeMs[i] = 0L
                    bassBuf[i] = 0f
                    midBuf[i] = 0f
                    trebleBuf[i] = 0f
                    rmsBuf[i] = 0f
                    beatBuf[i] = 0f
                }
            } finally {
                seq++
            }
        }
    }
}

/**
 * Pass-through Media3 [BaseAudioProcessor] that isolates sub-bass/808 kicks (~110Hz 2-pole LP),
 * mids (~110Hz–2.2kHz), and treble (>2.2kHz) directly from decoded PCM samples without altering
 * audio playback or needing `RECORD_AUDIO`.
 */
@OptIn(UnstableApi::class)
class AudioReactiveProcessor : BaseAudioProcessor() {

    private var lpSub1 = 0f
    private var lpSub2 = 0f
    private var lpMid = 0f
    private var avgSub = 0.06f

    private var sampleRateHz = 44_100f

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        val enc = inputAudioFormat.encoding
        if (enc != C.ENCODING_PCM_16BIT && enc != C.ENCODING_PCM_FLOAT) {
            // Gracefully bypass unsupported PCM formats (e.g. 24-bit/32-bit/8-bit) instead of
            // aborting high-res FLAC/WAV playback with UnhandledAudioFormatException.
            return AudioFormat.NOT_SET
        }
        sampleRateHz = inputAudioFormat.sampleRate.coerceAtLeast(8_000).toFloat()
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining <= 0) return

        val ch = inputAudioFormat.channelCount.coerceAtLeast(1)
        val enc = inputAudioFormat.encoding
        val bytesPerSample = if (enc == C.ENCODING_PCM_FLOAT) 4 else 2
        val frameSize = ch * bytesPerSample
        val frameCount = remaining / frameSize

        // Copy samples untouched to output buffer
        inputBuffer.order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val out = replaceOutputBuffer(remaining)
        val readPos = inputBuffer.position()
        out.put(inputBuffer)
        out.flip()

        if (frameCount <= 0) return

        val step = max(1, frameCount / 256)
        val effSr = sampleRateHz / step
        val sA = (1f - exp(-2.0 * Math.PI * 110.0 / effSr).toFloat()).coerceIn(0.003f, 0.38f)
        val mA = (1f - exp(-2.0 * Math.PI * 2200.0 / effSr).toFloat()).coerceIn(0.08f, 0.85f)

        var sumSq = 0f
        var sumSubSq = 0f
        var sumMidSq = 0f
        var sumHighSq = 0f
        var count = 0

        var frame = 0
        while (frame < frameCount) {
            val base = readPos + frame * frameSize
            val rawSample: Float = if (enc == C.ENCODING_PCM_FLOAT) {
                var acc = 0f
                for (c in 0 until ch) {
                    val v = inputBuffer.getFloat(base + c * 4)
                    acc += if (v.isFinite()) v else 0f
                }
                acc / ch
            } else {
                var acc = 0f
                for (c in 0 until ch) {
                    acc += inputBuffer.getShort(base + c * 2) / 32768f
                }
                acc / ch
            }
            val sample = if (rawSample.isFinite()) rawSample.coerceIn(-1f, 1f) else 0f

            // 2-pole cascaded low-pass isolates genuine kick/808 sub-bass energy
            lpSub1 += sA * (sample - lpSub1)
            lpSub2 += sA * (lpSub1 - lpSub2)
            lpMid += mA * (sample - lpMid)

            val subS = lpSub2
            val midS = lpMid - lpSub2
            val highS = sample - lpMid

            sumSq += sample * sample
            sumSubSq += subS * subS
            sumMidSq += midS * midS
            sumHighSq += highS * highS
            count++
            frame += step
        }

        if (count == 0) return
        val inv = 1f / count
        val rawRms = (sqrt(sumSq * inv) * 2.2f).coerceIn(0f, 1f)
        val rawSub = (sqrt(sumSubSq * inv) * 3.8f).coerceIn(0f, 1f)
        val rawMid = (sqrt(sumMidSq * inv) * 3.2f).coerceIn(0f, 1f)
        val rawTreble = (sqrt(sumHighSq * inv) * 4.8f).coerceIn(0f, 1f)

        val nowMs = SystemClock.elapsedRealtime()
        // Smooth continuous sub-bass envelope scaled by chunk duration
        val dtSec = (frameCount.toFloat() / sampleRateHz).coerceIn(0.005f, 0.25f)
        val envAlpha = (1f - exp(-dtSec / 0.22f)).coerceIn(0.02f, 0.35f)
        avgSub += (rawSub - avgSub) * envAlpha
        if (!avgSub.isFinite()) avgSub = 0.06f
        val smoothBass = (rawSub * 0.65f + avgSub * 0.35f).coerceIn(0f, 1f)

        AudioReactiveState.push(
            nowMs = nowMs,
            bass = smoothBass,
            mid = rawMid,
            treble = rawTreble,
            rms = rawRms,
            beat = 0f,
        )
    }

    @Deprecated("Deprecated in Java")
    override fun onFlush() {
        lpSub1 = 0f
        lpSub2 = 0f
        lpMid = 0f
        avgSub = 0.06f
        AudioReactiveState.reset()
    }

    override fun onReset() {
        lpSub1 = 0f
        lpSub2 = 0f
        lpMid = 0f
        avgSub = 0.06f
        AudioReactiveState.reset()
    }
}
