package dev.clearmusic.feature.chrome

import org.junit.Assert.assertEquals
import org.junit.Test

class PillGeometryTest {

    @Test
    fun computesConcentricMarginForRoundedDisplay() {
        // Screen corner 46dp, pill radius 32dp -> concentric margin = 14dp
        val geo = PillGeometry.compute(screenBottomLeftDp = 46f, screenBottomRightDp = 46f, pillHeightDp = 64f)
        assertEquals(14f, geo.outerMarginDp, 0.01f)
        assertEquals(32f, geo.cornerRadiusDp, 0.01f)
    }

    @Test
    fun clampsMarginForTightOrFlatDisplay() {
        val flat = PillGeometry.compute(0f, 0f)
        assertEquals(14f, flat.outerMarginDp, 0.01f)

        val tight = PillGeometry.compute(36f, 36f)
        assertEquals(PillGeometry.MIN_OUTER_MARGIN_DP, tight.outerMarginDp, 0.01f)

        val huge = PillGeometry.compute(72f, 72f)
        assertEquals(PillGeometry.MAX_OUTER_MARGIN_DP, huge.outerMarginDp, 0.01f)
    }

    @Test
    fun clampsCornerRadiusWithoutTurningExpandedMenuIntoOval() {
        // Expanded Organic Quick Menu: 360dp wide x 340dp tall, desired radius 32dp -> stays 32dp!
        val r = PillGeometry.clampedRadiusPx(desiredRadiusPx = 96f, widthPx = 1080f, heightPx = 1020f)
        assertEquals(96f, r, 0.01f)

        // Collapsed pill: 1080px wide x 192px tall -> max 96px
        val collapsed = PillGeometry.clampedRadiusPx(desiredRadiusPx = 120f, widthPx = 1080f, heightPx = 192f)
        assertEquals(96f, collapsed, 0.01f)
    }
}
