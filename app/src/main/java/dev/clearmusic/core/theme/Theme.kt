package dev.clearmusic.core.theme

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * Full-app dynamic theme:
 * - When a track is loaded (playing OR paused) and [vibrantSeed] is available: tints the
 *   entire app with BoomingMusic-style vibrant cover colors.
 * - When no track is loaded ([vibrantSeed] == null): falls back to Material 3 wallpaper
 *   dynamic colors (API 31+) or standard Material 3 dark/light.
 * - Smoothly crossfades colors across track transitions.
 */
@Composable
fun ClearMusicTheme(
    isDark: Boolean,
    vibrantSeed: VibrantPaletteSeed?,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val targetScheme: ColorScheme = remember(isDark, vibrantSeed, context) {
        when {
            vibrantSeed != null -> {
                VibrantColorExtractor.buildColorScheme(vibrantSeed, isDark)
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
                if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            }
            else -> {
                if (isDark) darkColorScheme() else lightColorScheme()
            }
        }
    }

    val animatedScheme = animateColorScheme(targetScheme)

    MaterialTheme(
        colorScheme = animatedScheme,
        typography = ClearMusicTypography,
    ) {
        CompositionLocalProvider(LocalContentColor provides animatedScheme.onSurface) {
            content()
        }
    }
}

@Composable
private fun animateColorScheme(target: ColorScheme): ColorScheme {
    val spec = remember { tintColorSpec() }
    val primary by animateColorAsState(target.primary, spec, label = "primary")
    val onPrimary by animateColorAsState(target.onPrimary, spec, label = "onPrimary")
    val primaryContainer by animateColorAsState(target.primaryContainer, spec, label = "primaryContainer")
    val onPrimaryContainer by animateColorAsState(target.onPrimaryContainer, spec, label = "onPrimaryContainer")
    val secondary by animateColorAsState(target.secondary, spec, label = "secondary")
    val onSecondary by animateColorAsState(target.onSecondary, spec, label = "onSecondary")
    val secondaryContainer by animateColorAsState(target.secondaryContainer, spec, label = "secondaryContainer")
    val onSecondaryContainer by animateColorAsState(target.onSecondaryContainer, spec, label = "onSecondaryContainer")
    val tertiary by animateColorAsState(target.tertiary, spec, label = "tertiary")
    val onTertiary by animateColorAsState(target.onTertiary, spec, label = "onTertiary")
    val background by animateColorAsState(target.background, spec, label = "background")
    val onBackground by animateColorAsState(target.onBackground, spec, label = "onBackground")
    val surface by animateColorAsState(target.surface, spec, label = "surface")
    val onSurface by animateColorAsState(target.onSurface, spec, label = "onSurface")
    val surfaceVariant by animateColorAsState(target.surfaceVariant, spec, label = "surfaceVariant")
    val onSurfaceVariant by animateColorAsState(target.onSurfaceVariant, spec, label = "onSurfaceVariant")
    val surfaceDim by animateColorAsState(target.surfaceDim, spec, label = "surfaceDim")
    val surfaceBright by animateColorAsState(target.surfaceBright, spec, label = "surfaceBright")
    val surfaceContainerLowest by animateColorAsState(target.surfaceContainerLowest, spec, label = "cLowest")
    val surfaceContainerLow by animateColorAsState(target.surfaceContainerLow, spec, label = "cLow")
    val surfaceContainer by animateColorAsState(target.surfaceContainer, spec, label = "c")
    val surfaceContainerHigh by animateColorAsState(target.surfaceContainerHigh, spec, label = "cHigh")
    val surfaceContainerHighest by animateColorAsState(target.surfaceContainerHighest, spec, label = "cHighest")
    val outline by animateColorAsState(target.outline, spec, label = "outline")
    val outlineVariant by animateColorAsState(target.outlineVariant, spec, label = "outlineVariant")

    return target.copy(
        primary = primary,
        onPrimary = onPrimary,
        primaryContainer = primaryContainer,
        onPrimaryContainer = onPrimaryContainer,
        secondary = secondary,
        onSecondary = onSecondary,
        secondaryContainer = secondaryContainer,
        onSecondaryContainer = onSecondaryContainer,
        tertiary = tertiary,
        onTertiary = onTertiary,
        background = background,
        onBackground = onBackground,
        surface = surface,
        onSurface = onSurface,
        surfaceVariant = surfaceVariant,
        onSurfaceVariant = onSurfaceVariant,
        surfaceDim = surfaceDim,
        surfaceBright = surfaceBright,
        surfaceContainerLowest = surfaceContainerLowest,
        surfaceContainerLow = surfaceContainerLow,
        surfaceContainer = surfaceContainer,
        surfaceContainerHigh = surfaceContainerHigh,
        surfaceContainerHighest = surfaceContainerHighest,
        outline = outline,
        outlineVariant = outlineVariant,
    )
}
