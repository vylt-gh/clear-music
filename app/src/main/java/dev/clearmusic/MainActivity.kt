package dev.clearmusic

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.view.RoundedCorner
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dev.clearmusic.core.data.Album
import dev.clearmusic.core.data.AppTheme
import dev.clearmusic.core.data.Artist
import dev.clearmusic.core.data.LyricsDoc
import dev.clearmusic.core.data.MusicSettings
import dev.clearmusic.core.data.Track
import dev.clearmusic.core.theme.ClearMusicTheme
import dev.clearmusic.core.theme.LivingBackground
import dev.clearmusic.core.theme.VibrantPaletteSeed
import dev.clearmusic.core.theme.rememberLivingMotionState
import dev.clearmusic.feature.chrome.MusicChromeOverlay
import dev.clearmusic.feature.chrome.MusicTab
import dev.clearmusic.feature.library.AlbumsScreen
import dev.clearmusic.feature.library.ArtistsScreen
import dev.clearmusic.feature.library.TracksScreen
import dev.clearmusic.feature.lyrics.LyricsScreen
import dev.clearmusic.feature.lyrics.rememberSmoothPositionMs
import dev.clearmusic.feature.nowplaying.NowPlayingScreen
import dev.clearmusic.feature.onboarding.OnboardingScreen
import dev.clearmusic.feature.queue.QueueScreen
import dev.clearmusic.feature.search.SearchScreen
import dev.clearmusic.feature.settings.SettingsScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private val hasAudioPermissionState = mutableStateOf(false)
    private val hasNotificationPermissionState = mutableStateOf(true)
    private val bottomLeftCornerDp = mutableFloatStateOf(0f)
    private val bottomRightCornerDp = mutableFloatStateOf(0f)

    private val audioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasAudioPermissionState.value = granted || checkAudioPermission()
        if (hasAudioPermissionState.value) {
            triggerLibraryScan()
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasNotificationPermissionState.value = granted || checkNotificationPermission()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)

        hasAudioPermissionState.value = checkAudioPermission()
        hasNotificationPermissionState.value = checkNotificationPermission()

        val app = application as ClearMusicApp
        // Defer MediaController / PlaybackService / MediaStore scan until after the first frame renders.
        window.decorView.post {
            app.playbackController.connect()
            if (hasAudioPermissionState.value) {
                triggerLibraryScan()
            }
        }

        // Capture physical display rounded corner radii (API 31+, matching wave-mobile)
        ViewCompat.setOnApplyWindowInsetsListener(window.decorView) { view, insets ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val platformInsets = insets.toWindowInsets()
                val blPx = platformInsets?.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT)?.radius ?: 0
                val brPx = platformInsets?.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_RIGHT)?.radius ?: 0
                val dens = resources.displayMetrics.density.coerceAtLeast(1f)
                bottomLeftCornerDp.floatValue = blPx / dens
                bottomRightCornerDp.floatValue = brPx / dens
            }
            ViewCompat.onApplyWindowInsets(view, insets)
        }

        setContent {
            val settings by app.settingsStore.settings.collectAsStateWithLifecycle()
            val systemDark = isSystemInDarkTheme()
            val currentTrack by app.playbackController.currentTrack.collectAsStateWithLifecycle()
            val queueRestored by app.playbackController.queueRestored.collectAsStateWithLifecycle()
            // Initialize synchronously from cached seed so frame 1 already has the exact cover tint
            // with zero wallpaper flash and zero 26-channel root color animation storm on cold boot.
            var vibrantSeed by remember { mutableStateOf<VibrantPaletteSeed?>(app.settingsStore.loadBootVibrantSeed()) }

            LaunchedEffect(currentTrack?.id, currentTrack?.albumArtUri, queueRestored) {
                val track = currentTrack
                if (track == null) {
                    if (queueRestored && vibrantSeed != null) {
                        vibrantSeed = null
                        app.settingsStore.saveBootVibrantSeed(null)
                    }
                    return@LaunchedEffect
                }
                val extracted = app.albumArtLoader.loadVibrantSeed(track)
                if (extracted != vibrantSeed) {
                    vibrantSeed = extracted
                    app.settingsStore.saveBootVibrantSeed(extracted)
                }
            }

            val isDark = when (settings.appTheme) {
                AppTheme.SYSTEM -> systemDark
                AppTheme.DARK -> true
                AppTheme.LIGHT -> false
            }

            LaunchedEffect(isDark) {
                enableEdgeToEdge(
                    statusBarStyle = if (isDark) {
                        SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                    },
                    navigationBarStyle = if (isDark) {
                        SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                    },
                )
            }

            ClearMusicTheme(
                isDark = isDark,
                vibrantSeed = vibrantSeed,
            ) {
                dev.clearmusic.feature.common.ProvideSharedSkeletonPulse {
                    if (!settings.onboardingCompleted) {
                        OnboardingScreen(
                            settings = settings,
                            isDark = isDark,
                            hasAudioPermission = hasAudioPermissionState.value,
                            hasNotificationPermission = hasNotificationPermissionState.value,
                            onRequestAudioPermission = { requestAudioPermission() },
                            onRequestNotificationPermission = { requestNotificationPermission() },
                            onLrclibChange = { enabled ->
                                app.settingsStore.update { it.copy(lrclibEnabled = enabled) }
                            },
                            onCurvedProgressChange = { enabled ->
                                app.settingsStore.update { it.copy(curvedPillProgressEnabled = enabled) }
                            },
                            onComplete = {
                                app.settingsStore.update { it.copy(onboardingCompleted = true) }
                                val granted = checkAudioPermission()
                                val had = hasAudioPermissionState.value
                                hasAudioPermissionState.value = granted
                                if (granted && !had) {
                                    triggerLibraryScan()
                                }
                            },
                        )
                    } else {
                        ClearMusicRoot(
                            app = app,
                            isDark = isDark,
                            vibrantSeed = vibrantSeed,
                            hasAudioPermission = hasAudioPermissionState.value,
                            cornerBottomLeftDp = bottomLeftCornerDp.floatValue,
                            cornerBottomRightDp = bottomRightCornerDp.floatValue,
                            onRequestAudioPermission = { requestAudioPermission() },
                            onRescan = { triggerLibraryScan(clearArtMissing = true) },
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val hadAudio = hasAudioPermissionState.value
        val nowAudio = checkAudioPermission()
        hasAudioPermissionState.value = nowAudio
        hasNotificationPermissionState.value = checkNotificationPermission()
        if (!hadAudio && nowAudio) {
            triggerLibraryScan()
        }
    }

    private fun checkAudioPermission(): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED
    }

    private fun checkNotificationPermission(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    }

    private fun requestAudioPermission() {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        audioPermissionLauncher.launch(perm)
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun triggerLibraryScan(clearArtMissing: Boolean = false) {
        val app = application as ClearMusicApp
        if (clearArtMissing) {
            app.albumArtLoader.clearMissingCache()
        }
        lifecycleScope.launch {
            app.musicRepository.rescan()
        }
    }
}

private sealed interface BackTarget {
    data class ToTab(val tab: MusicTab) : BackTarget
    data object CloseAlbumDetail : BackTarget
    data object CloseArtistDetail : BackTarget
}

private data class ScreenNavKey(
    val tab: MusicTab,
    val albumId: Long?,
    val artistName: String?,
)

@Composable
private fun ClearMusicRoot(
    app: ClearMusicApp,
    isDark: Boolean,
    vibrantSeed: VibrantPaletteSeed?,
    hasAudioPermission: Boolean,
    cornerBottomLeftDp: Float,
    cornerBottomRightDp: Float,
    onRequestAudioPermission: () -> Unit,
    onRescan: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val settings by app.settingsStore.settings.collectAsStateWithLifecycle()
    val tracks by app.musicRepository.tracks.collectAsStateWithLifecycle()
    val albums by app.musicRepository.albums.collectAsStateWithLifecycle()
    val artists by app.musicRepository.artists.collectAsStateWithLifecycle()
    val folders by app.musicRepository.folders.collectAsStateWithLifecycle()
    val isScanning by app.musicRepository.isScanning.collectAsStateWithLifecycle()

    val currentTrack by app.playbackController.currentTrack.collectAsStateWithLifecycle()
    val isPlaying by app.playbackController.isPlaying.collectAsStateWithLifecycle()
    val queueState by app.playbackController.queueState.collectAsStateWithLifecycle()
    val queueTracks by app.playbackController.queueTracks.collectAsStateWithLifecycle()
    val durationMs by app.playbackController.durationMs.collectAsStateWithLifecycle()
    val positionMsState = app.playbackController.positionMs.collectAsStateWithLifecycle()
    val progressState = app.playbackController.progress.collectAsStateWithLifecycle()
    val automixUiState by app.automixCoordinator.uiState.collectAsStateWithLifecycle()
    val automixModelStates by app.automixModelManager.states.collectAsStateWithLifecycle()
    var automixCacheRefresh by remember { mutableIntStateOf(0) }
    var automixCachedTracks by remember { mutableIntStateOf(0) }
    var automixCacheBytes by remember { mutableStateOf(0L) }

    var activeTab by remember { mutableStateOf(MusicTab.TRACKS) }
    LaunchedEffect(activeTab == MusicTab.SETTINGS, automixCacheRefresh, automixUiState.libraryAnalyzing) {
        if (activeTab == MusicTab.SETTINGS) {
            val (cnt, bytes) = withContext(Dispatchers.IO) {
                app.automixCoordinator.analyzer.cache.cachedTrackCount() to
                    app.automixCoordinator.analyzer.cache.cacheSizeBytes()
            }
            automixCachedTracks = cnt
            automixCacheBytes = bytes
        }
    }
    LaunchedEffect(activeTab == MusicTab.SETTINGS, automixUiState.cacheVersion) {
        if (activeTab == MusicTab.SETTINGS) {
            kotlinx.coroutines.delay(900L)
            val (cnt, bytes) = withContext(Dispatchers.IO) {
                app.automixCoordinator.analyzer.cache.cachedTrackCount() to
                    app.automixCoordinator.analyzer.cache.cacheSizeBytes()
            }
            automixCachedTracks = cnt
            automixCacheBytes = bytes
        }
    }
    var previousBrowseTab by remember { mutableStateOf(MusicTab.TRACKS) }
    var settingsReturnTab by remember { mutableStateOf(MusicTab.TRACKS) }
    var menuExpanded by remember { mutableStateOf(false) }

    var selectedAlbum by remember { mutableStateOf<Album?>(null) }
    var selectedArtist by remember { mutableStateOf<Artist?>(null) }

    var currentLyrics by remember { mutableStateOf<LyricsDoc?>(null) }
    var lyricsLoading by remember { mutableStateOf(false) }
    var lyricsRetryCount by remember { mutableIntStateOf(0) }
    var pendingForceOnlineTrackId by remember { mutableStateOf<Long?>(null) }

    // Predictive back swipe state
    val backProgress = remember { Animatable(0f) }
    var backEdge by remember { mutableIntStateOf(BackEventCompat.EDGE_LEFT) }
    var isSwipingBack by remember { mutableStateOf(false) }
    var isProgrammaticBack by remember { mutableStateOf(false) }
    var swipeToken by remember { mutableIntStateOf(0) }
    var activeSwipeTarget by remember { mutableStateOf<BackTarget?>(null) }

    val computedBackTarget: BackTarget? = when {
        menuExpanded -> null
        activeTab == MusicTab.LYRICS -> BackTarget.ToTab(MusicTab.NOW_PLAYING)
        activeTab == MusicTab.NOW_PLAYING -> BackTarget.ToTab(previousBrowseTab)
        activeTab == MusicTab.SETTINGS -> BackTarget.ToTab(settingsReturnTab)
        activeTab == MusicTab.ALBUMS && selectedAlbum != null -> BackTarget.CloseAlbumDetail
        activeTab == MusicTab.ARTISTS && selectedArtist != null -> BackTarget.CloseArtistDetail
        activeTab != MusicTab.TRACKS -> BackTarget.ToTab(MusicTab.TRACKS)
        else -> null
    }

    fun commitBackTarget(target: BackTarget) {
        when (target) {
            is BackTarget.ToTab -> activeTab = target.tab
            BackTarget.CloseAlbumDetail -> selectedAlbum = null
            BackTarget.CloseArtistDetail -> selectedArtist = null
        }
    }

    fun triggerAnimatedBack(target: BackTarget) {
        if (isSwipingBack || isProgrammaticBack) return
        val startTab = activeTab
        val startAlbumId = selectedAlbum?.id
        val startArtistName = selectedArtist?.name
        val myToken = ++swipeToken
        isProgrammaticBack = true
        scope.launch {
            activeSwipeTarget = target
            backEdge = BackEventCompat.EDGE_LEFT
            isSwipingBack = true
            try {
                backProgress.snapTo(0f)
                backProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = 140, easing = FastOutLinearInEasing),
                )
                val sameContext = activeTab == startTab && when (target) {
                    BackTarget.CloseAlbumDetail -> selectedAlbum?.id == startAlbumId
                    BackTarget.CloseArtistDetail -> selectedArtist?.name == startArtistName
                    is BackTarget.ToTab -> true
                }
                if (swipeToken == myToken && sameContext) {
                    commitBackTarget(target)
                }
            } finally {
                isProgrammaticBack = false
                if (swipeToken == myToken) {
                    isSwipingBack = false
                    activeSwipeTarget = null
                    withContext(NonCancellable) { backProgress.snapTo(0f) }
                }
            }
        }
    }

    // Boost position tick frequency while synced lyrics are visible (Lyrics OR Now Playing current line)
    val needsFastTicks = activeTab == MusicTab.LYRICS || activeTab == MusicTab.NOW_PLAYING
    DisposableEffect(needsFastTicks) {
        app.playbackController.setHighFrequencyLyricsMode(needsFastTicks)
        onDispose {
            app.playbackController.setHighFrequencyLyricsMode(false)
        }
    }

    LaunchedEffect(currentTrack?.id, settings.lrclibEnabled, settings.lyricsSourceOrder, lyricsRetryCount) {
        val track = currentTrack
        currentLyrics = null
        if (track == null) {
            lyricsLoading = false
            pendingForceOnlineTrackId = null
            if (activeTab == MusicTab.NOW_PLAYING) menuExpanded = false
            return@LaunchedEffect
        }
        val forceOnline = pendingForceOnlineTrackId == track.id
        pendingForceOnlineTrackId = null
        lyricsLoading = true
        currentLyrics = app.lyricsRepository.loadLyrics(track, forceOnline = forceOnline)
        lyricsLoading = false
    }

    // Hoist lyrics scroll states and 120Hz smooth clock above the predictive-back branch so
    // Lyrics & Now Playing preview never reset to index 0 when swiping back.
    val lyricsListState = rememberLazyListState()
    val nowPlayingPreviewListState = rememberLazyListState()
    val sharedSmoothPosMs = rememberSmoothPositionMs(
        positionMsState = positionMsState,
        isPlaying = isPlaying && needsFastTicks && currentLyrics?.synced == true,
        resetKey = currentTrack?.id,
    )

    // Back menu collapse keeps its own organic morph animation
    BackHandler(enabled = menuExpanded) {
        menuExpanded = false
    }

    // Predictive swipe-away back gesture for all screens and detail views
    PredictiveBackHandler(enabled = !menuExpanded && !isProgrammaticBack && computedBackTarget != null) { progressFlow ->
        if (isProgrammaticBack) return@PredictiveBackHandler
        val target = computedBackTarget ?: return@PredictiveBackHandler
        val myToken = ++swipeToken
        activeSwipeTarget = target
        isSwipingBack = true
        try {
            progressFlow.collect { event ->
                backEdge = event.swipeEdge
                backProgress.snapTo(event.progress.coerceIn(0f, 1f))
            }
            val current = backProgress.value
            if (current < 0.88f) {
                backProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = 85, easing = FastOutLinearInEasing),
                )
            }
            commitBackTarget(target)
        } catch (_: CancellationException) {
            if (currentCoroutineContext().isActive && swipeToken == myToken) {
                backProgress.animateTo(
                    targetValue = 0f,
                    animationSpec = spring(dampingRatio = 0.92f, stiffness = 950f),
                )
            }
        } finally {
            if (swipeToken == myToken) {
                isSwipingBack = false
                activeSwipeTarget = null
                withContext(NonCancellable) { backProgress.snapTo(0f) }
            }
        }
    }

    val openSettingsFrom: (MusicTab) -> Unit = { from ->
        menuExpanded = false
        settingsReturnTab = when {
            from == MusicTab.SETTINGS -> settingsReturnTab
            (from == MusicTab.NOW_PLAYING || from == MusicTab.LYRICS) &&
                previousBrowseTab == MusicTab.SETTINGS -> settingsReturnTab
            else -> from
        }
        activeTab = MusicTab.SETTINGS
    }

    // Sibling GraphicsLayer split: `contentLayer` records ONLY screen content beneath the frosted chrome
    val contentLayer = rememberGraphicsLayer()

    val currentKey = ScreenNavKey(
        tab = activeTab,
        albumId = if (activeTab == MusicTab.ALBUMS) selectedAlbum?.id else null,
        artistName = if (activeTab == MusicTab.ARTISTS) selectedArtist?.name else null,
    )

    val renderScreen: @Composable (ScreenNavKey) -> Unit = { key ->
        val keyAlbum = if (key.tab == MusicTab.ALBUMS && key.albumId != null) {
            albums.firstOrNull { it.id == key.albumId } ?: selectedAlbum?.takeIf { it.id == key.albumId }
        } else {
            null
        }
        val keyArtist = if (key.tab == MusicTab.ARTISTS && key.artistName != null) {
            artists.firstOrNull { it.name == key.artistName } ?: selectedArtist?.takeIf { it.name == key.artistName }
        } else {
            null
        }
        ClearMusicScreenContent(
            tab = key.tab,
            app = app,
            settings = settings,
            tracks = tracks,
            albums = albums,
            artists = artists,
            folders = folders,
            isScanning = isScanning,
            hasAudioPermission = hasAudioPermission,
            currentTrack = currentTrack,
            isPlaying = isPlaying,
            shuffleEnabled = queueState.shuffleEnabled,
            repeatMode = queueState.repeatMode,
            queueTracks = queueTracks,
            currentQueueIndex = queueState.currentIndex,
            positionMsState = positionMsState,
            durationMs = durationMs,
            currentLyrics = currentLyrics,
            lyricsLoading = lyricsLoading,
            automixUiState = automixUiState,
            automixModelStates = automixModelStates,
            automixCachedTracks = automixCachedTracks,
            automixCacheBytes = automixCacheBytes,
            selectedAlbum = keyAlbum,
            selectedArtist = keyArtist,
            lyricsListState = lyricsListState,
            nowPlayingPreviewListState = nowPlayingPreviewListState,
            sharedSmoothPosMsState = sharedSmoothPosMs,
            onRequestAudioPermission = onRequestAudioPermission,
            onRescan = onRescan,
            onSelectAlbum = { selectedAlbum = it },
            onSelectArtist = { selectedArtist = it },
            onOpenAlbumFromArtist = { album ->
                selectedArtist = null
                selectedAlbum = album
                previousBrowseTab = MusicTab.ALBUMS
                activeTab = MusicTab.ALBUMS
            },
            onOpenAlbumFromSearch = { album ->
                selectedAlbum = album
                previousBrowseTab = MusicTab.ALBUMS
                activeTab = MusicTab.ALBUMS
            },
            onOpenArtistFromSearch = { artist ->
                selectedArtist = artist
                previousBrowseTab = MusicTab.ARTISTS
                activeTab = MusicTab.ARTISTS
            },
            onDismissNowPlaying = { triggerAnimatedBack(BackTarget.ToTab(previousBrowseTab)) },
            onOpenSettings = { openSettingsFrom(key.tab) },
            onOpenLyrics = { activeTab = MusicTab.LYRICS },
            onRetryFetchOnlineLyrics = {
                currentTrack?.id?.let { id ->
                    pendingForceOnlineTrackId = id
                    lyricsRetryCount++
                }
            },
            onClearLyricsCache = {
                scope.launch { app.lyricsRepository.clearCache() }
            },
            onClearAutomixCache = {
                app.automixCoordinator.clearAnalysisCache()
                automixCacheRefresh++
            },
            onBackAlbumDetail = { triggerAnimatedBack(BackTarget.CloseAlbumDetail) },
            onBackArtistDetail = { triggerAnimatedBack(BackTarget.CloseArtistDetail) },
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithContent {
                    contentLayer.record {
                        this@drawWithContent.drawContent()
                    }
                    drawLayer(contentLayer)
                }
                .background(MaterialTheme.colorScheme.background),
        ) {
            val sharedMotion = if (settings.livingBackgroundEnabled) {
                rememberLivingMotionState(isPlaying = isPlaying)
            } else {
                null
            }
            val swipeCornerShape = remember { RoundedCornerShape(24.dp) }
            if (settings.livingBackgroundEnabled && !isSwipingBack) {
                LivingBackground(
                    vibrantSeed = vibrantSeed,
                    isPlaying = isPlaying,
                    isDark = isDark,
                    sharedMotionState = sharedMotion,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            val swipeTarget = activeSwipeTarget

            if (isSwipingBack && swipeTarget != null) {
                val sign = if (backEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f
                val underlayKey = when (swipeTarget) {
                    is BackTarget.ToTab -> ScreenNavKey(
                        tab = swipeTarget.tab,
                        albumId = if (swipeTarget.tab == MusicTab.ALBUMS) selectedAlbum?.id else null,
                        artistName = if (swipeTarget.tab == MusicTab.ARTISTS) selectedArtist?.name else null,
                    )
                    BackTarget.CloseAlbumDetail -> ScreenNavKey(MusicTab.ALBUMS, null, null)
                    BackTarget.CloseArtistDetail -> ScreenNavKey(MusicTab.ARTISTS, null, null)
                }

                // Destination screen revealed with fast parallax + fading scrim
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            translationX = -sign * size.width * 0.14f * (1f - backProgress.value)
                        }
                        .background(MaterialTheme.colorScheme.background),
                ) {
                    if (settings.livingBackgroundEnabled) {
                        LivingBackground(
                            vibrantSeed = vibrantSeed,
                            isPlaying = isPlaying,
                            isDark = isDark,
                            sharedMotionState = sharedMotion,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    renderScreen(underlayKey)
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                alpha = (0.24f * (1f - backProgress.value)).coerceIn(0f, 0.24f)
                            }
                            .background(Color.Black),
                    )
                }

                // Foreground screen actively swiped off 1:1 with the user's finger (zero per-frame shape allocs)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val p = backProgress.value
                            translationX = sign * size.width * p
                            val s = 1f - 0.025f * p
                            scaleX = s
                            scaleY = s
                            shadowElevation = (12f * p).dp.toPx()
                            shape = swipeCornerShape
                            clip = p > 0.02f
                        }
                        .background(MaterialTheme.colorScheme.background),
                ) {
                    if (settings.livingBackgroundEnabled) {
                        LivingBackground(
                            vibrantSeed = vibrantSeed,
                            isPlaying = isPlaying,
                            isDark = isDark,
                            sharedMotionState = sharedMotion,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    renderScreen(currentKey)
                }
            } else {
                AnimatedContent(
                    targetState = currentKey,
                    transitionSpec = {
                        fadeIn(tween(durationMillis = 180)) togetherWith fadeOut(tween(durationMillis = 180))
                    },
                    label = "activeScreen",
                ) { key ->
                    renderScreen(key)
                }
            }
        }

        val nextQueueTrack = remember(queueTracks, queueState.currentIndex, queueState.repeatMode) {
            val nextIdx = queueState.currentIndex + 1
            when {
                nextIdx in queueTracks.indices -> queueTracks[nextIdx]
                queueState.repeatMode == dev.clearmusic.core.data.RepeatMode.ALL && queueTracks.size > 1 -> queueTracks.firstOrNull()
                else -> null
            }
        }
        val prevQueueTrack = remember(queueTracks, queueState.currentIndex, queueState.repeatMode) {
            val prevIdx = queueState.currentIndex - 1
            when {
                prevIdx in queueTracks.indices -> queueTracks[prevIdx]
                queueState.repeatMode == dev.clearmusic.core.data.RepeatMode.ALL && queueTracks.size > 1 -> queueTracks.lastOrNull()
                else -> null
            }
        }

        // Persistent frosted blur bottom pill + unified morphed Organic Quick Menu
        MusicChromeOverlay(
            currentTrack = currentTrack,
            nextTrack = nextQueueTrack,
            prevTrack = prevQueueTrack,
            queueTracks = queueTracks,
            currentQueueIndex = queueState.currentIndex,
            queueCount = queueTracks.size,
            isPlaying = isPlaying,
            activeTab = activeTab,
            menuExpanded = menuExpanded,
            isDark = isDark,
            glassBlurAmount = settings.liquidGlassBlur,
            curvedProgressEnabled = settings.curvedPillProgressEnabled,
            progressState = progressState,
            contentLayer = contentLayer,
            albumArtLoader = app.albumArtLoader,
            cornerBottomLeftDp = cornerBottomLeftDp,
            cornerBottomRightDp = cornerBottomRightDp,
            onToggleMenu = { menuExpanded = it },
            onSelectTab = { tab ->
                if (tab == MusicTab.SETTINGS) {
                    openSettingsFrom(activeTab)
                } else {
                    if (tab != MusicTab.NOW_PLAYING && tab != MusicTab.LYRICS) {
                        previousBrowseTab = tab
                    }
                    if (tab != MusicTab.ALBUMS) selectedAlbum = null
                    if (tab != MusicTab.ARTISTS) selectedArtist = null
                    activeTab = tab
                }
            },
            onTapPill = {
                if (activeTab == MusicTab.LYRICS) {
                    activeTab = MusicTab.NOW_PLAYING
                } else if (activeTab != MusicTab.NOW_PLAYING) {
                    previousBrowseTab = activeTab
                    activeTab = MusicTab.NOW_PLAYING
                }
            },
            onJumpToQueueIndex = { app.playbackController.jumpToQueueIndex(it) },
            onRemoveQueueIndex = { app.playbackController.removeFromQueue(it) },
            onClearUpcoming = { app.playbackController.clearUpcoming() },
            onTogglePlayPause = { app.playbackController.togglePlayPause() },
            onNextTrack = { app.playbackController.next() },
            onPreviousTrack = { app.playbackController.skipToPrevious() },
        )
    }
}

@Composable
private fun ClearMusicScreenContent(
    tab: MusicTab,
    app: ClearMusicApp,
    settings: MusicSettings,
    tracks: List<Track>,
    albums: List<Album>,
    artists: List<Artist>,
    folders: List<dev.clearmusic.core.data.MusicFolder>,
    isScanning: Boolean,
    hasAudioPermission: Boolean,
    currentTrack: Track?,
    isPlaying: Boolean,
    shuffleEnabled: Boolean,
    repeatMode: dev.clearmusic.core.data.RepeatMode,
    queueTracks: List<Track>,
    currentQueueIndex: Int,
    positionMsState: State<Long>,
    durationMs: Long,
    currentLyrics: LyricsDoc?,
    lyricsLoading: Boolean,
    automixUiState: dev.clearmusic.core.automix.AutomixUiState,
    automixModelStates: Map<dev.clearmusic.core.automix.ModelPackId, dev.clearmusic.core.automix.PackDownloadState>,
    automixCachedTracks: Int,
    automixCacheBytes: Long,
    selectedAlbum: Album?,
    selectedArtist: Artist?,
    lyricsListState: LazyListState,
    nowPlayingPreviewListState: LazyListState,
    sharedSmoothPosMsState: State<Long>,
    onRequestAudioPermission: () -> Unit,
    onRescan: () -> Unit,
    onSelectAlbum: (Album?) -> Unit,
    onSelectArtist: (Artist?) -> Unit,
    onOpenAlbumFromArtist: (Album) -> Unit,
    onOpenAlbumFromSearch: (Album) -> Unit,
    onOpenArtistFromSearch: (Artist) -> Unit,
    onDismissNowPlaying: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenLyrics: () -> Unit,
    onRetryFetchOnlineLyrics: () -> Unit,
    onClearLyricsCache: () -> Unit,
    onClearAutomixCache: () -> Unit,
    onBackAlbumDetail: () -> Unit,
    onBackArtistDetail: () -> Unit,
) {
    when (tab) {
        MusicTab.TRACKS -> TracksScreen(
            tracks = tracks,
            currentTrackId = currentTrack?.id,
            isPlaying = isPlaying,
            isScanning = isScanning,
            hasAudioPermission = hasAudioPermission,
            sortOrder = settings.sortOrder,
            sortDirection = settings.trackSortDirection,
            albumArtLoader = app.albumArtLoader,
            onRequestPermission = onRequestAudioPermission,
            onRescan = onRescan,
            onSortChange = { order, direction ->
                app.settingsStore.update { it.copy(sortOrder = order, trackSortDirection = direction) }
            },
            onPlayTrack = { list, idx ->
                app.playbackController.playTracks(list, idx, shuffle = false)
            },
            onShuffleTracks = { list ->
                if (list.isNotEmpty()) {
                    val startIdx = list.indices.random()
                    app.playbackController.playTracks(list, startIdx, shuffle = true)
                }
            },
            onPlayNext = { app.playbackController.playNext(it) },
            onAddToQueue = { app.playbackController.addToQueue(it) },
        )

        MusicTab.ALBUMS -> {
            val albumTracks = remember(selectedAlbum?.id, tracks) {
                selectedAlbum?.let { app.musicRepository.tracksForAlbum(it.id) }.orEmpty()
            }
            AlbumsScreen(
                albums = albums,
                selectedAlbum = selectedAlbum,
                selectedAlbumTracks = albumTracks,
                currentTrackId = currentTrack?.id,
                isPlaying = isPlaying,
                sortOrder = settings.albumSortOrder,
                sortDirection = settings.albumSortDirection,
                albumArtLoader = app.albumArtLoader,
                onSortChange = { order, direction ->
                    app.settingsStore.update { it.copy(albumSortOrder = order, albumSortDirection = direction) }
                },
                onSelectAlbum = { album ->
                    if (album == null) onBackAlbumDetail() else onSelectAlbum(album)
                },
                onPlayTracks = { list, idx, shuf ->
                    app.playbackController.playTracks(list, idx, shuffle = shuf)
                },
                onPlayNext = { app.playbackController.playNext(it) },
                onAddToQueue = { app.playbackController.addToQueue(it) },
            )
        }

        MusicTab.ARTISTS -> {
            val artistAlbums = remember(selectedArtist?.name, albums, tracks) {
                selectedArtist?.let { app.musicRepository.albumsForArtist(it.name) }.orEmpty()
            }
            val artistTracks = remember(selectedArtist?.name, tracks) {
                selectedArtist?.let { app.musicRepository.tracksForArtist(it.name) }.orEmpty()
            }
            ArtistsScreen(
                artists = artists,
                selectedArtist = selectedArtist,
                selectedArtistAlbums = artistAlbums,
                selectedArtistTracks = artistTracks,
                currentTrackId = currentTrack?.id,
                isPlaying = isPlaying,
                sortOrder = settings.artistSortOrder,
                sortDirection = settings.artistSortDirection,
                albumArtLoader = app.albumArtLoader,
                onSortChange = { order, direction ->
                    app.settingsStore.update { it.copy(artistSortOrder = order, artistSortDirection = direction) }
                },
                onSelectArtist = { artist ->
                    if (artist == null) onBackArtistDetail() else onSelectArtist(artist)
                },
                onOpenAlbum = onOpenAlbumFromArtist,
                onPlayTracks = { list, idx, shuf ->
                    app.playbackController.playTracks(list, idx, shuffle = shuf)
                },
                onPlayNext = { app.playbackController.playNext(it) },
                onAddToQueue = { app.playbackController.addToQueue(it) },
            )
        }

        MusicTab.SEARCH -> SearchScreen(
            currentTrackId = currentTrack?.id,
            isPlaying = isPlaying,
            albumArtLoader = app.albumArtLoader,
            tracks = tracks,
            albums = albums,
            artists = artists,
            onSearch = { q -> app.musicRepository.search(q) },
            onPlayTracks = { list, idx ->
                app.playbackController.playTracks(list, idx, shuffle = false)
            },
            onOpenAlbum = onOpenAlbumFromSearch,
            onOpenArtist = onOpenArtistFromSearch,
            onPlayNext = { app.playbackController.playNext(it) },
            onAddToQueue = { app.playbackController.addToQueue(it) },
        )

        MusicTab.QUEUE -> QueueScreen(
            queueTracks = queueTracks,
            currentIndex = currentQueueIndex,
            isPlaying = isPlaying,
            albumArtLoader = app.albumArtLoader,
            onJumpToIndex = { app.playbackController.jumpToQueueIndex(it) },
            onMoveItem = { from, to -> app.playbackController.moveQueueItem(from, to) },
            onRemoveIndex = { app.playbackController.removeFromQueue(it) },
            onClearUpcoming = { app.playbackController.clearUpcoming() },
        )

        MusicTab.NOW_PLAYING -> NowPlayingScreen(
            track = currentTrack,
            lyrics = currentLyrics,
            isPlaying = isPlaying,
            shuffleEnabled = shuffleEnabled,
            repeatMode = repeatMode,
            positionMsState = positionMsState,
            durationMs = durationMs,
            albumArtLoader = app.albumArtLoader,
            onDismiss = onDismissNowPlaying,
            onOpenSettings = onOpenSettings,
            onOpenLyrics = onOpenLyrics,
            onTogglePlayPause = { app.playbackController.togglePlayPause() },
            onPrevious = { app.playbackController.previous() },
            onNext = { app.playbackController.next() },
            onSeekTo = { app.playbackController.seekTo(it) },
            onToggleShuffle = { app.playbackController.toggleShuffle() },
            onCycleRepeat = { app.playbackController.cycleRepeatMode() },
            automixUiState = automixUiState,
            previewListState = nowPlayingPreviewListState,
            sharedSmoothPosMsState = sharedSmoothPosMsState,
        )

        MusicTab.LYRICS -> LyricsScreen(
            lyrics = currentLyrics,
            isPlaying = isPlaying,
            isLoading = lyricsLoading,
            lrclibEnabled = settings.lrclibEnabled,
            positionMsState = positionMsState,
            onSeekTo = { app.playbackController.seekTo(it) },
            onRetryFetchOnline = onRetryFetchOnlineLyrics,
            onOpenSettings = onOpenSettings,
            listState = lyricsListState,
            sharedSmoothPosMsState = sharedSmoothPosMsState,
        )

        MusicTab.SETTINGS -> SettingsScreen(
            settings = settings,
            folders = folders,
            automixUiState = automixUiState,
            automixModelStates = automixModelStates,
            automixCachedTracks = automixCachedTracks,
            automixCacheBytes = automixCacheBytes,
            totalTrackCount = tracks.size,
            onUpdateSettings = { transform -> app.settingsStore.update(transform) },
            onRescanLibrary = onRescan,
            onClearLyricsCache = onClearLyricsCache,
            onDownloadModelPack = { app.automixModelManager.downloadPack(it) },
            onDownloadAllModels = { app.automixModelManager.downloadAllMissing() },
            onCancelModelDownload = { app.automixModelManager.cancelDownload(it) },
            onDeleteModelPack = { app.automixModelManager.deletePack(it) },
            onAnalyzeLibrary = { app.automixCoordinator.startAnalyzeEntireLibrary(tracks) },
            onCancelAnalyzeLibrary = { app.automixCoordinator.cancelAnalyzeEntireLibrary() },
            onClearAutomixCache = onClearAutomixCache,
            onRerunOnboarding = {
                app.settingsStore.update { it.copy(onboardingCompleted = false) }
            },
        )
    }
}
