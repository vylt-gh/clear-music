package dev.clearmusic.core.automix

import android.content.Context
import android.os.Process
import android.util.Log
import dev.clearmusic.core.data.AutomixBeatEngine
import dev.clearmusic.core.data.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import kotlin.math.min

/**
 * Orchestrates per-track offline analysis (intro + outro beat/downbeat grids via `beat_this` or
 * `md_beat_this`, RMS/spectral flux envelopes, Camelot musical key, and optional Open-Unmix HQ
 * vocal presence) with permanent atomic caching in [TrackAnalysisCache].
 */
class TrackAnalyzer(
    context: Context,
    val modelManager: AutomixModelManager,
    val cache: TrackAnalysisCache,
) {
    private val decoder = OfflinePcmDecoder(context)
    private val smallBeatTracker = FastBeatTrackerOnnx(modelManager, useSmallModel = true)
    private val fastBeatTracker = FastBeatTrackerOnnx(modelManager, useSmallModel = false)
    private val beatTracker = BeatTrackerOnnx(modelManager)
    private val vocalAnalyzer = VocalClashAnalyzer(modelManager)
    private val analyzeLock = Mutex()

    fun isBeatModelReady(): Boolean =
        smallBeatTracker.isReady() || fastBeatTracker.isReady() || beatTracker.isReady()

    fun isVocalModelReady(): Boolean = vocalAnalyzer.isReady()

    suspend fun getOrAnalyze(
        track: Track,
        useVocalGuard: Boolean,
        beatEngine: AutomixBeatEngine = AutomixBeatEngine.SMALL,
    ): TrackAnalysis? {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        if (track.durationMs < MIN_ANALYZE_DURATION_MS) return null
        val (sizeBytes, mtimeMs) = fileFingerprint(track)
        val analyzerId = resolveAnalyzerId(beatEngine)
        val acceptedIds = acceptedAnalyzerIds(analyzerId)
        val wantVocal = useVocalGuard && vocalAnalyzer.isReady()

        for (id in acceptedIds) {
            cache.get(
                trackId = track.id,
                fileSizeBytes = sizeBytes,
                lastModifiedMs = mtimeMs,
                expectedAnalyzerId = id,
                requireVocal = wantVocal,
            )?.let { return it }
        }

        return analyzeLock.withLock {
            currentCoroutineContext().ensureActive()
            for (id in acceptedIds) {
                cache.get(
                    trackId = track.id,
                    fileSizeBytes = sizeBytes,
                    lastModifiedMs = mtimeMs,
                    expectedAnalyzerId = id,
                    requireVocal = wantVocal,
                )?.let { return@withLock it }
            }

            runAnalysisLocked(track, sizeBytes, mtimeMs, analyzerId, wantVocal)
        }
    }

    suspend fun releaseSessions() {
        smallBeatTracker.release()
        fastBeatTracker.release()
        beatTracker.release()
        vocalAnalyzer.release()
    }

    private fun resolveAnalyzerId(engine: AutomixBeatEngine): String = when (engine) {
        AutomixBeatEngine.SMALL -> when {
            smallBeatTracker.isReady() -> FastBeatTrackerOnnx.SMALL_ANALYZER_ID
            fastBeatTracker.isReady() -> FastBeatTrackerOnnx.ANALYZER_ID
            beatTracker.isReady() -> BeatTrackerOnnx.ANALYZER_ID
            else -> DSP_ONLY_ANALYZER_ID
        }
        AutomixBeatEngine.FAST -> when {
            fastBeatTracker.isReady() -> FastBeatTrackerOnnx.ANALYZER_ID
            smallBeatTracker.isReady() -> FastBeatTrackerOnnx.SMALL_ANALYZER_ID
            beatTracker.isReady() -> BeatTrackerOnnx.ANALYZER_ID
            else -> DSP_ONLY_ANALYZER_ID
        }
        AutomixBeatEngine.DIFFUSION -> when {
            beatTracker.isReady() -> BeatTrackerOnnx.ANALYZER_ID
            fastBeatTracker.isReady() -> FastBeatTrackerOnnx.ANALYZER_ID
            smallBeatTracker.isReady() -> FastBeatTrackerOnnx.SMALL_ANALYZER_ID
            else -> DSP_ONLY_ANALYZER_ID
        }
    }

    private fun acceptedAnalyzerIds(analyzerId: String): List<String> = when (analyzerId) {
        FastBeatTrackerOnnx.SMALL_ANALYZER_ID -> listOf(
            FastBeatTrackerOnnx.SMALL_ANALYZER_ID,
            FastBeatTrackerOnnx.ANALYZER_ID,
            BeatTrackerOnnx.ANALYZER_ID,
        )
        FastBeatTrackerOnnx.ANALYZER_ID -> listOf(
            FastBeatTrackerOnnx.ANALYZER_ID,
            BeatTrackerOnnx.ANALYZER_ID,
        )
        else -> listOf(analyzerId)
    }

    private suspend fun runAnalysisLocked(
        track: Track,
        sizeBytes: Long,
        mtimeMs: Long,
        analyzerId: String,
        wantVocal: Boolean,
    ): TrackAnalysis? {
        val tStart = System.nanoTime()
        val dur = track.durationMs.coerceAtLeast(1L)
        val singleWindow = dur <= SINGLE_WINDOW_THRESHOLD_MS

        // Single-pass decode: when vocal guard is active, decode 44.1 kHz stereo ONCE per window
        // and derive 22.05 kHz mono in memory instead of opening/seeking the file 4 times.
        val windowMs = if (analyzerId == FastBeatTrackerOnnx.SMALL_ANALYZER_ID) SMALL_WINDOW_MS else WINDOW_MS
        val decodeSr = if (wantVocal) VocalClashAnalyzer.SAMPLE_RATE else BeatTrackerOnnx.SAMPLE_RATE
        val introDecoded = decoder.decodeWindow(
            contentUri = track.contentUri,
            filePath = track.filePath,
            startMs = 0L,
            durationMs = if (singleWindow) dur else windowMs,
            targetSampleRate = decodeSr,
            keepStereo = wantVocal,
        ) ?: return null

        currentCoroutineContext().ensureActive()

        val outroDecoded = if (singleWindow) {
            introDecoded
        } else {
            val outroStart = (dur - windowMs).coerceAtLeast(0L)
            decoder.decodeWindow(
                contentUri = track.contentUri,
                filePath = track.filePath,
                startMs = outroStart,
                durationMs = dur - outroStart,
                targetSampleRate = decodeSr,
                keepStereo = wantVocal,
            ) ?: introDecoded
        }
        val tDecoded = System.nanoTime()

        currentCoroutineContext().ensureActive()

        val introMono22k = if (decodeSr == BeatTrackerOnnx.SAMPLE_RATE) {
            introDecoded.mono
        } else {
            OfflinePcmDecoder.resample(introDecoded.mono, decodeSr, BeatTrackerOnnx.SAMPLE_RATE)
        }
        val outroMono22k = if (outroDecoded === introDecoded) {
            introMono22k
        } else if (decodeSr == BeatTrackerOnnx.SAMPLE_RATE) {
            outroDecoded.mono
        } else {
            OfflinePcmDecoder.resample(outroDecoded.mono, decodeSr, BeatTrackerOnnx.SAMPLE_RATE)
        }

        var introEnv = SignalFeatures.computeEnvelope(introMono22k, BeatTrackerOnnx.SAMPLE_RATE, introDecoded.actualStartMs)
        var outroEnv = if (outroDecoded === introDecoded) {
            introEnv
        } else {
            SignalFeatures.computeEnvelope(outroMono22k, BeatTrackerOnnx.SAMPLE_RATE, outroDecoded.actualStartMs)
        }

        val (audibleStart, _) = SignalFeatures.findAudibleBounds(introEnv, 0L, dur)
        val (_, audibleEnd) = SignalFeatures.findAudibleBounds(outroEnv, 0L, dur)

        val introKey = SignalFeatures.detectKey(introMono22k, BeatTrackerOnnx.SAMPLE_RATE)
        val outroKey = if (outroDecoded === introDecoded) introKey else SignalFeatures.detectKey(outroMono22k, BeatTrackerOnnx.SAMPLE_RATE)
        val tDsp = System.nanoTime()

        val introGrid = if (analyzerId == DSP_ONLY_ANALYZER_ID) {
            BeatGrid(LongArray(0), LongArray(0), 0f, 0f, 0f)
        } else {
            runBeatTracker(analyzerId, introMono22k, introDecoded.actualStartMs, track.title, "intro")
                ?: return null
        }

        currentCoroutineContext().ensureActive()

        val outroGrid = when {
            outroDecoded === introDecoded -> introGrid
            analyzerId == DSP_ONLY_ANALYZER_ID -> BeatGrid(LongArray(0), LongArray(0), 0f, 0f, 0f)
            else -> runBeatTracker(analyzerId, outroMono22k, outroDecoded.actualStartMs, track.title, "outro")
                ?: return null
        }
        val tBeat = System.nanoTime()

        if (wantVocal) {
            currentCoroutineContext().ensureActive()
            val introVocEnd = (audibleStart + VocalClashAnalyzer.WINDOW_DURATION_MS).coerceAtMost(dur)
            val introVocalSlice = sliceStereoWindow(introDecoded, audibleStart, introVocEnd)
                ?: decoder.decodeWindow(
                    contentUri = track.contentUri,
                    filePath = track.filePath,
                    startMs = audibleStart,
                    durationMs = VocalClashAnalyzer.WINDOW_DURATION_MS.coerceAtMost(dur - audibleStart),
                    targetSampleRate = VocalClashAnalyzer.SAMPLE_RATE,
                    keepStereo = true,
                )
            if (introVocalSlice?.stereoLeft != null && introVocalSlice.stereoRight != null) {
                val introVocal = try {
                    vocalAnalyzer.analyzeVocalEnvelope(
                        introVocalSlice.stereoLeft,
                        introVocalSlice.stereoRight,
                        introVocalSlice.actualStartMs,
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
            val outroVocalSlice = sliceStereoWindow(outroDecoded, outroVocStart, audibleEnd)
                ?: decoder.decodeWindow(
                    contentUri = track.contentUri,
                    filePath = track.filePath,
                    startMs = outroVocStart,
                    durationMs = (audibleEnd - outroVocStart).coerceAtMost(VocalClashAnalyzer.WINDOW_DURATION_MS),
                    targetSampleRate = VocalClashAnalyzer.SAMPLE_RATE,
                    keepStereo = true,
                )
            if (outroVocalSlice?.stereoLeft != null && outroVocalSlice.stereoRight != null) {
                val outroVocal = try {
                    vocalAnalyzer.analyzeVocalEnvelope(
                        outroVocalSlice.stereoLeft,
                        outroVocalSlice.stereoRight,
                        outroVocalSlice.actualStartMs,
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
        val tEnd = System.nanoTime()

        Log.i(
            TAG,
            "Analyzed '${track.title}' [$analyzerId] in ${(tEnd - tStart) / 1_000_000L}ms " +
                "(decode=${(tDecoded - tStart) / 1_000_000L}ms dsp=${(tDsp - tDecoded) / 1_000_000L}ms " +
                "beat=${(tBeat - tDsp) / 1_000_000L}ms vocal=${(tEnd - tBeat) / 1_000_000L}ms)",
        )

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

    private suspend fun runBeatTracker(
        analyzerId: String,
        mono22k: FloatArray,
        actualStartMs: Long,
        title: String,
        section: String,
    ): BeatGrid? = try {
        when (analyzerId) {
            FastBeatTrackerOnnx.SMALL_ANALYZER_ID -> smallBeatTracker.analyzeWindow(mono22k, actualStartMs)
            FastBeatTrackerOnnx.ANALYZER_ID -> fastBeatTracker.analyzeWindow(mono22k, actualStartMs)
            BeatTrackerOnnx.ANALYZER_ID -> beatTracker.analyzeWindow(mono22k, actualStartMs)
            else -> null
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: Exception) {
        Log.e(TAG, "$section beat analysis failed for $title", e)
        null
    }

    private fun sliceStereoWindow(
        src: DecodedWindow,
        wantStartMs: Long,
        wantEndMs: Long,
    ): DecodedWindow? {
        val left = src.stereoLeft ?: return null
        val right = src.stereoRight ?: return null
        val sr = src.sampleRate
        val srcDurMs = (left.size * 1000L) / sr
        val srcEndMs = src.actualStartMs + srcDurMs
        // Reuse in-memory stereo buffer whenever it covers at least ~92% of the target vocal window
        if (wantStartMs < src.actualStartMs - 100L || wantEndMs > srcEndMs + 100L) return null
        val startSample = (((wantStartMs - src.actualStartMs).coerceAtLeast(0L) * sr) / 1000L).toInt().coerceIn(0, left.size)
        val endSample = min(left.size, (((wantEndMs - src.actualStartMs).coerceAtLeast(0L) * sr) / 1000L).toInt())
        if (endSample - startSample < sr * 2) return null
        val actualMs = src.actualStartMs + (startSample * 1000L) / sr
        return DecodedWindow(
            actualStartMs = actualMs,
            sampleRate = sr,
            mono = FloatArray(0),
            stereoLeft = left.copyOfRange(startSample, endSample),
            stereoRight = right.copyOfRange(startSample, endSample),
        )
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
        private const val SMALL_WINDOW_MS = 24_000L // Matches TransitionPlanner maxOverlapMs; ~35% faster O(T^2) attention
        private const val WINDOW_MS = 29_800L // Single 1500-frame beat_this / md_beat_this chunk
        private const val SINGLE_WINDOW_THRESHOLD_MS = 50_000L
        private const val MIN_ANALYZE_DURATION_MS = 12_000L
    }
}
