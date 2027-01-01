package dev.clearmusic.core.automix

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin audio DSP routines for Automix:
 * - In-place Radix-2 FFT
 * - RMS energy & half-wave-rectified spectral flux envelopes + audible start/end bounds
 * - Chromagram + Krumhansl-Schmuckler key estimation & Camelot wheel distance
 * - Beat/downbeat timing smoother (spurious removal, missed-beat fill, BPM/stability)
 * - Open-Unmix HQ exact stereo STFT magnitude (`n_fft=4096, hop=1024, 960 frames`)
 */
object SignalFeatures {

    private val MAJOR_PROFILE = floatArrayOf(
        6.35f, 2.23f, 3.48f, 2.33f, 4.38f, 4.09f, 2.52f, 5.19f, 2.39f, 3.66f, 2.29f, 2.88f,
    )
    private val MINOR_PROFILE = floatArrayOf(
        6.33f, 2.68f, 3.52f, 5.38f, 2.60f, 3.53f, 2.54f, 4.75f, 3.98f, 2.69f, 3.34f, 3.17f,
    )

    // Pitch class (0=C .. 11=B) -> Camelot number for major ('B') and minor ('A')
    private val MAJOR_CAMELOT = intArrayOf(8, 3, 10, 5, 12, 7, 2, 9, 4, 11, 6, 1)
    private val MINOR_CAMELOT = intArrayOf(5, 12, 7, 2, 9, 4, 11, 6, 1, 8, 3, 10)

    /** Standard in-place iterative radix-2 Cooley-Tukey FFT (`re.size == im.size == power of 2`). */
    fun fft(re: FloatArray, im: FloatArray) {
        val n = re.size
        if (n <= 1) return
        require(n == im.size && (n and (n - 1)) == 0) { "FFT size must be a power of 2" }

        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }

        var len = 2
        while (len <= n) {
            val half = len shr 1
            val angle = -2.0 * PI / len
            val wLenR = cos(angle).toFloat()
            val wLenI = sin(angle).toFloat()
            var i = 0
            while (i < n) {
                var wr = 1f
                var wi = 0f
                for (k in 0 until half) {
                    val uR = re[i + k]
                    val uI = im[i + k]
                    val vR = re[i + k + half] * wr - im[i + k + half] * wi
                    val vI = re[i + k + half] * wi + im[i + k + half] * wr
                    re[i + k] = uR + vR
                    im[i + k] = uI + vI
                    re[i + k + half] = uR - vR
                    im[i + k + half] = uI - vI
                    val nextWr = wr * wLenR - wi * wLenI
                    wi = wr * wLenI + wi * wLenR
                    wr = nextWr
                }
                i += len
            }
            len = len shl 1
        }
    }

    /** Computes RMS energy & half-wave-rectified spectral flux envelopes at [hopMs] resolution. */
    fun computeEnvelope(
        mono: FloatArray,
        sampleRate: Int,
        startOffsetMs: Long,
        hopMs: Int = 100,
    ): WindowEnvelope {
        if (mono.isEmpty() || sampleRate <= 0) {
            return WindowEnvelope(startOffsetMs, hopMs, FloatArray(0), FloatArray(0))
        }
        val nFft = 1024
        val hopSamples = max(1, (sampleRate * hopMs) / 1000)
        val numFrames = max(1, (mono.size - nFft) / hopSamples + 1)
        val rmsOut = FloatArray(numFrames)
        val fluxOut = FloatArray(numFrames)

        val window = FloatArray(nFft) { i -> (0.5 * (1.0 - cos(2.0 * PI * i / nFft))).toFloat() }
        val re = FloatArray(nFft)
        val im = FloatArray(nFft)
        val prevMag = FloatArray(nFft / 2 + 1)

        var maxFlux = 1e-6f
        for (f in 0 until numFrames) {
            val base = f * hopSamples
            var sumSq = 0.0
            for (i in 0 until nFft) {
                val s = if (base + i < mono.size) mono[base + i] else 0f
                sumSq += s * s
                re[i] = s * window[i]
                im[i] = 0f
            }
            rmsOut[f] = sqrt(sumSq / nFft).toFloat().coerceIn(0f, 1f)
            fft(re, im)

            var flux = 0f
            val bins = nFft / 2 + 1
            for (b in 0 until bins) {
                val mag = sqrt(re[b] * re[b] + im[b] * im[b])
                if (f > 0) {
                    val diff = mag - prevMag[b]
                    if (diff > 0f) flux += diff
                }
                prevMag[b] = mag
            }
            fluxOut[f] = flux
            if (flux > maxFlux) maxFlux = flux
        }
        // Normalize spectral flux to 0..1
        val invFlux = 1f / maxFlux
        for (f in 0 until numFrames) {
            fluxOut[f] = (fluxOut[f] * invFlux).coerceIn(0f, 1f)
        }
        return WindowEnvelope(
            startOffsetMs = startOffsetMs,
            hopMs = hopMs,
            rms = rmsOut,
            spectralFlux = fluxOut,
        )
    }

    /** Finds the first and last non-silent timestamps (threshold ≈ -45 dBFS ≈ 0.0056 RMS). */
    fun findAudibleBounds(envelope: WindowEnvelope, fallbackStartMs: Long, fallbackEndMs: Long): Pair<Long, Long> {
        if (envelope.rms.isEmpty()) return fallbackStartMs to fallbackEndMs
        val threshold = 0.0056f
        val firstIdx = envelope.rms.indexOfFirst { it >= threshold }
        val lastIdx = envelope.rms.indexOfLast { it >= threshold }
        if (firstIdx < 0 || lastIdx < firstIdx) return fallbackStartMs to fallbackEndMs
        val start = envelope.startOffsetMs + firstIdx.toLong() * envelope.hopMs
        val end = envelope.startOffsetMs + (lastIdx + 1).toLong() * envelope.hopMs
        val clampedStart = start.coerceIn(fallbackStartMs, fallbackEndMs)
        val clampedEnd = end.coerceIn(clampedStart, fallbackEndMs)
        return clampedStart to clampedEnd
    }

    /**
     * Estimates musical key & Camelot wheel code from a mono audio buffer using a log-frequency
     * chromagram (65 Hz .. 2.2 kHz) correlated against Krumhansl-Schmuckler tonal profiles.
     */
    fun detectKey(mono: FloatArray, sampleRate: Int): MusicalKey? {
        if (mono.size < 4096 || sampleRate <= 0) return null
        val nFft = 4096
        val hop = 2048
        val frames = ((mono.size - nFft) / hop + 1).coerceAtMost(240)
        if (frames <= 0) return null

        val window = FloatArray(nFft) { i -> (0.5 * (1.0 - cos(2.0 * PI * i / nFft))).toFloat() }
        val re = FloatArray(nFft)
        val im = FloatArray(nFft)
        val chroma = DoubleArray(12)

        val minBin = max(1, (65.0 * nFft / sampleRate).roundToInt())
        val maxBin = min(nFft / 2 - 1, (2200.0 * nFft / sampleRate).roundToInt())
        val binPitchClass = IntArray(maxBin + 1) { b ->
            if (b < minBin) -1
            else {
                val freq = b.toDouble() * sampleRate / nFft
                val midi = 69.0 + 12.0 * ln(freq / 440.0) / ln(2.0)
                val pc = midi.roundToInt() % 12
                if (pc < 0) pc + 12 else pc
            }
        }

        for (f in 0 until frames) {
            val base = f * hop
            for (i in 0 until nFft) {
                re[i] = mono[base + i] * window[i]
                im[i] = 0f
            }
            fft(re, im)
            for (b in minBin..maxBin) {
                val pc = binPitchClass[b]
                if (pc >= 0) {
                    val power = re[b] * re[b] + im[b] * im[b]
                    chroma[pc] += sqrt(power.toDouble())
                }
            }
        }

        val totalEnergy = chroma.sum()
        if (totalEnergy < 1e-6) return null
        val normChroma = FloatArray(12) { (chroma[it] / totalEnergy).toFloat() }

        var bestCorr = -2.0
        var secondCorr = -2.0
        var bestPc = 0
        var bestMajor = true

        for (pc in 0 until 12) {
            val majCorr = pearsonRotated(normChroma, MAJOR_PROFILE, pc)
            if (majCorr > bestCorr) {
                secondCorr = bestCorr
                bestCorr = majCorr
                bestPc = pc
                bestMajor = true
            } else if (majCorr > secondCorr) {
                secondCorr = majCorr
            }
            val minCorr = pearsonRotated(normChroma, MINOR_PROFILE, pc)
            if (minCorr > bestCorr) {
                secondCorr = bestCorr
                bestCorr = minCorr
                bestPc = pc
                bestMajor = false
            } else if (minCorr > secondCorr) {
                secondCorr = minCorr
            }
        }

        val confidence = ((bestCorr - max(0.0, secondCorr)) * 2.5 + bestCorr * 0.45).toFloat().coerceIn(0f, 1f)
        val camelotNum = if (bestMajor) MAJOR_CAMELOT[bestPc] else MINOR_CAMELOT[bestPc]
        val camelotLetter = if (bestMajor) 'B' else 'A'
        return MusicalKey(
            pitchClass = bestPc,
            isMajor = bestMajor,
            camelotNumber = camelotNum,
            camelotLetter = camelotLetter,
            confidence = confidence,
        )
    }

    /**
     * Harmonic distance on the Camelot wheel (`0` = identical key, `1` = ±1 step or relative
     * major/minor, `2..6` = increasing clash). Returns `-1` if either key is missing or low-confidence.
     */
    fun camelotDistance(a: MusicalKey?, b: MusicalKey?): Int {
        if (a == null || b == null || a.confidence < 0.25f || b.confidence < 0.25f) return -1
        val rawDiff = abs(a.camelotNumber - b.camelotNumber)
        val ringDist = min(rawDiff, 12 - rawDiff)
        val modePenalty = if (a.camelotLetter == b.camelotLetter) 0 else 1
        return (ringDist + modePenalty).coerceAtMost(6)
    }

    /**
     * Cleans raw beat/downbeat timestamp arrays using the `md-beat-1` smoother spec:
     * 1. Remove spurious beats (`< 0.6 * medianIbi`)
     * 2. Fill missed beats (`> 1.7 * medianIbi`, up to 2x gap)
     * 3. Ensure every downbeat snaps to a valid beat and reject impossible consecutive downbeats
     * 4. Compute median BPM, confidence, and tempo stability (`fraction of IBIs within ±8% of median`).
     */
    fun buildSmoothedBeatGrid(
        rawBeatsMs: LongArray,
        rawDownbeatsMs: LongArray,
        windowDurationMs: Long,
    ): BeatGrid {
        val sortedBeats = rawBeatsMs.distinct().sorted().toMutableList()
        if (sortedBeats.size < 4) {
            return BeatGrid(
                beatTimesMs = sortedBeats.toLongArray(),
                downbeatTimesMs = rawDownbeatsMs.distinct().sorted().toLongArray(),
                bpm = 0f,
                bpmConfidence = 0f,
                tempoStability = 0f,
            )
        }

        // Compute robust median inter-beat interval
        val rawIbis = LongArray(sortedBeats.size - 1) { sortedBeats[it + 1] - sortedBeats[it] }
            .filter { it in 220L..1600L } // 37.5 .. 272 BPM
        if (rawIbis.size < 3) {
            return BeatGrid(sortedBeats.toLongArray(), LongArray(0), 0f, 0f, 0f)
        }
        val medianIbi = medianLong(rawIbis).toDouble()

        // 1. Remove spurious beats closer than 0.6 * medianIbi
        val cleaned = ArrayList<Long>(sortedBeats.size)
        for (t in sortedBeats) {
            if (cleaned.isEmpty() || (t - cleaned.last()) >= (medianIbi * 0.60).roundToLong()) {
                cleaned.add(t)
            }
        }

        // 2. Fill single missed beats when gap is between 1.7x and 2.35x medianIbi
        val filled = ArrayList<Long>(cleaned.size + 8)
        for (i in cleaned.indices) {
            filled.add(cleaned[i])
            if (i + 1 < cleaned.size) {
                val gap = cleaned[i + 1] - cleaned[i]
                if (gap >= (medianIbi * 1.70).roundToLong() && gap <= (medianIbi * 2.35).roundToLong()) {
                    filled.add(cleaned[i] + gap / 2L)
                }
            }
        }

        // Recompute median IBI & tempo stability on cleaned sequence
        val finalIbis = ArrayList<Long>(filled.size)
        for (i in 0 until filled.lastIndex) {
            val d = filled[i + 1] - filled[i]
            if (d in 220L..1600L) finalIbis.add(d)
        }
        if (finalIbis.size < 3) {
            return BeatGrid(filled.toLongArray(), LongArray(0), 0f, 0f, 0f)
        }
        val finalMedianIbi = medianLong(finalIbis).toDouble()
        val bpm = (60_000.0 / finalMedianIbi).toFloat()

        val stableCount = finalIbis.count { abs(it - finalMedianIbi) <= finalMedianIbi * 0.08 }
        val stability = (stableCount.toFloat() / finalIbis.size.toFloat()).coerceIn(0f, 1f)

        // Snap downbeats to nearest valid beat and reject consecutive downbeats closer than 2.4 beats
        val snappedDownbeats = ArrayList<Long>()
        val minBarMs = (finalMedianIbi * 2.4).roundToLong()
        for (db in rawDownbeatsMs.sorted()) {
            val nearest = filled.minByOrNull { abs(it - db) } ?: continue
            if (abs(nearest - db) <= (finalMedianIbi * 0.35).roundToLong()) {
                if (snappedDownbeats.isEmpty() || nearest - snappedDownbeats.last() >= minBarMs) {
                    snappedDownbeats.add(nearest)
                }
            }
        }

        // Estimate beatsPerBar (usually 4, occasionally 3)
        var beatsPerBar = 4
        if (snappedDownbeats.size >= 2) {
            val barBeats = ArrayList<Int>()
            for (i in 0 until snappedDownbeats.lastIndex) {
                val idxA = filled.indexOf(snappedDownbeats[i])
                val idxB = filled.indexOf(snappedDownbeats[i + 1])
                if (idxA >= 0 && idxB > idxA) {
                    val diff = idxB - idxA
                    if (diff in 2..6) barBeats.add(diff)
                }
            }
            if (barBeats.isNotEmpty()) {
                val modeBar = barBeats.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
                if (modeBar == 3 || modeBar == 4) beatsPerBar = modeBar
            }
        } else if (filled.size >= 8) {
            // Synthesize downbeats every 4 beats preserving phase if 1 downbeat was detected
            val anchorIdx = snappedDownbeats.firstOrNull()?.let { filled.indexOf(it).coerceAtLeast(0) } ?: 0
            val phase = anchorIdx % 4
            snappedDownbeats.clear()
            for (i in phase until filled.size step 4) {
                snappedDownbeats.add(filled[i])
            }
        }

        // Confidence combines coverage of window duration + tempo stability
        val expectedBeats = (windowDurationMs / finalMedianIbi).coerceAtLeast(1.0)
        val coverage = (filled.size / expectedBeats).toFloat().coerceIn(0f, 1f)
        val confidence = (0.55f * stability + 0.45f * coverage).coerceIn(0f, 1f)

        return BeatGrid(
            beatTimesMs = filled.toLongArray(),
            downbeatTimesMs = snappedDownbeats.toLongArray(),
            bpm = bpm,
            bpmConfidence = confidence,
            tempoStability = stability,
            beatsPerBar = beatsPerBar,
        )
    }

    /**
     * Computes stereo STFT magnitude tensor `[1, 2, 2049, 960]` flattened in row-major order for
     * Open-Unmix HQ (`model_vocals_umxhq_int8.onnx`: 44.1 kHz, `n_fft=4096`, `hop=1024`, Hann window).
     */
    fun computeUmxHqMagnitude(left: FloatArray, right: FloatArray, numFrames: Int = 960): FloatArray {
        val nFft = 4096
        val hop = 1024
        val bins = nFft / 2 + 1 // 2049
        val out = FloatArray(2 * bins * numFrames)
        val window = FloatArray(nFft) { i -> (0.5 * (1.0 - cos(2.0 * PI * i / nFft))).toFloat() }
        val re = FloatArray(nFft)
        val im = FloatArray(nFft)
        val pad = nFft / 2

        val channels = arrayOf(left, right)
        for (ch in 0 until 2) {
            val sig = channels[ch]
            val chBase = ch * bins * numFrames
            for (f in 0 until numFrames) {
                val center = f * hop
                for (i in 0 until nFft) {
                    val idx = center + i - pad
                    val s = if (idx in sig.indices) sig[idx] else 0f
                    re[i] = s * window[i]
                    im[i] = 0f
                }
                fft(re, im)
                for (b in 0 until bins) {
                    out[chBase + b * numFrames + f] = sqrt(re[b] * re[b] + im[b] * im[b])
                }
            }
        }
        return out
    }

    private fun pearsonRotated(chroma: FloatArray, profile: FloatArray, shift: Int): Double {
        var meanC = 0.0
        var meanP = 0.0
        for (i in 0 until 12) {
            meanC += chroma[(i + shift) % 12]
            meanP += profile[i]
        }
        meanC /= 12.0
        meanP /= 12.0
        var num = 0.0
        var denC = 0.0
        var denP = 0.0
        for (i in 0 until 12) {
            val dc = chroma[(i + shift) % 12] - meanC
            val dp = profile[i] - meanP
            num += dc * dp
            denC += dc * dc
            denP += dp * dp
        }
        val den = sqrt(denC * denP)
        return if (den > 1e-9) num / den else 0.0
    }

    private fun medianLong(values: List<Long>): Long {
        val sorted = values.sorted()
        val m = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[m] else (sorted[m - 1] + sorted[m]) / 2L
    }
}
