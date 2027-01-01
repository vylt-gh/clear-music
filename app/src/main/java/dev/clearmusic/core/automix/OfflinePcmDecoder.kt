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
        var extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            var opened = false
            if (contentUri.isNotBlank()) {
                opened = runCatching {
                    extractor.setDataSource(appContext, contentUri.toUri(), null)
                    true
                }.getOrDefault(false)
            }
            if (!opened && filePath.isNotBlank() && File(filePath).exists()) {
                runCatching { extractor.release() }
                extractor = MediaExtractor()
                opened = runCatching {
                    extractor.setDataSource(filePath)
                    true
                }.getOrDefault(false)
            }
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

            var srcSampleRate = if (inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8_000)
            } else {
                44_100
            }
            var srcChannels = if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            } else {
                2
            }
            var pcmEncoding = readPcmEncoding(inputFormat)

            val expectedSrcFrames = ((durationMs + 500L) * srcSampleRate / 1000L).toInt().coerceIn(1024, 1_500_000)
            val monoBuf = FloatGrowBuffer(expectedSrcFrames)
            val leftBuf = if (keepStereo) FloatGrowBuffer(expectedSrcFrames) else null
            val rightBuf = if (keepStereo) FloatGrowBuffer(expectedSrcFrames) else null

            var actualStartUs = -1L
            var inputDone = false
            var outputDone = false
            var idleLoops = 0
            val info = MediaCodec.BufferInfo()
            var shortScratch = ShortArray(0)

            while (!outputDone) {
                currentCoroutineContext().ensureActive()
                var madeProgress = false

                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        madeProgress = true
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf == null) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, 0)
                        } else {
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
                        madeProgress = true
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
                        madeProgress = true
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
                                        val takeFrames = maxTake - skipFrames
                                        val basePos = info.offset + skipFrames * frameBytes
                                        if (pcmEncoding == AudioFormat.ENCODING_PCM_16BIT && (srcChannels == 2 || srcChannels == 1)) {
                                            val sampleCount = takeFrames * srcChannels
                                            if (shortScratch.size < sampleCount) shortScratch = ShortArray(sampleCount)
                                            outBuf.position(basePos)
                                            outBuf.limit(basePos + sampleCount * 2)
                                            outBuf.asShortBuffer().get(shortScratch, 0, sampleCount)
                                            val inv = 1f / 32768f
                                            if (srcChannels == 2) {
                                                for (f in 0 until takeFrames) {
                                                    val idx = f * 2
                                                    val lSample = (shortScratch[idx] * inv).coerceIn(-1f, 1f)
                                                    val rSample = (shortScratch[idx + 1] * inv).coerceIn(-1f, 1f)
                                                    monoBuf.add((lSample + rSample) * 0.5f)
                                                    leftBuf?.add(lSample)
                                                    rightBuf?.add(rSample)
                                                }
                                            } else {
                                                for (f in 0 until takeFrames) {
                                                    val s = (shortScratch[f] * inv).coerceIn(-1f, 1f)
                                                    monoBuf.add(s)
                                                    leftBuf?.add(s)
                                                    rightBuf?.add(s)
                                                }
                                            }
                                        } else {
                                            for (f in 0 until takeFrames) {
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
                if (madeProgress) {
                    idleLoops = 0
                } else if (++idleLoops > 200) {
                    return null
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
        // Precomputed 17-tap symmetric Hann-windowed sinc lowpass kernel (cutoff = 0.5 Nyquist)
        // for fast, zero-trig exact 2:1 decimation (44.1 kHz -> 22.05 kHz, 48 kHz -> 24 kHz).
        private val DECIMATE_2X_KERNEL: FloatArray = run {
            val halfTaps = 8
            val len = halfTaps * 2 + 1
            val raw = DoubleArray(len)
            var sum = 0.0
            for (i in 0 until len) {
                val x = (i - halfTaps).toDouble()
                val w = windowedSinc(x * 0.5, halfTaps * 0.5)
                raw[i] = w
                sum += w
            }
            FloatArray(len) { (raw[it] / sum).toFloat() }
        }

        // 64-phase precomputed Hann-windowed sinc table for arbitrary sample-rate ratios
        // (e.g. 48 kHz -> 44.1 kHz or 48 kHz -> 22.05 kHz) — zero sin()/cos() in the sample loop.
        private const val TABLE_PHASES = 64
        private const val TABLE_HALF_TAPS = 8
        private const val TABLE_TAPS = TABLE_HALF_TAPS * 2
        private val POLYPHASE_DOWN_TABLE: Array<FloatArray> = buildPolyphaseTable(cutoff = 0.5)
        private val POLYPHASE_UNITY_TABLE: Array<FloatArray> = buildPolyphaseTable(cutoff = 1.0)

        private fun buildPolyphaseTable(cutoff: Double): Array<FloatArray> {
            return Array(TABLE_PHASES + 1) { p ->
                val frac = p.toDouble() / TABLE_PHASES.toDouble()
                val raw = DoubleArray(TABLE_TAPS)
                var sum = 0.0
                for (t in 0 until TABLE_TAPS) {
                    val x = (t - TABLE_HALF_TAPS + 1) - frac
                    val w = windowedSinc(x * cutoff, TABLE_HALF_TAPS.toDouble() * cutoff)
                    raw[t] = w
                    sum += w
                }
                val inv = if (sum > 1e-9) 1.0 / sum else 1.0
                FloatArray(TABLE_TAPS) { (raw[it] * inv).toFloat() }
            }
        }

        /**
         * Fast anti-aliased polyphase FIR resampler (zero trig calls per sample). Uses a dedicated
         * 17-tap FIR path for exact 2:1 decimation (44.1kHz -> 22.05kHz).
         */
        fun resample(input: FloatArray, srcRate: Int, dstRate: Int): FloatArray {
            if (input.isEmpty() || srcRate <= 0 || dstRate <= 0 || srcRate == dstRate) return input
            var cur = input
            var curRate = srcRate.toDouble()
            // Stage 2:1 anti-aliased decimation so hi-res 96/192 kHz ratios stay inside (0.5, 1.0].
            while (curRate >= dstRate * 2.0) {
                if (curRate == dstRate * 2.0) return decimate2x(cur)
                cur = decimate2x(cur)
                curRate *= 0.5
            }
            val ratio = dstRate.toDouble() / curRate
            val outLen = max(1, (cur.size * ratio).toInt())
            val out = FloatArray(outLen)
            val invRatio = curRate / dstRate.toDouble()
            val table = if (ratio <= 0.72) POLYPHASE_DOWN_TABLE else POLYPHASE_UNITY_TABLE
            val n = cur.size

            for (i in 0 until outLen) {
                val center = i * invRatio
                val cInt = floor(center).toInt()
                val frac = center - cInt
                val pScaled = frac * TABLE_PHASES
                val pIdx = pScaled.toInt().coerceIn(0, TABLE_PHASES - 1)
                val wRow = table[pIdx]
                val base = cInt - TABLE_HALF_TAPS + 1
                var sum = 0f
                if (base >= 0 && base + TABLE_TAPS <= n) {
                    for (t in 0 until TABLE_TAPS) {
                        sum += cur[base + t] * wRow[t]
                    }
                } else {
                    for (t in 0 until TABLE_TAPS) {
                        val sIdx = base + t
                        if (sIdx in 0 until n) sum += cur[sIdx] * wRow[t]
                    }
                }
                out[i] = sum
            }
            return out
        }

        /** Fast exact 2:1 lowpass decimation (e.g. 44.1 kHz -> 22.05 kHz). */
        fun decimate2x(input: FloatArray): FloatArray {
            val n = input.size
            val outLen = max(1, n / 2)
            val out = FloatArray(outLen)
            val k = DECIMATE_2X_KERNEL
            val half = k.size / 2
            val safeStart = half
            val safeEnd = (n - half - 1) / 2
            for (i in 0 until outLen) {
                val c = i * 2
                var sum = 0f
                if (c >= safeStart && i <= safeEnd) {
                    val base = c - half
                    for (t in k.indices) {
                        sum += input[base + t] * k[t]
                    }
                } else {
                    var wSum = 0f
                    for (t in k.indices) {
                        val sIdx = c + t - half
                        if (sIdx in 0 until n) {
                            sum += input[sIdx] * k[t]
                            wSum += k[t]
                        }
                    }
                    if (wSum > 1e-6f) sum /= wSum
                }
                out[i] = sum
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
