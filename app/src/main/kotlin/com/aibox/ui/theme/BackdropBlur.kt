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
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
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

    // 渐进模糊专用「模糊阶梯」：3 个不同高斯半径的图层（低/中/高），仅在 progressive=true 时录制使用。
    // 关键：低层模糊图先接近满不透明铺在背景上，高层模糊图按 S 曲线叠在已模糊内容上，避免半透明模糊图叠在
    // 清晰原图上产生文字重影（之前用户反馈「到顶栏区域内容也只是稍微虚一点」的根因）。
    val blurLayerLow = rememberGraphicsLayer()
    val blurLayerMid = rememberGraphicsLayer()
    val blurLayerHigh = rememberGraphicsLayer()
    val rLowPx = (blurPx * 0.30f).coerceAtLeast(1f)
    val rMidPx = (blurPx * 0.64f).coerceAtLeast(1f)
    val progFxLow = remember(rLowPx) {
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            android.graphics.RenderEffect.createBlurEffect(rLowPx, rLowPx, Shader.TileMode.CLAMP).asComposeRenderEffect()
        } else null
    }
    val progFxMid = remember(rMidPx) {
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            android.graphics.RenderEffect.createBlurEffect(rMidPx, rMidPx, Shader.TileMode.CLAMP).asComposeRenderEffect()
        } else null
    }
    val progFxHigh = remember(blurPx) {
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            android.graphics.RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP).asComposeRenderEffect()
        } else null
    }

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

                    if (progressive) {
                        // S 曲线模糊剖面（顶栏视角）：上段（状态栏+标题区上部）满模糊，中段快速柔和下收，
                        // 尾段收在顶栏下边缘归零——对应用户手绘红线收短到黄线末端的位置。
                        val lowStops = listOf(
                            0.00f to 1.00f, 0.80f to 1.00f, 0.92f to 0.50f, 1.00f to 0.00f
                        )
                        val midStops = listOf(
                            0.00f to 1.00f, 0.50f to 1.00f, 0.66f to 0.90f,
                            0.82f to 0.50f, 0.93f to 0.12f, 1.00f to 0.00f
                        )
                        val highStops = listOf(
                            0.00f to 1.00f, 0.38f to 1.00f, 0.55f to 0.94f,
                            0.72f to 0.66f, 0.86f to 0.28f, 0.95f to 0.05f, 1.00f to 0.00f
                        )

                        val ladder = listOf(
                            Triple(blurLayerLow, progFxLow, lowStops),
                            Triple(blurLayerMid, progFxMid, midStops),
                            Triple(blurLayerHigh, progFxHigh, highStops)
                        )
                        for ((lyr, fx, _) in ladder) {
                            if (fx != null) {
                                lyr.renderEffect = fx
                                lyr.topLeft = IntOffset(-pad, -pad)
                                lyr.record(size = IntSize(w + pad * 2, h + pad * 2)) {
                                    drawRect(tintColor)
                                    translate(left = (-dx + pad).toFloat(), top = (-dy + pad).toFloat()) {
                                        drawLayer(cap.sourceLayer)
                                    }
                                }
                            }
                        }

                        val canvas = drawContext.canvas
                        for ((lyr, _, stops) in ladder) {
                            canvas.saveLayer(Rect(0f, 0f, size.width, size.height), layerPaint)
                            drawLayer(lyr)
                            drawRect(
                                brush = progressiveStopsBrush(stops, isTop, size.height),
                                size = Size(size.width, size.height),
                                blendMode = BlendMode.DstIn
                            )
                            canvas.restore()
                        }

                        // 纸色蒙层用同向平滑曲线渐隐，顶部保持纸感浓度、下边缘归零不留硬线
                        val scrimStops = listOf(
                            0.00f to 1.00f, 0.42f to 0.98f, 0.62f to 0.76f,
                            0.82f to 0.36f, 1.00f to 0.00f
                        )
                        val scOriented = if (isTop) scrimStops
                            else scrimStops.map { (f, a) -> (1f - f) to a }.sortedBy { it.first }
                        val scPairs = Array(scOriented.size) { i ->
                            scOriented[i].first to tintColor.copy(alpha = scrimAlpha * scOriented[i].second)
                        }
                        drawRect(
                            brush = Brush.verticalGradient(*scPairs, startY = 0f, endY = size.height),
                            size = Size(size.width, size.height)
                        )
                    } else {
                        blurLayer.renderEffect = blurEffect
                        blurLayer.topLeft = IntOffset(-pad, -pad)
                        blurLayer.record(size = IntSize(w + pad * 2, h + pad * 2)) {
                            // 底纸色铺底，避免源边缘外透明像素混入模糊
                            drawRect(tintColor)
                            translate(left = (-dx + pad).toFloat(), top = (-dy + pad).toFloat()) {
                                drawLayer(cap.sourceLayer)
                            }
                        }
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
/** 把 [(fraction, alpha)]（顶栏方向）转换为可按需反转方向的 DstIn 渐变遮罩（保证 offset 单调递增）。 */
private fun progressiveStopsBrush(stops: List<Pair<Float, Float>>, isTop: Boolean, heightPx: Float): Brush {
    val oriented = if (isTop) stops
        else stops.map { (f, a) -> (1f - f) to a }.sortedBy { it.first }
    val pairs = Array(oriented.size) { i ->
        oriented[i].first to Color.Black.copy(alpha = oriented[i].second.coerceIn(0f, 1f))
    }
    return Brush.verticalGradient(*pairs, startY = 0f, endY = heightPx)
}
