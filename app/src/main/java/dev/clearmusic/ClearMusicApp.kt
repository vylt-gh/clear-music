package dev.clearmusic

import android.app.Application
import dev.clearmusic.core.data.AlbumArtLoader
import dev.clearmusic.core.data.LocalMediaStoreRepo
import dev.clearmusic.core.data.LyricsRepository
import dev.clearmusic.core.data.MusicRepository
import dev.clearmusic.core.data.QueueStore
import dev.clearmusic.core.data.SettingsStore
import dev.clearmusic.core.player.PlaybackController
import java.io.File

class ClearMusicApp : Application() {

    lateinit var settingsStore: SettingsStore
        private set
    lateinit var musicRepository: MusicRepository
        private set
    lateinit var albumArtLoader: AlbumArtLoader
        private set
    lateinit var queueStore: QueueStore
        private set
    lateinit var lyricsRepository: LyricsRepository
        private set
    lateinit var playbackController: PlaybackController
        private set

    override fun onCreate() {
        super.onCreate()
        settingsStore = SettingsStore(this)
        musicRepository = LocalMediaStoreRepo(this, settingsStore)
        albumArtLoader = AlbumArtLoader(this)
        queueStore = QueueStore(File(filesDir, "queue_state.json"))
        lyricsRepository = LyricsRepository(this, settingsStore)
        cleanupLegacyAutomixFiles()
        playbackController = PlaybackController(
            context = this,
            musicRepository = musicRepository,
            queueStore = queueStore,
        )
    }

    private fun cleanupLegacyAutomixFiles() {
        val dir = File(filesDir, "automix")
        if (!dir.exists()) return
        Thread({
            runCatching { dir.deleteRecursively() }
        }, "clearmusic-automix-cleanup").apply {
            isDaemon = true
            start()
        }
    }
}
