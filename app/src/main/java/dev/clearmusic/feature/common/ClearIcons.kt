package dev.clearmusic.feature.common

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Smooth, rounded SF Symbols-inspired icons replacing Material's sharper angular glyphs
 * (Shuffle, Repeat, RepeatOne, Sort).
 */
object ClearIcons {

    val Shuffle: ImageVector by lazy {
        ImageVector.Builder(
            name = "ClearShuffle",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            val stroke = SolidColor(Color.Black)
            // Flowing S-curve: top-left -> bottom-right
            path(
                stroke = stroke,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(3.2f, 7.2f)
                horizontalLineTo(5.6f)
                curveTo(9.8f, 7.2f, 11.4f, 16.8f, 16.2f, 16.8f)
                horizontalLineTo(20.6f)
            }
            // Flowing S-curve: bottom-left -> top-right
            path(
                stroke = stroke,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(3.2f, 16.8f)
                horizontalLineTo(5.6f)
                curveTo(9.8f, 16.8f, 11.4f, 7.2f, 16.2f, 7.2f)
                horizontalLineTo(20.6f)
            }
            // Top-right soft chevron head
            path(
                stroke = stroke,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(18.0f, 4.6f)
                lineTo(20.8f, 7.2f)
                lineTo(18.0f, 9.8f)
            }
            // Bottom-right soft chevron head
            path(
                stroke = stroke,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(18.0f, 14.2f)
                lineTo(20.8f, 16.8f)
                lineTo(18.0f, 19.4f)
            }
        }.build()
    }

    val Repeat: ImageVector by lazy {
        ImageVector.Builder(
            name = "ClearRepeat",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            val stroke = SolidColor(Color.Black)
            // Top rounded loop arc sweeping left-up -> right
            path(
                stroke = stroke,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(3.6f, 11.2f)
                curveTo(3.6f, 8.2f, 5.4f, 6.6f, 8.2f, 6.6f)
                horizontalLineTo(19.6f)
            }
            // Top-right soft chevron head
            path(
                stroke = stroke,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(17.1f, 4.1f)
                lineTo(19.8f, 6.6f)
                lineTo(17.1f, 9.1f)
            }
            // Bottom rounded loop arc sweeping right-down -> left
            path(
                stroke = stroke,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(20.4f, 12.8f)
                curveTo(20.4f, 15.8f, 18.6f, 17.4f, 15.8f, 17.4f)
                horizontalLineTo(4.4f)
            }
            // Bottom-left soft chevron head
            path(
                stroke = stroke,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6.9f, 14.9f)
                lineTo(4.2f, 17.4f)
                lineTo(6.9f, 19.9f)
            }
        }.build()
    }

    val RepeatOne: ImageVector by lazy {
        ImageVector.Builder(
            name = "ClearRepeatOne",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            val stroke = SolidColor(Color.Black)
            path(
                stroke = stroke,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(3.6f, 11.2f)
                curveTo(3.6f, 8.2f, 5.4f, 6.6f, 8.2f, 6.6f)
                horizontalLineTo(19.6f)
            }
            path(
                stroke = stroke,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(17.1f, 4.1f)
                lineTo(19.8f, 6.6f)
                lineTo(17.1f, 9.1f)
            }
            path(
                stroke = stroke,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(20.4f, 12.8f)
                curveTo(20.4f, 15.8f, 18.6f, 17.4f, 15.8f, 17.4f)
                horizontalLineTo(4.4f)
            }
            path(
                stroke = stroke,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(6.9f, 14.9f)
                lineTo(4.2f, 17.4f)
                lineTo(6.9f, 19.9f)
            }
            // Crisp rounded "1" centered inside the loop
            path(
                stroke = stroke,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(10.8f, 10.6f)
                lineTo(12.2f, 9.5f)
                verticalLineTo(14.5f)
            }
        }.build()
    }

    val Sort: ImageVector by lazy {
        ImageVector.Builder(
            name = "ClearSort",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            val stroke = SolidColor(Color.Black)
            path(stroke = stroke, strokeLineWidth = 2.0f, strokeLineCap = StrokeCap.Round) {
                moveTo(4.0f, 7.0f)
                horizontalLineTo(20.0f)
                moveTo(6.8f, 12.0f)
                horizontalLineTo(17.2f)
                moveTo(9.8f, 17.0f)
                horizontalLineTo(14.2f)
            }
        }.build()
    }
}
