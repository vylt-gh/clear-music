package dev.clearmusic.core.automix

import dev.clearmusic.core.data.AutomixStyle
import dev.clearmusic.core.player.BiquadCrossoverFilter
import dev.clearmusic.core.player.DeckPcmRingBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class AutomixCoreTest {

    @Test
    fun fftDetectsPureSinePeakBin() {
        val n = 1024
        val kBin = 37
        val re = FloatArray(n) { i -> sin(2.0 * PI * kBin * i / n).toFloat() }
        val im = FloatArray(n)
        SignalFeatures.fft(re, im)
        var maxBin = 0
        var maxMag = 0f
        for (b in 0 until n / 2) {
            val m = sqrt(re[b] * re[b] + im[b] * im[b])
            if (m > maxMag) {
                maxMag = m
                maxBin = b
            }
        }
        assertEquals(kBin, maxBin)
        assertTrue(maxMag > 400f)
    }

    @Test
    fun detectsCMajorAndAMinorRelativeKeysWithCamelotDistanceOne() {
        val sr = 22_050
        val len = sr * 3
        // C major triad: C4 (261.63), E4 (329.63), G4 (392.00) + C3 (130.81)
        val cMajSig = FloatArray(len) { i ->
            val t = i.toDouble() / sr
            (0.35 * sin(2 * PI * 130.81 * t) +
                0.30 * sin(2 * PI * 261.63 * t) +
                0.22 * sin(2 * PI * 329.63 * t) +
                0.25 * sin(2 * PI * 392.00 * t)).toFloat()
        }
        // A minor triad: A3 (220.00), C4 (261.63), E4 (329.63) + A2 (110.00)
        val aMinSig = FloatArray(len) { i ->
            val t = i.toDouble() / sr
            (0.35 * sin(2 * PI * 110.00 * t) +
                0.30 * sin(2 * PI * 220.00 * t) +
                0.22 * sin(2 * PI * 261.63 * t) +
                0.25 * sin(2 * PI * 329.63 * t)).toFloat()
        }
        val kMaj = SignalFeatures.detectKey(cMajSig, sr)
        val kMin = SignalFeatures.detectKey(aMinSig, sr)
        assertNotNull(kMaj)
        assertNotNull(kMin)
        assertEquals("8B", kMaj!!.camelotCode)
        assertEquals("8A", kMin!!.camelotCode)
        assertEquals(1, SignalFeatures.camelotDistance(kMaj, kMin))
    }

    @Test
    fun beatGridSmootherRemovesSpuriousAndFillsMissedBeats() {
        // True 120 BPM = 500 ms interval across 20 beats (0..9500ms)
        val rawBeats = mutableListOf<Long>()
        val rawDownbeats = mutableListOf<Long>()
        for (i in 0 until 20) {
            if (i == 9) continue // Missing beat at 4500ms -> should be filled
            val t = i * 500L
            rawBeats.add(t)
            if (i % 4 == 0) rawDownbeats.add(t)
        }
        rawBeats.add(1150L) // Spurious beat 150ms after 1000ms -> should be removed
        rawDownbeats.add(2500L) // Impossible consecutive downbeat 500ms after 2000ms -> should be dropped

        val grid = SignalFeatures.buildSmoothedBeatGrid(rawBeats.toLongArray(), rawDownbeats.toLongArray(), 10_000L)
        assertEquals(120f, grid.bpm, 1.5f)
        assertTrue(grid.tempoStability >= 0.9f)
        assertTrue(grid.beatTimesMs.any { abs(it - 4500L) <= 20L }) // filled missed beat
        assertTrue(grid.beatTimesMs.none { abs(it - 1150L) <= 20L }) // removed spurious beat
        assertTrue(grid.downbeatTimesMs.none { abs(it - 2500L) <= 20L }) // rejected double downbeat
    }

    @Test
    fun transitionPlannerMatchesHalfDoubleTimeAndRespectsStretchGuard() {
        val trackA = syntheticAnalysis(id = 1L, bpm = 124f, key = MusicalKey(0, true, 8, 'B', 0.8f))
        val trackB = syntheticAnalysis(id = 2L, bpm = 128f, key = MusicalKey(9, false, 8, 'A', 0.8f))

        val balanced = TransitionPlanner.plan(trackA, trackB, AutomixStyle.BALANCED, maxStretchPct = 7)!!
        assertEquals(TransitionMode.BEAT_MATCH_MIX, balanced.mode)
        assertEquals(124f / 128f, balanced.inStartSpeed, 0.005f)
        assertEquals(1, balanced.camelotDistance)
        assertTrue(balanced.overlapMs > 12_000L) // 8 bars @ 124 BPM ≈ 15.48s

        // Half-time 75 BPM -> 150 BPM should normalize to 150 BPM with 1.0x speed
        val fast = syntheticAnalysis(id = 3L, bpm = 150f)
        val half = syntheticAnalysis(id = 4L, bpm = 75f)
        val halfPlan = TransitionPlanner.plan(fast, half, AutomixStyle.BALANCED, maxStretchPct = 7)!!
        assertEquals(TransitionMode.BEAT_MATCH_MIX, halfPlan.mode)
        assertEquals(150f, halfPlan.inBpmEffective, 0.5f)
        assertEquals(1.0f, halfPlan.inStartSpeed, 0.01f)

        // Moderate gap 110 -> 125 BPM (~13.6% > 7%) -> BASS_SWAP_SHORT
        val slow = syntheticAnalysis(id = 5L, bpm = 110f)
        val mod = syntheticAnalysis(id = 6L, bpm = 125f)
        val shortPlan = TransitionPlanner.plan(slow, mod, AutomixStyle.BALANCED, maxStretchPct = 7)!!
        assertEquals(TransitionMode.BASS_SWAP_SHORT, shortPlan.mode)

        // Large gap 90 -> 132 BPM -> DROP_CUT or FILTER_FADE (never BEAT_MATCH_MIX)
        val hiphop = syntheticAnalysis(id = 7L, bpm = 90f)
        val house = syntheticAnalysis(id = 8L, bpm = 132f)
        val bigGap = TransitionPlanner.plan(hiphop, house, AutomixStyle.BALANCED, maxStretchPct = 7)!!
        assertTrue(bigGap.mode == TransitionMode.DROP_CUT || bigGap.mode == TransitionMode.FILTER_FADE)
    }

    @Test
    fun transitionPlannerAvoidsOverlappingVocals() {
        val dur = 180_000L
        val aVocal = FloatArray(450) { idx ->
            // Track A has heavy vocals until 164s (idx 290), instrumental outro 164s..180s
            if (idx < 290) 0.9f else 0.02f
        }
        val bVocal = FloatArray(450) { idx ->
            // Track B is instrumental 0..16s (idx < 160), vocals enter at 16s
            if (idx < 160) 0.02f else 0.9f
        }
        val a = syntheticAnalysis(id = 10L, bpm = 120f, durationMs = dur, outroVocal = aVocal)
        val b = syntheticAnalysis(id = 11L, bpm = 120f, durationMs = dur, introVocal = bVocal)

        val plan = TransitionPlanner.plan(a, b, AutomixStyle.BALANCED, maxStretchPct = 7, vocalGuardEnabled = true)!!
        assertEquals(TransitionMode.BEAT_MATCH_MIX, plan.mode)
        // Should pick outro cue at/near instrumental section (>= 160s) and intro cue near 0s
        assertTrue("Expected outCue >= 158000ms, got ${plan.outCueMs}", plan.outCueMs >= 158_000L)
        assertTrue("Expected inCue <= 4000ms, got ${plan.inCueMs}", plan.inCueMs <= 4_000L)
    }

    @Test
    fun biquadCrossoverPreservesUnityAndCutsBassCleanly() {
        val sr = 48_000
        val frames = 8192
        val filter = BiquadCrossoverFilter(sr, crossoverHz = 220.0)

        fun runSineRms(freqHz: Double, lowGain: Float, highGain: Float): Double {
            filter.reset()
            filter.setTargets(lowGain, highGain)
            val buf = FloatArray(frames * 2)
            for (f in 0 until frames) {
                val s = sin(2.0 * PI * freqHz * f / sr).toFloat()
                buf[f * 2] = s
                buf[f * 2 + 1] = s
            }
            // Warm up 15ms smoothing ramp, then measure second half
            filter.processInPlace(buf, 0, frames)
            var sumSq = 0.0
            for (f in frames / 2 until frames) {
                val v = buf[f * 2].toDouble()
                sumSq += v * v
            }
            return sqrt(sumSq / (frames / 2))
        }

        val refRms = sqrt(0.5) // 0.7071
        // Neutral unity magnitude across bass & treble
        assertEquals(refRms, runSineRms(60.0, 1f, 1f), 0.04)
        assertEquals(refRms, runSineRms(2000.0, 1f, 1f), 0.04)

        // Bass cut (lowGain = 0, highGain = 1): 60 Hz attenuated > 18 dB, 2 kHz untouched
        val cutBass = runSineRms(60.0, 0f, 1f)
        val passTreble = runSineRms(2000.0, 0f, 1f)
        assertTrue("Expected 60Hz attenuated (<0.12), got $cutBass", cutBass < 0.12)
        assertEquals(refRms, passTreble, 0.04)
    }

    @Test
    fun ringBufferWrapsCleanlyAndTracksConsumedSourceFrames() {
        val rb = DeckPcmRingBuffer(capacityFrames = 64)
        val src = FloatArray(48 * 2) { it.toFloat() }
        val dst = FloatArray(48 * 2)

        assertEquals(48, rb.write(src, 0, 48))
        assertEquals(16, rb.availableToWrite())
        assertEquals(32, rb.read(dst, 0, 32))
        assertEquals(32L, rb.consumedFrames())

        // Write 40 frames wrapping across boundary
        assertEquals(40, rb.write(src, 0, 40))
        val out2 = FloatArray(56 * 2)
        assertEquals(56, rb.read(out2, 0, 56))
        assertEquals(88L, rb.consumedFrames())
        assertEquals(0, rb.availableToRead())
        // Verify wrapped samples match exactly
        assertEquals(src[0], out2[16 * 2], 1e-6f)
        assertEquals(src[39 * 2 + 1], out2[55 * 2 + 1], 1e-6f)
    }

    @Test
    fun analysisCacheRoundTripsAndInvalidatesOnFingerprintChange() {
        val dir = File.createTempFile("automix_cache_test", "").apply {
            delete()
            mkdirs()
        }
        try {
            val cache = TrackAnalysisCache(dir)
            val a = syntheticAnalysis(id = 42L, bpm = 126f, key = MusicalKey(2, true, 10, 'B', 0.7f))
            cache.put(a)

            val loaded = cache.get(42L, a.fileSizeBytes, a.lastModifiedMs, a.analyzerId)
            assertNotNull(loaded)
            assertEquals(126f, loaded!!.outroGrid.bpm, 0.01f)
            assertEquals("10B", loaded.outroKey?.camelotCode)

            // Changed file size invalidates cache
            assertNull(cache.get(42L, a.fileSizeBytes + 1L, a.lastModifiedMs, a.analyzerId))
            // Requiring vocal envelope when absent returns null
            assertNull(cache.get(42L, a.fileSizeBytes, a.lastModifiedMs, a.analyzerId, requireVocal = true))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun syntheticAnalysis(
        id: Long,
        bpm: Float,
        durationMs: Long = 180_000L,
        key: MusicalKey? = null,
        introVocal: FloatArray? = null,
        outroVocal: FloatArray? = null,
    ): TrackAnalysis {
        val ibi = (60_000.0 / bpm).toLong()
        fun makeGrid(startMs: Long, endMs: Long): BeatGrid {
            val beats = ArrayList<Long>()
            val dbs = ArrayList<Long>()
            var t = startMs
            var idx = 0
            while (t < endMs) {
                beats.add(t)
                if (idx % 4 == 0) dbs.add(t)
                t += ibi
                idx++
            }
            return BeatGrid(beats.toLongArray(), dbs.toLongArray(), bpm, 0.92f, 0.96f, 4)
        }

        val introEnv = WindowEnvelope(0L, 100, FloatArray(450) { 0.2f }, FloatArray(450) { 0.2f }, introVocal)
        val outroStart = (durationMs - 45_000L).coerceAtLeast(0L)
        val outroEnv = WindowEnvelope(outroStart, 100, FloatArray(450) { 0.2f }, FloatArray(450) { 0.2f }, outroVocal)

        return TrackAnalysis(
            trackId = id,
            durationMs = durationMs,
            fileSizeBytes = 10_000_000L,
            lastModifiedMs = 1_700_000_000L,
            analyzerId = FastBeatTrackerOnnx.SMALL_ANALYZER_ID,
            introGrid = makeGrid(0L, 45_000L),
            outroGrid = makeGrid(outroStart, durationMs),
            introEnvelope = introEnv,
            outroEnvelope = outroEnv,
            introKey = key,
            outroKey = key,
            audibleStartMs = 0L,
            audibleEndMs = durationMs,
        )
    }
}
