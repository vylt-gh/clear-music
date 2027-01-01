package dev.clearmusic.core.player

import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Custom Media3 [AudioSink] that normalizes all decoded PCM formats (8/16/24/32-bit & float,
 * mono or multi-channel) to `48_000 Hz` stereo `Float32` and feeds a lock-free [DeckPcmRingBuffer]
 * inside [AutomixMixer].
 *
 * Key invariants:
 * - **Non-blocking backpressure:** `handleBuffer` returns `false` when the ring buffer is full
 *   so ExoPlayer's renderer thread never blocks on `seekTo`, `pause`, or `release`.
 * - **Source-frame position tracking:** `getCurrentPositionUs` advances strictly by source frames
 *   consumed from [ringBuffer], keeping seekbars, lyrics, and Automix cue triggers locked even
 *   while Rubber Band R3 stretches output speed.
 */
@OptIn(UnstableApi::class)
class DeckAudioSink(
    private val ringBuffer: DeckPcmRingBuffer,
    private val latencyUsProvider: () -> Long,
) : AudioSink {

    private var listener: AudioSink.Listener? = null
    private var inputSampleRate = DeckPcmRingBuffer.SAMPLE_RATE
    private var inputChannels = 2
    private var inputEncoding = C.ENCODING_PCM_16BIT

    private var playbackParameters = PlaybackParameters.DEFAULT
    private var audioAttributes = AudioAttributes.DEFAULT
    private var skipSilence = false

    // Persistent resampling + anti-alias state across consecutive decoder buffers
    private var resampPhase = 0.0
    private var prevL = 0f
    private var prevR = 0f
    private var hasPrevSample = false
    private var aaLpL = 0f
    private var aaLpR = 0f

    // Scratch buffers (reused on ExoPlayer's playback thread, zero per-buffer GC churn)
    private var inStereoScratch = FloatArray(16_384)
    private var outStereoScratch = FloatArray(32_768)

    @Volatile private var basePresentationUs = C.TIME_UNSET
    @Volatile private var playing = false
    @Volatile private var inputEnded = false
    @Volatile private var handledDiscontinuity = false

    override fun setListener(listener: AudioSink.Listener) {
        this.listener = listener
    }

    override fun supportsFormat(format: Format): Boolean =
        getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

    override fun getFormatSupport(format: Format): Int {
        if (format.sampleMimeType != MimeTypes.AUDIO_RAW) return AudioSink.SINK_FORMAT_UNSUPPORTED
        return when (format.pcmEncoding) {
            C.ENCODING_PCM_8BIT,
            C.ENCODING_PCM_16BIT,
            C.ENCODING_PCM_24BIT,
            C.ENCODING_PCM_24BIT_BIG_ENDIAN,
            C.ENCODING_PCM_32BIT,
            C.ENCODING_PCM_32BIT_BIG_ENDIAN,
            C.ENCODING_PCM_FLOAT,
            -> AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
            else -> AudioSink.SINK_FORMAT_UNSUPPORTED
        }
    }

    @Deprecated("Deprecated in AudioSink")
    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        inputSampleRate = inputFormat.sampleRate.coerceAtLeast(8_000)
        inputChannels = inputFormat.channelCount.coerceAtLeast(1)
        inputEncoding = inputFormat.pcmEncoding
        resampPhase = 0.0
        hasPrevSample = false
        prevL = 0f
        prevR = 0f
        aaLpL = 0f
        aaLpR = 0f
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val base = basePresentationUs
        if (base == C.TIME_UNSET) return AudioSink.CURRENT_POSITION_NOT_SET
        val consumedUs = (ringBuffer.consumedFrames() * 1_000_000L) / DeckPcmRingBuffer.SAMPLE_RATE
        val latency = if (playing) latencyUsProvider().coerceAtLeast(0L) else 0L
        return (base + consumedUs - latency).coerceAtLeast(base)
    }

    override fun play() {
        playing = true
    }

    override fun pause() {
        playing = false
    }

    override fun handleDiscontinuity() {
        handledDiscontinuity = true
    }

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
    ): Boolean {
        val remaining = buffer.remaining()
        if (remaining <= 0) return true

        val bytesPerSample = bytesPerSample(inputEncoding)
        val frameBytes = bytesPerSample * inputChannels
        val inFrames = remaining / frameBytes
        if (inFrames <= 0) {
            buffer.position(buffer.limit())
            return true
        }

        val ratio = DeckPcmRingBuffer.SAMPLE_RATE.toDouble() / inputSampleRate.toDouble()
        val maxInFramesPerChunk = kotlin.math.max(
            1,
            kotlin.math.min(inFrames, ((DeckPcmRingBuffer.DEFAULT_CAPACITY_FRAMES / 2) / ratio).toInt()),
        )
        val estOutFrames = ceil(maxInFramesPerChunk * ratio).toInt() + ceil(ratio).toInt() + 4
        if (ringBuffer.availableToWrite() < estOutFrames) {
            // Non-blocking backpressure: ExoPlayer retries on next render cycle without freezing seek/pause
            return false
        }

        if (basePresentationUs == C.TIME_UNSET || handledDiscontinuity) {
            basePresentationUs = presentationTimeUs -
                (ringBuffer.consumedFrames() * 1_000_000L) / DeckPcmRingBuffer.SAMPLE_RATE
            handledDiscontinuity = false
        }

        val chunkFrames = maxInFramesPerChunk

        // 1. Decode input PCM into interleaved stereo float32 (with proper multi-channel downmix)
        if (inStereoScratch.size < chunkFrames * 2) {
            inStereoScratch = FloatArray(chunkFrames * 2)
        }
        val origOrder = buffer.order()
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        val startPos = buffer.position()
        val needsAaFilter = inputSampleRate > DeckPcmRingBuffer.SAMPLE_RATE + 1_000
        val aaAlpha = if (needsAaFilter) {
            (1.0 - kotlin.math.exp(-2.0 * Math.PI * 20_000.0 / inputSampleRate.toDouble())).toFloat().coerceIn(0.05f, 0.95f)
        } else {
            1f
        }
        for (f in 0 until chunkFrames) {
            val fOff = startPos + f * frameBytes
            var l: Float
            var r: Float
            when {
                inputChannels == 1 -> {
                    val m = readSample(buffer, fOff, inputEncoding)
                    l = m; r = m
                }
                inputChannels == 2 -> {
                    l = readSample(buffer, fOff, inputEncoding)
                    r = readSample(buffer, fOff + bytesPerSample, inputEncoding)
                }
                else -> {
                    // Downmix >2 channels cleanly (fold center/surrounds into L/R and normalize)
                    val fl = readSample(buffer, fOff, inputEncoding)
                    val fr = readSample(buffer, fOff + bytesPerSample, inputEncoding)
                    var sumL = fl
                    var sumR = fr
                    for (c in 2 until inputChannels) {
                        val s = readSample(buffer, fOff + c * bytesPerSample, inputEncoding) * 0.5f
                        when {
                            c == 2 || c == 3 -> { // Center / LFE equally folded into L & R
                                sumL += s * 0.7f
                                sumR += s * 0.7f
                            }
                            c % 2 == 0 -> sumL += s
                            else -> sumR += s
                        }
                    }
                    val norm = 1f / (1f + 0.35f * (inputChannels - 2))
                    l = (sumL * norm).coerceIn(-1f, 1f)
                    r = (sumR * norm).coerceIn(-1f, 1f)
                }
            }
            if (needsAaFilter) {
                aaLpL += aaAlpha * (l - aaLpL)
                aaLpR += aaAlpha * (r - aaLpR)
                l = aaLpL
                r = aaLpR
            }
            inStereoScratch[f * 2] = l
            inStereoScratch[f * 2 + 1] = r
        }
        buffer.order(origOrder)

        // 2. Resample to 48_000 Hz stereo if needed (continuous phase across buffers)
        val outFrames: Int
        val outArray: FloatArray
        if (inputSampleRate == DeckPcmRingBuffer.SAMPLE_RATE) {
            outFrames = chunkFrames
            outArray = inStereoScratch
        } else {
            val needOut = ceil(chunkFrames * ratio).toInt() + 8
            if (outStereoScratch.size < needOut * 2) {
                outStereoScratch = FloatArray(needOut * 2)
            }
            outFrames = resampleStereoLinear(inStereoScratch, chunkFrames, outStereoScratch)
            outArray = outStereoScratch
        }

        if (outFrames > 0) {
            ringBuffer.write(outArray, 0, outFrames)
        }
        buffer.position(startPos + chunkFrames * frameBytes)
        return chunkFrames == inFrames
    }

    override fun playToEndOfStream() {
        inputEnded = true
        ringBuffer.markEndOfStream()
    }

    override fun isEnded(): Boolean = inputEnded && ringBuffer.availableToRead() == 0

    override fun hasPendingData(): Boolean = ringBuffer.availableToRead() > 0

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        this.playbackParameters = playbackParameters
    }

    override fun getPlaybackParameters(): PlaybackParameters = playbackParameters

    override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) {
        skipSilence = skipSilenceEnabled
    }

    override fun getSkipSilenceEnabled(): Boolean = skipSilence

    override fun setAudioAttributes(audioAttributes: AudioAttributes) {
        this.audioAttributes = audioAttributes
    }

    override fun getAudioAttributes(): AudioAttributes = audioAttributes

    override fun setAudioSessionId(audioSessionId: Int) = Unit
    override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) = Unit
    override fun getAudioTrackBufferSizeUs(): Long =
        (DeckPcmRingBuffer.DEFAULT_CAPACITY_FRAMES * 1_000_000L) / DeckPcmRingBuffer.SAMPLE_RATE

    override fun enableTunnelingV21() = Unit
    override fun disableTunneling() = Unit
    override fun setVolume(volume: Float) = Unit

    override fun flush() {
        ringBuffer.clear()
        basePresentationUs = C.TIME_UNSET
        inputEnded = false
        handledDiscontinuity = false
        resampPhase = 0.0
        hasPrevSample = false
        prevL = 0f
        prevR = 0f
        aaLpL = 0f
        aaLpR = 0f
    }

    override fun reset() {
        flush()
        playing = false
    }

    private fun resampleStereoLinear(src: FloatArray, srcFrames: Int, dst: FloatArray): Int {
        val step = inputSampleRate.toDouble() / DeckPcmRingBuffer.SAMPLE_RATE.toDouble()
        var outCount = 0
        var pos = resampPhase
        val maxDstFrames = dst.size / 2

        while (pos < srcFrames - 1 && outCount < maxDstFrames) {
            val i0 = floor(pos).toInt()
            val frac = (pos - i0).toFloat()
            val l0: Float
            val r0: Float
            if (i0 < 0) {
                l0 = if (hasPrevSample) prevL else src[0]
                r0 = if (hasPrevSample) prevR else src[1]
            } else {
                l0 = src[i0 * 2]
                r0 = src[i0 * 2 + 1]
            }
            val i1 = (i0 + 1).coerceIn(0, srcFrames - 1)
            val l1 = src[i1 * 2]
            val r1 = src[i1 * 2 + 1]
            dst[outCount * 2] = l0 + (l1 - l0) * frac
            dst[outCount * 2 + 1] = r0 + (r1 - r0) * frac
            outCount++
            pos += step
        }

        // Preserve final sample & fractional carry for seamless continuity into next buffer
        prevL = src[(srcFrames - 1) * 2]
        prevR = src[(srcFrames - 1) * 2 + 1]
        hasPrevSample = true
        resampPhase = pos - srcFrames
        return outCount
    }

    private fun bytesPerSample(encoding: Int): Int = when (encoding) {
        C.ENCODING_PCM_8BIT -> 1
        C.ENCODING_PCM_16BIT -> 2
        C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 3
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN, C.ENCODING_PCM_FLOAT -> 4
        else -> 2
    }

    private fun readSample(buf: ByteBuffer, offset: Int, encoding: Int): Float = when (encoding) {
        C.ENCODING_PCM_FLOAT -> {
            val v = buf.getFloat(offset)
            if (v.isFinite()) v.coerceIn(-1f, 1f) else 0f
        }
        C.ENCODING_PCM_16BIT -> (buf.getShort(offset) / 32768f).coerceIn(-1f, 1f)
        C.ENCODING_PCM_24BIT -> {
            val b0 = buf.get(offset).toInt() and 0xFF
            val b1 = buf.get(offset + 1).toInt() and 0xFF
            val b2 = buf.get(offset + 2).toInt()
            (((b2 shl 16) or (b1 shl 8) or b0) / 8388608f).coerceIn(-1f, 1f)
        }
        C.ENCODING_PCM_24BIT_BIG_ENDIAN -> {
            val b0 = buf.get(offset).toInt()
            val b1 = buf.get(offset + 1).toInt() and 0xFF
            val b2 = buf.get(offset + 2).toInt() and 0xFF
            (((b0 shl 16) or (b1 shl 8) or b2) / 8388608f).coerceIn(-1f, 1f)
        }
        C.ENCODING_PCM_32BIT -> (buf.getInt(offset) / 2147483648.0).toFloat().coerceIn(-1f, 1f)
        C.ENCODING_PCM_32BIT_BIG_ENDIAN -> {
            val v = ((buf.get(offset).toInt() and 0xFF) shl 24) or
                ((buf.get(offset + 1).toInt() and 0xFF) shl 16) or
                ((buf.get(offset + 2).toInt() and 0xFF) shl 8) or
                (buf.get(offset + 3).toInt() and 0xFF)
            (v / 2147483648.0).toFloat().coerceIn(-1f, 1f)
        }
        C.ENCODING_PCM_8BIT -> (((buf.get(offset).toInt() and 0xFF) - 128) / 128f).coerceIn(-1f, 1f)
        else -> 0f
    }
}
