package dev.clearmusic.feature.nowplaying

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.clearmusic.core.automix.AutomixUiState
import dev.clearmusic.core.data.AlbumArtLoader
import dev.clearmusic.core.data.LyricsDoc
import dev.clearmusic.core.data.RepeatMode
import dev.clearmusic.core.data.Track
import dev.clearmusic.core.data.formatDuration
import dev.clearmusic.core.theme.SfProDisplayFontFamily
import dev.clearmusic.feature.common.AlbumArtImage
import dev.clearmusic.feature.common.BOTTOM_PILL_CLEARANCE
import dev.clearmusic.feature.common.ClearIcons
import dev.clearmusic.feature.lyrics.InstrumentalDots
import dev.clearmusic.feature.lyrics.LyricDisplayItem
import dev.clearmusic.feature.lyrics.WordWipeText
import dev.clearmusic.feature.lyrics.buildLyricDisplayTimeline
import dev.clearmusic.feature.lyrics.findActiveTimelineIndex
import dev.clearmusic.feature.lyrics.rememberSmoothPositionMs

/**
 * Minimal full-screen vibrant Now Playing view:
 * - Whisper-minimal top chevron
 * - Large rounded album cover (**tapping opens full Lyrics**)
 * - 3-line vertically stacked rolling lyric reel directly below the cover (non-focused lines
 *   smaller & faded, focused middle line glides up cleanly on every transition with L-to-R word wipe)
 * - Track title, artist, sleek seekbar, balanced transport controls
 */
@Composable
fun NowPlayingScreen(
    track: Track?,
    lyrics: LyricsDoc?,
    isPlaying: Boolean,
    shuffleEnabled: Boolean,
    repeatMode: RepeatMode,
    positionMsState: State<Long>,
    durationMs: Long,
    albumArtLoader: AlbumArtLoader,
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenLyrics: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    automixUiState: AutomixUiState = AutomixUiState(),
    previewListState: LazyListState? = null,
    sharedSmoothPosMsState: State<Long>? = null,
) {
    val smoothPosMsState = sharedSmoothPosMsState
        ?: rememberSmoothPositionMs(positionMsState, isPlaying && lyrics?.synced == true)
    val timeline = remember(lyrics?.version) {
        lyrics?.takeIf { it.synced }?.let { buildLyricDisplayTimeline(it) }.orEmpty()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(bottom = BOTTOM_PILL_CLEARANCE),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onDismiss) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = "Back",
                    tint = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.85f),
                    modifier = Modifier.size(28.dp),
                )
            }
            if (automixUiState.isMixing) {
                val label = automixUiState.activePlan?.summary?.takeIf { it.isNotBlank() }?.let { "Mixing · $it" } ?: "Mixing"
                Row(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .padding(horizontal = 8.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.65f))
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                    )
                    Text(
                        text = label,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            IconButton(onClick = onOpenSettings) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = "Settings",
                    tint = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.78f),
                    modifier = Modifier.size(22.dp),
                )
            }
        }

        if (track == null) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Nothing playing",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 16.sp,
                )
            }
            return
        }

        Spacer(modifier = Modifier.height(6.dp))

        // Large prominent cover art — fills up to min(width - 48dp, remainingHeight) without losing space to weighted spacers
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            AlbumArtImage(
                contentUri = track.contentUri,
                albumArtUri = track.albumArtUri,
                albumArtLoader = albumArtLoader,
                sizePx = 900,
                cornerRadius = 24.dp,
                deferForFling = false,
                allowSlowFallback = true,
                contentDescription = "Open lyrics",
                modifier = Modifier
                    .aspectRatio(1f, matchHeightConstraintsFirst = false)
                    .shadow(
                        elevation = 22.dp,
                        shape = RoundedCornerShape(24.dp),
                        ambientColor = Color.Black.copy(alpha = 0.45f),
                        spotColor = Color.Black.copy(alpha = 0.45f),
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onOpenLyrics,
                    ),
            )
        }

        // 3-line vertically stacked rolling lyrics strip directly below album cover
        if (timeline.isNotEmpty() && lyrics != null) {
            Spacer(modifier = Modifier.height(10.dp))
            ThreeLineRollingLyrics(
                lyricsVersion = lyrics.version,
                timeline = timeline,
                posMsState = smoothPosMsState,
                onClick = onOpenLyrics,
                listState = previewListState,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 26.dp),
        ) {
            Text(
                text = track.title,
                fontFamily = SfProDisplayFontFamily,
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.4).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = track.displayArtist,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        NowPlayingSeekBar(
            trackId = track.id,
            positionMsState = positionMsState,
            durationMs = durationMs.coerceAtLeast(track.durationMs).coerceAtLeast(1L),
            onSeekTo = onSeekTo,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 26.dp),
        )

        Spacer(modifier = Modifier.height(6.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onToggleShuffle) {
                Icon(
                    imageVector = ClearIcons.Shuffle,
                    contentDescription = "Shuffle",
                    tint = if (shuffleEnabled) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onBackground.copy(alpha = 0.55f)
                    },
                    modifier = Modifier.size(23.dp),
                )
            }

            IconButton(
                onClick = onPrevious,
                modifier = Modifier.size(52.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.SkipPrevious,
                    contentDescription = "Previous",
                    tint = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.size(36.dp),
                )
            }

            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onBackground)
                    .clickable(onClick = onTogglePlayPause),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (isPlaying) "Pause" else "Play",
                    tint = MaterialTheme.colorScheme.background,
                    modifier = Modifier.size(34.dp),
                )
            }

            IconButton(
                onClick = onNext,
                modifier = Modifier.size(52.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.SkipNext,
                    contentDescription = "Next",
                    tint = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.size(36.dp),
                )
            }

            IconButton(onClick = onCycleRepeat) {
                val icon = if (repeatMode == RepeatMode.ONE) ClearIcons.RepeatOne else ClearIcons.Repeat
                val tint = if (repeatMode != RepeatMode.OFF) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onBackground.copy(alpha = 0.55f)
                }
                Icon(
                    imageVector = icon,
                    contentDescription = "Repeat",
                    tint = tint,
                    modifier = Modifier.size(23.dp),
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
    }
}

/**
 * 3-line vertically stacked rolling lyric preview:
 * - Shows previous line (top, smaller/faded), current line (center, full size with L-to-R word
 *   wipe or animated triple dots), and next line (bottom, smaller/faded).
 * - Smoothly glides upward via `LazyListState.animateScrollToItem` whenever the active line changes.
 */
@Composable
private fun ThreeLineRollingLyrics(
    lyricsVersion: Long,
    timeline: List<LyricDisplayItem>,
    posMsState: State<Long>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState? = null,
) {
    val initialIdx = remember(lyricsVersion) {
        if (timeline.isNotEmpty()) {
            findActiveTimelineIndex(timeline, posMsState.value).coerceIn(0, timeline.lastIndex)
        } else {
            0
        }
    }
    val resolvedListState = listState ?: rememberLazyListState(initialFirstVisibleItemIndex = initialIdx)
    val scrollEasing = remember { CubicBezierEasing(0.22f, 1f, 0.36f, 1f) }
    val activeIndex by remember(lyricsVersion, timeline) {
        derivedStateOf { findActiveTimelineIndex(timeline, posMsState.value) }
    }

    var alignedVersion by remember { mutableLongStateOf(-1L) }
    LaunchedEffect(activeIndex, lyricsVersion) {
        if (timeline.isEmpty()) return@LaunchedEffect
        val target = activeIndex.coerceIn(0, timeline.lastIndex)
        val isInitialForTrack = alignedVersion != lyricsVersion
        alignedVersion = lyricsVersion
        val info = resolvedListState.layoutInfo
        val visible = info.visibleItemsInfo.firstOrNull { it.index == target }
        if (isInitialForTrack) {
            if (visible != null) {
                val desiredTopInBox = (info.viewportSize.height - visible.size) * 0.5f
                val currentTopInBox = (info.beforeContentPadding + visible.offset).toFloat()
                val delta = currentTopInBox - desiredTopInBox
                if (kotlin.math.abs(delta) > 4f) {
                    resolvedListState.scrollToItem(
                        index = target,
                        scrollOffset = (-(desiredTopInBox - info.beforeContentPadding).toInt()).coerceAtLeast(0),
                    )
                }
            } else {
                resolvedListState.scrollToItem(index = target, scrollOffset = 0)
                androidx.compose.runtime.withFrameNanos {}
                val postInfo = resolvedListState.layoutInfo
                val postVis = postInfo.visibleItemsInfo.firstOrNull { it.index == target }
                if (postVis != null) {
                    val desiredTopInBox = (postInfo.viewportSize.height - postVis.size) * 0.5f
                    val off = (-(desiredTopInBox - postInfo.beforeContentPadding).toInt()).coerceAtLeast(0)
                    resolvedListState.scrollToItem(index = target, scrollOffset = off)
                }
            }
        } else if (visible != null) {
            val desiredTopInBox = (info.viewportSize.height - visible.size) * 0.5f
            val currentTopInBox = (info.beforeContentPadding + visible.offset).toFloat()
            val delta = currentTopInBox - desiredTopInBox
            if (kotlin.math.abs(delta) > 1f) {
                if (kotlin.math.abs(delta) < 600f) {
                    resolvedListState.animateScrollBy(
                        value = delta,
                        animationSpec = tween(durationMillis = 420, easing = scrollEasing),
                    )
                } else {
                    val scrollOffset = -(desiredTopInBox - info.beforeContentPadding).toInt()
                    resolvedListState.scrollToItem(index = target, scrollOffset = scrollOffset.coerceAtLeast(0))
                }
            }
        } else {
            resolvedListState.scrollToItem(index = target, scrollOffset = 0)
            androidx.compose.runtime.withFrameNanos {}
            val postInfo = resolvedListState.layoutInfo
            val postVis = postInfo.visibleItemsInfo.firstOrNull { it.index == target }
            if (postVis != null) {
                val desiredTopInBox = (postInfo.viewportSize.height - postVis.size) * 0.5f
                val off = (-(desiredTopInBox - postInfo.beforeContentPadding).toInt()).coerceAtLeast(0)
                resolvedListState.scrollToItem(index = target, scrollOffset = off)
            }
        }
    }

    val totalHeight = 122.dp
    val onBg = MaterialTheme.colorScheme.onBackground

    BoxWithConstraints(
        modifier = modifier
            .height(totalHeight)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
    ) {
        val edgePad = maxHeight * 0.42f
        val fadeBrush = remember {
            Brush.verticalGradient(
                0f to Color.Transparent,
                0.20f to Color.Black,
                0.80f to Color.Black,
                1f to Color.Transparent,
            )
        }
        LazyColumn(
            state = resolvedListState,
            userScrollEnabled = false,
            contentPadding = PaddingValues(vertical = edgePad),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                .drawWithContent {
                    drawContent()
                    drawRect(
                        brush = fadeBrush,
                        blendMode = BlendMode.DstIn,
                    )
                },
        ) {
            itemsIndexed(
                items = timeline,
                key = { idx, item ->
                    when (item) {
                        is LyricDisplayItem.SungLine -> "${lyricsVersion}_pL_${item.lineIndex}_$idx"
                        is LyricDisplayItem.InstrumentalBreak -> "${lyricsVersion}_pB_${item.id}"
                    }
                },
            ) { index, item ->
                val isFocused = index == activeIndex
                val scale by animateFloatAsState(
                    targetValue = if (isFocused) 1.0f else 0.80f,
                    animationSpec = tween(durationMillis = 260),
                    label = "previewScale",
                )
                val hasWordWipe = item is LyricDisplayItem.SungLine && item.line.words.isNotEmpty()
                val alpha by animateFloatAsState(
                    // WordWipeText renders base text at 0.36f already, so keep layer alpha at 1.0f to avoid double-dimming
                    targetValue = if (isFocused || hasWordWipe) 1.0f else 0.36f,
                    animationSpec = tween(durationMillis = if (isFocused && hasWordWipe) 0 else 260),
                    label = "previewAlpha",
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 28.dp)
                        .padding(vertical = 2.dp)
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            this.alpha = alpha
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    when (item) {
                        is LyricDisplayItem.InstrumentalBreak -> {
                            InstrumentalDots(
                                startMs = item.startMs,
                                endMs = item.endMs,
                                posMsState = posMsState,
                                color = onBg,
                                dotSize = 7.dp,
                                spacing = 7.dp,
                                isActive = isFocused,
                            )
                        }
                        is LyricDisplayItem.SungLine -> {
                            val line = item.line
                            if (line.words.isNotEmpty()) {
                                WordWipeText(
                                    line = line,
                                    isActive = isFocused,
                                    posMsState = posMsState,
                                    activeColor = onBg,
                                    fontSize = 18.sp,
                                    lineHeight = 23.sp,
                                    letterSpacing = (-0.25).sp,
                                    dimAlpha = 0.36f,
                                )
                            } else {
                                Text(
                                    text = line.text,
                                    fontFamily = SfProDisplayFontFamily,
                                    fontSize = 18.sp,
                                    lineHeight = 23.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = (-0.25).sp,
                                    color = onBg,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NowPlayingSeekBar(
    trackId: Long,
    positionMsState: State<Long>,
    durationMs: Long,
    onSeekTo: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    var isDragging by remember(trackId) { mutableStateOf(false) }
    var dragFraction by remember(trackId) { mutableFloatStateOf(0f) }
    var pendingSeekMs by remember(trackId) { mutableStateOf<Long?>(null) }
    val latestOnSeekTo by rememberUpdatedState(onSeekTo)
    val latestDurationMs by rememberUpdatedState(durationMs)

    val rawLivePos = positionMsState.value.coerceIn(0L, durationMs)
    LaunchedEffect(pendingSeekMs, trackId) {
        val target = pendingSeekMs ?: return@LaunchedEffect
        kotlinx.coroutines.withTimeoutOrNull(1_500L) {
            androidx.compose.runtime.snapshotFlow { positionMsState.value }.first {
                kotlin.math.abs(it - target) < 600L
            }
        }
        pendingSeekMs = null
    }
    val livePos = (pendingSeekMs ?: rawLivePos).coerceIn(0L, durationMs)
    val fraction = if (isDragging) dragFraction else (livePos.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    val displayPos = if (isDragging) (dragFraction * durationMs).toLong() else livePos

    val activeColor = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.92f)
    val inactiveColor = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.22f)
    val thumbColor = MaterialTheme.colorScheme.onBackground

    Column(modifier = modifier) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .pointerInput(trackId) {
                    detectTapGestures { offset ->
                        val dur = latestDurationMs.coerceAtLeast(1L)
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        val next = (offset.x / w).coerceIn(0f, 1f)
                        val targetMs = (next * dur).toLong()
                        pendingSeekMs = targetMs
                        latestOnSeekTo(targetMs)
                    }
                }
                .pointerInput(trackId) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            isDragging = true
                            pendingSeekMs = null
                            val w = size.width.toFloat().coerceAtLeast(1f)
                            dragFraction = (offset.x / w).coerceIn(0f, 1f)
                        },
                        onHorizontalDrag = { change, _ ->
                            change.consume()
                            val w = size.width.toFloat().coerceAtLeast(1f)
                            dragFraction = (change.position.x / w).coerceIn(0f, 1f)
                        },
                        onDragEnd = {
                            val dur = latestDurationMs.coerceAtLeast(1L)
                            val targetMs = (dragFraction * dur).toLong()
                            isDragging = false
                            pendingSeekMs = targetMs
                            latestOnSeekTo(targetMs)
                        },
                        onDragCancel = {
                            isDragging = false
                        },
                    )
                },
        ) {
            val trackH = if (isDragging) 6.dp.toPx() else 4.dp.toPx()
            val y = (size.height - trackH) * 0.5f
            val r = trackH * 0.5f
            val fillW = (size.width * fraction).coerceIn(0f, size.width)

            drawRoundRect(
                color = inactiveColor,
                topLeft = Offset(0f, y),
                size = Size(size.width, trackH),
                cornerRadius = CornerRadius(r, r),
            )
            if (fillW > 0.5f) {
                drawRoundRect(
                    color = activeColor,
                    topLeft = Offset(0f, y),
                    size = Size(fillW, trackH),
                    cornerRadius = CornerRadius(r, r),
                )
            }
            val thumbR = if (isDragging) 7.dp.toPx() else 5.dp.toPx()
            drawCircle(
                color = thumbColor,
                radius = thumbR,
                center = Offset(fillW.coerceIn(thumbR, (size.width - thumbR).coerceAtLeast(thumbR)), size.height * 0.5f),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = formatDuration(displayPos),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
            )
            Text(
                text = formatDuration(durationMs),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
            )
        }
    }
}
