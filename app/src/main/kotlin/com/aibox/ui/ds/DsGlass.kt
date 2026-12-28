package com.aibox.ui.ds

import androidx.compose.foundation.background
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
 * Ds 渐进毛玻璃（顶栏 / 底部悬浮区专用）。
 *
 * - 不再是均匀模糊玻璃板：顶栏上段（标题与按钮区）保持高模糊与不透明纸色蒙层，
 *   底部一段 blur 与蒙层同步渐隐到 0，与下方清晰滚动内容自然衔接，因此去掉底边硬 hairline；
 * - isTop=false 用于底部悬浮区，方向反转（靠近控件一侧最实，靠列表一侧渐隐）；
 * - 采样偏移经 localPositionOf 计算并对齐整数物理像素（见 BackdropBlur.kt），抑制慢滑闪烁；
 * - 自研 1:1 背板采样 + 原生 RenderEffect，blurLayer 每个玻璃控件实例独立、严格裁剪在自身矩形内。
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
        isDark -> 0.50f
        else -> 0.62f
    }

    this
        .clip(RectangleShape)
        .aiboxBackdropGlass(
            state = state,
            tintColor = fallbackColor,
            scrimAlpha = scrimAlpha,
            blurRadiusDp = blurRadius,
            progressive = true,
            isTop = isTop
        )
}
