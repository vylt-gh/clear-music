package dev.clearmusic.feature.common

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.clearmusic.core.theme.SfProDisplayFontFamily

/** Top clearance for scrollable lists floating under [FloatingGradientHeader]. */
@Composable
fun gradientHeaderTopPadding(extra: Dp = 96.dp): Dp =
    WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + extra

/**
 * Masks scrolling list content cleanly below [headerBottom] using `DstIn` alpha so the
 * LivingBackground glows uninterrupted edge-to-edge behind the status bar and header while
 * scrolled rows dissolve cleanly BEFORE colliding with the header title/subtitle.
 */
fun Modifier.topEdgeFade(
    headerBottom: Dp,
    fadeHeight: Dp = 28.dp,
): Modifier = this
    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
    .drawWithContent {
        drawContent()
        val h = size.height.coerceAtLeast(1f)
        val solidEndPx = (headerBottom.toPx() + 4.dp.toPx()).coerceIn(0f, h)
        val fadeStartPx = (solidEndPx - fadeHeight.toPx()).coerceIn(0f, solidEndPx)
        drawRect(
            brush = Brush.verticalGradient(
                0f to Color.Transparent,
                (fadeStartPx / h).coerceIn(0f, 1f) to Color.Transparent,
                (solidEndPx / h).coerceIn(0f, 1f) to Color.Black,
                1f to Color.Black,
            ),
            blendMode = BlendMode.DstIn,
        )
    }

/**
 * Fully transparent floating top header so the cover-colored LivingBackground shines
 * edge-to-edge behind the status bar, title, and action icons (pair with [topEdgeFade] on
 * the scrolling list underneath).
 */
@Composable
fun FloatingGradientHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .pointerInput(Unit) { detectTapGestures {} }
            .statusBarsPadding()
            .padding(start = 22.dp, end = 12.dp, top = 12.dp, bottom = 22.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontFamily = SfProDisplayFontFamily,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.6).sp,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                content = actions,
            )
        }
    }
}

/**
 * Feather-soft status-bar-only top scrim for headerless screens (Lyrics, Now Playing, detail views)
 * that keeps the LivingBackground colors rich and continuous behind the status bar.
 */
@Composable
fun StatusBarGradientScrim(
    modifier: Modifier = Modifier,
    extraHeight: Dp = 44.dp,
) {
    val bg = MaterialTheme.colorScheme.background
    val statusBarHeight = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val gradient = remember(bg) {
        Brush.verticalGradient(
            0.00f to bg.copy(alpha = 0.28f),
            0.60f to bg.copy(alpha = 0.10f),
            1.00f to Color.Transparent,
        )
    }
    Spacer(
        modifier = modifier
            .fillMaxWidth()
            .height(statusBarHeight + extraHeight)
            .background(gradient),
    )
}
