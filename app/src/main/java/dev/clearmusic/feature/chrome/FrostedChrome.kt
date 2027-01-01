package dev.clearmusic.feature.chrome

import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/**
 * Frosted backdrop blur layer powered by Compose's `GraphicsLayer` + Skia Gaussian
 * `RenderEffect.createBlurEffect` (API 31+), with translucent album-tinted veil and subtle rim.
 */
@Composable
fun FrostedBlurBackdropLayer(
    contentLayer: GraphicsLayer?,
    boundsLeftInRootState: State<Float>,
    boundsTopInRootState: State<Float>,
    isDark: Boolean,
    tintColor: Color,
    cornerRadius: Dp,
    blurAmount: Int,
    extraBlur: Float = 0f,
    pressGlowState: State<Float>? = null,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current.density
    val scaledExtra = if (blurAmount <= 0) 0f else extraBlur * (blurAmount.coerceIn(0, 100) / 100f)
    val sigmaPx = ((blurAmount.coerceIn(0, 100) / 100f) * MAX_FROST_BLUR_SIGMA_DP + scaledExtra * 8f) * density
    val veilAlpha = ((if (isDark) 0.56f else 0.62f) + extraBlur * 0.12f).coerceIn(0f, 1f)
    val veilColor = tintColor.copy(alpha = veilAlpha)
    val rimColor = (if (isDark) Color.White else Color.Black).copy(alpha = if (isDark) 0.14f else 0.08f)

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && contentLayer != null) {
        val blurCache = remember { FrostBlurCache() }
        val blurEffect = blurCache.effectFor(sigmaPx)
        Box(modifier = modifier) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer {
                        clip = true
                        renderEffect = blurEffect
                    }
                    .drawBehind {
                        if (contentLayer.size.width <= 0 || contentLayer.size.height <= 0) return@drawBehind
                        val left = boundsLeftInRootState.value
                        val top = boundsTopInRootState.value
                        translate(left = -left, top = -top) {
                            drawLayer(contentLayer)
                        }
                    },
            )
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .drawBehind {
                        val glow = pressGlowState?.value ?: 0f
                        drawRect(veilColor)
                        if (glow > 0.005f) {
                            drawRect(Color.White.copy(alpha = glow * if (isDark) 0.08f else 0.14f))
                        }
                        val strokePx = 0.8.dp.toPx()
                        val inset = strokePx * 0.5f
                        val effW = (size.width - strokePx).coerceAtLeast(1f)
                        val effH = (size.height - strokePx).coerceAtLeast(1f)
                        val r = PillGeometry.clampedRadiusPx((cornerRadius.toPx() - inset).coerceAtLeast(0f), effW, effH)
                        drawRoundRect(
                            color = rimColor,
                            topLeft = Offset(inset, inset),
                            size = Size(effW, effH),
                            cornerRadius = CornerRadius(r, r),
                            style = Stroke(width = strokePx),
                        )
                    },
            )
        }
    } else {
        val (fillBrush, rimBrush) = rememberFallbackBrushes(isDark, tintColor)
        Box(
            modifier = modifier.drawBehind {
                if (size.width <= 0f || size.height <= 0f) return@drawBehind
                val radiusPx = PillGeometry.clampedRadiusPx(cornerRadius.toPx(), size.width, size.height)
                val cr = CornerRadius(radiusPx, radiusPx)
                drawRoundRect(brush = fillBrush, cornerRadius = cr)
                val glow = pressGlowState?.value ?: 0f
                if (glow > 0.005f) {
                    drawRoundRect(
                        color = Color.White.copy(alpha = glow * if (isDark) 0.08f else 0.14f),
                        cornerRadius = cr,
                    )
                }
                val strokePx = 0.9.dp.toPx()
                val inset = strokePx * 0.5f
                val effW = (size.width - strokePx).coerceAtLeast(1f)
                val effH = (size.height - strokePx).coerceAtLeast(1f)
                val rimR = PillGeometry.clampedRadiusPx((cornerRadius.toPx() - inset).coerceAtLeast(0f), effW, effH)
                drawRoundRect(
                    brush = rimBrush,
                    topLeft = Offset(inset, inset),
                    size = Size(effW, effH),
                    cornerRadius = CornerRadius(rimR, rimR),
                    style = Stroke(width = strokePx),
                )
            },
        )
    }
}

@RequiresApi(Build.VERSION_CODES.S)
private class FrostBlurCache {
    private var lastSigma = -1f
    private var cached: RenderEffect? = null

    fun effectFor(sigmaPx: Float): RenderEffect? {
        val s = sigmaPx.coerceIn(0f, 80f)
        if (s <= 0.25f) {
            cached = null
            lastSigma = -1f
            return null
        }
        val existing = cached
        if (existing != null && abs(s - lastSigma) < 0.75f) return existing
        val created = AndroidRenderEffect.createBlurEffect(s, s, Shader.TileMode.CLAMP).asComposeRenderEffect()
        cached = created
        lastSigma = s
        return created
    }
}

@Composable
private fun rememberFallbackBrushes(isDark: Boolean, tintColor: Color): Pair<Brush, Brush> =
    remember(isDark, tintColor) {
        val fillBrush = if (isDark) {
            Brush.verticalGradient(listOf(tintColor.copy(alpha = 0.84f), tintColor.copy(alpha = 0.92f)))
        } else {
            Brush.verticalGradient(listOf(tintColor.copy(alpha = 0.86f), tintColor.copy(alpha = 0.76f)))
        }
        val rimBrush = if (isDark) {
            Brush.linearGradient(
                listOf(Color.White.copy(alpha = 0.48f), Color.White.copy(alpha = 0.12f), Color.White.copy(alpha = 0.28f)),
            )
        } else {
            Brush.linearGradient(
                listOf(Color.White.copy(alpha = 0.94f), Color.Black.copy(alpha = 0.10f), Color.White.copy(alpha = 0.68f)),
            )
        }
        fillBrush to rimBrush
    }

/**
 * Album-tinted translucent frosted surface style for inner menu pills and onboarding cards.
 */
@Composable
fun rememberFrostedSurfaceStyle(
    isDark: Boolean,
    tintColor: Color = Color.Unspecified,
): Pair<Brush, BorderStroke> = remember(isDark, tintColor) {
    val hasTint = tintColor != Color.Unspecified
    val background = if (isDark) {
        if (hasTint) {
            Brush.verticalGradient(
                listOf(
                    tintColor.copy(alpha = 0.34f),
                    tintColor.copy(alpha = 0.20f),
                ),
            )
        } else {
            Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.13f), Color.White.copy(alpha = 0.07f)))
        }
    } else {
        if (hasTint) {
            Brush.verticalGradient(
                listOf(
                    tintColor.copy(alpha = 0.42f),
                    tintColor.copy(alpha = 0.26f),
                ),
            )
        } else {
            Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.65f), Color.White.copy(alpha = 0.45f)))
        }
    }
    val border = if (isDark) {
        BorderStroke(
            0.9.dp,
            Brush.linearGradient(
                listOf(
                    Color.White.copy(alpha = 0.34f),
                    Color.White.copy(alpha = 0.09f),
                    Color.White.copy(alpha = 0.20f),
                ),
            ),
        )
    } else {
        BorderStroke(
            0.9.dp,
            Brush.linearGradient(
                listOf(
                    Color.White.copy(alpha = 0.92f),
                    Color.Black.copy(alpha = 0.08f),
                    Color.White.copy(alpha = 0.68f),
                ),
            ),
        )
    }
    background to border
}

private const val MAX_FROST_BLUR_SIGMA_DP = 24f
