package dev.clearmusic.core.automix

import dev.clearmusic.core.data.AutomixStyle
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Pure-Kotlin DJ Transition Planner.
 * Takes cached per-track [TrackAnalysis] for Track A (outgoing) and Track B (incoming) and
 * computes an exact, reliable [TransitionPlan] in < 1 ms:
 * - Half/double-time BPM normalization
 * - ±[maxStretchPct] tempo-stretch guard with clean fallbacks (`BASS_SWAP_SHORT`, `FILTER_FADE`, `DROP_CUT`)
 * - Phase-locked shared tempo ramp (zero tempo jump at mix start or end)
 * - Camelot harmonic compatibility scoring
 * - Energy + Open-Unmix vocal-clash cue-point optimization
 */
object TransitionPlanner {

    private const val MIN_BEAT_MIX_DURATION_MS = 40_000L
    private const val MIN_FADE_DURATION_MS = 15_000L
    private const val MIN_BPM_CONFIDENCE = 0.35f
    private const val MIN_TEMPO_STABILITY = 0.72f

    fun plan(
        from: TrackAnalysis?,
        to: TrackAnalysis?,
        style: AutomixStyle = AutomixStyle.BALANCED,
        maxStretchPct: Int = 7,
        vocalGuardEnabled: Boolean = true,
    ): TransitionPlan? {
        if (from == null || to == null) return null
        if (from.trackId == to.trackId) return null
        if (from.durationMs < MIN_FADE_DURATION_MS || to.durationMs < MIN_FADE_DURATION_MS) {
            return gaplessPlan(from, to, "Short track")
        }

        val outGrid = from.outroGrid
        val inGrid = to.introGrid
        val camelotDist = SignalFeatures.camelotDistance(from.outroKey, to.introKey)

        val rhythmicReady = from.durationMs >= MIN_BEAT_MIX_DURATION_MS &&
            to.durationMs >= MIN_BEAT_MIX_DURATION_MS &&
            outGrid.bpm in 55f..210f &&
            inGrid.bpm in 55f..210f &&
            outGrid.bpmConfidence >= MIN_BPM_CONFIDENCE &&
            inGrid.bpmConfidence >= MIN_BPM_CONFIDENCE &&
            outGrid.tempoStability >= MIN_TEMPO_STABILITY &&
            inGrid.tempoStability >= MIN_TEMPO_STABILITY &&
            outGrid.downbeatTimesMs.size >= 2 &&
            inGrid.downbeatTimesMs.size >= 2

        if (!rhythmicReady) {
            return buildFilterFadePlan(from, to, camelotDist, "Ambient / non-grid fade")
        }

        val bpmA = outGrid.bpm
        val effectiveBpmB = normalizeHalfDoubleBpm(bpmA, inGrid.bpm)
        val stretchRatio = bpmA / effectiveBpmB // Deck B speed needed to match Deck A
        val stretchDiffPct = abs(stretchRatio - 1.0f) * 100f
        val maxStretch = maxStretchPct.coerceIn(3, 12).toFloat()

        // 1. Full beat-matched mix when BPMs are within maxStretch%
        if (stretchDiffPct <= maxStretch) {
            val beatsPerBar = outGrid.beatsPerBar.coerceIn(3, 4)
            val barMsA = (60_000.0 / bpmA * beatsPerBar).roundToLong()

            var bars = when (style) {
                AutomixStyle.CONSERVATIVE -> 4
                AutomixStyle.BALANCED -> if (camelotDist >= 3) 4 else 8
                AutomixStyle.CLUB -> if (camelotDist >= 3) 8 else 16
            }
            val maxOverlapMs = (min(from.durationMs, to.durationMs) * 0.30).roundToLong().coerceAtMost(24_000L)
            while (bars > 4 && bars * barMsA > maxOverlapMs) {
                bars /= 2
            }
            val overlapMs = (bars * barMsA).coerceIn(3_500L, maxOverlapMs.coerceAtLeast(3_500L))

            val (outCueMs, inCueMs) = pickBestDownbeatCuePair(
                from = from,
                to = to,
                overlapMs = overlapMs,
                barMsA = barMsA,
                vocalGuardEnabled = vocalGuardEnabled,
            )

            // Phase-locked shared tempo ramp:
            // At t=0: A runs at 1.0x (bpmA), B enters at bpmA/effectiveBpmB (locked to bpmA).
            // By t=overlapMs: both reach midBpm (or effectiveBpmB for long Club mixes).
            val targetBlendBpm = if (bars >= 12) effectiveBpmB else (bpmA + effectiveBpmB) * 0.5f
            val outEndSpeed = (targetBlendBpm / bpmA).coerceIn(0.88f, 1.12f)
            val inEndSpeed = (targetBlendBpm / effectiveBpmB).coerceIn(0.88f, 1.12f)
            val barMsB = (60_000.0 / effectiveBpmB * beatsPerBar).roundToLong()
            val postEaseMs = if (abs(inEndSpeed - 1f) < 0.004f) 0L else (barMsB * 4L).coerceIn(3_000L, 10_000L)

            // Bass swap lands on exact midpoint bar downbeat inside the overlap
            val swapBar = max(1, bars / 2)
            val bassSwapOffsetMs = (swapBar * barMsA).coerceIn(overlapMs / 3L, (overlapMs * 2L) / 3L)

            val keyNote = if (camelotDist in 0..1) " · harmonic" else ""
            return TransitionPlan(
                fromTrackId = from.trackId,
                toTrackId = to.trackId,
                mode = TransitionMode.BEAT_MATCH_MIX,
                outCueMs = outCueMs,
                inCueMs = inCueMs,
                overlapMs = overlapMs,
                outBpm = bpmA,
                inBpmEffective = effectiveBpmB,
                inStartSpeed = stretchRatio.coerceIn(0.85f, 1.18f),
                outEndSpeed = outEndSpeed,
                inEndSpeed = inEndSpeed,
                postEaseMs = postEaseMs,
                bassSwapOffsetMs = bassSwapOffsetMs,
                camelotDistance = camelotDist,
                summary = "${bpmA.roundToInt()} → ${effectiveBpmB.roundToInt()} BPM · ${bars} bars$keyNote",
            )
        }

        // 2. Moderate BPM gap (maxStretch .. 18%): short rhythmic 2-4 bar bass-swap without heavy warping
        if (stretchDiffPct <= 18f) {
            val beatsPerBar = outGrid.beatsPerBar.coerceIn(3, 4)
            val barMsA = (60_000.0 / bpmA * beatsPerBar).roundToLong()
            val bars = if (style == AutomixStyle.CONSERVATIVE) 2 else 4
            val overlapMs = (bars * barMsA).coerceIn(2_500L, 9_000L)
            val (outCueMs, inCueMs) = pickBestDownbeatCuePair(from, to, overlapMs, barMsA, vocalGuardEnabled)

            // Gentle capped stretch (±3% max) so no chipmunking/dragging
            val gentleCap = (maxStretch * 0.45f / 100f).coerceIn(0.02f, 0.04f)
            val clampedInStart = stretchRatio.coerceIn(1f - gentleCap, 1f + gentleCap)
            return TransitionPlan(
                fromTrackId = from.trackId,
                toTrackId = to.trackId,
                mode = TransitionMode.BASS_SWAP_SHORT,
                outCueMs = outCueMs,
                inCueMs = inCueMs,
                overlapMs = overlapMs,
                outBpm = bpmA,
                inBpmEffective = effectiveBpmB,
                inStartSpeed = clampedInStart,
                outEndSpeed = 1f,
                inEndSpeed = 1f,
                postEaseMs = 2_000L,
                bassSwapOffsetMs = overlapMs / 2L,
                camelotDistance = camelotDist,
                summary = "${bpmA.roundToInt()} → ${effectiveBpmB.roundToInt()} BPM · quick swap",
            )
        }

        // 3. Large BPM gap (> 18%): DJ drop-cut on downbeat if B hits hard right away, else smooth filter fade
        val inFirstDb = inGrid.downbeatTimesMs.firstOrNull { it >= to.audibleStartMs } ?: to.audibleStartMs
        val inHitEnergy = to.introEnvelope.averageRms(inFirstDb, inFirstDb + 2_000L)
        if (inHitEnergy >= 0.14f) {
            val barMsA = (60_000.0 / bpmA * outGrid.beatsPerBar.coerceIn(3, 4)).roundToLong()
            val outDropDb = outGrid.downbeatTimesMs.lastOrNull { it <= from.audibleEndMs - 1_500L }
                ?: (from.audibleEndMs - 2_000L).coerceAtLeast(0L)
            val overlapMs = min(barMsA, 2_200L).coerceAtLeast(900L)
            return TransitionPlan(
                fromTrackId = from.trackId,
                toTrackId = to.trackId,
                mode = TransitionMode.DROP_CUT,
                outCueMs = (outDropDb - overlapMs / 2L).coerceAtLeast(0L),
                inCueMs = inFirstDb,
                overlapMs = overlapMs,
                outBpm = bpmA,
                inBpmEffective = effectiveBpmB,
                inStartSpeed = 1f,
                outEndSpeed = 1f,
                inEndSpeed = 1f,
                postEaseMs = 0L,
                bassSwapOffsetMs = overlapMs / 2L,
                camelotDistance = camelotDist,
                summary = "${bpmA.roundToInt()} → ${effectiveBpmB.roundToInt()} BPM · drop cut",
            )
        }

        return buildFilterFadePlan(from, to, camelotDist, "${bpmA.roundToInt()} → ${effectiveBpmB.roundToInt()} BPM · filter fade")
    }

    /** Picks the half/double-time octave of [bpmB] closest to [bpmA]. */
    fun normalizeHalfDoubleBpm(bpmA: Float, bpmB: Float): Float {
        if (bpmA <= 0f || bpmB <= 0f) return bpmB
        val candidates = floatArrayOf(bpmB, bpmB * 2f, bpmB * 0.5f)
        var best = bpmB
        var bestErr = abs(bpmA / bpmB - 1f)
        for (c in candidates) {
            if (c in 50f..220f) {
                val err = abs(bpmA / c - 1f)
                if (err < bestErr) {
                    bestErr = err
                    best = c
                }
            }
        }
        return best
    }

    private fun pickBestDownbeatCuePair(
        from: TrackAnalysis,
        to: TrackAnalysis,
        overlapMs: Long,
        barMsA: Long,
        vocalGuardEnabled: Boolean,
    ): Pair<Long, Long> {
        val outMax = max(0L, from.audibleEndMs - overlapMs)
        val outMin = max(from.audibleEndMs - 28_000L, from.audibleStartMs).coerceAtMost(outMax)

        val outCandidates = from.outroGrid.downbeatTimesMs
            .filter { it in outMin..outMax }
            .ifEmpty {
                val fallback = (from.audibleEndMs - overlapMs - barMsA / 2L).coerceIn(0L, max(0L, from.durationMs - overlapMs))
                listOf(fallback)
            }

        val inMin = to.audibleStartMs.coerceAtLeast(0L)
        val inMax = min(inMin + 20_000L, max(inMin, to.durationMs - overlapMs - 5_000L))
        val inCandidates = to.introGrid.downbeatTimesMs
            .filter { it in inMin..inMax }
            .ifEmpty { listOf(inMin) }

        var bestOut = outCandidates.last()
        var bestIn = inCandidates.first()
        var bestCost = Float.MAX_VALUE

        for (outCue in outCandidates) {
            val outRms = from.outroEnvelope.averageRms(outCue, outCue + overlapMs)
            val outVocal = if (vocalGuardEnabled) from.outroEnvelope.averageVocal(outCue, outCue + overlapMs) else 0f
            // Prefer cues closer to the natural outro without cutting the song abruptly early
            val remainingAfterCue = (from.audibleEndMs - (outCue + overlapMs)).coerceAtLeast(0L)
            val earlyCutPenalty = (remainingAfterCue / 12_000f).coerceIn(0f, 1.5f) * 0.40f

            for (inCue in inCandidates) {
                val inRms = to.introEnvelope.averageRms(inCue, inCue + overlapMs)
                val inVocal = if (vocalGuardEnabled) to.introEnvelope.averageVocal(inCue, inCue + overlapMs) else 0f
                val skipIntoBPenalty = ((inCue - inMin) / 10_000f).coerceIn(0f, 2f) * 0.55f

                // Heavily penalize overlapping active lead vocals!
                val vocalClashPenalty = if (vocalGuardEnabled) {
                    computeOverlapVocalClash(from.outroEnvelope, outCue, to.introEnvelope, inCue, overlapMs) * 3.0f +
                        (outVocal * inVocal) * 1.4f
                } else {
                    0f
                }

                // Prefer Track A receding energy and avoid slamming two maxed-out choruses together
                val loudnessClashPenalty = max(0f, (outRms + inRms) - 0.55f) * 1.2f
                val deadAirPenalty = if (outRms < 0.015f || inRms < 0.012f) 0.8f else 0f

                val cost = earlyCutPenalty + skipIntoBPenalty + vocalClashPenalty + loudnessClashPenalty + deadAirPenalty
                if (cost < bestCost) {
                    bestCost = cost
                    bestOut = outCue
                    bestIn = inCue
                }
            }
        }
        return bestOut to bestIn
    }

    private fun computeOverlapVocalClash(
        outEnv: WindowEnvelope,
        outCueMs: Long,
        inEnv: WindowEnvelope,
        inCueMs: Long,
        overlapMs: Long,
    ): Float {
        if (outEnv.vocalActivity == null || inEnv.vocalActivity == null || overlapMs <= 0L) return 0f
        val stepMs = 250L
        var sum = 0f
        var count = 0
        var off = 0L
        while (off < overlapMs) {
            val va = outEnv.sampleVocalAt(outCueMs + off)
            val vb = inEnv.sampleVocalAt(inCueMs + off)
            if (va > 0.25f && vb > 0.25f) {
                sum += va * vb
            }
            count++
            off += stepMs
        }
        return if (count > 0) sum / count else 0f
    }

    private fun buildFilterFadePlan(
        from: TrackAnalysis,
        to: TrackAnalysis,
        camelotDist: Int,
        reason: String,
    ): TransitionPlan {
        val overlapMs = min(3_800L, min(from.durationMs, to.durationMs) / 4L).coerceAtLeast(1_500L)
        val outCueMs = (from.audibleEndMs - overlapMs).coerceIn(0L, max(0L, from.durationMs - overlapMs))
        val inCueMs = to.audibleStartMs.coerceIn(0L, max(0L, to.durationMs - overlapMs))
        return TransitionPlan(
            fromTrackId = from.trackId,
            toTrackId = to.trackId,
            mode = TransitionMode.FILTER_FADE,
            outCueMs = outCueMs,
            inCueMs = inCueMs,
            overlapMs = overlapMs,
            outBpm = from.outroGrid.bpm,
            inBpmEffective = to.introGrid.bpm,
            inStartSpeed = 1f,
            outEndSpeed = 1f,
            inEndSpeed = 1f,
            postEaseMs = 0L,
            bassSwapOffsetMs = overlapMs / 2L,
            camelotDistance = camelotDist,
            summary = reason,
        )
    }

    private fun gaplessPlan(from: TrackAnalysis, to: TrackAnalysis, reason: String): TransitionPlan =
        TransitionPlan(
            fromTrackId = from.trackId,
            toTrackId = to.trackId,
            mode = TransitionMode.GAPLESS,
            outCueMs = from.durationMs,
            inCueMs = 0L,
            overlapMs = 0L,
            outBpm = 0f,
            inBpmEffective = 0f,
            inStartSpeed = 1f,
            outEndSpeed = 1f,
            inEndSpeed = 1f,
            postEaseMs = 0L,
            bassSwapOffsetMs = 0L,
            camelotDistance = -1,
            summary = reason,
        )
}
