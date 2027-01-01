package dev.clearmusic.core.player

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Standard Media3 [SimpleBasePlayer] facade wrapping [AutomixEngine] so `MediaSession`,
 * lock-screen notifications, Bluetooth AVRCP controls, Pano Scrobbler, and [PlaybackController]
 * interact with a clean, single logical player while dual-deck Automix runs transparently underneath.
 */
@OptIn(UnstableApi::class)
class AutomixSessionPlayer(
    private val engine: AutomixEngine,
    private val audioAttributes: AudioAttributes,
    private val onRequestFocus: (play: Boolean) -> Boolean,
    private val onAbandonFocus: () -> Unit,
) : SimpleBasePlayer(Looper.getMainLooper()) {

    fun notifyEngineStateChanged() {
        invalidateState()
    }

    override fun getState(): State {
        val entries = engine.entries
        val curIdx = if (entries.isEmpty()) C.INDEX_UNSET else engine.currentIndex.coerceIn(0, entries.lastIndex)
        val curDurMs = engine.currentDurationMs()

        val playlistData = entries.mapIndexed { idx, entry ->
            val metaDurMs = entry.item.mediaMetadata.durationMs ?: 0L
            val durMs = if (idx == curIdx && curDurMs > 0L) curDurMs else metaDurMs
            val durUs = if (durMs > 0L) durMs * 1000L else C.TIME_UNSET
            MediaItemData.Builder(entry.uid)
                .setMediaItem(entry.item)
                .setMediaMetadata(entry.item.mediaMetadata)
                .setDurationUs(durUs)
                .setIsSeekable(true)
                .build()
        }

        val posSupplier = PositionSupplier {
            engine.currentPositionMs()
        }

        val commands = Player.Commands.Builder()
            .addAll(
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_PREPARE,
                Player.COMMAND_STOP,
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
                Player.COMMAND_SEEK_TO_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SET_REPEAT_MODE,
                Player.COMMAND_SET_SHUFFLE_MODE,
                Player.COMMAND_SET_MEDIA_ITEM,
                Player.COMMAND_CHANGE_MEDIA_ITEMS,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_TIMELINE,
                Player.COMMAND_GET_METADATA,
                Player.COMMAND_SET_VOLUME,
                Player.COMMAND_RELEASE,
            )
            .build()

        val builder = State.Builder()
            .setAvailableCommands(commands)
            .setPlayWhenReady(engine.playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(engine.playbackState)
            .setPlayerError(engine.playerError)
            .setRepeatMode(engine.repeatMode)
            .setShuffleModeEnabled(false)
            .setAudioAttributes(audioAttributes)
            .setVolume(engine.volume)
            .setPlaylist(playlistData)
            .setContentPositionMs(posSupplier)

        if (curIdx != C.INDEX_UNSET) {
            builder.setCurrentMediaItemIndex(curIdx)
        }
        return builder.build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (playWhenReady) {
            if (!onRequestFocus(true)) return Futures.immediateVoidFuture()
        } else {
            onAbandonFocus()
        }
        engine.setPlayWhenReady(playWhenReady)
        return Futures.immediateVoidFuture()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        engine.prepare()
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        onAbandonFocus()
        engine.stop()
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> {
        onAbandonFocus()
        engine.release()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        engine.setRepeatMode(repeatMode)
        return Futures.immediateVoidFuture()
    }

    override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> =
        Futures.immediateVoidFuture()

    @Deprecated("Deprecated in SimpleBasePlayer")
    override fun handleSetVolume(volume: Float): ListenableFuture<*> {
        engine.setVolume(volume)
        return Futures.immediateVoidFuture()
    }

    override fun handleSetMediaItems(
        mediaItems: MutableList<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<*> {
        val safeIdx = if (startIndex == C.INDEX_UNSET) 0 else startIndex
        val safePos = if (startPositionMs == C.TIME_UNSET) 0L else startPositionMs
        engine.setMediaItems(mediaItems, safeIdx, safePos)
        return Futures.immediateVoidFuture()
    }

    override fun handleAddMediaItems(index: Int, mediaItems: MutableList<MediaItem>): ListenableFuture<*> {
        engine.addMediaItems(index, mediaItems)
        return Futures.immediateVoidFuture()
    }

    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
        engine.removeMediaItems(fromIndex, toIndex)
        return Futures.immediateVoidFuture()
    }

    override fun handleMoveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int): ListenableFuture<*> {
        engine.moveMediaItems(fromIndex, toIndex, newIndex)
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        val safeIdx = if (mediaItemIndex == C.INDEX_UNSET) engine.currentIndex else mediaItemIndex
        val safePos = if (positionMs == C.TIME_UNSET) 0L else positionMs
        engine.seekTo(safeIdx, safePos)
        return Futures.immediateVoidFuture()
    }
}
