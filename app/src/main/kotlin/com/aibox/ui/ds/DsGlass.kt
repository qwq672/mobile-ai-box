package com.aibox.ui.ds

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import com.aibox.ui.theme.GLASS_DEEP
import com.aibox.ui.theme.GLASS_OFF
import com.aibox.ui.theme.GLASS_STANDARD
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeChild

/**
 * Ds 经典高斯毛玻璃（顶栏 / 底部悬浮区专用）。
 *
 * v41 修正（实机验证"看着只有渐变没有模糊"后的根因修复）：
 * - 旧版把 `HazeChildScope.mask`（内部走 RenderEffect BlendMode.DST_IN 合成）叠在模糊层上，
 *   遮罩按未外扩的控件尺寸建 shader，而 Haze 模糊层外扩了 blurRadius×2，尺寸不匹配导致
 *   模糊层在下半段被乘掉大半；上面再叠一层 alpha 0.70~0.86 的纸色渐变蒙层，
 *   残余模糊被彻底盖死，肉眼只剩蒙层渐变。
 * - 现在退回经典整块高斯毛玻璃（iOS 7~15 导航栏形态）：不设 mask、不设 progressive、
 *   不画额外蒙层；颜色由 HazeStyle 自身的 backgroundColor（低透明度纸色）提供，
 *   细 hairline 描边负责收边，内容滑入栏下时直接呈"模糊变毛"的效果。
 * - 函数签名保持不变（5 个调用页面零改动）。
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
    // 纸色底直接作为 Haze 模糊层的底层背景：模糊后的内容叠在它上面，而不是盖一层不透明蒙层
    val bgAlpha = when {
        mode == GLASS_DEEP -> if (isDark) 0.42f else 0.58f
        isDark -> 0.55f
        else -> 0.72f
    }

    val style = HazeStyle(
        backgroundColor = fallbackColor.copy(alpha = bgAlpha),
        tints = emptyList(),
        blurRadius = blurRadius,
        noiseFactor = 0.02f,
        fallbackTint = HazeTint(fallbackColor.copy(alpha = if (isDark) 0.94f else 0.95f))
    )

    this
        .hazeChild(state, style = style)
        .border(
            0.5.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
        )
}
