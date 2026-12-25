package com.aibox.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.haze
import dev.chrisbanes.haze.hazeChild

/**
 * 磨砂玻璃档位（跟随设置，默认 [GLASS_STANDARD]）。
 * - [GLASS_OFF]：全部退回半透明实色，零模糊开销；
 * - [GLASS_STANDARD]：顶栏 / 悬浮输入条 / 浮层轻磨砂，12–20dp 轻糊 + alpha 0.72；
 * - [GLASS_DEEP]：同样只作用于浮层，但更通透（更糊、底色更透）。
 *
 * 静态卡片永不参与磨砂：背后是纯色，模糊无视觉收益却费 GPU、伤灰字对比。
 */
const val GLASS_OFF = 0
const val GLASS_STANDARD = 1
const val GLASS_DEEP = 2

val LocalGlassMode = compositionLocalOf { GLASS_STANDARD }

@Composable
fun ProvideGlassMode(mode: Int, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalGlassMode provides mode.coerceIn(GLASS_OFF, GLASS_DEEP), content = content)
}

/** 持有模糊源（滚动内容 / 背景图）的状态；每个页面一个。 */
@Composable
fun rememberAIBoxHazeState(): HazeState = remember { HazeState() }

/**
 * 标记模糊源的容器（内容从玻璃层下方穿过）。
 * 仅当玻璃开启时挂上 haze modifier，关闭时零额外开销。
 */
fun Modifier.glassSource(state: HazeState, enabled: Boolean): Modifier =
    if (enabled) this.haze(state) else this

/**
 * 悬浮层玻璃：轻模糊 + 半透明底色 + squircle + hairline 亮边 + 顶部微高光。
 *
 * 降级由 haze 库自身按系统能力处理（API < 31 无硬件 RenderEffect 时只绘制底色）；
 * 本函数额外承担用户开关（[LocalGlassMode]）与本地推理高负载的降级入口。
 *
 * @param fallbackColor 关闭或降级时的实色底色
 */
fun Modifier.glassSurface(
    state: HazeState,
    shape: Shape,
    fallbackColor: Color,
    mode: Int = GLASS_STANDARD
): Modifier = composed {
    if (mode == GLASS_OFF) {
        this
            .background(fallbackColor, shape)
            .border(1.dp, hairlineBrush(), shape)
            .edgeHighlight(shape, alpha = 0.08f)
    } else {
        val blurRadius: Dp = if (mode == GLASS_DEEP) 22.dp else 16.dp
        val baseAlpha = if (mode == GLASS_DEEP) 0.68f else 0.76f
        val style = HazeStyle(
            backgroundColor = fallbackColor.copy(alpha = baseAlpha),
            tints = listOf(HazeTint(Colors.surface.copy(alpha = 0.06f))),
            blurRadius = blurRadius,
            noiseFactor = 0f,
            fallbackTint = HazeTint(fallbackColor.copy(alpha = 0.94f))
        )
        this
            .hazeChild(state, shape, style)
            .border(1.dp, hairlineBrush(), shape)
            .edgeHighlight(shape, alpha = 0.09f)
    }
}
