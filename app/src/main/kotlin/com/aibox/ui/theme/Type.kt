package com.aibox.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.aibox.R

/** 字体样式档位：系统默认（黑体） / 衬线字体（内嵌思源宋体中文子集）。 */
const val FONT_STYLE_SYSTEM = "system"
const val FONT_STYLE_SERIF = "serif"

/**
 * 内嵌思源宋体 SC（Noto Serif CJK SC，SIL OFL 1.1）子集。
 *
 * 为什么不直接用 FontFamily.Serif：多数国产 ROM 的 serif 只含拉丁字形，
 * 中文会静默回退黑体，切了和没切一样。这里内嵌 GB2312 全集 + 排版符号（约 7560 字），
 * 未覆盖的生僻字与 emoji 由 Android minikin 自动回退系统字体。
 */
val NotoSerifScFamily = FontFamily(
    Font(R.font.noto_serif_sc_regular, FontWeight.Normal),
    Font(R.font.noto_serif_sc_bold, FontWeight.Bold)
)

/** 全局字体档位（由 AIBoxTheme 注入），供 Ds 组件与正文组件读取。 */
val LocalFontStyle = staticCompositionLocalOf { FONT_STYLE_SYSTEM }

/** 阅读正文字体：衬线档下为思源宋体，系统档下为系统默认。 */
val LocalReadingFontFamily = staticCompositionLocalOf<FontFamily> { FontFamily.Default }

private val Family = FontFamily.Default

val PocketTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = Family, fontWeight = FontWeight.SemiBold,
        fontSize = 36.sp, lineHeight = 44.sp, letterSpacing = (-0.5).sp
    ),
    displayMedium = TextStyle(
        fontFamily = Family, fontWeight = FontWeight.SemiBold,
        fontSize = 32.sp, lineHeight = 40.sp, letterSpacing = (-0.25).sp
    ),
    displaySmall = TextStyle(
        fontFamily = Family, fontWeight = FontWeight.SemiBold,
        fontSize = 28.sp, lineHeight = 36.sp, letterSpacing = (-0.5).sp
    ),
    headlineLarge = TextStyle(
        fontFamily = Family, fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp, lineHeight = 32.sp
    ),
    headlineMedium = TextStyle(
        fontFamily = Family, fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp, lineHeight = 28.sp
    ),
    headlineSmall = TextStyle(
        fontFamily = Family, fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp, lineHeight = 26.sp
    ),
    titleLarge = TextStyle(
        fontFamily = Family, fontWeight = FontWeight.Medium,
        fontSize = 18.sp, lineHeight = 24.sp
    ),
    titleMedium = TextStyle(
        fontFamily = Family, fontWeight = FontWeight.Medium,
        fontSize = 16.sp, lineHeight = 22.sp
    ),
    titleSmall = TextStyle(
        fontFamily = Family, fontWeight = FontWeight.Medium,
        fontSize = 14.sp, lineHeight = 20.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = Family, fontWeight = FontWeight.Normal,
        fontSize = 16.sp, lineHeight = 24.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = Family, fontWeight = FontWeight.Normal,
        fontSize = 14.sp, lineHeight = 20.sp
    ),
    bodySmall = TextStyle(
        fontFamily = Family, fontWeight = FontWeight.Normal,
        fontSize = 12.sp, lineHeight = 16.sp
    ),
    labelLarge = TextStyle(
        fontFamily = Family, fontWeight = FontWeight.Medium,
        fontSize = 14.sp, lineHeight = 20.sp
    ),
    labelMedium = TextStyle(
        fontFamily = Family, fontWeight = FontWeight.Medium,
        fontSize = 12.sp, lineHeight = 16.sp
    ),
    labelSmall = TextStyle(
        fontFamily = Family, fontWeight = FontWeight.Medium,
        fontSize = 11.sp, lineHeight = 16.sp
    )
)

/**
 * 刊物衬线排印：display / headline / titleLarge / titleMedium / bodyLarge / bodyMedium 换衬线，
 * titleSmall / bodySmall / label*（按钮、标签、辅助小字、参数）保留黑体避免小字笔画发糊。
 */
val PocketSerifTypography: Typography by lazy {
    PocketTypography.copy(
        displayLarge = PocketTypography.displayLarge.copy(fontFamily = NotoSerifScFamily),
        displayMedium = PocketTypography.displayMedium.copy(fontFamily = NotoSerifScFamily),
        displaySmall = PocketTypography.displaySmall.copy(fontFamily = NotoSerifScFamily),
        headlineLarge = PocketTypography.headlineLarge.copy(fontFamily = NotoSerifScFamily),
        headlineMedium = PocketTypography.headlineMedium.copy(fontFamily = NotoSerifScFamily),
        headlineSmall = PocketTypography.headlineSmall.copy(fontFamily = NotoSerifScFamily),
        titleLarge = PocketTypography.titleLarge.copy(fontFamily = NotoSerifScFamily),
        titleMedium = PocketTypography.titleMedium.copy(fontFamily = NotoSerifScFamily),
        bodyLarge = PocketTypography.bodyLarge.copy(fontFamily = NotoSerifScFamily),
        bodyMedium = PocketTypography.bodyMedium.copy(fontFamily = NotoSerifScFamily)
    )
}
