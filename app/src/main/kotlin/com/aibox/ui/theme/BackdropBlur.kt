package com.aibox.ui.theme

import android.graphics.Shader
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toIntSize
import androidx.compose.ui.zIndex
import dev.chrisbanes.haze.HazeState
import java.util.WeakHashMap
import kotlin.math.roundToInt

/**
 * 自研背板毛玻璃采样（替代 Haze 1.1.1 的 haze / hazeChild 绘制路径）。
 *
 * 为什么不用 Haze 1.1.1 了（在荣耀 Android 16 / SDK 36 实机上的两个症状）：
 * 1. "只是虚了不是模糊"：Haze 的 inputScale 默认在普通模式下降到 0.3334（1/3 分辨率采样），
 *    低分辨率放大后字像是近视脱焦，而不是干净的 Gaussian 模糊；
 * 2. "滑动时完全模糊的部分闪烁"：Haze 共享 contentLayer 的录制与 hazeChild 读取可能跨帧错位，
 *    模糊层里的字跟底下的清晰字差一帧。
 *
 * 本实现的保证：
 * - 全分辨率 1.0 采样（不降采样）；
 * - source 层 `zIndex(-1f)`，保证每一帧**先录制 source、后绘制玻璃层**，绝不跨帧错配；
 * - 直接给原生 RenderEffect.createBlurEffect 作用在 GraphicsLayer 上，不经 Haze 内部
 *   mask / DST_IN / inputScale 中间环节；
 * - 位置用普通变量存（onGloballyPositioned 每帧布局后更新），不触发 recomposition、不等下一帧。
 */

class AiboxBackdropCapture(
    val sourceLayer: androidx.compose.ui.graphics.layer.GraphicsLayer,
    val blurLayer: androidx.compose.ui.graphics.layer.GraphicsLayer
) {
    var srcX: Float = 0f
    var srcY: Float = 0f
    var barX: Float = 0f
    var barY: Float = 0f
}

private val backdropRegistry = WeakHashMap<HazeState, AiboxBackdropCapture>()

@Composable
private fun rememberBackdropCapture(state: HazeState): AiboxBackdropCapture {
    val src = rememberGraphicsLayer()
    val blur = rememberGraphicsLayer()
    return remember(state, src, blur) {
        synchronized(backdropRegistry) {
            backdropRegistry.getOrPut(state) { AiboxBackdropCapture(src, blur) }
        }
    }
}

/** 模糊源：把整块内容录制到 1:1 图层，再原样画到屏幕（视觉无差别，只是多录一份）。 */
fun Modifier.aiboxBackdropSource(state: HazeState): Modifier = composed {
    val cap = rememberBackdropCapture(state)
    this
        .zIndex(-1f)
        .onGloballyPositioned { coords ->
            val p = coords.positionInWindow()
            cap.srcX = p.x
            cap.srcY = p.y
        }
        .drawWithContent {
            cap.sourceLayer.record(size = size.toIntSize()) {
                this@drawWithContent.drawContent()
            }
            drawLayer(cap.sourceLayer)
        }
}

/**
 * 玻璃层：从背板 1:1 图层截取本栏下方区域，原生高斯模糊后铺纸色蒙层（在模糊之上、文字之下），
 * 最后画本栏自己的文字与按钮（保持锐利）。
 */
fun Modifier.aiboxBackdropGlass(
    state: HazeState,
    tintColor: Color,
    scrimAlpha: Float,
    blurRadiusDp: androidx.compose.ui.unit.Dp
): Modifier = composed {
    val cap = rememberBackdropCapture(state)
    val density = androidx.compose.ui.platform.LocalDensity.current
    val blurPx = with(density) { blurRadiusDp.toPx() }.coerceAtLeast(1f)
    val blurEffect = remember(blurPx) {
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            android.graphics.RenderEffect.createBlurEffect(
                blurPx, blurPx, Shader.TileMode.CLAMP
            ).asComposeRenderEffect()
        } else null
    }
    val padPx = (blurPx * 2f).roundToInt().coerceAtLeast(1)

    this
        .onGloballyPositioned { coords ->
            val p = coords.positionInWindow()
            cap.barX = p.x
            cap.barY = p.y
        }
        .drawWithContent {
            if (blurEffect == null || cap.sourceLayer.size.width <= 0) {
                drawRect(tintColor.copy(alpha = (scrimAlpha + 0.35f).coerceAtMost(0.95f)))
            } else {
                val w = size.width.roundToInt()
                val h = size.height.roundToInt()
                val pad = padPx
                val dx = cap.barX - cap.srcX
                val dy = cap.barY - cap.srcY

                cap.blurLayer.renderEffect = blurEffect
                cap.blurLayer.record(size = IntSize(w + pad * 2, h + pad * 2)) {
                    // 底纸色铺底，避免源边缘外透明像素混入模糊
                    drawRect(tintColor)
                    translate(left = -dx + pad, top = -dy + pad) {
                        drawLayer(cap.sourceLayer)
                    }
                }
                // record 会重置图层位置属性，必须在 record 之后设置绘制落点
                cap.blurLayer.topLeft = IntOffset(-pad, -pad)
                drawLayer(cap.blurLayer)
                drawRect(tintColor.copy(alpha = scrimAlpha))
            }
            drawContent()
        }
}
