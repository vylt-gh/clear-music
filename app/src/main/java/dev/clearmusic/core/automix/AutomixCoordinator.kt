package dev.clearmusic.core.automix

import android.os.Process
import android.util.Log
import dev.clearmusic.core.data.MusicSettings
import dev.clearmusic.core.data.RepeatMode
import dev.clearmusic.core.data.SettingsStore
import dev.clearmusic.core.data.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

/**
 * Coordinates background per-track Automix analysis for the active & upcoming queued track,
 * publishes live [TransitionPlan]s for the playback engine, and handles optional whole-library
 * cache pre-warming ($O(N)$ — once per track).
 */
class AutomixCoordinator(
    val analyzer: TrackAnalyzer,
    private val settingsStore: SettingsStore,
) {
    // Dedicated low-priority background thread (Linux nice +10) so Automix analysis never starves
    // Dispatchers.Default, Compose UI/RenderThread, or Media3 audio decoding.
    private val analysisDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            r.run()
        }, "ClearMusic-AutomixML").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + analysisDispatcher)

    @Volatile private var pairPlanJob: Job? = null
    @Volatile private var libraryJob: Job? = null
    @Volatile private var idleReleaseJob: Job? = null
    @Volatile private var lastMixEmitMs: Long = 0L

    private val _currentPlan = MutableStateFlow<TransitionPlan?>(null)
    val currentPlan: StateFlow<TransitionPlan?> = _currentPlan.asStateFlow()

    private val _uiState = MutableStateFlow(AutomixUiState(enabled = settingsStore.settings.value.automixEnabled))
    val uiState: StateFlow<AutomixUiState> = _uiState.asStateFlow()

    @Volatile private var lastPairKey: String? = null

    fun onQueueOrSettingsChanged(
        currentTrack: Track?,
        nextTrack: Track?,
        repeatMode: RepeatMode,
        settings: MusicSettings = settingsStore.settings.value,
    ) {
        updateUi { it.copy(enabled = settings.automixEnabled) }
        if (!settings.automixEnabled || repeatMode == RepeatMode.ONE || currentTrack == null || nextTrack == null || currentTrack.id == nextTrack.id) {
            pairPlanJob?.cancel()
            pairPlanJob = null
            lastPairKey = null
            _currentPlan.value = null
            updateUi { it.copy(isAnalyzing = false, activePlan = null) }
            return
        }

        val resolvedId = analyzer.activeAnalyzerId(settings.automixBeatEngine)
        val key = "${currentTrack.id}->${nextTrack.id}|${settings.automixStyle}|${settings.automixMaxStretchPct}|${settings.automixVocalGuardEnabled}|$resolvedId|${analyzer.isVocalModelReady()}"
        if (key == lastPairKey) {
            return
        }
        lastPairKey = key
        pairPlanJob?.cancel()
        idleReleaseJob?.cancel()
        _currentPlan.value = null
        updateUi { it.copy(isAnalyzing = true, activePlan = null) }

        val startedPairJob = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val fromAnalysis = analyzer.getOrAnalyze(currentTrack, settings.automixVocalGuardEnabled, settings.automixBeatEngine)
                val toAnalysis = analyzer.getOrAnalyze(nextTrack, settings.automixVocalGuardEnabled, settings.automixBeatEngine)
                val plan = TransitionPlanner.plan(
                    from = fromAnalysis,
                    to = toAnalysis,
                    style = settings.automixStyle,
                    maxStretchPct = settings.automixMaxStretchPct,
                    vocalGuardEnabled = settings.automixVocalGuardEnabled,
                )
                currentCoroutineContext().ensureActive()
                if (lastPairKey == key) {
                    _currentPlan.value = plan
                    updateUi { it.copy(isAnalyzing = false, activePlan = plan, cacheVersion = it.cacheVersion + 1) }
                    Log.i(TAG, "Planned transition ${currentTrack.title} -> ${nextTrack.title}: ${plan?.mode} (${plan?.summary})")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.e(TAG, "Transition planning failed", e)
                if (lastPairKey == key) {
                    _currentPlan.value = null
                    updateUi { it.copy(isAnalyzing = false, activePlan = null) }
                }
            } finally {
                scheduleIdleModelRelease()
            }
        }
        pairPlanJob = startedPairJob
        startedPairJob.start()
    }

    fun updateMixingProgress(isMixing: Boolean, progress: Float, plan: TransitionPlan?) {
        val now = android.os.SystemClock.elapsedRealtime()
        val cur = _uiState.value
        val stateChanged = cur.isMixing != isMixing || cur.activePlan != (plan ?: cur.activePlan)
        // Throttle progress updates to ~4 Hz (never emit 94 Hz from the audio mixer loop!)
        if (!stateChanged && isMixing && (now - lastMixEmitMs) < 250L) {
            return
        }
        lastMixEmitMs = now
        val clamped = if (isMixing) progress.coerceIn(0f, 1f) else 0f
        if (!stateChanged && kotlin.math.abs(cur.mixProgress - clamped) < 0.02f) {
            return
        }
        updateUi {
            it.copy(
                isMixing = isMixing,
                mixProgress = clamped,
                activePlan = if (isMixing) (plan ?: it.activePlan) else (plan ?: _currentPlan.value),
            )
        }
    }

    fun startAnalyzeEntireLibrary(tracks: List<Track>) {
        if (tracks.isEmpty() || libraryJob?.isActive == true) return
        val useVocal = settingsStore.settings.value.automixVocalGuardEnabled
        val beatEngine = settingsStore.settings.value.automixBeatEngine
        idleReleaseJob?.cancel()
        updateUi {
            it.copy(
                libraryAnalyzing = true,
                libraryProgressDone = 0,
                libraryProgressTotal = tracks.size,
            )
        }
        lateinit var startedJob: Job
        startedJob = scope.launch(start = CoroutineStart.LAZY) {
            try {
                for ((idx, track) in tracks.withIndex()) {
                    analyzer.getOrAnalyze(track, useVocal, beatEngine)
                    updateUi { it.copy(libraryProgressDone = idx + 1, cacheVersion = it.cacheVersion + 1) }
                    // Light breather between tracks so the SoC stays cool and UI remains 120fps
                    delay(30L)
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                if (libraryJob === startedJob) {
                    updateUi { it.copy(libraryAnalyzing = false) }
                }
                scheduleIdleModelRelease()
            }
        }
        libraryJob = startedJob
        startedJob.start()
    }

    private fun scheduleIdleModelRelease() {
        idleReleaseJob?.cancel()
        idleReleaseJob = scope.launch {
            delay(25_000L)
            if (pairPlanJob?.isActive != true && libraryJob?.isActive != true) {
                analyzer.releaseSessions()
            }
        }
    }

    fun cancelAnalyzeEntireLibrary() {
        libraryJob?.cancel()
        libraryJob = null
        updateUi { it.copy(libraryAnalyzing = false) }
    }

    fun clearAnalysisCache() {
        cancelAnalyzeEntireLibrary()
        pairPlanJob?.cancel()
        pairPlanJob = null
        idleReleaseJob?.cancel()
        idleReleaseJob = null
        lastPairKey = null
        _currentPlan.value = null
        updateUi {
            it.copy(
                activePlan = null,
                isAnalyzing = false,
                libraryProgressDone = 0,
                libraryProgressTotal = 0,
            )
        }
        // Single-threaded FIFO analysisDispatcher ensures clear() runs off the main thread and
        // strictly after any cancelled in-flight analysis unwinds from cache.put().
        scope.launch {
            analyzer.cache.clear()
            updateUi { it.copy(cacheVersion = it.cacheVersion + 1) }
        }
    }

    suspend fun releaseModels() {
        analyzer.releaseSessions()
    }

    private inline fun updateUi(transform: (AutomixUiState) -> AutomixUiState) {
        _uiState.update(transform)
    }

    companion object {
        private const val TAG = "ClearMusicAutomix"
    }
}
