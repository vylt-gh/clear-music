package dev.clearmusic.feature.lyrics

import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.Shader
import android.os.Build
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.clearmusic.core.data.LyricLine
import dev.clearmusic.core.data.LyricsDoc
import dev.clearmusic.core.theme.SfProDisplayFontFamily
import dev.clearmusic.feature.common.BOTTOM_PILL_CLEARANCE
import dev.clearmusic.feature.common.topEdgeFade
import dev.clearmusic.feature.common.StatusBarGradientScrim
import kotlin.math.abs
import kotlin.math.sin

/**
 * Shared 120Hz monotonic drift-corrected playback clock anchored to [positionMsState] ticks.
 *
 * Reads [positionMsState] strictly inside [LaunchedEffect] (never in composition) so 60ms IPC
 * polls never trigger full-screen recompositions, never cancel the frame loop, and never jump
 * backward on Binder/audio-buffer jitter.
 */
@Composable
fun rememberSmoothPositionMs(
    positionMsState: State<Long>,
    isPlaying: Boolean,
    resetKey: Any? = null,
): State<Long> {
    val smoothPosMsState = remember { mutableLongStateOf(positionMsState.value) }
    val latestPolled = rememberUpdatedState(positionMsState)

    LaunchedEffect(isPlaying, resetKey) {
        if (!isPlaying) {
            snapshotFlow { latestPolled.value.value }.collect { pos ->
                smoothPosMsState.longValue = pos
            }
            return@LaunchedEffect
        }

        var lastObservedPolled = latestPolled.value.value
        var clockMs = lastObservedPolled.toDouble()
        var lastFrameNs = 0L
        smoothPosMsState.longValue = lastObservedPolled

        while (true) {
            val nowNs = withFrameNanos { it }
            val dtMs = if (lastFrameNs == 0L) 0.0 else ((nowNs - lastFrameNs) / 1_000_000.0).coerceIn(0.0, 100.0)
            lastFrameNs = nowNs

            val polled = latestPolled.value.value
            val prevClock = clockMs
            clockMs += dtMs

            if (polled != lastObservedPolled) {
                val polledMovedBackward = polled < lastObservedPolled - 250L
                lastObservedPolled = polled
                val drift = polled - clockMs
                if (abs(drift) > 900.0 || polledMovedBackward) {
                    // Genuine seek, track change, or stall -> snap immediately
                    clockMs = polled.toDouble()
                } else if (drift > 0.0) {
                    // Polled clock is ahead -> gently catch up
                    clockMs += drift * 0.20
                } else {
                    // Polled clock lags slightly behind -> ease speed without ever stepping backward
                    clockMs = maxOf(prevClock, clockMs + drift * 0.08)
                }
            }
            smoothPosMsState.longValue = clockMs.toLong()
        }
    }
    return smoothPosMsState
}

/**
 * Display timeline item combining sung lyric lines with Apple Music-style instrumental
 * triple-dot breaks (intro before first line + long gaps >= 4.5s between lines).
 */
sealed class LyricDisplayItem {
    abstract val startMs: Long
    abstract val endMs: Long

    data class SungLine(
        val lineIndex: Int,
        val line: LyricLine,
        override val startMs: Long = line.startMs,
        override val endMs: Long = line.endMs,
    ) : LyricDisplayItem()

    data class InstrumentalBreak(
        val id: String,
        override val startMs: Long,
        override val endMs: Long,
    ) : LyricDisplayItem()
}

fun buildLyricDisplayTimeline(doc: LyricsDoc): List<LyricDisplayItem> {
    if (!doc.synced || doc.lines.isEmpty()) {
        return doc.lines.mapIndexed { idx, line -> LyricDisplayItem.SungLine(idx, line) }
    }
    val out = ArrayList<LyricDisplayItem>(doc.lines.size + 6)
    val firstStart = doc.lines.first().startMs
    if (firstStart >= INTRO_DOTS_MIN_MS) {
        out.add(LyricDisplayItem.InstrumentalBreak(id = "intro", startMs = 0L, endMs = firstStart))
    }
    for (i in doc.lines.indices) {
        val line = doc.lines[i]
        val contentEnd = (
            if (line.words.isNotEmpty()) {
                line.words.last().endMs.coerceAtMost(line.endMs.takeIf { it > 0L } ?: Long.MAX_VALUE)
            } else {
                // Estimate sung duration for line-synced lyrics (~4.5s max before interlude)
                val nextStart = doc.lines.getOrNull(i + 1)?.startMs ?: (line.startMs + 4000L)
                minOf(nextStart, line.startMs + 4500L)
            }
            ).coerceAtLeast(line.startMs)
        out.add(LyricDisplayItem.SungLine(lineIndex = i, line = line, startMs = line.startMs, endMs = contentEnd))

        val next = doc.lines.getOrNull(i + 1)
        if (next != null) {
            val gapStart = contentEnd + 600L
            val gapDuration = next.startMs - gapStart
            if (gapDuration >= INTERLUDE_DOTS_MIN_MS) {
                out.add(
                    LyricDisplayItem.InstrumentalBreak(
                        id = "gap_$i",
                        startMs = gapStart,
                        endMs = next.startMs,
                    ),
                )
            }
        }
    }
    return out
}

fun findActiveTimelineIndex(timeline: List<LyricDisplayItem>, posMs: Long): Int {
    if (timeline.isEmpty()) return -1
    var lo = 0
    var hi = timeline.lastIndex
    var ans = -1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (timeline[mid].startMs <= posMs) {
            ans = mid
            lo = mid + 1
        } else {
            hi = mid - 1
        }
    }
    return ans
}

/**
 * Apple Music-style animated triple dots (`• • •`) whose three dots illuminate sequentially
 * left-to-right across the instrumental break with a gentle breathing pulse.
 */
@Composable
fun InstrumentalDots(
    startMs: Long,
    endMs: Long,
    posMsState: State<Long>,
    color: Color,
    modifier: Modifier = Modifier,
    dotSize: Dp = 12.dp,
    spacing: Dp = 10.dp,
    isActive: Boolean = true,
) {
    // Do not read posMsState in composition — prevents 120Hz recomposition for every visible break.
    val totalDur = (endMs - startMs).coerceAtLeast(1L).toFloat()
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(spacing, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (i in 0 until 3) {
            val segStart = i / 3f
            val segEnd = (i + 1) / 3f
            Box(
                modifier = Modifier
                    .size(dotSize)
                    .graphicsLayer {
                        if (!isActive) {
                            scaleX = 0.86f
                            scaleY = 0.86f
                            alpha = 0.24f
                        } else {
                            val posMs = posMsState.value
                            val progress = ((posMs - startMs).toFloat() / totalDur).coerceIn(0f, 1f)
                            val breathe = 1f + 0.08f * sin((posMs % 1800L) / 1800.0 * Math.PI * 2.0).toFloat()
                            val dotFill = ((progress - segStart) / (segEnd - segStart)).coerceIn(0f, 1f)
                            val dotScale = (0.86f + 0.22f * dotFill) * breathe
                            scaleX = dotScale
                            scaleY = dotScale
                            alpha = 0.24f + 0.76f * dotFill
                        }
                    }
                    .clip(CircleShape)
                    .background(color),
            )
        }
    }
}

/**
 * Headerless, horizontally centered synced lyrics closely matching Apple Music:
 * - Real **SF Pro Display Bold** at generous `34.sp` / `44.sp` line height & `44.dp` spacing.
 * - True **left-to-right wiping word highlight** via `TextLayoutResult` horizontal gradients
 *   at 120Hz (highlight grows smoothly from the start of each word to its end).
 * - Animated **triple dots** during intros and long instrumental gaps.
 * - Soft top status-bar gradient fade; tap any synced line to seek directly to its timestamp.
 */
@Composable
fun LyricsScreen(
    lyrics: LyricsDoc?,
    isPlaying: Boolean,
    isLoading: Boolean,
    lrclibEnabled: Boolean,
    positionMsState: State<Long>,
    onSeekTo: (Long) -> Unit,
    onRetryFetchOnline: () -> Unit,
    onOpenSettings: () -> Unit,
    listState: LazyListState? = null,
    sharedSmoothPosMsState: State<Long>? = null,
) {
    val timeline = remember(lyrics?.version) {
        lyrics?.let { buildLyricDisplayTimeline(it) }.orEmpty()
    }
    val initialIdx = remember(lyrics?.version) {
        if (lyrics?.synced == true && timeline.isNotEmpty()) {
            findActiveTimelineIndex(timeline, positionMsState.value).coerceIn(0, timeline.lastIndex)
        } else {
            0
        }
    }
    val resolvedListState = listState ?: rememberLazyListState(initialFirstVisibleItemIndex = initialIdx)
    val smoothPosMsState = sharedSmoothPosMsState
        ?: rememberSmoothPositionMs(positionMsState, isPlaying && lyrics?.synced == true)
    val density = LocalDensity.current
    val scrollEasing = remember { CubicBezierEasing(0.22f, 1f, 0.36f, 1f) }
    val blurEffects = remember(density) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val radiiDp = floatArrayOf(0f, 0.4f, 0.8f, 1.2f, 1.6f, 2.1f, 2.6f)
            Array(radiiDp.size) { idx ->
                val dpVal = radiiDp[idx]
                if (dpVal <= 0f) {
                    null
                } else {
                    val px = with(density) { dpVal.dp.toPx() }
                    AndroidRenderEffect.createBlurEffect(px, px, Shader.TileMode.DECAL)
                        .asComposeRenderEffect()
                }
            }
        } else {
            emptyArray()
        }
    }

    val activeIndex by remember(lyrics?.version, timeline) {
        derivedStateOf {
            val doc = lyrics ?: return@derivedStateOf -1
            if (!doc.synced) return@derivedStateOf -1
            findActiveTimelineIndex(timeline, smoothPosMsState.value)
        }
    }

    var alignedVersion by remember { mutableLongStateOf(-1L) }
    var lastUserScrollMs by remember { mutableLongStateOf(0L) }
    var isUserDragging by remember { mutableStateOf(false) }
    var userScrolledSinceIdle by remember { mutableStateOf(false) }
    LaunchedEffect(resolvedListState) {
        resolvedListState.interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> {
                    isUserDragging = true
                    userScrolledSinceIdle = true
                    lastUserScrollMs = System.currentTimeMillis()
                }
                is DragInteraction.Stop, is DragInteraction.Cancel -> {
                    isUserDragging = false
                    if (!resolvedListState.isScrollInProgress) {
                        userScrolledSinceIdle = false
                    }
                    lastUserScrollMs = System.currentTimeMillis()
                }
            }
        }
    }
    LaunchedEffect(resolvedListState) {
        snapshotFlow { resolvedListState.isScrollInProgress }.collect { scrolling ->
            if (!scrolling && userScrolledSinceIdle) {
                userScrolledSinceIdle = false
                lastUserScrollMs = System.currentTimeMillis()
            }
        }
    }
    LaunchedEffect(activeIndex, lyrics?.version) {
        val doc = lyrics ?: return@LaunchedEffect
        val isInitialForTrack = alignedVersion != doc.version
        if (!doc.synced || timeline.isEmpty()) {
            if (isInitialForTrack) {
                alignedVersion = doc.version
                resolvedListState.scrollToItem(0, 0)
            }
            return@LaunchedEffect
        }
        val targetIdx = if (activeIndex in timeline.indices) activeIndex else 0
        alignedVersion = doc.version
        if (!isInitialForTrack) {
            // Pause auto-scroll ONLY during/after genuine user drags (never on programmatic animateScrollBy)
            if (isUserDragging || userScrolledSinceIdle || System.currentTimeMillis() - lastUserScrollMs < 3_500L) {
                return@LaunchedEffect
            }
        }
        val visible = resolvedListState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == targetIdx }
        if (isInitialForTrack) {
            // Snap instantly on first mount/track load so lyrics never visibly scroll down from index 0
            if (visible == null || abs(visible.offset) > 8) {
                resolvedListState.scrollToItem(index = targetIdx, scrollOffset = 0)
            }
        } else if (visible != null && abs(visible.offset) < 1400) {
            if (visible.offset != 0) {
                resolvedListState.animateScrollBy(
                    value = visible.offset.toFloat(),
                    animationSpec = tween(durationMillis = 520, easing = scrollEasing),
                )
            }
        } else {
            resolvedListState.scrollToItem(index = targetIdx, scrollOffset = 0)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding(),
            contentAlignment = Alignment.Center,
        ) {
            val centerTopPad = (maxHeight * 0.27f).coerceIn(130.dp, 280.dp)

            when {
                isLoading -> {
                    CircularProgressIndicator(
                        modifier = Modifier.padding(bottom = BOTTOM_PILL_CLEARANCE),
                    )
                }
                lyrics == null || (!lyrics.instrumental && lyrics.lines.isEmpty()) -> {
                    Column(
                        modifier = Modifier
                            .padding(horizontal = 32.dp)
                            .padding(bottom = BOTTOM_PILL_CLEARANCE),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "No lyrics",
                            fontFamily = SfProDisplayFontFamily,
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        if (lrclibEnabled) {
                            FilledTonalButton(onClick = onRetryFetchOnline) {
                                Text("Retry")
                            }
                        } else {
                            FilledTonalButton(onClick = onOpenSettings) {
                                Text("Enable online lyrics")
                            }
                        }
                    }
                }
                lyrics.instrumental -> {
                    Text(
                        text = "Instrumental",
                        fontFamily = SfProDisplayFontFamily,
                        fontSize = 32.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.5).sp,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.72f),
                        modifier = Modifier.padding(bottom = BOTTOM_PILL_CLEARANCE),
                    )
                }
                else -> {
                    val onBg = MaterialTheme.colorScheme.onBackground
                    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
                    LazyColumn(
                        state = resolvedListState,
                        modifier = Modifier
                            .fillMaxSize()
                            .let { base ->
                                if (!lyrics.synced) base.topEdgeFade(headerBottom = statusTop + 60.dp) else base
                            },
                        contentPadding = PaddingValues(
                            start = 28.dp,
                            end = 28.dp,
                            top = if (lyrics.synced) centerTopPad else statusTop + 68.dp,
                            bottom = BOTTOM_PILL_CLEARANCE + centerTopPad,
                        ),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(44.dp),
                    ) {
                        itemsIndexed(
                            items = timeline,
                            key = { index, item ->
                                when (item) {
                                    is LyricDisplayItem.SungLine -> "${lyrics.version}_L_${item.lineIndex}_$index"
                                    is LyricDisplayItem.InstrumentalBreak -> "${lyrics.version}_B_${item.id}"
                                }
                            },
                        ) { index, item ->
                            val isActive = lyrics.synced && index == activeIndex
                            val isPast = lyrics.synced && activeIndex >= 0 && index < activeIndex
                            val distance = when {
                                !lyrics.synced -> 0
                                activeIndex >= 0 -> abs(index - activeIndex)
                                else -> index + 1
                            }

                            when (item) {
                                is LyricDisplayItem.InstrumentalBreak -> {
                                    // Show animated triple dots only while active (or gently faded nearby)
                                    val dotAlpha by animateFloatAsState(
                                        targetValue = if (isActive) 1f else 0.16f,
                                        animationSpec = tween(durationMillis = 320),
                                        label = "dotsAlpha",
                                    )
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(44.dp)
                                            .alpha(dotAlpha),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        InstrumentalDots(
                                            startMs = item.startMs,
                                            endMs = item.endMs,
                                            posMsState = smoothPosMsState,
                                            color = onBg,
                                            dotSize = 13.dp,
                                            spacing = 12.dp,
                                            isActive = isActive,
                                        )
                                    }
                                }

                                is LyricDisplayItem.SungLine -> {
                                    val line = item.line
                                    val targetAlpha = when {
                                        !lyrics.synced -> 0.92f
                                        isActive -> 1.0f
                                        isPast -> if (distance == 1) 0.28f else 0.16f
                                        distance == 1 -> 0.42f
                                        distance == 2 -> 0.28f
                                        else -> 0.16f
                                    }
                                    val hasWordWipe = lyrics.synced && line.words.isNotEmpty()
                                    // Compensate layer alpha when WordWipeText renders base text at dimAlpha (0.42f)
                                    // so inactive word-synced lines match line-synced brightness without flashing on exit.
                                    val layerTargetAlpha = if (hasWordWipe && !isActive) {
                                        (targetAlpha / 0.42f).coerceIn(0f, 1f)
                                    } else {
                                        targetAlpha
                                    }
                                    val animatedAlpha by animateFloatAsState(
                                        targetValue = layerTargetAlpha,
                                        animationSpec = tween(durationMillis = if (isActive && hasWordWipe) 0 else 420, easing = scrollEasing),
                                        label = "lyricAlpha",
                                    )
                                    val targetScale = if (isActive) 1.03f else 0.97f
                                    val animatedScale by animateFloatAsState(
                                        targetValue = targetScale,
                                        animationSpec = tween(durationMillis = 420, easing = scrollEasing),
                                        label = "lyricScale",
                                    )
                                    val targetBlurStep = when {
                                        !lyrics.synced || isActive -> 0f
                                        distance == 1 -> 2f // 0.8.dp
                                        distance == 2 -> 4f // 1.6.dp
                                        else -> 6f          // 2.6.dp
                                    }
                                    val animatedBlurStep by animateFloatAsState(
                                        targetValue = targetBlurStep,
                                        animationSpec = tween(durationMillis = 420, easing = scrollEasing),
                                        label = "lyricBlur",
                                    )
                                    val blurIdx = animatedBlurStep.toInt().coerceIn(0, (blurEffects.size - 1).coerceAtLeast(0))
                                    val lineBlurEffect = blurEffects.getOrNull(blurIdx)

                                    val lineMod = Modifier
                                        .fillMaxWidth()
                                        .graphicsLayer {
                                            scaleX = animatedScale
                                            scaleY = animatedScale
                                            alpha = animatedAlpha
                                            renderEffect = lineBlurEffect
                                        }
                                        .let { m ->
                                            if (lyrics.synced) {
                                                m.clickable(
                                                    interactionSource = remember { MutableInteractionSource() },
                                                    indication = null,
                                                    onClick = {
                                                        lastUserScrollMs = 0L
                                                        userScrolledSinceIdle = false
                                                        isUserDragging = false
                                                        onSeekTo(line.startMs)
                                                    },
                                                )
                                            } else {
                                                m
                                            }
                                        }

                                    if (lyrics.synced && line.words.isNotEmpty()) {
                                        WordWipeText(
                                            line = line,
                                            isActive = isActive,
                                            posMsState = smoothPosMsState,
                                            activeColor = onBg,
                                            fontSize = 34.sp,
                                            lineHeight = 44.sp,
                                            letterSpacing = (-0.5).sp,
                                            dimAlpha = 0.42f,
                                            modifier = lineMod,
                                        )
                                    } else {
                                        Text(
                                            text = line.text,
                                            fontFamily = SfProDisplayFontFamily,
                                            textAlign = TextAlign.Center,
                                            fontSize = 34.sp,
                                            lineHeight = 44.sp,
                                            fontWeight = FontWeight.Bold,
                                            letterSpacing = (-0.5).sp,
                                            color = onBg,
                                            modifier = lineMod,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        StatusBarGradientScrim(
            extraHeight = 56.dp,
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }
}

/**
 * Zero-allocation GPU left-to-right sweeping word-synced text renderer:
 * - Keeps ONE static [Text] composable mounted so [TextLayoutResult] is already cached before
 *   the line becomes active (eliminates frame-0 flashes and `AnnotatedString` relayouts).
 * - While [isActive] is true, draws the cached [TextLayoutResult] once per wrapped visual line
 *   inside [drawWithContent] using a feathered horizontal gradient (`activeColor -> Transparent`)
 *   whose edge glides continuously across every word in time with [posMsState].
 */
@Composable
fun WordWipeText(
    line: LyricLine,
    posMsState: State<Long>,
    activeColor: Color,
    fontSize: TextUnit,
    lineHeight: TextUnit,
    letterSpacing: TextUnit,
    modifier: Modifier = Modifier,
    isActive: Boolean = true,
    dimAlpha: Float = 0.42f,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    var layoutResult by remember(line.text) { mutableStateOf<TextLayoutResult?>(null) }
    val dimColor = remember(activeColor, dimAlpha) { activeColor.copy(alpha = dimAlpha) }
    val fadeEndColor = remember(activeColor) { activeColor.copy(alpha = 0f) }
    val gradientColors = remember(activeColor, fadeEndColor) { listOf(activeColor, fadeEndColor) }
    // Keep baseColor consistent at dimColor so losing active focus never flashes unlit words to 100% alpha!
    val baseColor = dimColor

    Text(
        text = line.text,
        fontFamily = SfProDisplayFontFamily,
        color = baseColor,
        textAlign = TextAlign.Center,
        fontSize = fontSize,
        lineHeight = lineHeight,
        fontWeight = FontWeight.Bold,
        letterSpacing = letterSpacing,
        maxLines = maxLines,
        overflow = overflow,
        onTextLayout = { layoutResult = it },
        modifier = modifier.drawWithContent {
            drawContent()
            if (!isActive) return@drawWithContent
            val lr = layoutResult ?: return@drawWithContent
            val posMs = posMsState.value
            val words = line.words
            val textLen = line.text.length
            if (words.isEmpty() || textLen == 0) return@drawWithContent

            for (lineIdx in 0 until lr.lineCount) {
                val lineStartChar = lr.getLineStart(lineIdx)
                val lineEndChar = lr.getLineEnd(lineIdx, visibleEnd = true).coerceAtLeast(lineStartChar)
                val lineLeft = lr.getLineLeft(lineIdx)
                val lineRight = lr.getLineRight(lineIdx)
                val lineWidth = (lineRight - lineLeft).coerceAtLeast(1f)
                val feather = (lineWidth * 0.06f).coerceIn(14f, 34f)

                val wipeX = computeLineWipeX(
                    lr = lr,
                    words = words,
                    textLen = textLen,
                    lineStartChar = lineStartChar,
                    lineEndChar = lineEndChar,
                    lineLeft = lineLeft,
                    lineRight = lineRight,
                    feather = feather,
                    posMs = posMs,
                )
                if (wipeX <= lineLeft - feather * 0.5f) continue

                val clipTop = if (lineIdx == 0) 0f else (lr.getLineTop(lineIdx) - 2f).coerceAtLeast(0f)
                val clipBottom = if (lineIdx == lr.lineCount - 1) size.height else (lr.getLineBottom(lineIdx) + 2f).coerceAtMost(size.height)

                clipRect(
                    left = 0f,
                    top = clipTop,
                    right = size.width,
                    bottom = clipBottom,
                ) {
                    if (wipeX >= lineRight + feather * 0.5f) {
                        drawText(textLayoutResult = lr, color = activeColor)
                    } else {
                        val gStart = wipeX - feather * 0.5f
                        val gEnd = (wipeX + feather * 0.5f).coerceAtLeast(gStart + 1f)
                        val brush = Brush.horizontalGradient(
                            colors = gradientColors,
                            startX = gStart,
                            endX = gEnd,
                        )
                        drawText(textLayoutResult = lr, brush = brush, alpha = 1f)
                    }
                }
            }
        },
    )
}

private fun computeLineWipeX(
    lr: TextLayoutResult,
    words: List<dev.clearmusic.core.data.LyricWord>,
    textLen: Int,
    lineStartChar: Int,
    lineEndChar: Int,
    lineLeft: Float,
    lineRight: Float,
    feather: Float,
    posMs: Long,
): Float {
    var firstIdx = -1
    var lastIdx = -1
    for (i in words.indices) {
        val w = words[i]
        if (w.charEnd > lineStartChar && w.charStart < lineEndChar) {
            if (firstIdx == -1) firstIdx = i
            lastIdx = i
        }
    }
    if (firstIdx == -1) {
        val nextWord = words.firstOrNull { it.charStart >= lineStartChar }
        if (nextWord != null) {
            return if (posMs >= nextWord.startMs) lineRight + feather else lineLeft - feather
        }
        val prevWord = words.lastOrNull { it.charEnd <= lineStartChar } ?: return lineLeft - feather
        return if (posMs >= prevWord.endMs) lineRight + feather else lineLeft - feather
    }

    val firstWord = words[firstIdx]
    val lastWord = words[lastIdx]
    if (posMs < firstWord.startMs) return lineLeft - feather
    if (posMs >= lastWord.endMs) return lineRight + feather

    var prevRight = lineLeft
    for (i in firstIdx..lastIdx) {
        val w = words[i]
        val cs = w.charStart.coerceIn(lineStartChar, (lineEndChar - 1).coerceAtLeast(lineStartChar)).coerceIn(0, (textLen - 1).coerceAtLeast(0))
        val ce = (w.charEnd - 1).coerceIn(cs, (lineEndChar - 1).coerceAtLeast(cs)).coerceIn(0, (textLen - 1).coerceAtLeast(0))
        val wLeft = lr.getBoundingBox(cs).left
        val wRight = lr.getBoundingBox(ce).right.coerceAtLeast(wLeft + 1f)

        if (posMs < w.startMs) {
            // Smoothly sit at the end of the previous word during short pauses
            return prevRight
        }
        if (posMs <= w.endMs) {
            val dur = (w.endMs - w.startMs).coerceAtLeast(1L).toFloat()
            val frac = ((posMs - w.startMs).toFloat() / dur).coerceIn(0f, 1f)
            return wLeft + (wRight - wLeft) * frac
        }
        prevRight = wRight
    }
    return lineRight + feather
}

private const val INTRO_DOTS_MIN_MS = 2_500L
private const val INTERLUDE_DOTS_MIN_MS = 4_500L
