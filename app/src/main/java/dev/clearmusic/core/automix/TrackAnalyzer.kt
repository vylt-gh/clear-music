package dev.clearmusic.core.automix

import android.content.Context
import android.util.Log
import dev.clearmusic.core.data.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Orchestrates per-track offline analysis (intro + outro beat/downbeat grids via `md_beat_this`,
 * RMS/spectral flux envelopes, Camelot musical key, and optional Open-Unmix HQ vocal presence)
 * with permanent atomic caching in [TrackAnalysisCache].
 */
class TrackAnalyzer(
    context: Context,
    val modelManager: AutomixModelManager,
    val cache: TrackAnalysisCache,
) {
    private val decoder = OfflinePcmDecoder(context)
    private val beatTracker = BeatTrackerOnnx(modelManager)
    private val vocalAnalyzer = VocalClashAnalyzer(modelManager)
    private val analyzeLock = Mutex()

    fun isBeatModelReady(): Boolean = beatTracker.isReady()
    fun isVocalModelReady(): Boolean = vocalAnalyzer.isReady()

    suspend fun getOrAnalyze(
        track: Track,
        useVocalGuard: Boolean,
    ): TrackAnalysis? = withContext(Dispatchers.Default) {
        if (track.durationMs < MIN_ANALYZE_DURATION_MS) return@withContext null
        val (sizeBytes, mtimeMs) = fileFingerprint(track)
        val analyzerId = if (beatTracker.isReady()) BeatTrackerOnnx.ANALYZER_ID else DSP_ONLY_ANALYZER_ID
        val wantVocal = useVocalGuard && vocalAnalyzer.isReady()

        cache.get(
            trackId = track.id,
            fileSizeBytes = sizeBytes,
            lastModifiedMs = mtimeMs,
            expectedAnalyzerId = analyzerId,
            requireVocal = wantVocal,
        )?.let { return@withContext it }

        analyzeLock.withLock {
            currentCoroutineContext().ensureActive()
            cache.get(
                trackId = track.id,
                fileSizeBytes = sizeBytes,
                lastModifiedMs = mtimeMs,
                expectedAnalyzerId = analyzerId,
                requireVocal = wantVocal,
            )?.let { return@withLock it }

            runAnalysisLocked(track, sizeBytes, mtimeMs, analyzerId, wantVocal)
        }
    }

    suspend fun releaseSessions() {
        beatTracker.release()
        vocalAnalyzer.release()
    }

    private suspend fun runAnalysisLocked(
        track: Track,
        sizeBytes: Long,
        mtimeMs: Long,
        analyzerId: String,
        wantVocal: Boolean,
    ): TrackAnalysis? {
        val dur = track.durationMs.coerceAtLeast(1L)
        val singleWindow = dur <= SINGLE_WINDOW_THRESHOLD_MS

        val introWin = decoder.decodeWindow(
            contentUri = track.contentUri,
            filePath = track.filePath,
            startMs = 0L,
            durationMs = if (singleWindow) dur else WINDOW_MS,
            targetSampleRate = BeatTrackerOnnx.SAMPLE_RATE,
            keepStereo = false,
        ) ?: return null

        currentCoroutineContext().ensureActive()

        val outroWin = if (singleWindow) {
            introWin
        } else {
            val outroStart = (dur - WINDOW_MS).coerceAtLeast(0L)
            decoder.decodeWindow(
                contentUri = track.contentUri,
                filePath = track.filePath,
                startMs = outroStart,
                durationMs = dur - outroStart,
                targetSampleRate = BeatTrackerOnnx.SAMPLE_RATE,
                keepStereo = false,
            ) ?: introWin
        }

        currentCoroutineContext().ensureActive()

        var introEnv = SignalFeatures.computeEnvelope(introWin.mono, introWin.sampleRate, introWin.actualStartMs)
        var outroEnv = if (outroWin === introWin) {
            introEnv
        } else {
            SignalFeatures.computeEnvelope(outroWin.mono, outroWin.sampleRate, outroWin.actualStartMs)
        }

        val (audibleStart, _) = SignalFeatures.findAudibleBounds(introEnv, 0L, dur)
        val (_, audibleEnd) = SignalFeatures.findAudibleBounds(outroEnv, 0L, dur)

        val introKey = SignalFeatures.detectKey(introWin.mono, introWin.sampleRate)
        val outroKey = if (outroWin === introWin) introKey else SignalFeatures.detectKey(outroWin.mono, outroWin.sampleRate)

        val emptyGrid = BeatGrid(LongArray(0), LongArray(0), 0f, 0f, 0f)
        val introGrid = if (beatTracker.isReady()) {
            try {
                beatTracker.analyzeWindow(introWin.mono, introWin.actualStartMs) ?: emptyGrid
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.e(TAG, "Intro beat analysis failed for ${track.title}", e)
                emptyGrid
            }
        } else {
            emptyGrid
        }

        currentCoroutineContext().ensureActive()

        val outroGrid = if (outroWin === introWin) {
            introGrid
        } else if (beatTracker.isReady()) {
            try {
                beatTracker.analyzeWindow(outroWin.mono, outroWin.actualStartMs) ?: emptyGrid
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.e(TAG, "Outro beat analysis failed for ${track.title}", e)
                emptyGrid
            }
        } else {
            emptyGrid
        }

        if (wantVocal) {
            currentCoroutineContext().ensureActive()
            val introStereo = decoder.decodeWindow(
                contentUri = track.contentUri,
                filePath = track.filePath,
                startMs = audibleStart,
                durationMs = VocalClashAnalyzer.WINDOW_DURATION_MS.coerceAtMost(dur - audibleStart),
                targetSampleRate = VocalClashAnalyzer.SAMPLE_RATE,
                keepStereo = true,
            )
            if (introStereo?.stereoLeft != null && introStereo.stereoRight != null) {
                val introVocal = try {
                    vocalAnalyzer.analyzeVocalEnvelope(
                        introStereo.stereoLeft,
                        introStereo.stereoRight,
                        introStereo.actualStartMs,
                        introEnv,
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Log.w(TAG, "Intro vocal analysis failed", e)
                    null
                }
                if (introVocal != null) introEnv = introEnv.copy(vocalActivity = introVocal)
            }

            currentCoroutineContext().ensureActive()
            val outroVocStart = (audibleEnd - VocalClashAnalyzer.WINDOW_DURATION_MS).coerceAtLeast(0L)
            val outroStereo = decoder.decodeWindow(
                contentUri = track.contentUri,
                filePath = track.filePath,
                startMs = outroVocStart,
                durationMs = (audibleEnd - outroVocStart).coerceAtMost(VocalClashAnalyzer.WINDOW_DURATION_MS),
                targetSampleRate = VocalClashAnalyzer.SAMPLE_RATE,
                keepStereo = true,
            )
            if (outroStereo?.stereoLeft != null && outroStereo.stereoRight != null) {
                val outroVocal = try {
                    vocalAnalyzer.analyzeVocalEnvelope(
                        outroStereo.stereoLeft,
                        outroStereo.stereoRight,
                        outroStereo.actualStartMs,
                        outroEnv,
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Log.w(TAG, "Outro vocal analysis failed", e)
                    null
                }
                if (outroVocal != null) outroEnv = outroEnv.copy(vocalActivity = outroVocal)
            }
        }

        val analysis = TrackAnalysis(
            trackId = track.id,
            durationMs = dur,
            fileSizeBytes = sizeBytes,
            lastModifiedMs = mtimeMs,
            analyzerId = analyzerId,
            introGrid = introGrid,
            outroGrid = outroGrid,
            introEnvelope = introEnv,
            outroEnvelope = outroEnv,
            introKey = introKey,
            outroKey = outroKey,
            audibleStartMs = audibleStart,
            audibleEndMs = audibleEnd.coerceAtLeast(audibleStart + 1_000L).coerceAtMost(dur),
        )
        cache.put(analysis)
        return analysis
    }

    private fun fileFingerprint(track: Track): Pair<Long, Long> {
        val f = track.filePath.takeIf { it.isNotBlank() }?.let { File(it) }
        return if (f != null && f.exists()) {
            f.length() to f.lastModified()
        } else {
            track.durationMs to track.dateAddedSec
        }
    }

    companion object {
        private const val TAG = "ClearMusicAnalyzer"
        private const val DSP_ONLY_ANALYZER_ID = "dsp_only_1"
        private const val WINDOW_MS = 29_800L // Single 1500-frame md_beat_this chunk (2x faster, zero chunk seam)
        private const val SINGLE_WINDOW_THRESHOLD_MS = 50_000L
        private const val MIN_ANALYZE_DURATION_MS = 12_000L
    }
}
