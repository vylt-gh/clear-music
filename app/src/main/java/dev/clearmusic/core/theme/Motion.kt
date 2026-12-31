package dev.clearmusic.core.theme

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

/**
 * Motion tokens ported directly from Clear Browser (`dev.clearbrowser.core.theme.Motion`).
 * Springs for spatial/morphing transitions, non-overshooting tweens for perceptual fades and color shifts.
 */
@Composable
fun chromeSpring(): FiniteAnimationSpec<IntOffset> = spring(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = 600f,
)

fun chromeSpatialSpring(): FiniteAnimationSpec<Float> = spring(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = 600f,
)

fun chromeMorphSpring(): FiniteAnimationSpec<Float> = spring(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = 320f,
)

fun chromeMorphDpSpring(): FiniteAnimationSpec<Dp> = spring(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = 320f,
)

fun chromeMorphSizeSpring(): FiniteAnimationSpec<IntSize> = spring(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = 340f,
)

fun chromeFadeSpec(): FiniteAnimationSpec<Float> = tween(durationMillis = 150)

fun tintColorSpec(): FiniteAnimationSpec<Color> = tween(durationMillis = 450)

@Composable
fun fastSpring(): FiniteAnimationSpec<IntOffset> = spring(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = 900f,
)

fun lerpDp(start: Dp, end: Dp, fraction: Float): Dp =
    start + (end - start) * fraction.coerceIn(0f, 1f)
