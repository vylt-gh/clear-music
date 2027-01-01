package dev.clearmusic

import android.app.Application
import android.content.ComponentCallbacks2
import dev.clearmusic.core.automix.AutomixCoordinator
import dev.clearmusic.core.automix.AutomixModelManager
import dev.clearmusic.core.automix.TrackAnalysisCache
import dev.clearmusic.core.automix.TrackAnalyzer
import dev.clearmusic.core.data.AlbumArtLoader
import dev.clearmusic.core.data.LocalMediaStoreRepo
import dev.clearmusic.core.data.LyricsRepository
import dev.clearmusic.core.data.MusicRepository
import dev.clearmusic.core.data.QueueStore
import dev.clearmusic.core.data.SettingsStore
import dev.clearmusic.core.player.PlaybackController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

class ClearMusicApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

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
    lateinit var automixModelManager: AutomixModelManager
        private set
    lateinit var automixCoordinator: AutomixCoordinator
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
        automixModelManager = AutomixModelManager(this)
        val analysisCache = TrackAnalysisCache(File(filesDir, "automix/cache"))
        val trackAnalyzer = TrackAnalyzer(this, automixModelManager, analysisCache)
        automixCoordinator = AutomixCoordinator(trackAnalyzer, settingsStore)
        playbackController = PlaybackController(
            context = this,
            musicRepository = musicRepository,
            queueStore = queueStore,
            settingsStore = settingsStore,
            automixCoordinator = automixCoordinator,
        )
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            appScope.launch {
                automixCoordinator.releaseModels()
            }
        }
    }
}
