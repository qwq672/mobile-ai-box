package com.aibox.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.aibox.ui.theme.LocalReduceMotion
import com.aibox.ui.theme.MotionSpec
import kotlinx.coroutines.delay

/**
 * 统一的「入场动效」容器：淡入 + 上浮 12dp + 0.985→1 轻微放大，340ms ease-out。
 *
 * - [index] 用于错峰：延迟 = index × 44ms，最多 6 步（约 264ms），到点一次成型。
 * - 状态用 rememberSaveable 记住：LazyColumn 滚动回收后不会重播。
 * - 遵循 [LocalReduceMotion]：开启时只做 0ms 状态切换、无位移无缩放。
 * - 只用于「首屏可见」的区块/卡片，不要给整页再加一层淡入（NavHost 已有页面转场）。
 */
@Composable
fun EnterReveal(
    index: Int = 0,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit
) {
    val reduce = LocalReduceMotion.current || !enabled
    var shown by rememberSaveable { mutableStateOf(reduce) }

    LaunchedEffect(Unit) {
        if (!shown) {
            val step = index.coerceIn(0, MotionSpec.maxStaggerSteps)
            if (step > 0) delay(step * MotionSpec.staggerStepMs.toLong())
            shown = true
        }
    }

    val progress by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(MotionSpec.revealMs, easing = MotionSpec.enterEasing),
        label = "enterReveal"
    )

    Box(
        modifier = modifier.graphicsLayer {
            alpha = progress
            if (!reduce) {
                translationY = (1f - progress) * 12.dp.toPx()
                val s = 0.985f + 0.015f * progress
                scaleX = s
                scaleY = s
            }
        }
    ) {
        content()
    }
}
