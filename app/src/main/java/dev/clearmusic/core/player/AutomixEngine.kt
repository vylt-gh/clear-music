package dev.clearmusic.core.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import dev.clearmusic.core.automix.AutomixCoordinator
import dev.clearmusic.core.automix.TransitionMode
import dev.clearmusic.core.automix.TransitionPlan
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Dual-deck sample-accurate playback & Automix state machine.
 *
 * All public control methods MUST be invoked on the main thread (enforced by [AutomixSessionPlayer]).
 * [AutomixMixer]'s real-time thread reads lock-free volatile transition parameters and posts
 * discrete state transitions (mix start, logical handoff, mix completion) onto [mainHandler].
 */
@OptIn(UnstableApi::class)
class AutomixEngine(
    private val context: Context,
    private val coordinator: AutomixCoordinator,
    private val onStateChanged: () -> Unit,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mixer = AutomixMixer(onBlockMixed = ::onMixerBlock)

    private var decks: Array<ExoPlayer>? = null

    data class PlaylistEntry(val uid: Long, val item: MediaItem)

    // Logical playlist & transport state (main thread owned)
    private val playlist = ArrayList<PlaylistEntry>()
    private var nextEntryUid = 1L
    var currentIndex: Int = 0
        private set
    var playWhenReady: Boolean = false
        private set
    var repeatMode: Int = Player.REPEAT_MODE_OFF
        private set
    var playbackState: Int = Player.STATE_IDLE
        private set
    var playerError: PlaybackException? = null
        private set
    var volume: Float = 1f
        private set

    private var activeDeckIdx: Int = 0
    private var preloadedNextIdx: Int = -1
    private var preloadedPlan: TransitionPlan? = null

    // Active mix state (written by main thread on start/abort, advanced on mixer thread during MIXING)
    @Volatile private var mixPhase: MixPhase = MixPhase.NONE
    @Volatile private var activeMixPlan: TransitionPlan? = null
    @Volatile private var mixOutDeckIdx: Int = 0
    @Volatile private var mixInDeckIdx: Int = 1
    @Volatile private var mixTargetNextIndex: Int = -1
    @Volatile private var mixElapsedMs: Double = 0.0
    @Volatile private var handoffDispatched: Boolean = false
    @Volatile private var postEaseDeckIdx: Int = 0
    @Volatile private var postEaseStartSpeed: Double = 1.0
    @Volatile private var postEaseDurationMs: Double = 0.0
    @Volatile private var postEaseElapsedMs: Double = 0.0

    // Cue trigger monitor (main thread 25ms check while playing and plan is armed)
    private val cueMonitorRunnable = object : Runnable {
        override fun run() {
            if (!playWhenReady || playbackState != Player.STATE_READY) return
            checkAutomixTriggers()
            mainHandler.postDelayed(this, 25L)
        }
    }

    private enum class MixPhase {
        NONE,
        MIXING,
        POST_EASE,
    }

    val entries: List<PlaylistEntry> get() = playlist.toList()
    val mediaItems: List<MediaItem> get() = playlist.map { it.item }
    val audioSessionId: Int get() = mixer.audioSessionId

    fun currentPositionMs(): Long {
        val d = decks ?: return 0L
        return d[activeDeckIdx].currentPosition.coerceAtLeast(0L)
    }

    fun currentDurationMs(): Long {
        val d = decks ?: return 0L
        val dur = d[activeDeckIdx].duration
        return if (dur > 0L) dur else 0L
    }

    fun isActuallyPlaying(): Boolean = playWhenReady && playbackState == Player.STATE_READY

    fun setMediaItems(items: List<MediaItem>, startIndex: Int, startPositionMs: Long) {
        abortMixAndPreload(silentFade = false)
        playlist.clear()
        for (item in items) {
            playlist.add(PlaylistEntry(nextEntryUid++, item))
        }
        playerError = null
        if (playlist.isEmpty()) {
            currentIndex = 0
            playbackState = Player.STATE_IDLE
            mixer.pauseOutput()
            decks?.forEach { it.clearMediaItems() }
            onStateChanged()
            return
        }
        currentIndex = startIndex.coerceIn(0, playlist.lastIndex)
        ensureDecks()
        loadActiveDeck(playlist[currentIndex].item, startPositionMs.coerceAtLeast(0L), autoPlay = playWhenReady)
        onStateChanged()
    }

    fun addMediaItems(index: Int, items: List<MediaItem>) {
        if (items.isEmpty()) return
        val wasEmpty = playlist.isEmpty()
        val insertIdx = index.coerceIn(0, playlist.size)
        val wrapped = items.map { PlaylistEntry(nextEntryUid++, it) }
        playlist.addAll(insertIdx, wrapped)
        if (!wasEmpty && insertIdx <= currentIndex) {
            currentIndex += items.size
        }
        if (wasEmpty) {
            currentIndex = 0
            ensureDecks()
            loadActiveDeck(playlist[0].item, 0L, autoPlay = playWhenReady)
        } else {
            invalidateStandbyIfNextChanged()
        }
        onStateChanged()
    }

    fun removeMediaItems(fromIndex: Int, toIndex: Int) {
        val safeFrom = fromIndex.coerceIn(0, playlist.size)
        val safeTo = toIndex.coerceIn(safeFrom, playlist.size)
        if (safeFrom >= safeTo) return

        val removedActive = currentIndex in safeFrom until safeTo
        playlist.subList(safeFrom, safeTo).clear()
        if (playlist.isEmpty()) {
            abortMixAndPreload(silentFade = false)
            currentIndex = 0
            playbackState = Player.STATE_IDLE
            mixer.pauseOutput()
            decks?.forEach { it.clearMediaItems() }
            onStateChanged()
            return
        }

        if (removedActive) {
            abortMixAndPreload(silentFade = false)
            currentIndex = safeFrom.coerceIn(0, playlist.lastIndex)
            ensureDecks()
            loadActiveDeck(playlist[currentIndex].item, 0L, autoPlay = playWhenReady)
        } else {
            if (safeTo <= currentIndex) {
                currentIndex -= (safeTo - safeFrom)
            }
            invalidateStandbyIfNextChanged()
        }
        onStateChanged()
    }

    fun moveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int) {
        if (fromIndex < 0 || toIndex > playlist.size || fromIndex >= toIndex) return
        val curUid = playlist.getOrNull(currentIndex)?.uid
        val moved = ArrayList(playlist.subList(fromIndex, toIndex))
        playlist.subList(fromIndex, toIndex).clear()
        val dst = newIndex.coerceIn(0, playlist.size)
        playlist.addAll(dst, moved)
        if (curUid != null) {
            val found = playlist.indexOfFirst { it.uid == curUid }
            if (found >= 0) currentIndex = found
        }
        invalidateStandbyIfNextChanged()
        onStateChanged()
    }

    fun prepare() {
        if (playlist.isEmpty()) return
        ensureDecks()
        val active = decks!![activeDeckIdx]
        if (active.mediaItemCount == 0) {
            loadActiveDeck(playlist[currentIndex].item, 0L, autoPlay = playWhenReady)
        } else if (active.playbackState == Player.STATE_IDLE) {
            active.prepare()
        }
        onStateChanged()
    }

    fun setPlayWhenReady(play: Boolean) {
        if (playWhenReady == play && (play == (playbackState == Player.STATE_READY))) {
            // Still ensure output resumes if needed
            if (play && playlist.isNotEmpty()) mixer.startOutput()
            return
        }
        playWhenReady = play
        if (playlist.isEmpty()) {
            mixer.pauseOutput()
            onStateChanged()
            return
        }
        ensureDecks()
        val d = decks!!
        if (play) {
            if (d[activeDeckIdx].mediaItemCount == 0) {
                loadActiveDeck(playlist[currentIndex].item, 0L, autoPlay = true)
            } else {
                if (d[activeDeckIdx].playbackState == Player.STATE_ENDED) {
                    d[activeDeckIdx].seekTo(0L)
                }
                if (d[activeDeckIdx].playbackState == Player.STATE_IDLE) {
                    d[activeDeckIdx].prepare()
                }
                d[activeDeckIdx].playWhenReady = true
                if (mixPhase == MixPhase.MIXING) {
                    d[mixOutDeckIdx].playWhenReady = true
                    d[mixInDeckIdx].playWhenReady = true
                }
                mixer.startOutput()
            }
            scheduleCueMonitor()
        } else {
            mainHandler.removeCallbacks(cueMonitorRunnable)
            d[0].playWhenReady = false
            d[1].playWhenReady = false
            mixer.pauseOutput()
        }
        onStateChanged()
    }

    fun seekTo(mediaItemIndex: Int, positionMs: Long) {
        if (playlist.isEmpty()) return
        val targetIdx = mediaItemIndex.coerceIn(0, playlist.lastIndex)
        val targetPos = positionMs.coerceAtLeast(0L)
        ensureDecks()

        if (targetIdx != currentIndex) {
            abortMixAndPreload(silentFade = false)
            currentIndex = targetIdx
            loadActiveDeck(playlist[currentIndex].item, targetPos, autoPlay = playWhenReady)
        } else {
            // Seeking inside current track cancels any armed mix or fading outgoing tail cleanly
            if (mixPhase == MixPhase.MIXING) {
                val other = 1 - activeDeckIdx
                decks!![other].stop()
                decks!![other].clearMediaItems()
                mixer.decks[other].deactivateAndReset()
                mixer.decks[activeDeckIdx].configureNeutral(isActive = true)
                mixPhase = MixPhase.NONE
                activeMixPlan = null
                coordinator.updateMixingProgress(false, 0f, null)
            } else if (mixPhase == MixPhase.POST_EASE) {
                mixer.decks[activeDeckIdx].configureNeutral(isActive = true)
                mixPhase = MixPhase.NONE
            }
            clearPreloadedStandby()
            decks!![activeDeckIdx].seekTo(targetPos)
        }
        onStateChanged()
    }

    fun setRepeatMode(mode: Int) {
        if (repeatMode == mode) return
        repeatMode = mode
        invalidateStandbyIfNextChanged()
        onStateChanged()
    }

    fun setVolume(vol: Float) {
        volume = vol.coerceIn(0f, 1f)
        mixer.setMasterVolume(volume)
    }

    fun stop() {
        mainHandler.removeCallbacks(cueMonitorRunnable)
        abortMixAndPreload(silentFade = false)
        playWhenReady = false
        playbackState = Player.STATE_IDLE
        decks?.forEach { it.stop() }
        mixer.pauseOutput()
        onStateChanged()
    }

    fun release() {
        mainHandler.removeCallbacks(cueMonitorRunnable)
        mixPhase = MixPhase.NONE
        decks?.forEach { it.release() }
        decks = null
        mixer.release()
    }

    private fun ensureDecks() {
        if (decks != null) return
        decks = Array(2) { idx -> createDeckPlayer(idx) }
    }

    private fun createDeckPlayer(deckIdx: Int): ExoPlayer {
        val sink = DeckAudioSink(
            ringBuffer = mixer.decks[deckIdx].ringBuffer,
            latencyUsProvider = { mixer.estimatedLatencyUs() },
        )
        val rf = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = sink
        }
        val player = ExoPlayer.Builder(context, rf)
            .setHandleAudioBecomingNoisy(false) // Handled centrally by PlaybackService
            .build()
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (deckIdx != activeDeckIdx) return
                handleActiveDeckStateChanged(state)
            }

            override fun onPlayerError(error: PlaybackException) {
                if (deckIdx != activeDeckIdx) {
                    Log.w(TAG, "Standby deck $deckIdx error: ${error.message}")
                    clearPreloadedStandby()
                    return
                }
                Log.e(TAG, "Active deck error: ${error.message}", error)
                playerError = error
                playbackState = Player.STATE_IDLE
                playWhenReady = false
                mixer.pauseOutput()
                onStateChanged()
            }
        })
        return player
    }

    private fun handleActiveDeckStateChanged(state: Int) {
        when (state) {
            Player.STATE_BUFFERING -> {
                playbackState = Player.STATE_BUFFERING
                onStateChanged()
            }
            Player.STATE_READY -> {
                playerError = null
                playbackState = Player.STATE_READY
                if (playWhenReady) {
                    mixer.startOutput()
                    scheduleCueMonitor()
                }
                onStateChanged()
            }
            Player.STATE_ENDED -> {
                if (mixPhase == MixPhase.MIXING) {
                    // Track A finished naturally while mixing; complete handoff if not already done
                    finishMixOnMainThread()
                    return
                }
                advanceNaturallyAfterTrackEnd()
            }
            Player.STATE_IDLE -> {
                if (playlist.isEmpty()) {
                    playbackState = Player.STATE_IDLE
                    onStateChanged()
                }
            }
        }
    }

    private fun advanceNaturallyAfterTrackEnd() {
        if (playlist.isEmpty()) return
        if (repeatMode == Player.REPEAT_MODE_ONE) {
            decks?.get(activeDeckIdx)?.seekTo(0L)
            decks?.get(activeDeckIdx)?.playWhenReady = playWhenReady
            onStateChanged()
            return
        }
        val nextIdx = resolveNextIndex()
        if (nextIdx != null) {
            clearPreloadedStandby()
            currentIndex = nextIdx
            loadActiveDeck(playlist[currentIndex].item, 0L, autoPlay = playWhenReady)
        } else {
            playbackState = Player.STATE_ENDED
            playWhenReady = false
            mainHandler.removeCallbacks(cueMonitorRunnable)
            mixer.pauseOutput()
        }
        onStateChanged()
    }

    private fun loadActiveDeck(item: MediaItem, positionMs: Long, autoPlay: Boolean) {
        val d = decks ?: return
        val standby = 1 - activeDeckIdx
        d[standby].stop()
        d[standby].clearMediaItems()
        mixer.decks[standby].deactivateAndReset()

        val active = d[activeDeckIdx]
        mixer.decks[activeDeckIdx].configureNeutral(isActive = true)
        active.setMediaItem(item, positionMs)
        active.prepare()
        active.playWhenReady = autoPlay
        playbackState = Player.STATE_BUFFERING
        if (autoPlay) {
            mixer.startOutput()
            scheduleCueMonitor()
        }
    }

    private fun scheduleCueMonitor() {
        mainHandler.removeCallbacks(cueMonitorRunnable)
        mainHandler.postDelayed(cueMonitorRunnable, 25L)
    }

    private fun checkAutomixTriggers() {
        if (mixPhase == MixPhase.MIXING || repeatMode == Player.REPEAT_MODE_ONE) return
        val d = decks ?: return
        val nextIdx = resolveNextIndex() ?: return
        val curItem = playlist.getOrNull(currentIndex)?.item ?: return
        val nextItem = playlist.getOrNull(nextIdx)?.item ?: return
        val curId = curItem.mediaId.toLongOrNull() ?: return
        val nextId = nextItem.mediaId.toLongOrNull() ?: return

        val plan = coordinator.currentPlan.value ?: return
        if (plan.fromTrackId != curId || plan.toTrackId != nextId || plan.mode == TransitionMode.GAPLESS || plan.overlapMs <= 0L) {
            return
        }

        val posMs = d[activeDeckIdx].currentPosition.coerceAtLeast(0L)
        val timeToCueMs = plan.outCueMs - posMs

        // 1. Preload standby deck ~14 seconds before outCueMs
        if (timeToCueMs <= 14_000L && timeToCueMs > -1_500L && preloadedNextIdx != nextIdx) {
            preloadStandbyDeck(nextIdx, nextItem, plan)
        }

        // 2. Launch sample-accurate mix right at outCueMs
        if (preloadedNextIdx == nextIdx && preloadedPlan == plan && posMs >= plan.outCueMs) {
            val standbyIdx = 1 - activeDeckIdx
            if (d[standbyIdx].playbackState == Player.STATE_READY) {
                startTransition(plan, nextIdx)
            }
        }
    }

    private fun preloadStandbyDeck(nextIdx: Int, nextItem: MediaItem, plan: TransitionPlan) {
        val d = decks ?: return
        val standbyIdx = 1 - activeDeckIdx
        mixer.decks[standbyIdx].deactivateAndReset()

        // Pre-warm Rubber Band R3 off the mix-start hot path and compensate its 2048-frame startDelay
        val needsStretch = kotlin.math.abs(plan.inStartSpeed - 1.0f) >= 0.002f ||
            kotlin.math.abs(plan.outEndSpeed - 1.0f) >= 0.002f
        val startDelayMs = if (needsStretch) mixer.prewarmStretchers() else 0L
        val compensatedInCueMs = (plan.inCueMs - startDelayMs).coerceAtLeast(0L)

        val standby = d[standbyIdx]
        standby.setMediaItem(nextItem, compensatedInCueMs)
        standby.playWhenReady = false
        standby.prepare()
        preloadedNextIdx = nextIdx
        preloadedPlan = plan
        Log.i(TAG, "Preloaded standby deck $standbyIdx at ${compensatedInCueMs}ms (raw=${plan.inCueMs}ms, rbDelay=${startDelayMs}ms) for ${plan.mode}")
    }

    private fun startTransition(plan: TransitionPlan, nextIdx: Int) {
        val d = decks ?: return
        val outIdx = activeDeckIdx
        val inIdx = 1 - activeDeckIdx

        mixOutDeckIdx = outIdx
        mixInDeckIdx = inIdx
        mixTargetNextIndex = nextIdx
        activeMixPlan = plan
        mixElapsedMs = 0.0
        handoffDispatched = false

        // Set initial DSP params before activating incoming deck so first sample is click-free
        val inSlot = mixer.decks[inIdx]
        inSlot.currentGain = 0f
        inSlot.setMixParams(
            gain = 0f,
            lowGain = if (plan.mode == TransitionMode.BEAT_MATCH_MIX || plan.mode == TransitionMode.BASS_SWAP_SHORT) 0.04f else 1f,
            highGain = 1f,
            sweepLpfHz = 20_000f,
            speed = plan.inStartSpeed.toDouble(),
        )
        inSlot.active = true
        d[inIdx].playWhenReady = true
        mixPhase = MixPhase.MIXING
        coordinator.updateMixingProgress(true, 0f, plan)
        Log.i(TAG, "Started ${plan.mode} mix: ${plan.summary}")
    }

    /**
     * Runs on [AutomixMixer]'s real-time audio thread every `10.67 ms` (`512` frames @ 48 kHz).
     * Drives sample-locked equal-power crossfade, bass-swap EQ, shared tempo ramp, and handoff.
     */
    private fun onMixerBlock(blockDurationMs: Double) {
        when (mixPhase) {
            MixPhase.NONE -> return
            MixPhase.MIXING -> {
                val plan = activeMixPlan ?: return
                mixElapsedMs += blockDurationMs
                val dur = plan.overlapMs.coerceAtLeast(1L).toDouble()
                val t = (mixElapsedMs / dur).coerceIn(0.0, 1.0)

                val outSlot = mixer.decks[mixOutDeckIdx]
                val inSlot = mixer.decks[mixInDeckIdx]

                // Equal-power cos/sin crossfade curve (constant perceived loudness)
                val outGain = cos(t * PI * 0.5).toFloat()
                val inGain = sin(t * PI * 0.5).toFloat()

                val swapT = (plan.bassSwapOffsetMs.toDouble() / dur).coerceIn(0.25, 0.75)
                val swapHalfWidth = 0.06 // ~450ms smooth crossover window centered on midpoint downbeat

                when (plan.mode) {
                    TransitionMode.BEAT_MATCH_MIX -> {
                        val outSpeed = 1.0 + (plan.outEndSpeed - 1.0) * t
                        val inSpeed = plan.inStartSpeed + (plan.inEndSpeed - plan.inStartSpeed) * t
                        val bassBlend = smoothstep(swapT - swapHalfWidth, swapT + swapHalfWidth, t).toFloat()
                        outSlot.setMixParams(outGain, lowGain = 1f - bassBlend, highGain = 1f, sweepLpfHz = 20_000f, speed = outSpeed)
                        inSlot.setMixParams(inGain, lowGain = 0.04f + 0.96f * bassBlend, highGain = 1f, sweepLpfHz = 20_000f, speed = inSpeed)
                    }
                    TransitionMode.BASS_SWAP_SHORT -> {
                        val inSpeed = plan.inStartSpeed + (1.0 - plan.inStartSpeed) * t
                        val bassBlend = smoothstep(swapT - 0.08, swapT + 0.08, t).toFloat()
                        outSlot.setMixParams(outGain, lowGain = 1f - bassBlend, highGain = 1f, sweepLpfHz = 20_000f, speed = 1.0)
                        inSlot.setMixParams(inGain, lowGain = 0.04f + 0.96f * bassBlend, highGain = 1f, sweepLpfHz = 20_000f, speed = inSpeed)
                    }
                    TransitionMode.FILTER_FADE -> {
                        // Gentle LPF sweep on outgoing deck (18kHz -> 700Hz)
                        val cutoff = (18_000.0 * Math.pow(700.0 / 18_000.0, t)).toFloat()
                        outSlot.setMixParams(outGain, lowGain = 1f, highGain = 1f, sweepLpfHz = cutoff, speed = 1.0)
                        inSlot.setMixParams(inGain, lowGain = 1f, highGain = 1f, sweepLpfHz = 20_000f, speed = 1.0)
                    }
                    TransitionMode.DROP_CUT -> {
                        val cut = smoothstep(swapT - 0.05, swapT + 0.05, t).toFloat()
                        val cutoff = (16_000.0 * (1.0 - 0.88 * cut)).toFloat().coerceAtLeast(600f)
                        outSlot.setMixParams(1f - cut, lowGain = 1f - cut, highGain = 1f, sweepLpfHz = cutoff, speed = 1.0)
                        inSlot.setMixParams(cut, lowGain = cut, highGain = 1f, sweepLpfHz = 20_000f, speed = 1.0)
                    }
                    TransitionMode.GAPLESS -> Unit
                }

                // Trigger logical UI/MediaSession/Pano handoff right on the bass-swap downbeat
                if (!handoffDispatched && mixElapsedMs >= plan.bassSwapOffsetMs) {
                    handoffDispatched = true
                    mainHandler.post { commitLogicalHandoffOnMainThread() }
                }

                if (mixElapsedMs >= dur) {
                    // Complete overlap
                    outSlot.deactivateAndReset()
                    if (plan.postEaseMs > 0L && kotlin.math.abs(plan.inEndSpeed - 1.0f) >= 0.003f) {
                        inSlot.setMixParams(1f, 1f, 1f, 20_000f, plan.inEndSpeed.toDouble())
                        postEaseDeckIdx = mixInDeckIdx
                        postEaseStartSpeed = plan.inEndSpeed.toDouble()
                        postEaseDurationMs = plan.postEaseMs.toDouble()
                        postEaseElapsedMs = 0.0
                        mixPhase = MixPhase.POST_EASE
                    } else {
                        inSlot.configureNeutral(isActive = true)
                        mixPhase = MixPhase.NONE
                    }
                    mainHandler.post { finishMixOnMainThread() }
                } else {
                    coordinator.updateMixingProgress(true, t.toFloat(), plan)
                }
            }
            MixPhase.POST_EASE -> {
                postEaseElapsedMs += blockDurationMs
                val t = (postEaseElapsedMs / postEaseDurationMs.coerceAtLeast(1.0)).coerceIn(0.0, 1.0)
                val easedSpeed = postEaseStartSpeed + (1.0 - postEaseStartSpeed) * t
                val slot = mixer.decks[postEaseDeckIdx]
                slot.setMixParams(1f, 1f, 1f, 20_000f, easedSpeed)
                if (t >= 1.0) {
                    slot.configureNeutral(isActive = true)
                    mixPhase = MixPhase.NONE
                }
            }
        }
    }

    private fun commitLogicalHandoffOnMainThread() {
        val targetIdx = mixTargetNextIndex
        if (targetIdx !in playlist.indices) return
        activeDeckIdx = mixInDeckIdx
        currentIndex = targetIdx
        preloadedNextIdx = -1
        preloadedPlan = null
        playbackState = decks?.get(activeDeckIdx)?.playbackState ?: Player.STATE_READY
        onStateChanged()
    }

    private fun finishMixOnMainThread() {
        if (!handoffDispatched) {
            handoffDispatched = true
            commitLogicalHandoffOnMainThread()
        }
        val oldDeck = decks?.get(mixOutDeckIdx)
        oldDeck?.stop()
        oldDeck?.clearMediaItems()
        activeMixPlan = null
        coordinator.updateMixingProgress(false, 0f, null)
        onStateChanged()
    }

    private fun abortMixAndPreload(silentFade: Boolean) {
        if (mixPhase != MixPhase.NONE) {
            mixPhase = MixPhase.NONE
            activeMixPlan = null
            coordinator.updateMixingProgress(false, 0f, null)
        }
        clearPreloadedStandby()
        if (!silentFade) {
            decks?.forEach {
                it.stop()
                it.clearMediaItems()
            }
            mixer.decks[0].deactivateAndReset()
            mixer.decks[1].deactivateAndReset()
        }
    }

    private fun clearPreloadedStandby() {
        if (preloadedNextIdx >= 0) {
            val standby = 1 - activeDeckIdx
            decks?.get(standby)?.stop()
            decks?.get(standby)?.clearMediaItems()
            mixer.decks[standby].deactivateAndReset()
            preloadedNextIdx = -1
            preloadedPlan = null
        }
    }

    private fun invalidateStandbyIfNextChanged() {
        if (preloadedNextIdx < 0) return
        val expected = resolveNextIndex()
        if (expected != preloadedNextIdx) {
            clearPreloadedStandby()
        }
    }

    private fun resolveNextIndex(): Int? {
        if (playlist.isEmpty()) return null
        return when {
            currentIndex + 1 < playlist.size -> currentIndex + 1
            repeatMode == Player.REPEAT_MODE_ALL && playlist.size > 1 -> 0
            else -> null
        }
    }

    private fun smoothstep(edge0: Double, edge1: Double, x: Double): Double {
        if (edge1 <= edge0) return if (x >= edge1) 1.0 else 0.0
        val u = ((x - edge0) / (edge1 - edge0)).coerceIn(0.0, 1.0)
        return u * u * (3.0 - 2.0 * u)
    }

    companion object {
        private const val TAG = "ClearMusicEngine"
    }
}
