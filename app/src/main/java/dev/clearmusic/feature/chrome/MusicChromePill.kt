package dev.clearmusic.feature.chrome

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.onSizeChanged
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.clearmusic.core.data.AlbumArtLoader
import dev.clearmusic.core.data.Track
import dev.clearmusic.core.theme.chromeFadeSpec
import dev.clearmusic.core.theme.chromeSpatialSpring
import dev.clearmusic.feature.common.AlbumArtImage
import kotlin.math.abs
import kotlin.math.roundToInt

enum class MusicTab {
    TRACKS,
    ALBUMS,
    ARTISTS,
    QUEUE,
    SEARCH,
    SETTINGS,
    NOW_PLAYING,
    LYRICS,
}

/**
 * Unified persistent frosted blur bottom pill + Clear Browser-faithful organic expanding menu.
 *
 * Uses Clear Browser's exact single-spring `.layout` clip-reveal pattern (`overlayExpandState`
 * with `stiffness = 460f/520f`, `DampingRatioNoBouncy`, `visibilityThreshold = 0.0005f`) so the
 * menu content remains stationary at 1:1 scale while the outer frosted surface and
 * `CurvedPillProgressBar` perimeter expand smoothly upward in lockstep at 120Hz.
 */
@Composable
fun MusicChromeOverlay(
    currentTrack: Track?,
    nextTrack: Track?,
    prevTrack: Track?,
    queueTracks: List<Track>,
    currentQueueIndex: Int,
    queueCount: Int,
    isPlaying: Boolean,
    activeTab: MusicTab,
    menuExpanded: Boolean,
    isDark: Boolean,
    glassBlurAmount: Int,
    curvedProgressEnabled: Boolean,
    progressState: State<Float>,
    contentLayer: GraphicsLayer?,
    albumArtLoader: AlbumArtLoader,
    cornerBottomLeftDp: Float,
    cornerBottomRightDp: Float,
    onToggleMenu: (Boolean) -> Unit,
    onSelectTab: (MusicTab) -> Unit,
    onTapPill: () -> Unit,
    onJumpToQueueIndex: (Int) -> Unit,
    onRemoveQueueIndex: (Int) -> Unit,
    onClearUpcoming: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNextTrack: () -> Unit,
    onPreviousTrack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val geometry = remember(cornerBottomLeftDp, cornerBottomRightDp) {
        PillGeometry.compute(cornerBottomLeftDp, cornerBottomRightDp)
    }
    val cornerRadius = geometry.cornerRadiusDp.dp
    val outerMargin = geometry.outerMarginDp.dp
    val pillHeight = geometry.pillHeightDp.dp
    val shape = remember(cornerRadius) { RoundedCornerShape(cornerRadius) }

    val view = LocalView.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val swipeThresholdPx = with(density) { 56.dp.toPx() }
    val swipeUpThresholdPx = with(density) { 28.dp.toPx() }
    val settleEasing = remember { CubicBezierEasing(0.22f, 1f, 0.36f, 1f) }

    // Unified organic morph spring with sub-pixel visibilityThreshold so tall drawers
    // (like Now Playing's Queue) settle smoothly without snapping the final few pixels.
    val overlayExpandState = animateFloatAsState(
        targetValue = if (menuExpanded) 1f else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = if (menuExpanded) 460f else 520f,
            visibilityThreshold = 0.0005f,
        ),
        label = "chrome-overlay-expand",
    )
    val latestMenuExpanded by rememberUpdatedState(menuExpanded)
    val overlaySurfaceActive by remember {
        derivedStateOf { latestMenuExpanded || overlayExpandState.value > 0.0005f }
    }
    val pOverlay = overlayExpandState.value.coerceIn(0f, 1f)

    val boundsLeftState = remember { mutableFloatStateOf(0f) }
    val boundsTopState = remember { mutableFloatStateOf(0f) }
    val pressGlowTarget = remember { mutableFloatStateOf(0f) }
    val pressGlowState = animateFloatAsState(
        targetValue = pressGlowTarget.floatValue,
        animationSpec = chromeFadeSpec(),
        label = "pressGlow",
    )

    var horizontalDragPx by remember { mutableFloatStateOf(0f) }
    val animatedDragX by animateFloatAsState(
        targetValue = horizontalDragPx,
        animationSpec = chromeSpatialSpring(),
        label = "pillDragX",
    )
    // Interactive 1:1 track info carousel slide inside the mini-player pill
    val contentSlidePx = remember { Animatable(0f) }
    var trackSlotWidthPx by remember { mutableFloatStateOf(with(density) { 260.dp.toPx() }) }
    var isSettlingSwipe by remember { mutableStateOf(false) }
    var settlingFromKey by remember { mutableStateOf<Pair<Long?, Int>?>(null) }
    val latestTrackId by rememberUpdatedState(currentTrack?.id)
    val latestQueueIndex by rememberUpdatedState(currentQueueIndex)
    val latestSwipeThresholdPx by rememberUpdatedState(swipeThresholdPx)
    val latestSwipeUpThresholdPx by rememberUpdatedState(swipeUpThresholdPx)
    val latestOnNextTrack by rememberUpdatedState(onNextTrack)
    val latestOnPreviousTrack by rememberUpdatedState(onPreviousTrack)
    val latestOnToggleMenu by rememberUpdatedState(onToggleMenu)
    var snapJob by remember { mutableStateOf<Job?>(null) }

    // Album-cover tint passed directly into frosted blur veil & fallback surfaces
    val glassTintColor = if (isDark) {
        MaterialTheme.colorScheme.surfaceContainerHigh
    } else {
        MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val innerPillTint = MaterialTheme.colorScheme.primaryContainer

    Box(modifier = modifier.fillMaxSize()) {
        if (overlaySurfaceActive) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.34f * pOverlay))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClickLabel = "Close menu",
                        onClick = { onToggleMenu(false) },
                    ),
            )
        }

        // Single continuous frosted blur surface anchored concentrically at the bottom
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = outerMargin)
                .padding(bottom = (outerMargin * 0.7f).coerceAtLeast(8.dp))
                .offset { IntOffset(animatedDragX.roundToInt(), 0) }
                .fillMaxWidth()
                .onGloballyPositioned { coords ->
                    val pos = coords.positionInRoot()
                    boundsLeftState.floatValue = pos.x
                    boundsTopState.floatValue = pos.y
                }
                .shadow(
                    elevation = (10f + 8f * pOverlay).dp,
                    shape = shape,
                    ambientColor = Color.Black.copy(alpha = if (isDark) 0.45f else 0.18f),
                    spotColor = Color.Black.copy(alpha = if (isDark) 0.45f else 0.18f),
                )
                .clip(shape),
        ) {
            // 1. Tinted GPU frosted blur backdrop (sibling GraphicsLayer -> Gaussian blur)
            FrostedBlurBackdropLayer(
                contentLayer = contentLayer,
                boundsLeftInRootState = boundsLeftState,
                boundsTopInRootState = boundsTopState,
                isDark = isDark,
                tintColor = glassTintColor,
                cornerRadius = cornerRadius,
                blurAmount = glassBlurAmount,
                extraBlur = 0.78f * pOverlay,
                pressGlowState = pressGlowState,
                modifier = Modifier.matchParentSize(),
            )

            // 2. Unified content: Clear Browser's exact .layout clip-reveal above the bottom pill row
            val isNowPlayingQueueMode = activeTab == MusicTab.NOW_PLAYING && currentTrack != null
            // Latch drawer content mode synchronously on open/close and retain the last open mode
            // only while collapsing so switching tabs never flashes the wrong drawer for 1 frame.
            var lastOpenQueueMode by remember { mutableStateOf(isNowPlayingQueueMode) }
            SideEffect {
                if (menuExpanded) lastOpenQueueMode = isNowPlayingQueueMode
            }
            val drawerQueueMode = if (menuExpanded || !overlaySurfaceActive) {
                isNowPlayingQueueMode
            } else {
                lastOpenQueueMode
            }
            Column(modifier = Modifier.fillMaxWidth()) {
                if (overlaySurfaceActive) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clipToBounds()
                            .pointerInput(Unit) { detectTapGestures {} }
                            .layout { measurable, constraints ->
                                val placeable = measurable.measure(
                                    constraints.copy(minHeight = 0),
                                )
                                val p = overlayExpandState.value.coerceIn(0f, 1f)
                                val h = (placeable.height * p).roundToInt().coerceAtLeast(0)
                                layout(placeable.width, h) {
                                    placeable.place(0, h - placeable.height)
                                }
                            },
                    ) {
                        if (drawerQueueMode) {
                            OrganicQueueDrawerContent(
                                queueTracks = queueTracks,
                                currentIndex = currentQueueIndex,
                                isPlaying = isPlaying,
                                isDark = isDark,
                                albumArtLoader = albumArtLoader,
                                onJumpToIndex = { idx ->
                                    onJumpToQueueIndex(idx)
                                    onToggleMenu(false)
                                },
                                onRemoveIndex = onRemoveQueueIndex,
                                onClearUpcoming = onClearUpcoming,
                                onClose = { onToggleMenu(false) },
                            )
                        } else {
                            OrganicTabMenuContent(
                                activeTab = activeTab,
                                isDark = isDark,
                                innerPillTint = innerPillTint,
                                onSelectTab = { tab ->
                                    onToggleMenu(false)
                                    onSelectTab(tab)
                                },
                            )
                        }
                    }
                }

                val latestHasTrack by rememberUpdatedState(currentTrack != null)
                val latestHasNext by rememberUpdatedState(nextTrack != null)
                val latestHasPrev by rememberUpdatedState(prevTrack != null)
                val latestIsQueueMode by rememberUpdatedState(isNowPlayingQueueMode)
                val pillGestureModifier = Modifier.pointerInput(Unit) {
                    var accumX = 0f
                    var accumY = 0f
                    var handledVertical = false
                    var gestureBlocked = false
                    try {
                        detectDragGestures(
                            onDragStart = {
                                accumX = 0f
                                accumY = 0f
                                handledVertical = false
                                gestureBlocked = isSettlingSwipe
                                if (!gestureBlocked) {
                                    pressGlowTarget.floatValue = 0.55f
                                }
                            },
                            onDragCancel = {
                                horizontalDragPx = 0f
                                pressGlowTarget.floatValue = 0f
                                snapJob?.cancel()
                                if (!isSettlingSwipe && !gestureBlocked) {
                                    scope.launch {
                                        contentSlidePx.animateTo(
                                            targetValue = 0f,
                                            animationSpec = spring(dampingRatio = 0.85f, stiffness = 560f),
                                        )
                                    }
                                }
                                gestureBlocked = false
                            },
                            onDragEnd = {
                                pressGlowTarget.floatValue = 0f
                                horizontalDragPx = 0f
                                snapJob?.cancel()
                                if (isSettlingSwipe || gestureBlocked) {
                                    gestureBlocked = false
                                    return@detectDragGestures
                                }
                                if (handledVertical || !latestHasTrack) {
                                    scope.launch {
                                        contentSlidePx.animateTo(
                                            targetValue = 0f,
                                            animationSpec = spring(dampingRatio = 0.85f, stiffness = 560f),
                                        )
                                    }
                                    return@detectDragGestures
                                }

                                val goNext = accumX <= -latestSwipeThresholdPx && latestHasNext
                                val goPrev = accumX >= latestSwipeThresholdPx && latestHasPrev
                                if (latestIsQueueMode) {
                                    if (!latestMenuExpanded && (goNext || goPrev)) {
                                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                        if (goNext) latestOnNextTrack() else latestOnPreviousTrack()
                                    }
                                } else if (!latestMenuExpanded && (goNext || goPrev)) {
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    val targetX = if (goNext) -trackSlotWidthPx else trackSlotWidthPx
                                    val oldKey = latestTrackId to latestQueueIndex
                                    settlingFromKey = oldKey
                                    isSettlingSwipe = true
                                    scope.launch {
                                        try {
                                            contentSlidePx.animateTo(
                                                targetValue = targetX,
                                                animationSpec = tween(durationMillis = 190, easing = settleEasing),
                                            )
                                            if (goNext) latestOnNextTrack() else latestOnPreviousTrack()
                                            // Wait briefly for Media3 StateFlow to publish the new track/index;
                                            // MiniPlayerRow synchronously treats the transition frame as 0f.
                                            withTimeoutOrNull(250L) {
                                                snapshotFlow { latestTrackId to latestQueueIndex }.first { it != oldKey }
                                            }
                                            contentSlidePx.snapTo(0f)
                                        } finally {
                                            settlingFromKey = null
                                            isSettlingSwipe = false
                                        }
                                    }
                                } else {
                                    scope.launch {
                                        contentSlidePx.animateTo(
                                            targetValue = 0f,
                                            animationSpec = spring(dampingRatio = 0.85f, stiffness = 560f),
                                        )
                                    }
                                }
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                if (isSettlingSwipe || gestureBlocked) return@detectDragGestures
                                accumX += dragAmount.x
                                accumY += dragAmount.y

                                if (!handledVertical && abs(accumY) > abs(accumX) * 1.15f) {
                                    if (!latestMenuExpanded && accumY <= -latestSwipeUpThresholdPx) {
                                        handledVertical = true
                                        horizontalDragPx = 0f
                                        pressGlowTarget.floatValue = 0f
                                        snapJob?.cancel()
                                        snapJob = scope.launch { contentSlidePx.snapTo(0f) }
                                        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                                        latestOnToggleMenu(true)
                                    } else if (latestMenuExpanded && accumY >= latestSwipeUpThresholdPx) {
                                        handledVertical = true
                                        horizontalDragPx = 0f
                                        pressGlowTarget.floatValue = 0f
                                        snapJob?.cancel()
                                        snapJob = scope.launch { contentSlidePx.snapTo(0f) }
                                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                        latestOnToggleMenu(false)
                                    }
                                } else if (!handledVertical && !latestMenuExpanded && latestHasTrack) {
                                    if (latestIsQueueMode) {
                                        horizontalDragPx = (accumX * 0.28f).coerceIn(-36f, 36f)
                                    } else {
                                        val canMove = (accumX < 0f && latestHasNext) || (accumX > 0f && latestHasPrev)
                                        val maxW = trackSlotWidthPx.coerceAtLeast(1f)
                                        val slide = if (canMove) {
                                            accumX.coerceIn(-maxW, maxW)
                                        } else {
                                            (accumX * 0.18f).coerceIn(-42f, 42f)
                                        }
                                        // Subtle edge rubber-band on pill shell when blocked
                                        horizontalDragPx = if (canMove) 0f else (accumX * 0.08f).coerceIn(-12f, 12f)
                                        snapJob?.cancel()
                                        snapJob = scope.launch { contentSlidePx.snapTo(slide) }
                                    }
                                }
                            },
                        )
                    } finally {
                        pressGlowTarget.floatValue = 0f
                    }
                }

                // On Now Playing, the UP NEXT pill morphs directly INTO the Queue drawer
                // (fading & collapsing away as the drawer expands instead of stacking underneath it).
                // Keep `.layout` unconditional so `pillGestureModifier`'s pointerInput node is never
                // torn down mid-gesture when `overlaySurfaceActive` flips.
                val latestQueueMode by rememberUpdatedState(isNowPlayingQueueMode)
                val pillRowMod = pillGestureModifier
                    .clipToBounds()
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints.copy(minHeight = 0))
                        if (!latestQueueMode) {
                            layout(placeable.width, placeable.height) {
                                placeable.place(0, 0)
                            }
                        } else {
                            val keep = (1f - overlayExpandState.value.coerceIn(0f, 1f))
                            val h = (placeable.height * keep).roundToInt().coerceAtLeast(0)
                            layout(placeable.width, h) {
                                placeable.placeWithLayer(0, 0) {
                                    alpha = (keep * 1.4f - 0.15f).coerceIn(0f, 1f)
                                }
                            }
                        }
                    }
                AnimatedContent(
                    targetState = isNowPlayingQueueMode,
                    transitionSpec = { fadeIn(chromeFadeSpec()) togetherWith fadeOut(chromeFadeSpec()) },
                    label = "pillMode",
                    modifier = pillRowMod,
                ) { inNowPlaying ->
                    if (inNowPlaying) {
                        NowPlayingPillRow(
                            nextTrack = nextTrack,
                            queueCount = queueCount,
                            menuExpanded = menuExpanded,
                            isDark = isDark,
                            albumArtLoader = albumArtLoader,
                            pillHeight = pillHeight,
                            onTapUpNext = { onToggleMenu(!menuExpanded) },
                            onToggleMenuButton = { onToggleMenu(!menuExpanded) },
                        )
                    } else {
                        MiniPlayerRow(
                            currentTrack = currentTrack,
                            currentQueueIndex = currentQueueIndex,
                            isSettlingSwipe = isSettlingSwipe,
                            settlingFromKey = settlingFromKey,
                            nextTrack = nextTrack,
                            prevTrack = prevTrack,
                            contentSlidePxState = contentSlidePx.asState(),
                            onSlotWidthChanged = { w ->
                                if (w > 40f) trackSlotWidthPx = w
                            },
                            isPlaying = isPlaying,
                            isDark = isDark,
                            albumArtLoader = albumArtLoader,
                            pillHeight = pillHeight,
                            onTapBody = {
                                if (menuExpanded) {
                                    onToggleMenu(false)
                                } else if (currentTrack == null) {
                                    onToggleMenu(true)
                                } else {
                                    onTapPill()
                                }
                            },
                            onTogglePlayPause = onTogglePlayPause,
                        )
                    }
                }
            }

            // 3. Progress bar: curved rim around the entire outer perimeter OR straight line along bottom
            if (currentTrack != null) {
                val activeStroke = lerp(
                    MaterialTheme.colorScheme.primary,
                    MaterialTheme.colorScheme.onBackground,
                    0.14f,
                ).copy(alpha = if (isDark) 0.85f else 0.80f)
                val trackStroke = (if (isDark) Color.White else Color.Black).copy(alpha = 0.16f)
                if (curvedProgressEnabled) {
                    CurvedPillProgressBar(
                        progressState = progressState,
                        cornerRadius = cornerRadius,
                        activeColor = activeStroke,
                        trackColor = trackStroke,
                        strokeWidth = 2.4.dp,
                        modifier = Modifier.matchParentSize(),
                    )
                } else {
                    // Flush bottom progress bar inset past the rounded corner chord so 0%–100% stays fully visible
                    androidx.compose.foundation.Canvas(modifier = Modifier.matchParentSize()) {
                        val barH = 3.dp.toPx()
                        val y = size.height - barH
                        val insetX = PillGeometry.clampedRadiusPx(cornerRadius.toPx(), size.width, size.height)
                        val usableW = (size.width - insetX * 2f).coerceAtLeast(1f)
                        drawRect(
                            color = trackStroke,
                            topLeft = androidx.compose.ui.geometry.Offset(insetX, y),
                            size = androidx.compose.ui.geometry.Size(usableW, barH),
                        )
                        val fillW = usableW * progressState.value.coerceIn(0f, 1f)
                        if (fillW > 0.5f) {
                            drawRect(
                                color = activeStroke,
                                topLeft = androidx.compose.ui.geometry.Offset(insetX, y),
                                size = androidx.compose.ui.geometry.Size(fillW, barH),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OrganicTabMenuContent(
    activeTab: MusicTab,
    isDark: Boolean,
    innerPillTint: Color,
    onSelectTab: (MusicTab) -> Unit,
) {
    val dividerColor = if (isDark) Color.White.copy(alpha = 0.13f) else Color.Black.copy(alpha = 0.09f)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 18.dp, start = 16.dp, end = 16.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OrganicGridPill(
                icon = Icons.AutoMirrored.Rounded.QueueMusic,
                label = "Queue",
                selected = activeTab == MusicTab.QUEUE,
                isDark = isDark,
                tintColor = innerPillTint,
                onClick = { onSelectTab(MusicTab.QUEUE) },
                modifier = Modifier.weight(1f),
            )
            OrganicGridPill(
                icon = Icons.Rounded.GraphicEq,
                label = "Tracks",
                selected = activeTab == MusicTab.TRACKS,
                isDark = isDark,
                tintColor = innerPillTint,
                onClick = { onSelectTab(MusicTab.TRACKS) },
                modifier = Modifier.weight(1f),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OrganicGridPill(
                icon = Icons.Rounded.Album,
                label = "Albums",
                selected = activeTab == MusicTab.ALBUMS,
                isDark = isDark,
                tintColor = innerPillTint,
                onClick = { onSelectTab(MusicTab.ALBUMS) },
                modifier = Modifier.weight(1f),
            )
            OrganicGridPill(
                icon = Icons.Rounded.Person,
                label = "Artists",
                selected = activeTab == MusicTab.ARTISTS,
                isDark = isDark,
                tintColor = innerPillTint,
                onClick = { onSelectTab(MusicTab.ARTISTS) },
                modifier = Modifier.weight(1f),
            )
        }

        HorizontalDivider(
            color = dividerColor,
            thickness = 0.6.dp,
            modifier = Modifier.padding(vertical = 2.dp),
        )

        OrganicMenuListRow(
            icon = Icons.Rounded.Search,
            label = "Search",
            selected = activeTab == MusicTab.SEARCH,
            onClick = { onSelectTab(MusicTab.SEARCH) },
        )
        OrganicMenuListRow(
            icon = Icons.Rounded.Settings,
            label = "Settings",
            selected = activeTab == MusicTab.SETTINGS,
            onClick = { onSelectTab(MusicTab.SETTINGS) },
        )

        HorizontalDivider(
            color = dividerColor,
            thickness = 0.6.dp,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun OrganicGridPill(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    isDark: Boolean,
    tintColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val (bgBrush, borderStroke) = rememberFrostedSurfaceStyle(isDark, tintColor)
    val selectedBg = MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.28f else 0.20f)
    val selectedBorder = MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.58f else 0.48f)
    val contentColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface

    val baseMod = modifier
        .height(48.dp)
        .clip(CircleShape)
        .let { m ->
            if (selected) {
                m.background(selectedBg).border(1.dp, selectedBorder, CircleShape)
            } else {
                m.background(bgBrush).border(borderStroke, CircleShape)
            }
        }
        .clickable(onClick = onClick)
        .padding(horizontal = 16.dp)

    Row(
        modifier = baseMod,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = label,
            color = contentColor,
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun OrganicMenuListRow(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint.copy(alpha = if (selected) 1f else 0.85f),
            modifier = Modifier.size(21.dp),
        )
        Text(
            text = label,
            color = tint,
            fontSize = 15.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        )
    }
}

@Composable
private fun MiniPlayerRow(
    currentTrack: Track?,
    currentQueueIndex: Int,
    isSettlingSwipe: Boolean,
    settlingFromKey: Pair<Long?, Int>?,
    nextTrack: Track?,
    prevTrack: Track?,
    contentSlidePxState: State<Float>,
    onSlotWidthChanged: (Float) -> Unit,
    isPlaying: Boolean,
    isDark: Boolean,
    albumArtLoader: AlbumArtLoader,
    pillHeight: androidx.compose.ui.unit.Dp,
    onTapBody: () -> Unit,
    onTogglePlayPause: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val textColor = MaterialTheme.colorScheme.onSurface
    val subTextColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.70f)
    var slotWidthPx by remember { mutableFloatStateOf(1f) }

    // Pre-warm adjacent pill covers so dragging reveals crisp art on frame 1
    LaunchedEffect(nextTrack?.id, prevTrack?.id) {
        nextTrack?.let {
            albumArtLoader.loadImage(it.contentUri, it.albumArtUri, targetSizePx = 160, allowSlowFallback = true)
        }
        prevTrack?.let {
            albumArtLoader.loadImage(it.contentUri, it.albumArtUri, targetSizePx = 160, allowSlowFallback = true)
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(pillHeight)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onTapBody,
            )
            .padding(start = 10.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxSize()
                .clipToBounds()
                .onSizeChanged { size ->
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    slotWidthPx = w
                    onSlotWidthChanged(w)
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            val currentKey = currentTrack?.id to currentQueueIndex
            val slidePx = if (isSettlingSwipe && settlingFromKey != null && currentKey != settlingFromKey) {
                0f
            } else {
                contentSlidePxState.value
            }

            // Incoming next track peeking smoothly from the right
            if (nextTrack != null && slidePx < -0.5f) {
                TrackInfoCell(
                    track = nextTrack,
                    isDark = isDark,
                    albumArtLoader = albumArtLoader,
                    textColor = textColor,
                    subTextColor = subTextColor,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            translationX = slotWidthPx + slidePx
                            val prog = ((-slidePx) / slotWidthPx).coerceIn(0f, 1f)
                            alpha = 0.45f + 0.55f * prog
                        },
                )
            }

            // Incoming previous track peeking smoothly from the left
            if (prevTrack != null && slidePx > 0.5f) {
                TrackInfoCell(
                    track = prevTrack,
                    isDark = isDark,
                    albumArtLoader = albumArtLoader,
                    textColor = textColor,
                    subTextColor = subTextColor,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            translationX = -slotWidthPx + slidePx
                            val prog = (slidePx / slotWidthPx).coerceIn(0f, 1f)
                            alpha = 0.45f + 0.55f * prog
                        },
                )
            }

            // Current track sliding smoothly out with the finger
            TrackInfoCell(
                track = currentTrack,
                isDark = isDark,
                albumArtLoader = albumArtLoader,
                textColor = textColor,
                subTextColor = subTextColor,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationX = slidePx
                        val prog = (abs(slidePx) / slotWidthPx).coerceIn(0f, 1f)
                        alpha = 1f - 0.50f * prog
                    },
            )
        }

        IconButton(
            onClick = {
                if (currentTrack != null) onTogglePlayPause() else onTapBody()
            },
            modifier = Modifier.size(46.dp),
        ) {
            Icon(
                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                contentDescription = if (currentTrack == null) "Open menu" else if (isPlaying) "Pause" else "Play",
                tint = textColor,
                modifier = Modifier.size(28.dp),
            )
        }
    }
}

@Composable
private fun TrackInfoCell(
    track: Track?,
    isDark: Boolean,
    albumArtLoader: AlbumArtLoader,
    textColor: Color,
    subTextColor: Color,
    modifier: Modifier = Modifier,
) {
    val cacheKey = remember(track?.id, track?.albumArtUri, track?.contentUri) {
        track?.let { albumArtLoader.cacheKeyFor(it.contentUri, it.albumArtUri, 160) }
    }
    var artBitmap by remember(cacheKey) {
        mutableStateOf<ImageBitmap?>(cacheKey?.let { albumArtLoader.cachedImage(it) })
    }
    LaunchedEffect(cacheKey) {
        if (track == null || cacheKey == null) {
            artBitmap = null
        } else if (artBitmap == null) {
            artBitmap = albumArtLoader.loadImage(
                track.contentUri,
                track.albumArtUri,
                targetSizePx = 160,
                allowSlowFallback = true,
            )
        }
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(
                    if (isDark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.08f),
                ),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = artBitmap
            if (bmp != null) {
                Image(
                    bitmap = bmp,
                    contentDescription = track?.album,
                    contentScale = ContentScale.Crop,
                    filterQuality = FilterQuality.High,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.MusicNote,
                    contentDescription = null,
                    tint = textColor.copy(alpha = 0.6f),
                    modifier = Modifier.size(22.dp),
                )
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 6.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = track?.title ?: "Nothing playing",
                color = textColor,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = track?.displayArtist ?: "Swipe up",
                color = subTextColor,
                fontSize = 12.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Contextual pill layout shown on Now Playing so the bottom bar carries useful, non-redundant info:
 * - Left/center: Up Next track cover + title (taps straight into Queue)
 * - Right: Queue drawer chevron toggle (in addition to swipe-up)
 */
@Composable
private fun NowPlayingPillRow(
    nextTrack: Track?,
    queueCount: Int,
    menuExpanded: Boolean,
    isDark: Boolean,
    albumArtLoader: AlbumArtLoader,
    pillHeight: androidx.compose.ui.unit.Dp,
    onTapUpNext: () -> Unit,
    onToggleMenuButton: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cacheKey = remember(nextTrack?.id, nextTrack?.albumArtUri, nextTrack?.contentUri) {
        nextTrack?.let { albumArtLoader.cacheKeyFor(it.contentUri, it.albumArtUri, 112) }
    }
    var artBitmap by remember(cacheKey) {
        mutableStateOf<ImageBitmap?>(cacheKey?.let { albumArtLoader.cachedImage(it) })
    }
    LaunchedEffect(cacheKey) {
        if (nextTrack == null || cacheKey == null) {
            artBitmap = null
        } else if (artBitmap == null) {
            artBitmap = albumArtLoader.loadImage(
                nextTrack.contentUri,
                nextTrack.albumArtUri,
                targetSizePx = 112,
                allowSlowFallback = true,
            )
        }
    }

    val textColor = MaterialTheme.colorScheme.onSurface
    val subTextColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(pillHeight)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onTapUpNext,
            )
            .padding(start = 10.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(
                    if (isDark) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.08f),
                ),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = artBitmap
            if (bmp != null) {
                Image(
                    bitmap = bmp,
                    contentDescription = nextTrack?.title,
                    contentScale = ContentScale.Crop,
                    filterQuality = FilterQuality.High,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                    contentDescription = "Queue",
                    tint = textColor.copy(alpha = 0.72f),
                    modifier = Modifier.size(22.dp),
                )
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = if (nextTrack != null) "UP NEXT" else "QUEUE",
                color = MaterialTheme.colorScheme.primary,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp,
                maxLines = 1,
            )
            Text(
                text = if (nextTrack != null) {
                    "${nextTrack.title} · ${nextTrack.displayArtist}"
                } else {
                    if (queueCount == 1) "End of queue · 1 track" else "End of queue · $queueCount tracks"
                },
                color = if (nextTrack != null) textColor else subTextColor,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        val chevronRotation by animateFloatAsState(
            targetValue = if (menuExpanded) 180f else 0f,
            animationSpec = chromeSpatialSpring(),
            label = "queueChevronRotation",
        )
        IconButton(
            onClick = onToggleMenuButton,
            modifier = Modifier.size(46.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowUp,
                contentDescription = if (menuExpanded) "Close queue" else "Open queue",
                tint = textColor.copy(alpha = 0.85f),
                modifier = Modifier
                    .size(26.dp)
                    .graphicsLayer { rotationZ = chevronRotation },
            )
        }
    }
}

@Composable
private fun OrganicQueueDrawerContent(
    queueTracks: List<Track>,
    currentIndex: Int,
    isPlaying: Boolean,
    isDark: Boolean,
    albumArtLoader: AlbumArtLoader,
    onJumpToIndex: (Int) -> Unit,
    onRemoveIndex: (Int) -> Unit,
    onClearUpcoming: () -> Unit,
    onClose: () -> Unit,
) {
    val view = LocalView.current
    val density = LocalDensity.current
    val swipeDownThresholdPx = with(density) { 28.dp.toPx() }
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = currentIndex.coerceAtLeast(0),
    )

    val latestOnClose by rememberUpdatedState(onClose)
    val latestSwipeDownThresholdPx by rememberUpdatedState(swipeDownThresholdPx)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 14.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(Unit) {
                    var accumY = 0f
                    var dismissed = false
                    detectDragGestures(
                        onDragStart = {
                            accumY = 0f
                            dismissed = false
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            accumY += dragAmount.y
                            if (!dismissed && accumY >= latestSwipeDownThresholdPx) {
                                dismissed = true
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                latestOnClose()
                            }
                        },
                    )
                }
                .padding(start = 20.dp, end = 14.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Queue",
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = if (queueTracks.size == 1) "1 track" else "${queueTracks.size} tracks",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                )
            }
            if (queueTracks.size > 1) {
                TextButton(onClick = onClearUpcoming) {
                    Text("Clear")
                }
            }
            IconButton(
                onClick = onClose,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = "Close queue",
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                    modifier = Modifier.size(24.dp),
                )
            }
        }

        if (queueTracks.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(96.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Queue is empty",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 14.sp,
                )
            }
        } else {
            val topFadeState = animateFloatAsState(
                targetValue = if (listState.canScrollBackward) 1f else 0f,
                animationSpec = chromeFadeSpec(),
                label = "queueTopFade",
            )
            val bottomFadeState = animateFloatAsState(
                targetValue = if (listState.canScrollForward) 1f else 0f,
                animationSpec = chromeFadeSpec(),
                label = "queueBottomFade",
            )
            val needsEdgeFade by remember {
                derivedStateOf {
                    listState.canScrollBackward || listState.canScrollForward ||
                        topFadeState.value > 0.001f || bottomFadeState.value > 0.001f
                }
            }
            LazyColumn(
                state = listState,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    start = 12.dp,
                    end = 12.dp,
                    top = 4.dp,
                    bottom = 18.dp,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 342.dp)
                    .let { base ->
                        if (!needsEdgeFade) {
                            base
                        } else {
                            base
                                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                                .drawWithContent {
                                    drawContent()
                                    val h = size.height.coerceAtLeast(1f)
                                    val fadePx = 28.dp.toPx()
                                    val topStop = (fadePx / h).coerceIn(0f, 0.25f)
                                    val botStop = (1f - fadePx / h).coerceIn(0.75f, 1f)
                                    drawRect(
                                        brush = Brush.verticalGradient(
                                            0f to Color.Black.copy(alpha = 1f - topFadeState.value),
                                            topStop to Color.Black,
                                            botStop to Color.Black,
                                            1f to Color.Black.copy(alpha = 1f - bottomFadeState.value),
                                        ),
                                        blendMode = BlendMode.DstIn,
                                    )
                                }
                        }
                    },
            ) {
                itemsIndexed(
                    items = queueTracks,
                    key = { idx, track -> "q_${track.id}_$idx" },
                ) { index, track ->
                    val isCurrent = index == currentIndex
                    val rowBg = if (isCurrent) {
                        MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.20f else 0.14f)
                    } else {
                        Color.Transparent
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(54.dp)
                            .padding(vertical = 2.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(rowBg)
                            .clickable { onJumpToIndex(index) }
                            .padding(start = 6.dp, end = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AlbumArtImage(
                            contentUri = track.contentUri,
                            albumArtUri = track.albumArtUri,
                            albumArtLoader = albumArtLoader,
                            sizePx = 112,
                            cornerRadius = 9.dp,
                            modifier = Modifier.size(38.dp),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Text(
                                    text = track.title,
                                    color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                    fontSize = 14.sp,
                                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (isCurrent && isPlaying) {
                                    Icon(
                                        imageVector = Icons.Rounded.GraphicEq,
                                        contentDescription = "Playing",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                            }
                            Text(
                                text = track.displayArtist,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(
                            onClick = { onRemoveIndex(index) },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Remove ${track.title} from queue",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                                modifier = Modifier.size(17.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
