package dev.clearmusic.feature.chrome

/**
 * Pure Kotlin geometry helpers for fitting the persistent bottom Liquid Glass pill
 * concentrically to the device's physical rounded display corners.
 */
data class PillCornerGeometry(
    val outerMarginDp: Float,
    val cornerRadiusDp: Float,
    val pillHeightDp: Float,
)

object PillGeometry {

    const val DEFAULT_PILL_HEIGHT_DP = 64f
    const val MIN_OUTER_MARGIN_DP = 10f
    const val MAX_OUTER_MARGIN_DP = 20f

    /**
     * Given the device's physical bottom corner radius in dp (from `WindowInsets.getRoundedCorner`),
     * computes concentric outer margin and capsule radius so the pill's arc aligns naturally with
     * the hardware bezel curvature:
     * `cornerRadius + outerMargin ≈ screenCornerRadius`.
     */
    fun compute(
        screenBottomLeftDp: Float,
        screenBottomRightDp: Float,
        pillHeightDp: Float = DEFAULT_PILL_HEIGHT_DP,
    ): PillCornerGeometry {
        val pillRadius = pillHeightDp * 0.5f
        val screenCorner = minOf(screenBottomLeftDp, screenBottomRightDp)
            .takeIf { it > 0f }
            ?: maxOf(screenBottomLeftDp, screenBottomRightDp)

        if (screenCorner <= 0f) {
            return PillCornerGeometry(
                outerMarginDp = 14f,
                cornerRadiusDp = pillRadius,
                pillHeightDp = pillHeightDp,
            )
        }

        // For concentric circles: outerMargin = screenCorner - pillRadius.
        // Clamp margin to a comfortable ergonomic range; if the screen corner is tighter than
        // pillRadius + minMargin, keep the pill a crisp capsule with the minimum margin.
        val idealMargin = (screenCorner - pillRadius).coerceIn(MIN_OUTER_MARGIN_DP, MAX_OUTER_MARGIN_DP)
        return PillCornerGeometry(
            outerMarginDp = idealMargin,
            cornerRadiusDp = pillRadius,
            pillHeightDp = pillHeightDp,
        )
    }

    /**
     * Clamps corner radius safely for any animated container dimensions (e.g. collapsed pill
     * or expanded Organic Quick Menu) so expanding height produces straight vertical walls
     * rather than an oval.
     */
    fun clampedRadiusPx(desiredRadiusPx: Float, widthPx: Float, heightPx: Float): Float {
        val maxRadius = minOf(widthPx, heightPx) * 0.5f
        return desiredRadiusPx.coerceIn(0f, maxRadius.coerceAtLeast(0f))
    }
}
