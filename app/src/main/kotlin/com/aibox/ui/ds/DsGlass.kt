package com.aibox.ui.ds

import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Brush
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
 * Ds 羽化玻璃（顶栏 / 底部悬浮区专用）。
 *
 * v27 重写（基于 Haze 1.1.1 字节码实证）：
 * 1. 不再使用 `HazeProgressive`：在 API 31/32 上 `preferPerformance=false` 会按切片多次叠画模糊导致
 *    重叠增亮/发花，`preferPerformance=true` 又会让模糊退化为恒定半径并在 `hazeChild` 边界硬切。
 * 2. 改用固定强度真模糊 + `HazeChildScope.mask`：非渐进路径会把 `mask` 传给模糊 RenderEffect 并以
 *    `BlendMode.DST_IN` 合成在模糊层自身（API 31/32/33+ 一致生效），只渐隐模糊、绝不影响标题或输入框。
 * 3. 纸色蒙层通过 `.background(...)` 画在模糊层之上、前景内容（`hazeChild` 内部 `drawContent()`）之下，
 *    保证文字/图标清晰可读，同时把蒙层透明度降到能透出模糊后的卡片与文字层次，消除“亮带假玻璃”。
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
        mode == GLASS_DEEP -> 30.dp
        isDark -> 28.dp
        else -> 24.dp
    }
    val style = HazeStyle(
        backgroundColor = Color.Transparent,
        tints = emptyList(),
        blurRadius = blurRadius,
        noiseFactor = 0.012f,
        fallbackTint = HazeTint(fallbackColor.copy(alpha = if (isDark) 0.86f else 0.92f))
    )

    // 模糊层原生 RenderEffect DST_IN 遮罩（只作用于模糊层，不接触前景文字与控件）
    val maskStops = if (isTop) {
        arrayOf(
            0.00f to Color.Black,
            0.56f to Color.Black,
            0.78f to Color.Black.copy(alpha = 0.60f),
            0.92f to Color.Black.copy(alpha = 0.18f),
            1.00f to Color.Transparent
        )
    } else {
        arrayOf(
            0.00f to Color.Transparent,
            0.14f to Color.Black.copy(alpha = 0.24f),
            0.34f to Color.Black.copy(alpha = 0.84f),
            0.52f to Color.Black,
            1.00f to Color.Black
        )
    }
    val maskBrush = Brush.verticalGradient(colorStops = maskStops)

    // 纸色蒙层：模糊之上、文字之下；透明度适中，让滚入的文字/卡片产生肉眼可见的毛玻璃柔化
    val scrimStops = if (isTop) {
        val aTop = if (isDark) 0.80f else 0.86f
        val aHold = if (isDark) 0.70f else 0.78f
        arrayOf(
            0.00f to fallbackColor.copy(alpha = aTop),
            0.56f to fallbackColor.copy(alpha = aHold),
            0.78f to fallbackColor.copy(alpha = if (isDark) 0.38f else 0.44f),
            0.92f to fallbackColor.copy(alpha = if (isDark) 0.10f else 0.12f),
            1.00f to fallbackColor.copy(alpha = 0f)
        )
    } else {
        arrayOf(
            0.00f to fallbackColor.copy(alpha = 0f),
            0.14f to fallbackColor.copy(alpha = if (isDark) 0.14f else 0.18f),
            0.36f to fallbackColor.copy(alpha = if (isDark) 0.50f else 0.58f),
            0.60f to fallbackColor.copy(alpha = if (isDark) 0.74f else 0.82f),
            1.00f to fallbackColor.copy(alpha = if (isDark) 0.86f else 0.90f)
        )
    }

    this
        .hazeChild(state, style = style) {
            progressive = null
            mask = maskBrush
        }
        .background(Brush.verticalGradient(colorStops = scrimStops))
}
