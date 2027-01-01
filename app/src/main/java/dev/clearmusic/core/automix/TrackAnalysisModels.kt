package dev.clearmusic.core.automix

/**
 * Pure Kotlin models for per-track Automix analysis (cached permanently per file) and
 * on-the-fly transition planning between Track A and Track B.
 */
data class BeatGrid(
    val beatTimesMs: LongArray,
    val downbeatTimesMs: LongArray,
    val bpm: Float,
    val bpmConfidence: Float,
    val tempoStability: Float,
    val beatsPerBar: Int = 4,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BeatGrid) return false
        return beatTimesMs.contentEquals(other.beatTimesMs) &&
            downbeatTimesMs.contentEquals(other.downbeatTimesMs) &&
            bpm == other.bpm &&
            bpmConfidence == other.bpmConfidence &&
            tempoStability == other.tempoStability &&
            beatsPerBar == other.beatsPerBar
    }

    override fun hashCode(): Int {
        var r = beatTimesMs.contentHashCode()
        r = 31 * r + downbeatTimesMs.contentHashCode()
        r = 31 * r + bpm.hashCode()
        r = 31 * r + bpmConfidence.hashCode()
        r = 31 * r + tempoStability.hashCode()
        r = 31 * r + beatsPerBar
        return r
    }
}

/**
 * Short-time energy, spectral novelty, and optional Open-Unmix vocal presence envelopes
 * anchored to exact [startOffsetMs] timestamps.
 */
data class WindowEnvelope(
    val startOffsetMs: Long,
    val hopMs: Int,
    val rms: FloatArray,
    val spectralFlux: FloatArray,
    val vocalActivity: FloatArray? = null,
) {
    fun sampleRmsAt(trackMs: Long): Float = sampleArrayAt(rms, trackMs)
    fun sampleFluxAt(trackMs: Long): Float = sampleArrayAt(spectralFlux, trackMs)
    fun sampleVocalAt(trackMs: Long): Float = vocalActivity?.let { sampleArrayAt(it, trackMs) } ?: 0f

    fun averageRms(startMs: Long, endMs: Long): Float = averageRange(rms, startMs, endMs)
    fun averageVocal(startMs: Long, endMs: Long): Float = vocalActivity?.let { averageRange(it, startMs, endMs) } ?: 0f

    private fun sampleArrayAt(arr: FloatArray, trackMs: Long): Float {
        if (arr.isEmpty() || hopMs <= 0) return 0f
        val idx = Math.floorDiv(trackMs - startOffsetMs, hopMs.toLong()).toInt()
        if (idx !in arr.indices) return 0f
        return arr[idx]
    }

    private fun averageRange(arr: FloatArray, startMs: Long, endMs: Long): Float {
        if (arr.isEmpty() || hopMs <= 0 || endMs <= startMs) return 0f
        val raw0 = Math.floorDiv(startMs - startOffsetMs, hopMs.toLong()).toInt()
        val raw1 = Math.floorDiv(endMs - startOffsetMs, hopMs.toLong()).toInt()
        if (raw1 < 0 || raw0 > arr.lastIndex) return 0f
        val i0 = raw0.coerceIn(0, arr.lastIndex)
        val i1 = raw1.coerceIn(i0, arr.lastIndex)
        var sum = 0f
        var n = 0
        for (i in i0..i1) {
            sum += arr[i]
            n++
        }
        return if (n > 0) sum / n else 0f
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WindowEnvelope) return false
        return startOffsetMs == other.startOffsetMs &&
            hopMs == other.hopMs &&
            rms.contentEquals(other.rms) &&
            spectralFlux.contentEquals(other.spectralFlux) &&
            ((vocalActivity == null && other.vocalActivity == null) ||
                (vocalActivity != null && other.vocalActivity != null && vocalActivity.contentEquals(other.vocalActivity)))
    }

    override fun hashCode(): Int {
        var r = startOffsetMs.hashCode()
        r = 31 * r + hopMs
        r = 31 * r + rms.contentHashCode()
        r = 31 * r + spectralFlux.contentHashCode()
        r = 31 * r + (vocalActivity?.contentHashCode() ?: 0)
        return r
    }
}

data class MusicalKey(
    val pitchClass: Int, // 0 = C .. 11 = B
    val isMajor: Boolean,
    val camelotNumber: Int, // 1..12
    val camelotLetter: Char, // 'A' minor, 'B' major
    val confidence: Float,
) {
    val camelotCode: String get() = "$camelotNumber$camelotLetter"
}

data class TrackAnalysis(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val trackId: Long,
    val durationMs: Long,
    val fileSizeBytes: Long,
    val lastModifiedMs: Long,
    val analyzerId: String,
    val introGrid: BeatGrid,
    val outroGrid: BeatGrid,
    val introEnvelope: WindowEnvelope,
    val outroEnvelope: WindowEnvelope,
    val introKey: MusicalKey?,
    val outroKey: MusicalKey?,
    val audibleStartMs: Long,
    val audibleEndMs: Long,
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

enum class TransitionMode {
    BEAT_MATCH_MIX,
    BASS_SWAP_SHORT,
    FILTER_FADE,
    DROP_CUT,
    GAPLESS,
}

data class TransitionPlan(
    val fromTrackId: Long,
    val toTrackId: Long,
    val mode: TransitionMode,
    /** Source position in Track A where Track B starts entering. */
    val outCueMs: Long,
    /** Source position in Track B where Deck B starts playing. */
    val inCueMs: Long,
    /** Nominal overlap duration in Track A's timeline (ms). */
    val overlapMs: Long,
    /** Native BPM of Track A (outro) and normalized effective BPM of Track B (intro). */
    val outBpm: Float,
    val inBpmEffective: Float,
    /** Speed multiplier Deck B starts at (`bpmA / bpmBEffective`, clamped near 1.0). */
    val inStartSpeed: Float,
    /** Target speed multiplier Deck A ramps toward by the end of overlap (usually midpoint). */
    val outEndSpeed: Float,
    /** Target speed multiplier Deck B reaches at the end of overlap before easing to 1.0. */
    val inEndSpeed: Float,
    /** Post-overlap easing duration (ms) for Deck B to glide smoothly back to 1.0x speed. */
    val postEaseMs: Long,
    /** Offset from [outCueMs] (ms) where low-end bass swaps from Deck A to Deck B (and UI handoff fires). */
    val bassSwapOffsetMs: Long,
    /** Camelot harmonic distance (0..6), or -1 if unknown. */
    val camelotDistance: Int,
    /** Short human-readable diagnostic label. */
    val summary: String,
)

data class AutomixUiState(
    val enabled: Boolean = false,
    val isMixing: Boolean = false,
    val isAnalyzing: Boolean = false,
    val mixProgress: Float = 0f,
    val activePlan: TransitionPlan? = null,
    val libraryProgressDone: Int = 0,
    val libraryProgressTotal: Int = 0,
    val libraryAnalyzing: Boolean = false,
    val cacheVersion: Int = 0,
)
