package com.aibox.ui.theme

import android.content.Context
import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb

/** 配色模式：纸感微彩（默认） / 莫奈·微染 / 黑白极简 / 自选主色。 */
const val COLOR_MODE_PAPER = "paper"
const val COLOR_MODE_MONET = "monet"
const val COLOR_MODE_MONO = "mono"
const val COLOR_MODE_CUSTOM = "custom"

const val TERRACOTTA_HEX = "#B84A32"

private fun hsl(h: Float, s: Float, l: Float): Color = Color(
    androidx.core.graphics.ColorUtils.HSLToColor(
        floatArrayOf(((h % 360f) + 360f) % 360f, s.coerceIn(0f, 1f), l.coerceIn(0f, 1f))
    )
)

private fun hueOf(color: Color): Pair<Float, Float> {
    val arr = FloatArray(3)
    androidx.core.graphics.ColorUtils.colorToHSL(color.toArgb(), arr)
    return arr[0] to arr[1]
}

/**
 * 纸感基底 + 赤陶信号色。
 * 关键原则：纸底与卡片全走暖中性色，绝不染成粉色/蓝色；所有 surfaceTint 归零防滚动泛色；
 * secondaryContainer / tertiaryContainer 用暖石灰而非 MD3 默认紫蓝，避免 chip 冒蓝光。
 */
fun paperColorScheme(dark: Boolean, accentHue: Float? = null, accentSat: Float? = null): ColorScheme {
    val h = accentHue ?: hueOf(Color(android.graphics.Color.parseColor(TERRACOTTA_HEX))).first
    val s = (accentSat ?: 0.57f).coerceIn(0.15f, 0.72f)

    return if (!dark) {
        lightColorScheme(
            primary = hsl(h, s, 0.40f),
            onPrimary = Color.White,
            primaryContainer = hsl(h, s * 0.55f, 0.91f),
            onPrimaryContainer = hsl(h, s.coerceAtMost(0.6f), 0.20f),
            secondary = hsl(h, 0.14f, 0.38f),
            onSecondary = Color.White,
            secondaryContainer = hsl(h, 0.16f, 0.91f),
            onSecondaryContainer = hsl(h, 0.14f, 0.22f),
            tertiary = hsl(h, 0.18f, 0.36f),
            onTertiary = Color.White,
            tertiaryContainer = hsl(h, 0.18f, 0.90f),
            onTertiaryContainer = hsl(h, 0.16f, 0.22f),
            error = Color(0xFFBA1A1A),
            onError = Color.White,
            errorContainer = Color(0xFFFFDAD6),
            onErrorContainer = Color(0xFF410002),
            background = Color(0xFFF2EFE8),
            onBackground = Color(0xFF201E1B),
            surface = Color(0xFFF7F4ED),
            onSurface = Color(0xFF201E1B),
            onSurfaceVariant = Color(0xFF6E675D),
            surfaceVariant = Color(0xFFEAE5DA),
            surfaceContainerLowest = Color(0xFFFFFFFF),
            surfaceContainerLow = Color(0xFFFCFBF8),
            surfaceContainer = Color(0xFFF5F2EB),
            surfaceContainerHigh = Color(0xFFECE8DF),
            surfaceContainerHighest = Color(0xFFE3DED3),
            outline = Color(0xFFB8B0A2),
            outlineVariant = Color(0xFFD8D2C6),
            inverseSurface = Color(0xFF2F2B27),
            inverseOnSurface = Color(0xFFF3EFE7),
            inversePrimary = Color(0xFFE89A86),
            surfaceTint = Color.Transparent,
            scrim = Color(0xFF000000)
        )
    } else {
        darkColorScheme(
            primary = hsl(h, (s * 0.86f).coerceIn(0.2f, 0.65f), 0.62f),
            onPrimary = Color(0xFF231D19),
            primaryContainer = hsl(h, (s * 0.7f).coerceIn(0.15f, 0.5f), 0.24f),
            onPrimaryContainer = hsl(h, 0.55f, 0.90f),
            secondary = hsl(h, 0.12f, 0.72f),
            onSecondary = Color(0xFF241F1B),
            secondaryContainer = hsl(h, 0.10f, 0.22f),
            onSecondaryContainer = hsl(h, 0.12f, 0.88f),
            tertiary = hsl(h, 0.14f, 0.72f),
            onTertiary = Color(0xFF241F1B),
            tertiaryContainer = hsl(h, 0.10f, 0.23f),
            onTertiaryContainer = hsl(h, 0.12f, 0.88f),
            error = Color(0xFFE57368),
            onError = Color(0xFF231D19),
            errorContainer = Color(0xFF5C1F18),
            onErrorContainer = Color(0xFFFFDAD6),
            background = Color(0xFF161513),
            onBackground = Color(0xFFECE7DE),
            surface = Color(0xFF1B1A17),
            onSurface = Color(0xFFECE7DE),
            onSurfaceVariant = Color(0xFFA69E92),
            surfaceVariant = Color(0xFF2B2823),
            surfaceContainerLowest = Color(0xFF0F0E0C),
            surfaceContainerLow = Color(0xFF201E1B),
            surfaceContainer = Color(0xFF24211E),
            surfaceContainerHigh = Color(0xFF2B2823),
            surfaceContainerHighest = Color(0xFF35312B),
            outline = Color(0xFF7A7267),
            outlineVariant = Color(0xFF3A3630),
            inverseSurface = Color(0xFFECE7DE),
            inverseOnSurface = Color(0xFF2F2B27),
            inversePrimary = Color(0xFFB84A32),
            surfaceTint = Color.Transparent,
            scrim = Color(0xFF000000)
        )
    }
}

/**
 * 莫奈·微染：只从系统壁纸取色相 Hue，低色度重算 primary*，纸底/卡片保持纸感中性不染。
 * Android 12 以下取不到壁纸动态色，回退赤陶。
 */
fun monetColorScheme(context: Context, dark: Boolean): ColorScheme {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val wallpaperAccent = dynamicLightColorScheme(context).primary
        val (h, s) = hueOf(wallpaperAccent)
        return paperColorScheme(dark, accentHue = h, accentSat = (s * 0.62f).coerceIn(0.18f, 0.52f))
    }
    return paperColorScheme(dark)
}

/** 自选主色：只染主色与 primaryContainer，纸底仍保持干净纸感；暗色 onPrimary 自动配深墨字。 */
fun customAccentColorScheme(seed: Color, dark: Boolean): ColorScheme {
    val (h, s) = hueOf(seed)
    val scheme = paperColorScheme(dark, accentHue = h, accentSat = s.coerceIn(0.18f, 0.8f))
    return if (dark) scheme.copy(onPrimary = Color(0xFF231D19)) else scheme.copy(onPrimary = Color.White)
}
