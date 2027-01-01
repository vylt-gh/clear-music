package dev.clearmusic.core.player

import android.content.ComponentName
import android.content.Context
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import dev.clearmusic.core.automix.AutomixCoordinator
import dev.clearmusic.core.data.MusicRepository
import dev.clearmusic.core.data.QueueState
import dev.clearmusic.core.data.QueueStore
import dev.clearmusic.core.data.RepeatMode
import dev.clearmusic.core.data.SettingsStore
import dev.clearmusic.core.data.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * UI-facing playback controller bridging [PlaybackService] (`MediaController`), [QueueState],
 * [QueueStore], and [AutomixCoordinator].
 *
 * High-frequency position/progress emissions live in dedicated [StateFlow]s so progress ticks
 * never trigger full-screen Compose recompositions.
 */
class PlaybackController(
    private val context: Context,
    private val musicRepository: MusicRepository,
    private val queueStore: QueueStore,
    private val settingsStore: SettingsStore,
    private val automixCoordinator: AutomixCoordinator,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val persistDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val persistScope = CoroutineScope(SupervisorJob() + persistDispatcher)

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var pendingRestoreSeekMs: Long = 0L
    private var pendingPushWhenConnected = false
    private var pendingPlayWhenConnected = false
    private var seekSuppressUntilMs: Long = 0L
    private val persistGen = AtomicLong(0L)
    private val persistWriteLock = Any()
    private var restoredFromDisk = false
    private var highFreqLyricsMode = false
    private var tickerJob: Job? = null

    private val _queueRestored = MutableStateFlow(false)
    val queueRestored: StateFlow<Boolean> = _queueRestored.asStateFlow()

    private val _queueState = MutableStateFlow(QueueState())
    val queueState: StateFlow<QueueState> = _queueState.asStateFlow()

    private val _queueTracks = MutableStateFlow<List<Track>>(emptyList())
    val queueTracks: StateFlow<List<Track>> = _queueTracks.asStateFlow()

    private val _currentTrack = MutableStateFlow<Track?>(null)
    val currentTrack: StateFlow<Track?> = _currentTrack.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    private val _progress = MutableStateFlow(0f)
    val progress: StateFlow<Float> = _progress.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private fun currentPlaybackPosMs(): Long =
        controller?.takeIf { it.mediaItemCount > 0 }?.currentPosition?.coerceAtLeast(0L) ?: _positionMs.value

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _isPlaying.value = isPlaying
            updateTicker()
            if (!isPlaying) {
                persistCurrentPosition(currentPlaybackPosMs())
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            _lastError.value = null
            syncIndexFromPlayer()
            if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) {
                persistCurrentPosition(currentPlaybackPosMs())
            }
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            val mapped = repeatMode.fromMedia3RepeatMode()
            if (_queueState.value.repeatMode != mapped) {
                _queueState.value = _queueState.value.copy(repeatMode = mapped)
                persistCurrentPosition(currentPlaybackPosMs())
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.e("ClearMusic", "Playback error (${error.errorCodeName}): ${error.message}", error)
            _lastError.value = error.localizedMessage ?: error.errorCodeName
            _isPlaying.value = false
            updateTicker()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val p = controller ?: return
            val dur = p.duration.takeIf { it > 0L } ?: _currentTrack.value?.durationMs ?: 0L
            _durationMs.value = dur
            if (p.mediaItemCount > 0) {
                updatePositionSnapshot(p.currentPosition, dur)
            }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK ||
                reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT
            ) {
                // Bypass updateTicker's small backward-jitter clamp for explicit external seeks
                updatePositionSnapshot(newPosition.positionMs, _durationMs.value)
            }
        }
    }

    init {
        scope.launch {
            musicRepository.tracks.collect { allTracks ->
                if (allTracks.isNotEmpty() && !restoredFromDisk) {
                    restoredFromDisk = true
                    restoreSavedQueue(allTracks)
                } else if (restoredFromDisk) {
                    reconcileQueueWithLibrary(allTracks)
                }
            }
        }
        scope.launch {
            combine(
                _queueState,
                _queueTracks,
                settingsStore.settings,
                automixCoordinator.analyzer.modelManager.states,
            ) { state, tracks, settings, _ ->
                Triple(state, tracks, settings)
            }.collect { (state, tracks, settings) ->
                val cur = tracks.getOrNull(state.currentIndex)
                val nextIdx = when {
                    state.currentIndex + 1 < tracks.size -> state.currentIndex + 1
                    state.repeatMode == RepeatMode.ALL && tracks.size > 1 -> 0
                    else -> -1
                }
                val nextTrack = if (nextIdx in tracks.indices) tracks[nextIdx] else null
                automixCoordinator.onQueueOrSettingsChanged(cur, nextTrack, state.repeatMode, settings)
            }
        }
    }

    fun connect() {
        if (controllerFuture != null) return
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val future = MediaController.Builder(context, token)
            .setListener(object : MediaController.Listener {
                override fun onDisconnected(c: MediaController) {
                    if (controller === c) {
                        controller = null
                        controllerFuture = null
                        _isPlaying.value = false
                        updateTicker()
                    }
                }
            })
            .buildAsync()
        controllerFuture = future
        future.addListener(
            {
                runCatching {
                    val mc = future.get()
                    controller = mc
                    mc.addListener(playerListener)
                    syncWithConnectedController(mc)
                }.onFailure { err ->
                    Log.e("ClearMusic", "Failed to connect MediaController", err)
                    controllerFuture = null
                }
            },
            ContextCompat.getMainExecutor(context),
        )
    }

    fun setHighFrequencyLyricsMode(enabled: Boolean) {
        if (highFreqLyricsMode == enabled) return
        highFreqLyricsMode = enabled
        updateTicker()
    }

    fun playTracks(tracks: List<Track>, startIndex: Int, shuffle: Boolean = _queueState.value.shuffleEnabled) {
        if (tracks.isEmpty()) return
        val ids = tracks.map { it.id }
        val next = _queueState.value.setQueue(ids, startIndex, shuffle = shuffle)
        applyQueueState(next, seekPositionMs = 0L, playImmediately = true)
    }

    fun togglePlayPause() {
        val mc = controller
        if (mc == null) {
            connect()
            return
        }
        if (mc.mediaItemCount == 0 && _queueTracks.value.isNotEmpty()) {
            pushQueueToPlayer(mc, _queueState.value, _positionMs.value, playImmediately = true)
            return
        }
        if (mc.isPlaying) {
            mc.pause()
        } else {
            when (mc.playbackState) {
                Player.STATE_IDLE -> mc.prepare()
                Player.STATE_ENDED -> mc.seekTo(mc.currentMediaItemIndex.coerceAtLeast(0), 0L)
            }
            mc.play()
        }
    }

    fun next() {
        val mc = controller
        if (mc == null) {
            connect()
            return
        }
        if (mc.mediaItemCount == 0) {
            val size = _queueTracks.value.size
            if (size > 0) {
                val curIdx = _queueState.value.currentIndex
                val nextIdx = when {
                    curIdx + 1 < size -> curIdx + 1
                    _queueState.value.repeatMode == RepeatMode.ALL -> 0
                    else -> return
                }
                jumpToQueueIndex(nextIdx)
            }
            return
        }
        if (mc.hasNextMediaItem()) {
            mc.seekToNextMediaItem()
            if (!mc.isPlaying) mc.play()
        } else if (_queueState.value.repeatMode == RepeatMode.ALL && mc.mediaItemCount > 0) {
            mc.seekTo(0, 0L)
            mc.play()
        }
    }

    fun previous() {
        val mc = controller
        if (mc == null) {
            connect()
            return
        }
        if (mc.mediaItemCount == 0) {
            val size = _queueTracks.value.size
            if (size > 0) {
                if (_positionMs.value > 3_500L) {
                    seekTo(0L)
                    return
                }
                val curIdx = _queueState.value.currentIndex
                val prevIdx = when {
                    curIdx - 1 >= 0 -> curIdx - 1
                    _queueState.value.repeatMode == RepeatMode.ALL -> size - 1
                    else -> {
                        seekTo(0L)
                        return
                    }
                }
                jumpToQueueIndex(prevIdx)
            }
            return
        }
        if (mc.currentPosition > 3_500L) {
            seekSuppressUntilMs = android.os.SystemClock.elapsedRealtime() + 800L
            mc.seekTo(0L)
            updatePositionSnapshot(0L, _durationMs.value)
        } else if (mc.hasPreviousMediaItem()) {
            mc.seekToPreviousMediaItem()
            if (!mc.isPlaying) mc.play()
        } else if (_queueState.value.repeatMode == RepeatMode.ALL && mc.mediaItemCount > 1) {
            mc.seekTo(mc.mediaItemCount - 1, 0L)
            mc.play()
        } else {
            seekSuppressUntilMs = android.os.SystemClock.elapsedRealtime() + 800L
            mc.seekTo(0L)
            updatePositionSnapshot(0L, _durationMs.value)
        }
    }

    /** Always skips to the previous track in the queue (used by pill swipe-right carousel). */
    fun skipToPrevious() {
        val mc = controller
        if (mc == null) {
            connect()
            return
        }
        if (mc.mediaItemCount == 0) {
            val size = _queueTracks.value.size
            if (size > 0) {
                val curIdx = _queueState.value.currentIndex
                val prevIdx = when {
                    curIdx - 1 >= 0 -> curIdx - 1
                    _queueState.value.repeatMode == RepeatMode.ALL && size > 1 -> size - 1
                    else -> 0
                }
                jumpToQueueIndex(prevIdx)
            }
            return
        }
        if (mc.hasPreviousMediaItem()) {
            mc.seekToPreviousMediaItem()
            if (!mc.isPlaying) mc.play()
        } else if (_queueState.value.repeatMode == RepeatMode.ALL && mc.mediaItemCount > 1) {
            mc.seekTo(mc.mediaItemCount - 1, 0L)
            mc.play()
        } else {
            seekSuppressUntilMs = android.os.SystemClock.elapsedRealtime() + 800L
            mc.seekTo(0L)
            updatePositionSnapshot(0L, _durationMs.value)
        }
    }

    fun seekTo(positionMs: Long) {
        val dur = _durationMs.value
        if (dur <= 0L) return
        val clamped = positionMs.coerceIn(0L, dur)
        seekSuppressUntilMs = android.os.SystemClock.elapsedRealtime() + 800L
        val mc = controller
        if (mc == null) {
            if (pendingPushWhenConnected) pendingRestoreSeekMs = clamped
        } else if (mc.mediaItemCount == 0 && _queueTracks.value.isNotEmpty()) {
            pushQueueToPlayer(mc, _queueState.value, clamped, playImmediately = false)
        } else {
            mc.seekTo(clamped)
        }
        updatePositionSnapshot(clamped, dur)
        persistCurrentPosition(clamped)
    }

    fun toggleShuffle() {
        val next = _queueState.value.toggleShuffle()
        val pos = currentPlaybackPosMs()
        val wasPlaying = controller?.playWhenReady == true
        applyQueueState(next, seekPositionMs = pos, playImmediately = wasPlaying)
    }

    fun cycleRepeatMode() {
        val next = _queueState.value.cycleRepeatMode()
        _queueState.value = next
        controller?.repeatMode = next.repeatMode.toMedia3RepeatMode()
        persistCurrentPosition(currentPlaybackPosMs())
    }

    fun jumpToQueueIndex(index: Int) {
        val next = _queueState.value.jumpTo(index)
        _queueState.value = next
        refreshDerivedTrackList(next)
        val mc = controller
        if (mc == null) {
            pendingRestoreSeekMs = 0L
            pendingPushWhenConnected = true
            pendingPlayWhenConnected = true
            connect()
        } else if (index in 0 until mc.mediaItemCount) {
            mc.seekTo(index, 0L)
            if (mc.playbackState == Player.STATE_IDLE) mc.prepare()
            mc.play()
        } else {
            pushQueueToPlayer(mc, next, 0L, playImmediately = true)
        }
        persistCurrentPosition(0L)
    }

    fun playNext(track: Track) {
        val wasEmpty = _queueState.value.isEmpty
        val next = _queueState.value.playNext(track.id)
        if (wasEmpty) {
            applyQueueState(next, seekPositionMs = 0L, playImmediately = true)
            return
        }
        _queueState.value = next
        refreshDerivedTrackList(next)
        val mc = controller
        if (mc != null && mc.mediaItemCount > 0) {
            val insertIdx = (_queueState.value.currentIndex + 1).coerceIn(0, mc.mediaItemCount)
            mc.addMediaItem(insertIdx, track.toMediaItem())
        }
        persistCurrentPosition(currentPlaybackPosMs())
    }

    fun addToQueue(track: Track) {
        val wasEmpty = _queueState.value.isEmpty
        val next = _queueState.value.addToQueue(track.id)
        if (wasEmpty) {
            applyQueueState(next, seekPositionMs = 0L, playImmediately = true)
            return
        }
        _queueState.value = next
        refreshDerivedTrackList(next)
        controller?.takeIf { it.mediaItemCount > 0 }?.addMediaItem(track.toMediaItem())
        persistCurrentPosition(currentPlaybackPosMs())
    }

    fun removeFromQueue(index: Int) {
        val prevCurId = _queueState.value.currentTrackId
        val prevCurIdx = _queueState.value.currentIndex
        val next = _queueState.value.removeAt(index)
        _queueState.value = next
        refreshDerivedTrackList(next)
        val mc = controller
        val lazyMode = mc == null || mc.mediaItemCount == 0
        val curRemovedOrChanged = index == prevCurIdx || next.currentTrackId != prevCurId
        val persistPos = if (next.isEmpty) {
            _durationMs.value = 0L
            pendingRestoreSeekMs = 0L
            updatePositionSnapshot(0L, 0L)
            0L
        } else if (curRemovedOrChanged) {
            if (lazyMode) {
                val newDur = _currentTrack.value?.durationMs ?: 0L
                _durationMs.value = newDur
                pendingRestoreSeekMs = 0L
                updatePositionSnapshot(0L, newDur)
            }
            0L
        } else {
            currentPlaybackPosMs()
        }
        if (mc != null && index in 0 until mc.mediaItemCount) {
            mc.removeMediaItem(index)
        }
        persistCurrentPosition(persistPos)
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        val next = _queueState.value.move(fromIndex, toIndex)
        if (next == _queueState.value) return
        _queueState.value = next
        refreshDerivedTrackList(next)
        val mc = controller
        if (mc != null && fromIndex in 0 until mc.mediaItemCount && toIndex in 0 until mc.mediaItemCount) {
            mc.moveMediaItem(fromIndex, toIndex)
        }
        persistCurrentPosition(currentPlaybackPosMs())
    }

    fun clearUpcoming() {
        val next = _queueState.value.clearUpcoming()
        val mc = controller
        if (mc != null && mc.mediaItemCount > 0) {
            val mcCur = mc.currentMediaItemIndex
            if (mcCur in 0 until mc.mediaItemCount) {
                // Remove upcoming & preceding items in place so current track audio stays uninterrupted
                if (mcCur + 1 < mc.mediaItemCount) {
                    mc.removeMediaItems(mcCur + 1, mc.mediaItemCount)
                }
                if (mcCur > 0) {
                    mc.removeMediaItems(0, mcCur)
                }
                _queueState.value = next
                refreshDerivedTrackList(next)
                persistCurrentPosition(mc.currentPosition)
                return
            }
        }
        val pos = currentPlaybackPosMs()
        val wasPlaying = controller?.playWhenReady == true
        applyQueueState(next, seekPositionMs = pos, playImmediately = wasPlaying)
    }

    fun persistCurrentPosition(positionMs: Long, sync: Boolean = false) {
        val snapshot = _queueState.value
        val gen = persistGen.incrementAndGet()
        if (sync) {
            synchronized(persistWriteLock) {
                if (persistGen.get() == gen) {
                    queueStore.save(snapshot, positionMs)
                }
            }
        } else {
            persistScope.launch {
                synchronized(persistWriteLock) {
                    if (persistGen.get() == gen) {
                        queueStore.save(snapshot, positionMs)
                    }
                }
            }
        }
    }

    private fun restoreSavedQueue(allTracks: List<Track>) {
        val saved = queueStore.load()
        if (saved == null) {
            _queueRestored.value = true
            return
        }
        val byId = allTracks.associateBy { it.id }
        val pruned = saved.state.pruneMissing(byId.keys)
        if (pruned.isEmpty) {
            _queueRestored.value = true
            return
        }

        val initialPos = if (pruned.currentTrackId == saved.state.currentTrackId) saved.positionMs else 0L
        _queueState.value = pruned
        pendingRestoreSeekMs = initialPos
        refreshDerivedTrackList(pruned)

        val current = _currentTrack.value
        if (current != null) {
            val dur = current.durationMs.coerceAtLeast(1L)
            val restoredPos = initialPos.coerceIn(0L, dur)
            _durationMs.value = dur
            updatePositionSnapshot(restoredPos, dur)
        }

        // Do NOT push 155 items + ExoPlayer.prepare() synchronously on cold boot if paused;
        // togglePlayPause() / next() / previous() push lazily when playback is actually requested.
        val mc = controller
        if (mc != null && mc.mediaItemCount == 0 && _isPlaying.value) {
            pushQueueToPlayer(mc, pruned, initialPos, playImmediately = true)
        }
        _queueRestored.value = true
    }

    private fun reconcileQueueWithLibrary(allTracks: List<Track>) {
        if (_queueState.value.isEmpty) return
        // Avoid destructively wiping persisted queue_state.json on a temporarily empty library
        // (e.g. revoked permission or overly restrictive folder filter).
        if (allTracks.isEmpty()) return
        val validIds = allTracks.mapTo(HashSet(allTracks.size)) { it.id }
        val prevCurId = _queueState.value.currentTrackId
        val pruned = _queueState.value.pruneMissing(validIds)
        if (pruned != _queueState.value) {
            _queueState.value = pruned
            refreshDerivedTrackList(pruned)
            val mc = controller
            val lazyMode = mc == null || mc.mediaItemCount == 0
            val removingActiveItem = mc != null && mc.mediaItemCount > 0 &&
                mc.currentMediaItemIndex in 0 until mc.mediaItemCount &&
                (mc.getMediaItemAt(mc.currentMediaItemIndex).mediaId.toLongOrNull() !in validIds)
            val persistPos = if (pruned.isEmpty) {
                _durationMs.value = 0L
                pendingRestoreSeekMs = 0L
                updatePositionSnapshot(0L, 0L)
                0L
            } else if (pruned.currentTrackId != prevCurId || removingActiveItem) {
                if (lazyMode) {
                    val newDur = _currentTrack.value?.durationMs ?: 0L
                    _durationMs.value = newDur
                    pendingRestoreSeekMs = 0L
                    updatePositionSnapshot(0L, newDur)
                }
                0L
            } else {
                currentPlaybackPosMs()
            }
            if (mc != null && mc.mediaItemCount > 0) {
                if (pruned.isEmpty) {
                    mc.clearMediaItems()
                } else {
                    for (i in mc.mediaItemCount - 1 downTo 0) {
                        val id = mc.getMediaItemAt(i).mediaId.toLongOrNull()
                        if (id == null || id !in validIds) {
                            mc.removeMediaItem(i)
                        }
                    }
                }
            }
            persistCurrentPosition(persistPos)
        } else {
            refreshDerivedTrackList(pruned)
        }
    }

    private fun syncWithConnectedController(mc: MediaController) {
        if (mc.mediaItemCount > 0) {
            // Re-attach to already-running background service session without overwriting from disk
            restoredFromDisk = true
            pendingPushWhenConnected = false
            pendingPlayWhenConnected = false
            _queueRestored.value = true
            val ids = List(mc.mediaItemCount) { i ->
                mc.getMediaItemAt(i).mediaId.toLongOrNull() ?: -1L
            }.filter { it >= 0L }
            if (ids.isNotEmpty()) {
                val idx = mc.currentMediaItemIndex.coerceIn(0, ids.lastIndex)
                val existing = _queueState.value
                val savedState = if (existing.originalIds.isEmpty()) queueStore.load()?.state else null
                val matchesSaved = savedState != null && savedState.activeIds == ids
                val synced = existing.copy(
                    originalIds = when {
                        existing.activeIds == ids && existing.originalIds.size == ids.size -> existing.originalIds
                        matchesSaved -> savedState.originalIds
                        else -> ids
                    },
                    activeIds = ids,
                    currentIndex = idx,
                    shuffleEnabled = if (matchesSaved) savedState.shuffleEnabled else existing.shuffleEnabled,
                    repeatMode = mc.repeatMode.fromMedia3RepeatMode(),
                )
                _queueState.value = synced
                refreshDerivedTrackList(synced)
                _isPlaying.value = mc.isPlaying
                val dur = mc.duration.takeIf { it > 0L } ?: _currentTrack.value?.durationMs ?: 0L
                _durationMs.value = dur
                updatePositionSnapshot(mc.currentPosition, dur)
                updateTicker()
            }
        } else if (!_queueState.value.isEmpty && (pendingPushWhenConnected || _isPlaying.value)) {
            val shouldPlay = pendingPlayWhenConnected || _isPlaying.value
            pendingPushWhenConnected = false
            pendingPlayWhenConnected = false
            pushQueueToPlayer(mc, _queueState.value, pendingRestoreSeekMs, playImmediately = shouldPlay)
        }
    }

    private fun applyQueueState(next: QueueState, seekPositionMs: Long, playImmediately: Boolean) {
        _queueState.value = next
        refreshDerivedTrackList(next)
        val cur = _currentTrack.value
        val dur = cur?.durationMs ?: 0L
        _durationMs.value = dur
        updatePositionSnapshot(seekPositionMs, dur)
        persistCurrentPosition(seekPositionMs)

        val mc = controller
        if (mc != null) {
            pendingPushWhenConnected = false
            pendingPlayWhenConnected = false
            pushQueueToPlayer(mc, next, seekPositionMs, playImmediately)
        } else {
            pendingRestoreSeekMs = seekPositionMs
            pendingPushWhenConnected = true
            pendingPlayWhenConnected = playImmediately
            connect()
        }
    }

    private fun pushQueueToPlayer(
        mc: MediaController,
        state: QueueState,
        seekPositionMs: Long,
        playImmediately: Boolean,
    ) {
        val byId = musicRepository.tracks.value.associateBy { it.id }
        val items = state.activeIds.mapNotNull { byId[it]?.toMediaItem() }
        if (items.isEmpty()) {
            mc.clearMediaItems()
            return
        }
        val safeIdx = state.currentIndex.coerceIn(0, items.lastIndex)
        mc.repeatMode = state.repeatMode.toMedia3RepeatMode()
        mc.shuffleModeEnabled = false // Managed deterministically by QueueState
        mc.setMediaItems(items, safeIdx, seekPositionMs.coerceAtLeast(0L))
        mc.prepare()
        if (playImmediately) {
            mc.play()
        } else {
            mc.pause()
        }
        updateTicker()
    }

    private fun syncIndexFromPlayer() {
        val mc = controller ?: return
        val idx = mc.currentMediaItemIndex
        val state = _queueState.value
        if (idx in state.activeIds.indices && idx != state.currentIndex) {
            val next = state.copy(currentIndex = idx)
            _queueState.value = next
            refreshDerivedTrackList(next)
        }
        val dur = mc.duration.takeIf { it > 0L } ?: _currentTrack.value?.durationMs ?: 0L
        _durationMs.value = dur
        updatePositionSnapshot(mc.currentPosition, dur)
    }

    private fun refreshDerivedTrackList(state: QueueState) {
        val byId = musicRepository.tracks.value.associateBy { it.id }
        val resolved = state.activeIds.mapNotNull { byId[it] }
        _queueTracks.value = resolved
        val curId = state.currentTrackId
        _currentTrack.value = curId?.let { byId[it] }
    }

    private fun updateTicker() {
        tickerJob?.cancel()
        if (!_isPlaying.value) return
        tickerJob = scope.launch {
            while (isActive) {
                val mc = controller
                if (mc != null && mc.isPlaying) {
                    if (android.os.SystemClock.elapsedRealtime() >= seekSuppressUntilMs) {
                        val rawPos = mc.currentPosition.coerceAtLeast(0L)
                        val prevPos = _positionMs.value
                        // Clamp small backward MediaController/AudioTrack IPC jitter during continuous
                        // playback; explicit seeks/skips bypass this ticker via updatePositionSnapshot().
                        val pos = if (rawPos < prevPos && (prevPos - rawPos) < 1_200L) prevPos else rawPos
                        val dur = mc.duration.takeIf { it > 0L } ?: _currentTrack.value?.durationMs ?: 0L
                        _durationMs.value = dur
                        updatePositionSnapshot(pos, dur)
                    }
                }
                delay(if (highFreqLyricsMode) 60L else 200L)
            }
        }
    }

    private fun updatePositionSnapshot(posMs: Long, durMs: Long) {
        val safePos = posMs.coerceAtLeast(0L)
        _positionMs.value = safePos
        _progress.value = if (durMs > 0L) (safePos.toFloat() / durMs.toFloat()).coerceIn(0f, 1f) else 0f
    }

    private fun Track.toMediaItem(): MediaItem {
        val metaBuilder = MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(displayArtist)
            .setAlbumTitle(album)
            .setDurationMs(durationMs.coerceAtLeast(0L))
        if (albumArtUri.isNotBlank()) {
            metaBuilder.setArtworkUri(albumArtUri.toUri())
        }
        return MediaItem.Builder()
            .setMediaId(id.toString())
            .setUri(contentUri.toUri())
            .setMediaMetadata(metaBuilder.build())
            .build()
    }

    private fun RepeatMode.toMedia3RepeatMode(): Int = when (this) {
        RepeatMode.OFF -> Player.REPEAT_MODE_OFF
        RepeatMode.ALL -> Player.REPEAT_MODE_ALL
        RepeatMode.ONE -> Player.REPEAT_MODE_ONE
    }

    private fun Int.fromMedia3RepeatMode(): RepeatMode = when (this) {
        Player.REPEAT_MODE_ONE -> RepeatMode.ONE
        Player.REPEAT_MODE_ALL -> RepeatMode.ALL
        else -> RepeatMode.OFF
    }
}
