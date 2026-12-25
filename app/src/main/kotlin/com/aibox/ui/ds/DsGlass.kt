package com.aibox.ui.ds

import androidx.compose.animation.core.LinearEasing
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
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
 * 业务页只需要传本页唯一的 [HazeState]（与滚动内容 `.glassSource` 同一个），不直接接触 Haze 配置。
 * - [isTop] = true：模糊强度在状态栏一侧最大（startIntensity=1），向下羽化到栏底为 0，内容连续模糊进状态栏；
 * - [isTop] = false：底部坞在底边强度最大，向上羽化到 0，列表滑入底部坞时平滑虚化。
 *
 * 调用方注意：
 * 1. 同一 [state] 全页只能挂一个 `glassSource`（见 v17 双源重影事故）；
 * 2. 配 `TopAppBar` 时务必将 `containerColor` 与 `scrolledContainerColor` 设为 `Color.Transparent`，
 *    否则 M3 默认不透明底色会盖住玻璃层。
 */
fun Modifier.dsProgressiveGlass(
    state: HazeState,
    fallbackColor: Color,
    mode: Int = GLASS_STANDARD,
    isTop: Boolean = true
): Modifier = composed {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    if (mode == GLASS_OFF) {
        this.background(fallbackColor.copy(alpha = 0.98f))
    } else {
        val blurRadius = when {
            isDark -> 22.dp
            mode == GLASS_DEEP -> 22.dp
            else -> 16.dp
        }
        // 深色下底压的是浅色字，alpha 必须够高防串字；浅色下压住黑字。
        val baseAlpha = when {
            isDark -> if (mode == GLASS_DEEP) 0.56f else 0.64f
            else -> if (mode == GLASS_DEEP) 0.70f else 0.82f
        }
        val style = HazeStyle(
            backgroundColor = fallbackColor.copy(alpha = baseAlpha),
            tints = listOf(HazeTint(fallbackColor.copy(alpha = if (isDark) 0.06f else 0.03f))),
            blurRadius = blurRadius,
            noiseFactor = 0.015f,
            fallbackTint = HazeTint(fallbackColor.copy(alpha = 0.97f))
        )
        val anchorAlpha = when {
            isTop && isDark -> 0.52f
            isTop -> 0.58f
            isDark -> 0.62f
            else -> 0.74f
        }
        val scrimColors = if (isTop) {
            listOf(fallbackColor.copy(alpha = anchorAlpha), fallbackColor.copy(alpha = 0f))
        } else {
            listOf(fallbackColor.copy(alpha = 0f), fallbackColor.copy(alpha = anchorAlpha))
        }
        this
            .background(Brush.verticalGradient(scrimColors))
            .hazeChild(state, style) {
                progressive = HazeProgressive.verticalGradient(
                    easing = LinearEasing,
                    startY = 0f,
                    startIntensity = if (isTop) 1f else 0f,
                    endY = 1f,
                    endIntensity = if (isTop) 0f else 1f,
                    preferPerformance = false
                )
            }
    }
}
