package com.aibox.ui.ds

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import com.aibox.ui.theme.GLASS_DEEP
import com.aibox.ui.theme.GLASS_OFF
import com.aibox.ui.theme.GLASS_STANDARD
import com.aibox.ui.theme.aiboxBackdropGlass
import dev.chrisbanes.haze.HazeState

/**
 * Ds 经典高斯毛玻璃（顶栏 / 底部悬浮区专用）。
 *
 * 最终方案（自研 1:1 背板采样，见 ui/theme/BackdropBlur.kt）：
 * - 彻底离开 Haze 1.1.1 绘制路径（它在 Android 16 上存在 1/3 降采样导致"虚而不糊"，
 *   以及跨帧采样错位导致滑动闪烁的问题）；
 * - 原生 RenderEffect 高斯模糊 + 低透明度纸色蒙层（在模糊之上、文字之下）；
 * - 函数签名保持不变，5 个调用页面零改动。
 */
fun Modifier.dsProgressiveGlass(
    state: HazeState,
    fallbackColor: Color,
    mode: Int = GLASS_STANDARD,
    isTop: Boolean = true
): Modifier = composed {
    if (mode == GLASS_OFF) {
        return@composed this.background(fallbackColor)
    }

    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val blurRadius = when {
        mode == GLASS_DEEP -> if (isDark) 26.dp else 22.dp
        isDark -> 20.dp
        else -> 16.dp
    }
    val scrimAlpha = when {
        mode == GLASS_DEEP -> if (isDark) 0.35f else 0.48f
        isDark -> 0.48f
        else -> 0.62f
    }

    this
        .clip(RectangleShape)
        .aiboxBackdropGlass(
            state = state,
            tintColor = fallbackColor,
            scrimAlpha = scrimAlpha,
            blurRadiusDp = blurRadius
        )
        .border(
            0.5.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
        )
}
