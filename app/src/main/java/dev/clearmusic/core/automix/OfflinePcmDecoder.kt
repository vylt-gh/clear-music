package dev.clearmusic.core.automix

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import androidx.core.net.toUri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Decoded audio window anchored to its exact media presentation timestamp so compressed formats
 * with seek overshoot or encoder priming delay (Opus/MP3/AAC) stay millisecond-accurate.
 */
data class DecodedWindow(
    val actualStartMs: Long,
    val sampleRate: Int,
    val mono: FloatArray,
    val stereoLeft: FloatArray? = null,
    val stereoRight: FloatArray? = null,
)

/**
 * Decodes bounded intro/outro PCM windows directly from local audio files via Android
 * `MediaExtractor` + `MediaCodec`, resampling cleanly to target sample rates without loading
 * entire multi-minute FLAC files into memory.
 */
class OfflinePcmDecoder(context: Context) {

    private val appContext = context.applicationContext

    suspend fun decodeWindow(
        contentUri: String,
        filePath: String,
        startMs: Long,
        durationMs: Long,
        targetSampleRate: Int = 22_050,
        keepStereo: Boolean = false,
    ): DecodedWindow? {
        if (durationMs <= 0L) return null
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            val opened = runCatching {
                if (contentUri.isNotBlank()) {
                    extractor.setDataSource(appContext, contentUri.toUri(), null)
                    true
                } else {
                    false
                }
            }.getOrDefault(false) || runCatching {
                if (filePath.isNotBlank() && File(filePath).exists()) {
                    extractor.setDataSource(filePath)
                    true
                } else {
                    false
                }
            }.getOrDefault(false)
            if (!opened) return null

            var audioTrackIndex = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    inputFormat = fmt
                    break
                }
            }
            if (audioTrackIndex < 0 || inputFormat == null) return null

            extractor.selectTrack(audioTrackIndex)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: return null
            val targetStartUs = startMs.coerceAtLeast(0L) * 1000L
            val targetEndUs = (startMs.coerceAtLeast(0L) + durationMs) * 1000L

            if (targetStartUs > 0L) {
                extractor.seekTo(targetStartUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inputFormat, null, null, 0)
            codec.start()

            var srcSampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var srcChannels = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            var pcmEncoding = readPcmEncoding(inputFormat)

            val expectedSrcFrames = ((durationMs + 500L) * srcSampleRate / 1000L).toInt().coerceAtLeast(1024)
            val monoBuf = FloatGrowBuffer(expectedSrcFrames)
            val leftBuf = if (keepStereo) FloatGrowBuffer(expectedSrcFrames) else null
            val rightBuf = if (keepStereo) FloatGrowBuffer(expectedSrcFrames) else null

            var actualStartUs = -1L
            var inputDone = false
            var outputDone = false
            val info = MediaCodec.BufferInfo()

            while (!outputDone) {
                currentCoroutineContext().ensureActive()

                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val ptsUs = extractor.sampleTime.coerceAtLeast(0L)
                                // Stop feeding once we are well past targetEndUs (allow 1s codec pipeline margin)
                                if (ptsUs > targetEndUs + 1_000_000L) {
                                    codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputDone = true
                                } else {
                                    codec.queueInputBuffer(inIdx, 0, sampleSize, ptsUs, 0)
                                    extractor.advance()
                                }
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 10_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val fmt = codec.outputFormat
                        if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            srcSampleRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8_000)
                        }
                        if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            srcChannels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        }
                        pcmEncoding = readPcmEncoding(fmt)
                    }
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            outBuf.order(ByteOrder.LITTLE_ENDIAN)

                            val bytesPerSample = bytesPerPcmSample(pcmEncoding)
                            val frameBytes = bytesPerSample * srcChannels
                            val frameCount = info.size / frameBytes
                            val bufPtsUs = info.presentationTimeUs.coerceAtLeast(0L)

                            if (frameCount > 0) {
                                val usPerFrame = 1_000_000.0 / srcSampleRate.toDouble()
                                val bufEndUs = bufPtsUs + (frameCount * usPerFrame).toLong()
                                if (bufEndUs > targetStartUs && bufPtsUs < targetEndUs) {
                                    val skipFrames = if (bufPtsUs < targetStartUs) {
                                        ceil((targetStartUs - bufPtsUs) / usPerFrame).toInt().coerceIn(0, frameCount)
                                    } else {
                                        0
                                    }
                                    val maxTake = if (bufEndUs > targetEndUs) {
                                        floor((targetEndUs - bufPtsUs) / usPerFrame).toInt().coerceIn(0, frameCount)
                                    } else {
                                        frameCount
                                    }
                                    if (maxTake > skipFrames) {
                                        if (actualStartUs < 0L) {
                                            actualStartUs = bufPtsUs + (skipFrames * usPerFrame).toLong()
                                        }
                                        val basePos = info.offset + skipFrames * frameBytes
                                        for (f in 0 until (maxTake - skipFrames)) {
                                            val fOff = basePos + f * frameBytes
                                            var sum = 0f
                                            var lSample = 0f
                                            var rSample = 0f
                                            for (c in 0 until srcChannels) {
                                                val s = readNormalizedSample(outBuf, fOff + c * bytesPerSample, pcmEncoding)
                                                sum += s
                                                if (c == 0) lSample = s
                                                if (c == 1) rSample = s
                                            }
                                            if (srcChannels == 1) rSample = lSample
                                            monoBuf.add(sum / srcChannels)
                                            leftBuf?.add(lSample)
                                            rightBuf?.add(rSample)
                                        }
                                    }
                                }
                                if (bufEndUs >= targetEndUs) {
                                    outputDone = true
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }

            if (monoBuf.size == 0) return null
            val finalStartMs = if (actualStartUs >= 0L) actualStartUs / 1000L else startMs.coerceAtLeast(0L)
            val rawMono = monoBuf.toFloatArray()
            val resampledMono = resample(rawMono, srcSampleRate, targetSampleRate)
            val resampledLeft = leftBuf?.toFloatArray()?.let { resample(it, srcSampleRate, targetSampleRate) }
            val resampledRight = rightBuf?.toFloatArray()?.let { resample(it, srcSampleRate, targetSampleRate) }

            return DecodedWindow(
                actualStartMs = finalStartMs,
                sampleRate = targetSampleRate,
                mono = resampledMono,
                stereoLeft = resampledLeft,
                stereoRight = resampledRight,
            )
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun readPcmEncoding(fmt: MediaFormat): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && fmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
            fmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
        } else {
            AudioFormat.ENCODING_PCM_16BIT
        }
    }

    private fun bytesPerPcmSample(encoding: Int): Int = when (encoding) {
        AudioFormat.ENCODING_PCM_FLOAT -> 4
        AudioFormat.ENCODING_PCM_32BIT -> 4
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
        AudioFormat.ENCODING_PCM_8BIT -> 1
        else -> 2
    }

    private fun readNormalizedSample(buf: java.nio.ByteBuffer, offset: Int, encoding: Int): Float = when (encoding) {
        AudioFormat.ENCODING_PCM_FLOAT -> {
            val v = buf.getFloat(offset)
            if (v.isFinite()) v.coerceIn(-1f, 1f) else 0f
        }
        AudioFormat.ENCODING_PCM_32BIT -> {
            (buf.getInt(offset) / 2147483648.0).toFloat().coerceIn(-1f, 1f)
        }
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
            val b0 = buf.get(offset).toInt() and 0xFF
            val b1 = buf.get(offset + 1).toInt() and 0xFF
            val b2 = buf.get(offset + 2).toInt()
            val signed = (b2 shl 16) or (b1 shl 8) or b0
            (signed / 8388608f).coerceIn(-1f, 1f)
        }
        AudioFormat.ENCODING_PCM_8BIT -> {
            (((buf.get(offset).toInt() and 0xFF) - 128) / 128f).coerceIn(-1f, 1f)
        }
        else -> (buf.getShort(offset) / 32768f).coerceIn(-1f, 1f)
    }

    companion object {
        /**
         * Anti-aliased windowed-sinc resampler (fast 8-tap Lanczos / Hamming-windowed sinc when
         * downsampling so high frequencies don't fold back into the 11 kHz mel bins).
         */
        fun resample(input: FloatArray, srcRate: Int, dstRate: Int): FloatArray {
            if (input.isEmpty() || srcRate <= 0 || dstRate <= 0 || srcRate == dstRate) return input
            val ratio = dstRate.toDouble() / srcRate.toDouble()
            val outLen = max(1, (input.size * ratio).toInt())
            val out = FloatArray(outLen)
            val cutoff = min(1.0, ratio)
            val halfTaps = if (ratio < 0.99) 8 else 4
            val invRatio = srcRate.toDouble() / dstRate.toDouble()

            for (i in 0 until outLen) {
                val center = i * invRatio
                val cInt = floor(center).toInt()
                val jStart = max(0, cInt - halfTaps + 1)
                val jEnd = min(input.lastIndex, cInt + halfTaps)
                var sum = 0.0
                var wSum = 0.0
                for (j in jStart..jEnd) {
                    val x = center - j
                    val w = windowedSinc(x * cutoff, halfTaps.toDouble())
                    sum += input[j] * w
                    wSum += w
                }
                out[i] = if (wSum > 1e-9) (sum / wSum).toFloat() else 0f
            }
            return out
        }

        private fun windowedSinc(x: Double, radius: Double): Double {
            val ax = kotlin.math.abs(x)
            if (ax >= radius) return 0.0
            if (ax < 1e-9) return 1.0
            val px = Math.PI * x
            val sinc = kotlin.math.sin(px) / px
            val hann = 0.5 * (1.0 + kotlin.math.cos(Math.PI * x / radius))
            return sinc * hann
        }
    }
}

private class FloatGrowBuffer(initialCapacity: Int) {
    private var data = FloatArray(initialCapacity.coerceAtLeast(1024))
    var size: Int = 0
        private set

    fun add(v: Float) {
        if (size >= data.size) {
            data = data.copyOf(data.size + (data.size shr 1).coerceAtLeast(4096))
        }
        data[size++] = v
    }

    fun toFloatArray(): FloatArray = data.copyOf(size)
}
