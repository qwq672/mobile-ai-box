package com.aibox.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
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
 * - [GLASS_STANDARD]：浮层轻磨砂。浅色主题更实更干净（遮字优先），深色主题更透更能托光晕；
 * - [GLASS_DEEP]：同样只作用于浮层，更通透一档（blur 更大，但浅色仍保证不串字）。
 *
 * 静态卡片永不参与磨砂：背后是纯色，模糊无视觉收益却费 GPU、伤灰字对比。
 * 注意：Haze 1.1.1 的 [HazeState] 内部只有一个共享 contentLayer 与 positionOnScreen，
 * **一个 HazeState 全页只允许挂一个 glassSource**，多个玻璃浮层可以共享这唯一源做 hazeChild。
 */
const val GLASS_OFF = 0
const val GLASS_STANDARD = 1
const val GLASS_DEEP = 2

val LocalGlassMode = compositionLocalOf { GLASS_STANDARD }

@Composable
fun ProvideGlassMode(mode: Int, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalGlassMode provides mode.coerceIn(GLASS_OFF, GLASS_DEEP), content = content)
}

/** 持有模糊源（滚动内容 / 背景图）的状态；每个页面一个，且只挂一个 glassSource。 */
@Composable
fun rememberAIBoxHazeState(): HazeState = remember { HazeState() }

/**
 * 标记模糊源的容器（内容从玻璃层下方穿过）。
 * 仅当玻璃开启时挂上 haze modifier，关闭时零额外开销。
 * 调用方必须保证同一页面同一 [state] 只出现一次（多源共享会互相覆盖 layer 导致重影）。
 */
fun Modifier.glassSource(state: HazeState, enabled: Boolean): Modifier =
    if (enabled) this.aiboxBackdropSource(state) else this

/**
 * 悬浮层玻璃：模糊 + 主题自适应半透明底色 + squircle + 单层 1dp hairline 渐变亮边。
 * （B2-4 去重：原实现同时叠 .border(hairlineBrush) 与 .edgeHighlight 两条 1dp 轮廓描边，
 *   同一 top edge 上两层亮色叠加容易显粗；现收敛为单层 1dp 渐变 hairline 描边。）
 *
 * 浅色主题的特殊性：深底玻璃靠亮色光晕成立，而浅底玻璃下压的是深色文字——
 * 若 alpha 只有 0.68~0.76，黑字穿透后与顶栏标题叠读。因此浅色把底色 alpha 提到 0.88/0.80，
 * 配中等 blur（12/18dp）轻糊轮廓；深色主题维持低 alpha（0.72/0.62）+ 较大 blur 突出通透感。
 *
 * 降级由 haze 库自身按系统能力处理（API < 31 无硬件 RenderEffect 时走 fallbackTint）。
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
    } else {
        val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
        val blurRadius: Dp
        val baseAlpha: Float
        if (isDark) {
            blurRadius = if (mode == GLASS_DEEP) 26.dp else 20.dp
            baseAlpha = if (mode == GLASS_DEEP) 0.62f else 0.72f
        } else {
            blurRadius = if (mode == GLASS_DEEP) 18.dp else 12.dp
            baseAlpha = if (mode == GLASS_DEEP) 0.80f else 0.88f
        }
        // 改用自研 1:1 背板采样模糊（BackdropBlur.kt）：blur 由 aiboxBackdropGlass 原生 RenderEffect 执行
        this
            .clip(shape)
            .aiboxBackdropGlass(
                state = state,
                tintColor = fallbackColor,
                scrimAlpha = if (isDark) baseAlpha * 0.42f else baseAlpha * 0.5f,
                blurRadiusDp = blurRadius
            )
            .border(1.dp, hairlineBrush(), shape)
    }
}
