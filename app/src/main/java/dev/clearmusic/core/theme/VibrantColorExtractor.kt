package dev.clearmusic.core.theme

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.scale
import androidx.palette.graphics.Palette
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Extracted album-cover seed colors used to drive BoomingMusic-style "Vibrant color" full-app tinting.
 */
data class VibrantPaletteSeed(
    val primaryArgb: Int,
    val accentArgb: Int,
    val livingPalette: List<Int> = emptyList(),
)

/**
 * Perceptual album-cover color extractor modeled after Material Color Utilities' `Score`
 * algorithm (proportion + chroma scoring over quantized swatches, rather than blindly picking
 * `darkVibrantSwatch` with `.clearFilters()`).
 *
 * Prevents muddy olive/swamp-brown tints on bright, sketchy, or warm-beige covers (such as
 * *U* by underscores) while preserving lush, jewel-toned backgrounds on saturated covers.
 */
object VibrantColorExtractor {

    private val cache = LruCache<String, VibrantPaletteSeed>(120)

    fun cached(key: String): VibrantPaletteSeed? = cache.get(key)

    fun clearCache() = cache.evictAll()

    fun extract(key: String, bitmap: Bitmap): VibrantPaletteSeed {
        cache.get(key)?.let { return it }

        val softwareBitmap = if (bitmap.config == Bitmap.Config.HARDWARE) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return VibrantPaletteSeed(0xFF1A2838.toInt(), 0xFF8FB8D8.toInt())
        } else {
            bitmap
        }
        val scaled = if (softwareBitmap.width > 96 || softwareBitmap.height > 96) {
            val scale = 96f / max(softwareBitmap.width, softwareBitmap.height)
            softwareBitmap.scale(
                (softwareBitmap.width * scale).toInt().coerceAtLeast(1),
                (softwareBitmap.height * scale).toInt().coerceAtLeast(1),
            )
        } else {
            softwareBitmap
        }

        // Quantize directly into a perceptual histogram so we have exact pixel proportions
        // and clean chroma scoring (no Palette.clearFilters() picking stray dark shadows).
        val width = scaled.width
        val height = scaled.height
        val pixels = IntArray(width * height)
        scaled.getPixels(pixels, 0, width, 0, 0, width, height)

        val palette = Palette.from(scaled)
            .maximumColorCount(24)
            .generate()

        if (scaled !== softwareBitmap && !scaled.isRecycled) {
            scaled.recycle()
        }
        if (softwareBitmap !== bitmap && !softwareBitmap.isRecycled) {
            softwareBitmap.recycle()
        }

        val candidates = ArrayList<ScoredColor>()

        // 1. Add Palette swatches (already quantized without muddying)
        val totalPixels = pixels.size.coerceAtLeast(1).toFloat()
        val hueBuckets = FloatArray(36) // 10-degree bins weighted by perceptual chroma
        var chromaticPixels = 0f

        val hsl = FloatArray(3)
        for (px in pixels) {
            val alpha = (px ushr 24) and 0xFF
            if (alpha < 128) continue
            ColorUtils.colorToHSL(px, hsl)
            val sat = hsl[1]
            val lum = hsl[2]
            // Ignore near-white paper, near-black ink, and flat grays when building hue proportions
            if (sat >= 0.16f && lum in 0.10f..0.90f) {
                val bin = ((hsl[0] / 10f).toInt()).coerceIn(0, 35)
                val chromaWeight = sat * (1f - abs(lum - 0.52f) * 1.4f).coerceIn(0.25f, 1f)
                hueBuckets[bin] += chromaWeight
                chromaticPixels += 1f
            }
        }

        val hasMeaningfulColor = chromaticPixels / totalPixels >= 0.03f
        val totalHueWeight = hueBuckets.sum().coerceAtLeast(0.0001f)

        // Smooth hue proportions across neighboring 10-degree bins (Monet-style +/- 15 deg excited proportion)
        val excitedProportion = FloatArray(36)
        for (i in 0 until 36) {
            var sum = hueBuckets[i]
            sum += hueBuckets[(i + 35) % 36] * 0.7f
            sum += hueBuckets[(i + 1) % 36] * 0.7f
            sum += hueBuckets[(i + 34) % 36] * 0.35f
            sum += hueBuckets[(i + 2) % 36] * 0.35f
            excitedProportion[i] = sum / totalHueWeight
        }

        val swatches = palette.swatches
        for (sw in swatches) {
            val hsl = sw.hsl
            val sat = hsl[1]
            val lum = hsl[2]
            if (!hasMeaningfulColor) {
                candidates.add(ScoredColor(sw.rgb, hsl, sw.population / totalPixels, sw.population / totalPixels))
                continue
            }
            // Skip near-white/near-black/gray swatches when the cover actually has colors
            if (sat < 0.14f || lum < 0.08f || lum > 0.92f) continue

            val bin = ((hsl[0] / 10f).toInt()).coerceIn(0, 35)
            val prop = excitedProportion[bin]
            // Penalize muddy yellow/olive/tan hues slightly unless they truly dominate the cover
            val muddyPenalty = muddyHueFactor(hsl[0], sat, lum)
            val chroma = sat * sqrt(1f - abs(lum - 0.50f) * 1.2f).coerceIn(0.25f, 1f)
            val score = (prop * 70f + chroma * 42f) * muddyPenalty
            candidates.add(ScoredColor(sw.rgb, hsl, score, prop))
        }

        val primaryArgb = when {
            !hasMeaningfulColor -> palette.dominantSwatch?.rgb ?: 0xFF1F2428.toInt()
            candidates.isNotEmpty() -> candidates.maxByOrNull { it.score }?.argb ?: 0xFF1A2838.toInt()
            else -> palette.vibrantSwatch?.rgb ?: palette.dominantSwatch?.rgb ?: 0xFF1A2838.toInt()
        }

        val baseHsl = FloatArray(3)
        ColorUtils.colorToHSL(primaryArgb, baseHsl)

        // Pick a contrasting accent ONLY if that second hue is genuinely well-represented on the cover
        // (>= 18% of excited chromatic weight). Prevents tiny yellow flecks on a blue cover from
        // tinting `primary` / the curved pill progress bar yellow.
        val accentArgb = candidates
            .filter { cand ->
                angularDiff(cand.hsl[0], baseHsl[0]) >= 28f &&
                    cand.hsl[1] >= 0.30f &&
                    cand.excitedProp >= 0.18f
            }
            .maxByOrNull { it.score }
            ?.argb
            ?: primaryArgb

        val livingPalette = buildLivingPalette(
            primaryArgb = primaryArgb,
            accentArgb = accentArgb,
            hasMeaningfulColor = hasMeaningfulColor,
            candidates = candidates,
            swatches = swatches,
        )

        val seed = VibrantPaletteSeed(
            primaryArgb = primaryArgb,
            accentArgb = accentArgb,
            livingPalette = livingPalette,
        )
        cache.put(key, seed)
        return seed
    }

    /**
     * Picks up to 5 faithful colors directly from the album artwork for the InterTune-style
     * living blur background. Never invents fake hues on monochrome or single-color covers.
     */
    private fun buildLivingPalette(
        primaryArgb: Int,
        accentArgb: Int,
        hasMeaningfulColor: Boolean,
        candidates: List<ScoredColor>,
        swatches: List<Palette.Swatch>,
    ): List<Int> {
        val picked = ArrayList<Int>(5)
        val pickedHsls = ArrayList<FloatArray>(5)

        fun tryAdd(argb: Int, minHueGap: Float, minLumGap: Float = 0.14f): Boolean {
            val full = argb or (0xFF shl 24)
            if (picked.contains(full)) return false
            val h = FloatArray(3)
            ColorUtils.colorToHSL(full, h)
            if (pickedHsls.isNotEmpty() && pickedHsls.any {
                    angularDiff(it[0], h[0]) < minHueGap && abs(it[2] - h[2]) < minLumGap
                }
            ) {
                return false
            }
            picked.add(full)
            pickedHsls.add(h)
            return true
        }

        if (!hasMeaningfulColor) {
            // Truly monochrome / grayscale cover: extract real neutral tones only
            for (sw in swatches.sortedByDescending { it.population }) {
                if (picked.size >= 5) break
                val h = FloatArray(3)
                ColorUtils.colorToHSL(sw.rgb or (0xFF shl 24), h)
                // Clamp stray faint compression-noise tint on B&W covers to clean neutral gray
                val neutral = ColorUtils.HSLToColor(floatArrayOf(h[0], h[1].coerceAtMost(0.04f), h[2]))
                tryAdd(neutral, minHueGap = 360f, minLumGap = 0.10f)
            }
            val baseHsl = FloatArray(3)
            ColorUtils.colorToHSL(primaryArgb or (0xFF shl 24), baseHsl)
            val neutralSat = baseHsl[1].coerceAtMost(0.04f)
            val monoLums = floatArrayOf(0.18f, 0.34f, 0.52f, 0.68f, 0.84f)
            for (l in monoLums) {
                if (picked.size >= 5) break
                picked.add(ColorUtils.HSLToColor(floatArrayOf(baseHsl[0], neutralSat, l)))
            }
            return picked
        }

        tryAdd(primaryArgb, minHueGap = 0f)
        if (accentArgb != primaryArgb) tryAdd(accentArgb, minHueGap = 18f)

        for (c in candidates.sortedByDescending { it.score }) {
            if (picked.size >= 5) break
            tryAdd(c.argb, minHueGap = 24f)
        }
        if (picked.size < 4) {
            for (sw in swatches.sortedByDescending { it.population }) {
                if (picked.size >= 5) break
                val h = FloatArray(3)
                ColorUtils.colorToHSL(sw.rgb or (0xFF shl 24), h)
                // Skip tiny near-neutral noise if we're already picking genuine colors
                if (h[1] < 0.08f && picked.size >= 2) continue
                tryAdd(sw.rgb, minHueGap = 18f, minLumGap = 0.12f)
            }
        }
        // Pad monochromatic-hue covers strictly with lightness variations (same real hue!)
        val baseHsl = FloatArray(3)
        ColorUtils.colorToHSL(primaryArgb or (0xFF shl 24), baseHsl)
        val lumOffsets = floatArrayOf(0.12f, -0.10f, 0.22f, -0.18f)
        for (delta in lumOffsets) {
            if (picked.size >= 5) break
            picked.add(
                ColorUtils.HSLToColor(
                    floatArrayOf(baseHsl[0], baseHsl[1], (baseHsl[2] + delta).coerceIn(0.08f, 0.90f)),
                ),
            )
        }
        return picked
    }

    /**
     * Gentle aesthetic penalty for dark/muted yellow-olive-brown tones (hue 36°–88°).
     * Clean warm amber/gold or overwhelmingly dominant yellow covers still shine through;
     * stray tan/brown sketch shadows lose to cleaner blues, reds, pinks, teals, and purples.
     */
    private fun muddyHueFactor(hue: Float, sat: Float, lum: Float): Float {
        if (hue !in 34f..90f) return 1.0f
        return when {
            lum < 0.42f -> 0.42f // dark yellow/tan reads as olive-brown mud
            sat < 0.48f -> 0.58f // desaturated beige/khaki
            else -> 0.78f        // bright saturated yellow still allowed if truly prominent
        }
    }

    /**
     * Builds a rich, album-cover-tinted Material 3 [ColorScheme] while clamping background chroma
     * perceptually by hue so yellow/tan/olive hues stay classy warm-slate/espresso instead of
     * turning into swamp green.
     */
    fun buildColorScheme(seed: VibrantPaletteSeed, isDark: Boolean): ColorScheme {
        val baseHsl = FloatArray(3)
        ColorUtils.colorToHSL(seed.primaryArgb, baseHsl)
        val accentHsl = FloatArray(3)
        ColorUtils.colorToHSL(seed.accentArgb, accentHsl)

        val hue = baseHsl[0]
        val baseSat = baseHsl[1]
        val isNeutralBase = baseSat < 0.08f
        val accentHue = accentHsl[0]
        val isNeutralAccent = accentHsl[1] < 0.08f
        val accentSat = if (isNeutralAccent) accentHsl[1].coerceAtMost(0.06f) else accentHsl[1].coerceAtLeast(0.28f)

        // Hue-aware background & accent grading:
        // - Keep blues, teals, pinks, reds, violets lush.
        // - In dark mode, raw yellow/gold/beige (34°–88°) suffers a strong perceptual shift toward
        //   swampy olive-green at low lightness. Warm those dark surfaces subtly toward antique
        //   espresso/bronze and pair them with refined brushed champagne-gold primaries.
        val isMuddyBand = hue in 34f..92f
        val isCoolOrRich = hue in 165f..355f || hue in 0f..28f

        return if (isDark) {
            val gradedHue = when {
                hue in 34f..86f -> 32f + (hue - 34f) * 0.18f
                else -> hue
            }
            val bgSat = when {
                baseSat < 0.08f -> baseSat
                isMuddyBand -> (baseSat * 0.72f).coerceIn(0.20f, 0.29f)
                isCoolOrRich -> baseSat.coerceIn(0.38f, 0.68f)
                else -> baseSat.coerceIn(0.28f, 0.52f)
            }
            val bgLum = if (isMuddyBand) 0.155f else 0.14f
            val bg = hslColor(gradedHue, bgSat, bgLum)
            val surface = hslColor(gradedHue, bgSat, bgLum + 0.02f)
            val surfaceDim = hslColor(gradedHue, bgSat, (bgLum - 0.035f).coerceAtLeast(0.05f))
            val surfaceBright = hslColor(gradedHue, (bgSat * 0.90f).coerceIn(0f, 1f), bgLum + 0.125f)
            val containerLowest = hslColor(gradedHue, bgSat, (bgLum - 0.04f).coerceAtLeast(0.045f))
            val containerLow = hslColor(gradedHue, bgSat, bgLum + 0.04f)
            val container = hslColor(gradedHue, (bgSat * 0.95f).coerceIn(0f, 1f), bgLum + 0.075f)
            val containerHigh = hslColor(gradedHue, (bgSat * 0.90f).coerceIn(0f, 1f), bgLum + 0.12f)
            val containerHighest = hslColor(gradedHue, (bgSat * 0.85f).coerceIn(0f, 1f), bgLum + 0.17f)

            val primaryHue = when {
                hue in 38f..78f -> (hue - 11f).coerceIn(32f, 44f)
                else -> gradedHue
            }
            val primarySat = when {
                isNeutralBase -> baseSat.coerceAtMost(0.06f)
                isMuddyBand -> (baseSat * 0.85f).coerceIn(0.32f, 0.50f)
                else -> (bgSat * 1.05f).coerceIn(0.28f, 0.78f)
            }
            val primary = ensureMinContrast(
                candidate = hslColor(primaryHue, primarySat, if (isMuddyBand) 0.80f else 0.78f),
                background = bg,
                minRatio = 5.5,
                preferLight = true,
            )
            val onPrimary = ensureMinContrast(
                candidate = hslColor(gradedHue, (bgSat * 0.8f).coerceIn(0f, 1f), 0.10f),
                background = primary,
                minRatio = 7.0,
                preferLight = false,
            )
            val primaryContainer = hslColor(gradedHue, (bgSat * 0.92f).coerceIn(0f, 1f), bgLum + 0.155f)
            val onPrimaryContainer = ensureMinContrast(
                candidate = hslColor(primaryHue, 0.22f, 0.95f),
                background = primaryContainer,
                minRatio = 7.0,
                preferLight = true,
            )

            val secondary = hslColor(primaryHue, (bgSat * 0.75f).coerceIn(0f, 1f), 0.76f)
            val onSecondary = hslColor(gradedHue, bgSat, 0.11f)
            val secondaryContainer = hslColor(gradedHue, (bgSat * 0.82f).coerceIn(0f, 1f), bgLum + 0.115f)
            val onSecondaryContainer = hslColor(primaryHue, 0.20f, 0.93f)

            val onBg = ensureMinContrast(
                candidate = hslColor(primaryHue, if (isMuddyBand) 0.12f else 0.14f, 0.96f),
                background = bg,
                minRatio = 10.0,
                preferLight = true,
            )
            val onSurfaceVar = ensureMinContrast(
                candidate = hslColor(primaryHue, if (isMuddyBand) 0.16f else 0.20f, 0.76f),
                background = surface,
                minRatio = 4.8,
                preferLight = true,
            )
            val outline = hslColor(gradedHue, (bgSat * 0.55f).coerceIn(0f, 0.30f), 0.52f)
            val outlineVar = hslColor(gradedHue, (bgSat * 0.65f).coerceIn(0f, 0.35f), 0.32f)

            darkColorScheme(
                primary = primary,
                onPrimary = onPrimary,
                primaryContainer = primaryContainer,
                onPrimaryContainer = onPrimaryContainer,
                secondary = secondary,
                onSecondary = onSecondary,
                secondaryContainer = secondaryContainer,
                onSecondaryContainer = onSecondaryContainer,
                tertiary = hslColor(accentHue, if (isNeutralAccent) accentSat else accentSat.coerceIn(0.38f, 0.86f), 0.74f),
                onTertiary = hslColor(accentHue, 0.45f, 0.12f),
                background = bg,
                onBackground = onBg,
                surface = surface,
                onSurface = onBg,
                surfaceVariant = containerHigh,
                onSurfaceVariant = onSurfaceVar,
                surfaceDim = surfaceDim,
                surfaceBright = surfaceBright,
                surfaceContainerLowest = containerLowest,
                surfaceContainerLow = containerLow,
                surfaceContainer = container,
                surfaceContainerHigh = containerHigh,
                surfaceContainerHighest = containerHighest,
                outline = outline,
                outlineVariant = outlineVar,
            )
        } else {
            val bgSat = when {
                baseSat < 0.08f -> baseSat
                isMuddyBand -> baseSat.coerceIn(0.18f, 0.32f)
                else -> baseSat.coerceIn(0.30f, 0.52f)
            }
            val bg = hslColor(hue, bgSat, 0.925f)
            val surface = hslColor(hue, bgSat, 0.91f)
            val surfaceDim = hslColor(hue, bgSat, 0.855f)
            val surfaceBright = hslColor(hue, (bgSat * 0.85f).coerceIn(0f, 1f), 0.96f)
            val containerLowest = hslColor(hue, (bgSat * 0.75f).coerceIn(0f, 1f), 0.965f)
            val containerLow = hslColor(hue, bgSat, 0.895f)
            val container = hslColor(hue, bgSat, 0.865f)
            val containerHigh = hslColor(hue, bgSat, 0.83f)
            val containerHighest = hslColor(hue, bgSat, 0.795f)

            val primary = ensureMinContrast(
                candidate = hslColor(hue, if (isNeutralBase) baseSat.coerceAtMost(0.06f) else (bgSat * 1.15f).coerceIn(0.36f, 0.78f), 0.34f),
                background = bg,
                minRatio = 4.8,
                preferLight = false,
            )
            val onPrimary = Color.White
            val primaryContainer = hslColor(hue, (bgSat * 1.05f).coerceIn(0f, 0.70f), 0.78f)
            val onPrimaryContainer = ensureMinContrast(
                candidate = hslColor(hue, 0.45f, 0.12f),
                background = primaryContainer,
                minRatio = 7.0,
                preferLight = false,
            )

            val secondary = ensureMinContrast(
                candidate = hslColor(hue, (bgSat * 0.85f).coerceIn(0f, 1f), 0.36f),
                background = Color.White,
                minRatio = 4.6,
                preferLight = false,
            )
            val onSecondary = Color.White
            val secondaryContainer = hslColor(hue, bgSat, 0.81f)
            val onSecondaryContainer = hslColor(hue, 0.42f, 0.14f)

            val onBg = ensureMinContrast(
                candidate = hslColor(hue, 0.35f, 0.11f),
                background = bg,
                minRatio = 10.0,
                preferLight = false,
            )
            val onSurfaceVar = ensureMinContrast(
                candidate = hslColor(hue, 0.26f, 0.30f),
                background = surface,
                minRatio = 5.0,
                preferLight = false,
            )
            val outline = hslColor(hue, 0.25f, 0.48f)
            val outlineVar = hslColor(hue, 0.28f, 0.72f)

            val lightTertiary = hslColor(accentHue, if (isNeutralAccent) accentSat else accentSat.coerceIn(0.42f, 0.82f), 0.38f)
            val lightOnTertiary = ensureMinContrast(Color.White, lightTertiary, minRatio = 4.5, preferLight = false)
            lightColorScheme(
                primary = primary,
                onPrimary = onPrimary,
                primaryContainer = primaryContainer,
                onPrimaryContainer = onPrimaryContainer,
                secondary = secondary,
                onSecondary = onSecondary,
                secondaryContainer = secondaryContainer,
                onSecondaryContainer = onSecondaryContainer,
                tertiary = lightTertiary,
                onTertiary = lightOnTertiary,
                background = bg,
                onBackground = onBg,
                surface = surface,
                onSurface = onBg,
                surfaceVariant = containerHigh,
                onSurfaceVariant = onSurfaceVar,
                surfaceDim = surfaceDim,
                surfaceBright = surfaceBright,
                surfaceContainerLowest = containerLowest,
                surfaceContainerLow = containerLow,
                surfaceContainer = container,
                surfaceContainerHigh = containerHigh,
                surfaceContainerHighest = containerHighest,
                outline = outline,
                outlineVariant = outlineVar,
            )
        }
    }

    private data class ScoredColor(
        val argb: Int,
        val hsl: FloatArray,
        val score: Float,
        val excitedProp: Float,
    )

    private fun hslColor(h: Float, s: Float, l: Float): Color {
        val rgb = ColorUtils.HSLToColor(floatArrayOf(h.coerceIn(0f, 360f), s.coerceIn(0f, 1f), l.coerceIn(0f, 1f)))
        return Color(rgb)
    }

    private fun angularDiff(a: Float, b: Float): Float {
        val d = abs(a - b) % 360f
        return min(d, 360f - d)
    }

    private fun ensureMinContrast(
        candidate: Color,
        background: Color,
        minRatio: Double,
        preferLight: Boolean,
    ): Color {
        val bgArgb = background.toArgb()
        var current = candidate
        if (ColorUtils.calculateContrast(current.toArgb(), bgArgb) >= minRatio) return current
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(current.toArgb(), hsl)
        val step = if (preferLight) 0.04f else -0.04f
        repeat(20) {
            hsl[2] = (hsl[2] + step).coerceIn(0.03f, 0.98f)
            current = Color(ColorUtils.HSLToColor(hsl))
            if (ColorUtils.calculateContrast(current.toArgb(), bgArgb) >= minRatio) {
                return current
            }
        }
        return if (background.luminance() < 0.5f) Color(0xFFF5F8FA) else Color(0xFF101418)
    }
}
