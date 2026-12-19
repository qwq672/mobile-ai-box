package com.aibox.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawOutline
import androidx.compose.ui.unit.dp

/**
 * 光效层：黑白极简体系里的「高级感」全部来自光，不来自装饰。
 *
 * 原则（写死在本文件，别处不要发明新光效）：
 * - 光是**材质**不是特效：顶部微高光模拟"表面被顶光照亮"，模拟真实物体的受光逻辑；
 * - 同屏氛围光**最多一处**，且只出现在无内容区域（空态/工作台顶部）；
 * - 强度上限：高光 alpha ≤ 0.10，氛围光 alpha ≤ 0.08——"注意到才发现"的档位；
 * - 不做霓虹、不做粒子、不做蓝紫方向的光。
 */

/**
 * 描边微渐变：hairline 边框从上到下渐隐，替代均匀描边，层次更细腻。
 */
@Composable
fun hairlineBrush(): Brush {
    val c = MaterialTheme.colorScheme.outlineVariant
    return Brush.verticalGradient(
        colors = listOf(c.copy(alpha = 0.45f), c.copy(alpha = 0.15f))
    )
}


/**
 * 暖色氛围光：径向渐隐的晚霞橙光斑（alpha 上限 0.08），
 * 只用于空态/工作台顶部等无内容区域，是 AIBox 唯一的色彩"签名"。
 */
fun Modifier.ambientWarmGlow(): Modifier = composed {
    drawWithContent {
        val r = size.minDimension * 0.85f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    Color(0xFFFF8A5C).copy(alpha = 0.08f),
                    Color(0xFFC94F6D).copy(alpha = 0.04f),
                    Color.Transparent
                ),
                center = Offset(size.center.x, size.height * 0.18f),
                radius = r
            )
        )
        drawContent()
    }
}

/** 在指定形状上绘制顶部微高光轮廓（用于圆角容器的高光只落在边缘）。 */
fun Modifier.edgeHighlight(shape: Shape, alpha: Float = 0.09f): Modifier = composed {
    val tint = MaterialTheme.colorScheme.onSurface
    drawWithContent {
        drawContent()
        if (alpha > 0f) {
            val stroke = Stroke(width = 1.dp.toPx())
            drawOutline(
                outline = shape.createOutline(size, layoutDirection, this),
                brush = Brush.verticalGradient(
                    colors = listOf(tint.copy(alpha = alpha), Color.Transparent),
                    startY = 0f,
                    endY = size.height * 0.5f
                ),
                style = stroke
            )
        }
    }
}
