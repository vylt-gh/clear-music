package dev.clearmusic.core.automix

import android.util.Log
import dev.clearmusic.core.data.MusicSettings
import dev.clearmusic.core.data.RepeatMode
import dev.clearmusic.core.data.SettingsStore
import dev.clearmusic.core.data.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Coordinates background per-track Automix analysis for the active & upcoming queued track,
 * publishes live [TransitionPlan]s for the playback engine, and handles optional whole-library
 * cache pre-warming ($O(N)$ — once per track).
 */
class AutomixCoordinator(
    val analyzer: TrackAnalyzer,
    private val settingsStore: SettingsStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var pairPlanJob: Job? = null
    private var libraryJob: Job? = null

    private val _currentPlan = MutableStateFlow<TransitionPlan?>(null)
    val currentPlan: StateFlow<TransitionPlan?> = _currentPlan.asStateFlow()

    private val _uiState = MutableStateFlow(AutomixUiState(enabled = settingsStore.settings.value.automixEnabled))
    val uiState: StateFlow<AutomixUiState> = _uiState.asStateFlow()

    private var lastPairKey: String? = null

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

        val key = "${currentTrack.id}->${nextTrack.id}|${settings.automixStyle}|${settings.automixMaxStretchPct}|${settings.automixVocalGuardEnabled}|${analyzer.isBeatModelReady()}|${analyzer.isVocalModelReady()}"
        if (key == lastPairKey && (_currentPlan.value != null || pairPlanJob?.isActive == true)) {
            return
        }
        lastPairKey = key
        pairPlanJob?.cancel()
        _currentPlan.value = null
        updateUi { it.copy(isAnalyzing = true, activePlan = null) }

        pairPlanJob = scope.launch {
            try {
                val fromAnalysis = analyzer.getOrAnalyze(currentTrack, settings.automixVocalGuardEnabled)
                val toAnalysis = analyzer.getOrAnalyze(nextTrack, settings.automixVocalGuardEnabled)
                val plan = TransitionPlanner.plan(
                    from = fromAnalysis,
                    to = toAnalysis,
                    style = settings.automixStyle,
                    maxStretchPct = settings.automixMaxStretchPct,
                    vocalGuardEnabled = settings.automixVocalGuardEnabled,
                )
                if (lastPairKey == key) {
                    _currentPlan.value = plan
                    updateUi { it.copy(isAnalyzing = false, activePlan = plan) }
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
            }
        }
    }

    fun updateMixingProgress(isMixing: Boolean, progress: Float, plan: TransitionPlan?) {
        updateUi {
            it.copy(
                isMixing = isMixing,
                mixProgress = if (isMixing) progress.coerceIn(0f, 1f) else 0f,
                activePlan = plan ?: it.activePlan,
            )
        }
    }

    fun startAnalyzeEntireLibrary(tracks: List<Track>) {
        if (tracks.isEmpty() || libraryJob?.isActive == true) return
        val useVocal = settingsStore.settings.value.automixVocalGuardEnabled
        updateUi {
            it.copy(
                libraryAnalyzing = true,
                libraryProgressDone = 0,
                libraryProgressTotal = tracks.size,
            )
        }
        libraryJob = scope.launch {
            try {
                for ((idx, track) in tracks.withIndex()) {
                    analyzer.getOrAnalyze(track, useVocal)
                    updateUi { it.copy(libraryProgressDone = idx + 1) }
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                updateUi { it.copy(libraryAnalyzing = false) }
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
        analyzer.cache.clear()
        lastPairKey = null
        _currentPlan.value = null
        updateUi { it.copy(activePlan = null, libraryProgressDone = 0, libraryProgressTotal = 0) }
    }

    suspend fun releaseModels() {
        analyzer.releaseSessions()
    }

    private inline fun updateUi(transform: (AutomixUiState) -> AutomixUiState) {
        _uiState.value = transform(_uiState.value)
    }

    companion object {
        private const val TAG = "ClearMusicAutomix"
    }
}
