package com.aibox.ui.ds

import androidx.compose.animation.core.LinearEasing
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
 * Ds 渐进玻璃（顶栏 / 底部坞专用）。
 *
 * 业务页只需要传本页唯一的 [state]（与滚动内容 `.glassSource` 同一个）。
 * 实现要点（v20 实机修复）：
 * 1. Haze 1.1.1 的 `HazeProgressive.verticalGradient` 的 `startY` / `endY` 单位是**像素 px**，
 *    不是 0~1 比例——此前传 endY=1f 导致只有顶部 1px 有模糊、其余区域全零模糊，文字直接穿透顶栏。
 * 2. `HazeStyle.backgroundColor` 若带 alpha，hazeChild 会铺一层**均匀底色**，抵消 scrim 的羽化并在栏底
 *    留下一条水平色差硬线；这里改为透明底 + 空 tints，只让 Haze 负责模糊与噪点。
 * 3. 压字与过渡由纸底色（[fallbackColor] 应传 `background` 纸底而非 `surfaceContainerLow` 卡片色）的
 *    多档 `colorStops` 渐变负责：状态栏/标题区域高不透明度保证可读，栏底平滑羽化到 alpha=0，无硬分界。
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
    var heightPx by remember { mutableFloatStateOf(260f) }

    val blurRadius = when {
        isDark -> 24.dp
        mode == GLASS_DEEP -> 22.dp
        else -> 18.dp
    }
    val style = HazeStyle(
        backgroundColor = Color.Transparent,
        tints = emptyList(),
        blurRadius = blurRadius,
        noiseFactor = 0.018f,
        fallbackTint = HazeTint(fallbackColor.copy(alpha = 0.94f))
    )

    // 压字蒙层：顶栏顶部 alpha 最高（状态栏图标与标题必须清晰），栏底精确收到 0
    val stops = if (isTop) {
        val aTop = if (isDark) 0.94f else 0.95f
        val aMid = if (isDark) 0.88f else 0.90f
        arrayOf(
            0.00f to fallbackColor.copy(alpha = aTop),
            0.52f to fallbackColor.copy(alpha = aMid),
            0.80f to fallbackColor.copy(alpha = if (isDark) 0.38f else 0.42f),
            1.00f to fallbackColor.copy(alpha = 0f)
        )
    } else {
        arrayOf(
            0.00f to fallbackColor.copy(alpha = 0f),
            0.28f to fallbackColor.copy(alpha = if (isDark) 0.42f else 0.46f),
            0.62f to fallbackColor.copy(alpha = if (isDark) 0.86f else 0.90f),
            1.00f to fallbackColor.copy(alpha = 0.97f)
        )
    }
    val positions = stops.map { it.first }.toFloatArray()
    val colors = stops.map { it.second }

    this
        .onSizeChanged { size -> if (size.height > 0) heightPx = size.height.toFloat() }
        .background(Brush.verticalGradient(colorStops = positions.zip(colors).toTypedArray()))
        .hazeChild(state, style) {
            progressive = HazeProgressive.verticalGradient(
                easing = LinearEasing,
                startY = 0f,
                startIntensity = if (isTop) 1f else 0f,
                endY = heightPx,
                endIntensity = if (isTop) 0f else 1f,
                preferPerformance = false
            )
        }
}
