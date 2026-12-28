package com.aibox.ui.theme

import android.graphics.Shader
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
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
 * 自研背板毛玻璃采样（1:1 分辨率 + 原生 RenderEffect 高斯模糊）。
 *
 * 关键不变量（针对荣耀 Android 16 实机两轮反馈修正）：
 * 1. sourceLayer 按 HazeState 共享，但 **blurLayer 每个玻璃控件实例各自独立**。
 *    之前所有玻璃共用一个 blurLayer：顶栏先提交 drawLayer，后面的玻璃又往同一 RenderNode
 *    里 record 自己的区域，RenderThread 执行时顶栏画出了别处的内容（越界带、重影、闪烁）。
 * 2. 玻璃内部用 canvas.clipRect 把模糊层和蒙层硬裁剪在自身 [0,w]x[0,h] 内，绝不越出控件边界。
 * 3. 坐标在 drawWithContent 绘制当下从 LayoutCoordinates.positionInWindow() 现取，不依赖上一帧回调缓存。
 * 4. sourceLayer 录制期间若有内嵌玻璃子项，禁止再嵌套 drawLayer(sourceLayer) 自身。
 */
class AiboxBackdropCapture(
    val sourceLayer: androidx.compose.ui.graphics.layer.GraphicsLayer
) {
    var srcCoords: LayoutCoordinates? = null
    var srcX: Float = 0f
    var srcY: Float = 0f
    var isRecordingSource: Boolean = false
}

private class GlassPosHolder {
    var coords: LayoutCoordinates? = null
}

private val backdropRegistry = WeakHashMap<HazeState, AiboxBackdropCapture>()

@Composable
private fun rememberBackdropCapture(state: HazeState): AiboxBackdropCapture {
    val src = rememberGraphicsLayer()
    return remember(state, src) {
        synchronized(backdropRegistry) {
            backdropRegistry.getOrPut(state) { AiboxBackdropCapture(src) }
        }
    }
}

/** 模糊源：把整块内容录制到 1:1 图层，再原样画到屏幕（视觉无差别）。 */
fun Modifier.aiboxBackdropSource(state: HazeState): Modifier = composed {
    val cap = rememberBackdropCapture(state)
    this
        .zIndex(-1f)
        .onGloballyPositioned { coords ->
            val p = coords.positionInWindow()
            cap.srcCoords = coords
            cap.srcX = p.x
            cap.srcY = p.y
        }
        .drawWithContent {
            if (cap.isRecordingSource) {
                drawContent()
            } else {
                cap.isRecordingSource = true
                try {
                    cap.sourceLayer.record(size = size.toIntSize()) {
                        this@drawWithContent.drawContent()
                    }
                } finally {
                    cap.isRecordingSource = false
                }
                drawLayer(cap.sourceLayer)
            }
        }
}

/**
 * 玻璃层：从背板 1:1 图层截取本栏下方区域，原生高斯模糊后铺纸色蒙层，最后画本栏内容。
 * 所有绘制严格裁剪在控件自身矩形内，且使用本控件独立的 blurLayer。
 */
fun Modifier.aiboxBackdropGlass(
    state: HazeState,
    tintColor: Color,
    scrimAlpha: Float,
    blurRadiusDp: androidx.compose.ui.unit.Dp,
    progressive: Boolean = false,
    isTop: Boolean = true
): Modifier = composed {
    val cap = rememberBackdropCapture(state)
    val blurLayer = rememberGraphicsLayer()
    val holder = remember { GlassPosHolder() }
    val layerPaint = remember { Paint().apply { color = Color.White; alpha = 1f; blendMode = BlendMode.SrcOver } }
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
        .onGloballyPositioned { coords -> holder.coords = coords }
        .drawWithContent {
            drawContext.canvas.save()
            drawContext.canvas.clipRect(0f, 0f, size.width, size.height, ClipOp.Intersect)
            try {
                if (blurEffect == null || cap.sourceLayer.size.width <= 0 || cap.isRecordingSource) {
                    drawRect(tintColor.copy(alpha = (scrimAlpha + 0.35f).coerceAtMost(0.95f)))
                } else {
                    val w = size.width.roundToInt()
                    val h = size.height.roundToInt()
                    val pad = padPx
                    val localOff = runCatching {
                        val sc = cap.srcCoords
                        val gc = holder.coords
                        if (sc != null && gc != null) sc.localPositionOf(gc, Offset.Zero) else null
                    }.getOrNull()
                    val sp = cap.srcCoords?.let { c -> runCatching { c.positionInWindow() }.getOrNull() }
                    val bp = holder.coords?.let { c -> runCatching { c.positionInWindow() }.getOrNull() }
                    val srcX = sp?.x ?: cap.srcX
                    val srcY = sp?.y ?: cap.srcY
                    // 用 localPositionOf 消除外层 scale/offset（抽屉缩放、进场位移）对采样的干扰；
                    // 偏移对齐到整数物理像素，消除慢速滑动时亚像素重采样导致的模糊光晕一明一暗闪烁。
                    val dx = (localOff?.x ?: ((bp?.x ?: srcX) - srcX)).roundToInt()
                    val dy = (localOff?.y ?: ((bp?.y ?: srcY) - srcY)).roundToInt()

                    blurLayer.renderEffect = blurEffect
                    blurLayer.topLeft = IntOffset(-pad, -pad)
                    blurLayer.record(size = IntSize(w + pad * 2, h + pad * 2)) {
                        // 底纸色铺底，避免源边缘外透明像素混入模糊
                        drawRect(tintColor)
                        translate(left = (-dx + pad).toFloat(), top = (-dy + pad).toFloat()) {
                            drawLayer(cap.sourceLayer)
                        }
                    }
                    if (progressive) {
                        // 渐进模糊：模糊层经垂直 alpha 渐变遮罩后与下方清晰内容自然衔接（控件外严格裁剪）
                        val canvas = drawContext.canvas
                        canvas.saveLayer(Rect(0f, 0f, size.width, size.height), layerPaint)
                        drawLayer(blurLayer)
                        val maskBrush = Brush.verticalGradient(
                            colors = if (isTop) listOf(
                                Color.Black, Color.Black.copy(alpha = 0.95f), Color.Black.copy(alpha = 0f)
                            ) else listOf(
                                Color.Black.copy(alpha = 0f), Color.Black.copy(alpha = 0.95f), Color.Black
                            ),
                            startY = 0f,
                            endY = size.height
                        )
                        drawRect(
                            brush = maskBrush,
                            size = Size(size.width, size.height),
                            blendMode = BlendMode.DstIn
                        )
                        canvas.restore()

                        // 纸色蒙层同步渐隐，顶栏底部不留硬边界线
                        val scrimBrush = Brush.verticalGradient(
                            colors = if (isTop) listOf(
                                tintColor.copy(alpha = scrimAlpha),
                                tintColor.copy(alpha = scrimAlpha * 0.82f),
                                tintColor.copy(alpha = 0f)
                            ) else listOf(
                                tintColor.copy(alpha = 0f),
                                tintColor.copy(alpha = scrimAlpha * 0.82f),
                                tintColor.copy(alpha = scrimAlpha)
                            ),
                            startY = 0f,
                            endY = size.height
                        )
                        drawRect(brush = scrimBrush, size = Size(size.width, size.height))
                    } else {
                        drawLayer(blurLayer)
                        drawRect(tintColor.copy(alpha = scrimAlpha))
                    }
                }
            } finally {
                drawContext.canvas.restore()
            }
            drawContent()
        }
}
