package dev.clearmusic.feature.chrome

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Mirrored progress bar wrapping the **outer perimeter of the unified frosted surface** at its
 * current animated `(width, height, cornerRadius)` — whether collapsed into a capsule pill OR
 * morphed upward into the Organic Quick Menu:
 * - Starts from a single point at the exact vertical midpoint of the left edge `(inset, H/2)`.
 * - Diverges symmetrically along the top and bottom halves, converging at `(W - inset, H/2)`.
 * - Caches full half-paths, `PathMeasure`s, and `Stroke` keyed on `(w, h, r, strokePx)` so
 *   playback ticks only extract the progress segment without rebuilding geometry or allocating.
 */
@Composable
fun CurvedPillProgressBar(
    progressState: State<Float>,
    cornerRadius: Dp,
    activeColor: Color,
    trackColor: Color,
    modifier: Modifier = Modifier,
    strokeWidth: Dp = 2.4.dp,
) {
    val cache = remember { CurvedBarGeometryCache() }

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        if (w <= 2f || h <= 2f) return@Canvas

        val strokePx = strokeWidth.toPx()
        val inset = strokePx * 0.5f + 0.5f
        val left = inset
        val top = inset
        val right = (w - inset).coerceAtLeast(left + 1f)
        val bottom = (h - inset).coerceAtLeast(top + 1f)
        val midY = (top + bottom) * 0.5f

        val effW = right - left
        val effH = bottom - top
        val r = PillGeometry.clampedRadiusPx((cornerRadius.toPx() - inset).coerceAtLeast(0f), effW, effH)
        val rawP = progressState.value
        val progress = (if (rawP.isFinite()) rawP else 0f).coerceIn(0f, 1f)

        cache.ensureGeometry(w, h, r, strokePx, left, top, right, bottom, midY)

        // Subtle remaining hairline track
        drawPath(path = cache.topFullPath, color = trackColor, style = cache.strokeStyle)
        drawPath(path = cache.bottomFullPath, color = trackColor, style = cache.strokeStyle)

        if (progress > 0.001f) {
            cache.topSegPath.reset()
            cache.topMeasure.getSegment(0f, cache.topLen * progress, cache.topSegPath, startWithMoveTo = true)
            drawPath(path = cache.topSegPath, color = activeColor, style = cache.strokeStyle)

            cache.bottomSegPath.reset()
            cache.bottomMeasure.getSegment(0f, cache.bottomLen * progress, cache.bottomSegPath, startWithMoveTo = true)
            drawPath(path = cache.bottomSegPath, color = activeColor, style = cache.strokeStyle)
        }
    }
}

private class CurvedBarGeometryCache {
    val topFullPath = Path()
    val bottomFullPath = Path()
    val topSegPath = Path()
    val bottomSegPath = Path()
    val topMeasure = PathMeasure()
    val bottomMeasure = PathMeasure()
    var topLen = 0f
    var bottomLen = 0f
    var strokeStyle = Stroke(width = 1f, cap = StrokeCap.Butt)

    private var lastW = -1f
    private var lastH = -1f
    private var lastR = -1f
    private var lastStroke = -1f

    fun ensureGeometry(
        w: Float,
        h: Float,
        r: Float,
        strokePx: Float,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        midY: Float,
    ) {
        if (w == lastW && h == lastH && r == lastR && strokePx == lastStroke) return
        lastW = w
        lastH = h
        lastR = r
        lastStroke = strokePx
        strokeStyle = Stroke(width = strokePx, cap = StrokeCap.Butt)

        topFullPath.reset()
        topFullPath.moveTo(left, midY)
        if (top + r < midY) topFullPath.lineTo(left, top + r)
        if (r > 0.5f) {
            topFullPath.arcTo(
                rect = Rect(left, top, left + 2f * r, top + 2f * r),
                startAngleDegrees = 180f,
                sweepAngleDegrees = 90f,
                forceMoveTo = false,
            )
        }
        topFullPath.lineTo(right - r, top)
        if (r > 0.5f) {
            topFullPath.arcTo(
                rect = Rect(right - 2f * r, top, right, top + 2f * r),
                startAngleDegrees = 270f,
                sweepAngleDegrees = 90f,
                forceMoveTo = false,
            )
        }
        if (top + r < midY) topFullPath.lineTo(right, midY)

        bottomFullPath.reset()
        bottomFullPath.moveTo(left, midY)
        if (bottom - r > midY) bottomFullPath.lineTo(left, bottom - r)
        if (r > 0.5f) {
            bottomFullPath.arcTo(
                rect = Rect(left, bottom - 2f * r, left + 2f * r, bottom),
                startAngleDegrees = 180f,
                sweepAngleDegrees = -90f,
                forceMoveTo = false,
            )
        }
        bottomFullPath.lineTo(right - r, bottom)
        if (r > 0.5f) {
            bottomFullPath.arcTo(
                rect = Rect(right - 2f * r, bottom - 2f * r, right, bottom),
                startAngleDegrees = 90f,
                sweepAngleDegrees = -90f,
                forceMoveTo = false,
            )
        }
        if (bottom - r > midY) bottomFullPath.lineTo(right, midY)

        topMeasure.setPath(topFullPath, false)
        topLen = topMeasure.length
        bottomMeasure.setPath(bottomFullPath, false)
        bottomLen = bottomMeasure.length
    }
}
