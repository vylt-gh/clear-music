package dev.clearmusic.core.theme

import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import dev.clearmusic.core.player.AudioReactiveState
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

class LivingMotionState {
    // Independent per-orb phase accumulators wrapped cleanly at 2π (never snap/teleport)
    val p0 = mutableFloatStateOf(0.2f)
    val p1 = mutableFloatStateOf(1.5f)
    val p2 = mutableFloatStateOf(2.8f)
    val p3 = mutableFloatStateOf(3.9f)
    val p4 = mutableFloatStateOf(4.8f)

    // Smooth continuous bass breath envelope (0..1)
    val breath = mutableFloatStateOf(0f)
    val warmth = mutableFloatStateOf(0f)
}

@Composable
fun rememberLivingMotionState(isPlaying: Boolean): LivingMotionState {
    val motion = remember { LivingMotionState() }
    LaunchedEffect(isPlaying) {
        var lastNs = 0L
        var sBreath = motion.breath.floatValue
        var sWarmth = motion.warmth.floatValue
        val sample = FloatArray(5)

        fun advancePhase(cur: Float, delta: Float): Float {
            var next = cur + delta
            if (next >= TWO_PI_F) next -= TWO_PI_F
            return next
        }

        while (true) {
            val nowNs = withFrameNanos { it }
            val dt = if (lastNs == 0L) 0f else ((nowNs - lastNs) / 1_000_000_000f).coerceIn(0f, 0.05f)
            lastNs = nowNs

            val nowMs = SystemClock.elapsedRealtime()
            val live = isPlaying && AudioReactiveState.sampleDelayed(
                nowMs,
                AudioReactiveState.DEFAULT_SYNC_DELAY_MS,
                sample,
            )

            // Velvet-smooth continuous envelopes (no sudden flashes, no off-beat jitter, NaN-safe)
            val s0 = if (live && sample[0].isFinite()) sample[0] else 0f
            val s1 = if (live && sample[1].isFinite()) sample[1] else 0f
            val s2 = if (live && sample[2].isFinite()) sample[2] else 0f
            val s3 = if (live && sample[3].isFinite()) sample[3] else 0f
            val targetBreath = if (live) (s0 * 0.7f + s3 * 0.3f).coerceIn(0f, 1f) else 0f
            val targetWarmth = if (live) (s1 * 0.65f + s2 * 0.35f).coerceIn(0f, 1f) else 0f

            if (!sBreath.isFinite()) sBreath = 0f
            if (!sWarmth.isFinite()) sWarmth = 0f
            sBreath += (targetBreath - sBreath) * (if (targetBreath > sBreath) 3.4f else 1.8f) * dt
            sWarmth += (targetWarmth - sWarmth) * (if (targetWarmth > sWarmth) 2.8f else 1.5f) * dt
            sBreath = if (sBreath.isFinite()) sBreath.coerceIn(0f, 1f) else 0f
            sWarmth = if (sWarmth.isFinite()) sWarmth.coerceIn(0f, 1f) else 0f

            motion.breath.floatValue = sBreath
            motion.warmth.floatValue = sWarmth

            // Steady hypnotic flow (faster while playing, calm drift when paused — never jerky)
            val speed = if (isPlaying) 0.28f else 0.09f
            motion.p0.floatValue = advancePhase(motion.p0.floatValue, dt * speed * 0.82f)
            motion.p1.floatValue = advancePhase(motion.p1.floatValue, dt * speed * 1.05f)
            motion.p2.floatValue = advancePhase(motion.p2.floatValue, dt * speed * 0.70f)
            motion.p3.floatValue = advancePhase(motion.p3.floatValue, dt * speed * 0.94f)
            motion.p4.floatValue = advancePhase(motion.p4.floatValue, dt * speed * 1.18f)
        }
    }
    return motion
}

/**
 * Calm Apple Music / InterTune-style "Living blur" background:
 * - 5 rich, high-contrast cover-art color pools glide smoothly along independent continuous orbits.
 * - Uses a gentle, heavily smoothed continuous bass envelope to subtly breathe pool scale and
 *   glow without twitchy flashes or erratic speed jumps.
 */
@Composable
fun LivingBackground(
    vibrantSeed: VibrantPaletteSeed?,
    isPlaying: Boolean,
    isDark: Boolean,
    modifier: Modifier = Modifier,
    sharedMotionState: LivingMotionState? = null,
) {
    val bg = MaterialTheme.colorScheme.background
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val tertiary = MaterialTheme.colorScheme.tertiary

    val rawPalette = vibrantSeed?.livingPalette.orEmpty()
    val targetColors = if (rawPalette.isNotEmpty()) {
        remember(rawPalette, isDark) {
            buildContrastingOrbs(
                raw = rawPalette,
                fallbackPrimary = primary,
                fallbackSecondary = secondary,
                fallbackTertiary = tertiary,
                isDark = isDark,
            )
        }
    } else {
        remember(isDark, bg, primary, secondary, tertiary) {
            buildContrastingOrbs(
                raw = emptyList(),
                fallbackPrimary = primary,
                fallbackSecondary = secondary,
                fallbackTertiary = tertiary,
                isDark = isDark,
            )
        }
    }

    val spec = remember { tintColorSpec() }
    val c0 by animateColorAsState(targetColors[0], spec, label = "living0")
    val c1 by animateColorAsState(targetColors[1], spec, label = "living1")
    val c2 by animateColorAsState(targetColors[2], spec, label = "living2")
    val c3 by animateColorAsState(targetColors[3], spec, label = "living3")
    val c4 by animateColorAsState(targetColors[4], spec, label = "living4")

    val motion = sharedMotionState ?: rememberLivingMotionState(isPlaying)

    val baseBg = remember(bg, isDark) {
        if (isDark) {
            val hsl = FloatArray(3)
            ColorUtils.colorToHSL(bg.toArgb(), hsl)
            hsl[2] = (hsl[2] * 0.62f).coerceIn(0.03f, 0.14f)
            Color(ColorUtils.HSLToColor(hsl))
        } else {
            bg
        }
    }

    // Pre-build unit-radius radial brushes keyed on animated color so draw frames allocate ZERO
    // OrbSpec objects, Pair arrays, or native RadialGradient shaders at 120Hz.
    val b0 = remember(c0) { unitOrbBrush(c0) }
    val b1 = remember(c1) { unitOrbBrush(c1) }
    val b2 = remember(c2) { unitOrbBrush(c2) }
    val b3 = remember(c3) { unitOrbBrush(c3) }
    val b4 = remember(c4) { unitOrbBrush(c4) }

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        if (w <= 1f || h <= 1f) return@Canvas

        drawRect(color = baseBg)

        val p0 = motion.p0.floatValue
        val p1 = motion.p1.floatValue
        val p2 = motion.p2.floatValue
        val p3 = motion.p3.floatValue
        val p4 = motion.p4.floatValue

        val breath = motion.breath.floatValue
        val warmth = motion.warmth.floatValue
        val maxDim = max(w, h)

        val baseAlpha = if (isDark) 0.56f else 0.45f
        val glowLift = breath * 0.10f
        val scaleLift = breath * 0.08f

        fun drawOrb(brush: Brush, cx: Float, cy: Float, radius: Float, alpha: Float) {
            withTransform({
                translate(left = cx, top = cy)
                scale(scaleX = radius, scaleY = radius, pivot = Offset.Zero)
            }) {
                drawCircle(
                    brush = brush,
                    radius = 1f,
                    center = Offset.Zero,
                    alpha = alpha.coerceIn(0f, 0.90f),
                )
            }
        }

        drawOrb(b0, w * (0.24f + 0.24f * sin(p0)), h * (0.20f + 0.15f * cos(p0)), maxDim * (0.48f + scaleLift), baseAlpha + glowLift)
        drawOrb(b1, w * (0.78f + 0.22f * cos(p1)), h * (0.30f + 0.18f * sin(p1)), maxDim * (0.46f + warmth * 0.07f), baseAlpha * 0.94f + warmth * 0.09f)
        drawOrb(b2, w * (0.26f + 0.25f * cos(p2)), h * (0.76f + 0.15f * sin(p2)), maxDim * (0.52f + scaleLift * 1.1f), baseAlpha + glowLift)
        drawOrb(b3, w * (0.76f + 0.22f * sin(p3)), h * (0.78f + 0.15f * cos(p3)), maxDim * (0.45f + warmth * 0.06f), baseAlpha * 0.90f + glowLift * 0.75f)
        drawOrb(b4, w * (0.50f + 0.28f * sin(p4)), h * (0.48f + 0.22f * cos(p4)), maxDim * (0.38f + breath * 0.06f + warmth * 0.04f), baseAlpha * 0.68f + glowLift * 0.85f)
    }
}

private fun unitOrbBrush(color: Color): Brush = Brush.radialGradient(
    0.00f to color,
    0.46f to color.copy(alpha = 0.45f),
    1.00f to Color.Transparent,
    center = Offset.Zero,
    radius = 1f,
)

private fun buildContrastingOrbs(
    raw: List<Int>,
    fallbackPrimary: Color,
    fallbackSecondary: Color,
    fallbackTertiary: Color,
    isDark: Boolean,
): List<Color> {
    val seedList = if (raw.isNotEmpty()) {
        raw
    } else {
        listOf(fallbackPrimary.toArgb(), fallbackSecondary.toArgb(), fallbackTertiary.toArgb())
    }
    val hsl = FloatArray(3)
    val out = ArrayList<Color>(5)
    for (idx in 0 until 5) {
        val srcArgb = seedList[idx % seedList.size] or (0xFF shl 24)
        ColorUtils.colorToHSL(srcArgb, hsl)
        val isNeutral = hsl[1] < 0.12f

        if (isDark) {
            hsl[1] = if (isNeutral) hsl[1].coerceAtMost(0.08f) else (hsl[1] * 1.08f).coerceIn(0f, 0.88f)
            hsl[2] = when (idx) {
                4 -> hsl[2].coerceIn(if (isNeutral) 0.30f else 0.42f, if (isNeutral) 0.48f else 0.62f)
                2 -> hsl[2].coerceIn(0.16f, 0.34f)
                else -> hsl[2].coerceIn(0.24f, 0.48f)
            }
        } else {
            hsl[1] = if (isNeutral) hsl[1].coerceAtMost(0.08f) else (hsl[1] * 1.06f).coerceIn(0f, 0.78f)
            hsl[2] = when (idx) {
                4 -> hsl[2].coerceIn(0.76f, 0.92f)
                2 -> hsl[2].coerceIn(0.58f, 0.76f)
                else -> hsl[2].coerceIn(0.66f, 0.84f)
            }
        }
        out.add(Color(ColorUtils.HSLToColor(hsl)))
    }
    return out
}

private const val TWO_PI_F = (Math.PI * 2.0).toFloat()
