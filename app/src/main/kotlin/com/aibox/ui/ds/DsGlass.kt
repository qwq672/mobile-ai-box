package com.aibox.ui.ds

import androidx.compose.animation.core.Easing
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import com.aibox.ui.theme.GLASS_DEEP
import com.aibox.ui.theme.GLASS_OFF
import com.aibox.ui.theme.GLASS_STANDARD
import dev.chrisbanes.haze.HazeProgressive
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeChild

/**
 * Ds 渐进玻璃（顶栏 / 底部坞 / 输入区底部羽化专用）。
 *
 * v21 关键修正：
 * 1. Modifier 链顺序必须是 `hazeChild` → `background(纸色蒙层)`。此前顺序写反导致 Haze 层盖在
 *    纸色蒙层之上，压字蒙层被模糊层冲淡，文字直接穿透顶栏/底坞。
 * 2. Haze 1.1.1 内部强度为 `lerp(startIntensity, endIntensity, easing(fraction))`（fraction∈[0,1]
 *    对应 startY→endY）。顶栏前 48% 高度（状态栏 + 标题行）模糊强度保持 ~0.96 以上，只在后段
 *    用二次曲线柔和衰减到 0；不再全程线性衰减导致标题区只剩两三成模糊。
 * 3. 纸色 scrim 同样在前 55% 保持高不透明度，后段平滑羽化到 0，边缘无硬分界。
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
    var heightPx by remember { mutableFloatStateOf(320f) }

    val blurRadius = when {
        isDark -> 26.dp
        mode == GLASS_DEEP -> 24.dp
        else -> 22.dp
    }
    val style = HazeStyle(
        backgroundColor = Color.Transparent,
        tints = emptyList(),
        blurRadius = blurRadius,
        noiseFactor = 0.018f,
        fallbackTint = HazeTint(fallbackColor.copy(alpha = 0.95f))
    )

    val topEasing = Easing { f ->
        if (f < 0.48f) {
            0.04f * (f / 0.48f)
        } else {
            val t = ((f - 0.48f) / 0.52f).coerceIn(0f, 1f)
            0.04f + 0.96f * t * t
        }
    }
    val ease: Easing = if (isTop) topEasing else Easing { f -> 1f - topEasing.transform(1f - f) }

    val stops = if (isTop) {
        val aTop = if (isDark) 0.94f else 0.95f
        val aHold = if (isDark) 0.88f else 0.90f
        arrayOf(
            0.00f to fallbackColor.copy(alpha = aTop),
            0.55f to fallbackColor.copy(alpha = aHold),
            0.78f to fallbackColor.copy(alpha = if (isDark) 0.45f else 0.48f),
            0.92f to fallbackColor.copy(alpha = if (isDark) 0.12f else 0.14f),
            1.00f to fallbackColor.copy(alpha = 0f)
        )
    } else {
        arrayOf(
            0.00f to fallbackColor.copy(alpha = 0f),
            0.12f to fallbackColor.copy(alpha = if (isDark) 0.14f else 0.16f),
            0.30f to fallbackColor.copy(alpha = if (isDark) 0.56f else 0.60f),
            0.52f to fallbackColor.copy(alpha = if (isDark) 0.90f else 0.92f),
            1.00f to fallbackColor.copy(alpha = 0.98f)
        )
    }
    val colorStops = stops.map { (p, c) -> p to c }.toTypedArray()

    this
        .onSizeChanged { size -> if (size.height > 0) heightPx = size.height.toFloat() }
        // hazeChild 在外层：先绘制模糊层，随后 background 蒙层画在模糊层之上、内容之下
        .hazeChild(state, style) {
            progressive = HazeProgressive.verticalGradient(
                easing = ease,
                startY = 0f,
                startIntensity = if (isTop) 1f else 0f,
                endY = heightPx,
                endIntensity = if (isTop) 0f else 1f,
                preferPerformance = false
            )
        }
        .background(Brush.verticalGradient(colorStops = colorStops))
}
