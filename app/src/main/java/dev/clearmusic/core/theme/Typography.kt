package dev.clearmusic.core.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import dev.clearmusic.R

val SfProTextFontFamily = FontFamily(
    Font(resId = R.font.sf_pro_text_regular, weight = FontWeight.Normal),
    Font(resId = R.font.sf_pro_text_medium, weight = FontWeight.Medium),
    Font(resId = R.font.sf_pro_text_semibold, weight = FontWeight.SemiBold),
    Font(resId = R.font.sf_pro_text_bold, weight = FontWeight.Bold),
)

val SfProDisplayFontFamily = FontFamily(
    Font(resId = R.font.sf_pro_display_semibold, weight = FontWeight.SemiBold),
    Font(resId = R.font.sf_pro_display_bold, weight = FontWeight.Bold),
    Font(resId = R.font.sf_pro_display_heavy, weight = FontWeight.ExtraBold),
)

private val BaseTypography = Typography()

val ClearMusicTypography = Typography(
    displayLarge = BaseTypography.displayLarge.copy(fontFamily = SfProDisplayFontFamily),
    displayMedium = BaseTypography.displayMedium.copy(fontFamily = SfProDisplayFontFamily),
    displaySmall = BaseTypography.displaySmall.copy(fontFamily = SfProDisplayFontFamily),
    headlineLarge = BaseTypography.headlineLarge.copy(fontFamily = SfProDisplayFontFamily),
    headlineMedium = BaseTypography.headlineMedium.copy(fontFamily = SfProDisplayFontFamily),
    headlineSmall = BaseTypography.headlineSmall.copy(fontFamily = SfProDisplayFontFamily),
    titleLarge = BaseTypography.titleLarge.copy(fontFamily = SfProTextFontFamily),
    titleMedium = BaseTypography.titleMedium.copy(fontFamily = SfProTextFontFamily),
    titleSmall = BaseTypography.titleSmall.copy(fontFamily = SfProTextFontFamily),
    bodyLarge = BaseTypography.bodyLarge.copy(fontFamily = SfProTextFontFamily),
    bodyMedium = BaseTypography.bodyMedium.copy(fontFamily = SfProTextFontFamily),
    bodySmall = BaseTypography.bodySmall.copy(fontFamily = SfProTextFontFamily),
    labelLarge = BaseTypography.labelLarge.copy(fontFamily = SfProTextFontFamily),
    labelMedium = BaseTypography.labelMedium.copy(fontFamily = SfProTextFontFamily),
    labelSmall = BaseTypography.labelSmall.copy(fontFamily = SfProTextFontFamily),
)
