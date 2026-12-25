package com.aibox.ui.theme

import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

/**
 * 连续曲率圆角（超椭圆 / "squircle"）。
 *
 * 与普通 [androidx.compose.foundation.shape.RoundedCornerShape] 的区别：
 * 普通圆角在直线与圆弧的切点处曲率突变（0 → 1/r），人眼在角部能感知到"硬切点"；
 * 超椭圆角部曲率连续渐变，视觉更柔和、更"高级"（iOS 全系图标 / Linear / Figma 的形态语言）。
 *
 * 数学形式：角部为超椭圆 |cos θ|^(2/n) / |sin θ|^(2/n) 参数弧，n=2 时退化为普通圆角，
 * n 越大越接近直角矩形。
 *
 * 与全局圆角倍率的联动见 [rememberSquircle]：**倍率同时映射"角部伸展半径"与"曲线指数"**——
 * 普通圆角乘倍率时小圆角会被乘没、大圆角会乘炸，超椭圆则通过指数变化实现
 * "方是真方、圆不胶囊化"，且嵌套时两条超椭圆即使不同心也不会出现弧线打架的硬切点。
 *
 * 用途约定（AIBox 形状体系，2026-12-24 统一）：
 * - **所有圆角矩形**（卡片 / 宫格 / 聊天气泡 / 设置分组 / 按钮 / 输入框 / chip / 底部面板）
 *   统一使用 squircle，半径各自独立，指数随半径自适应（见 [squircleExponentFor]）；
 * - **圆形元素**（头像 / 圆点 / 圆形滑块）与**全胶囊**（50%，如 Switch 轨道）保留半圆，
 *   它们本就不是圆角矩形，不参与 squircle。
 */
class SquircleShape private constructor(
    private val topStartSize: CornerSize,
    private val topEndSize: CornerSize,
    private val bottomEndSize: CornerSize,
    private val bottomStartSize: CornerSize,
    /** 超椭圆指数。2 = 圆；4.5 ≈ iOS 连续曲率观感；≥12 视觉上接近直角。 */
    private val exponent: Float
) : CornerBasedShape(
    topStart = topStartSize,
    topEnd = topEndSize,
    bottomEnd = bottomEndSize,
    bottomStart = bottomStartSize
) {
    /** 统一四角半径。 */
    constructor(
        cornerRadius: Dp,
        exponent: Float = DEFAULT_EXPONENT,
        topCornersOnly: Boolean = false,
        tailRadius: Dp = cornerRadius,
        tailAtEnd: Boolean = true
    ) : this(
        topStartSize = CornerSize(cornerRadius),
        topEndSize = CornerSize(cornerRadius),
        bottomEndSize = CornerSize(if (topCornersOnly) 0.dp else if (tailAtEnd) tailRadius else cornerRadius),
        bottomStartSize = CornerSize(if (topCornersOnly) 0.dp else if (tailAtEnd) cornerRadius else tailRadius),
        exponent = exponent
    )

    /** CornerBasedShape 传入的四角已按 LayoutDirection 归一为几何左上/右上/右下/左下。 */
    override fun createOutline(
        size: Size,
        topStart: Float,
        topEnd: Float,
        bottomEnd: Float,
        bottomStart: Float,
        layoutDirection: LayoutDirection
    ): Outline {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f || exponent >= 12f) {
            return Outline.Rectangle(Rect(0f, 0f, w, h))
        }
        var rTL = topStart.coerceAtLeast(0f)
        var rTR = topEnd.coerceAtLeast(0f)
        var rBR = bottomEnd.coerceAtLeast(0f)
        var rBL = bottomStart.coerceAtLeast(0f)
        // 相邻两角半径之和不得超过所在边长，否则角弧会互相穿过导致路径自交
        fun fitPair(a: Float, b: Float, limit: Float): FloatArray {
            val sum = a + b
            return if (sum > limit && sum > 0f) {
                val k = limit / sum
                floatArrayOf(a * k, b * k)
            } else floatArrayOf(a, b)
        }
        fitPair(rTL, rTR, w).also { rTL = it[0]; rTR = it[1] }
        fitPair(rBL, rBR, w).also { rBL = it[0]; rBR = it[1] }
        fitPair(rTL, rBL, h).also { rTL = it[0]; rBL = it[1] }
        fitPair(rTR, rBR, h).also { rTR = it[0]; rBR = it[1] }
        if (rTL <= 0f && rTR <= 0f && rBR <= 0f && rBL <= 0f) {
            return Outline.Rectangle(Rect(0f, 0f, w, h))
        }

        val p = 2f / exponent
        val segments = 24 // 每个角采样段数；24 段在手机上肉眼无可辨折线
        val path = Path()
        path.moveTo(rTR, 0f)

        // 四角（顺时针）：右上 → 右下 → 左下 → 左上，各自独立半径
        val corners = arrayOf(
            floatArrayOf(w - rTR, rTR, -Math.PI.toFloat() / 2f, 0f, rTR),
            floatArrayOf(w - rBR, h - rBR, 0f, Math.PI.toFloat() / 2f, rBR),
            floatArrayOf(rBL, h - rBL, Math.PI.toFloat() / 2f, Math.PI.toFloat(), rBL),
            floatArrayOf(rTL, rTL, Math.PI.toFloat(), Math.PI.toFloat() * 1.5f, rTL),
        )
        for ((cx, cy, start, end, cr) in corners) {
            if (cr <= 0f) {
                path.lineTo(cx, cy)
                continue
            }
            for (i in 0..segments) {
                val t = start + (end - start) * i / segments
                val c = cos(t.toDouble()).toFloat()
                val s = sin(t.toDouble()).toFloat()
                // 保号幂：负值取 -(|x|^p)，避免 NaN
                val x = cx + cr * if (c >= 0) c.pow(p) else -(-c).pow(p)
                val y = cy + cr * if (s >= 0) s.pow(p) else -(-s).pow(p)
                path.lineTo(x, y)
            }
        }
        path.close()
        return Outline.Generic(path)
    }

    override fun copy(
        topStart: CornerSize,
        topEnd: CornerSize,
        bottomEnd: CornerSize,
        bottomStart: CornerSize
    ): CornerBasedShape = SquircleShape(topStart, topEnd, bottomEnd, bottomStart, exponent)

    override fun equals(other: Any?): Boolean =
        other is SquircleShape && other.topStartSize == topStartSize &&
            other.topEndSize == topEndSize && other.bottomEndSize == bottomEndSize &&
            other.bottomStartSize == bottomStartSize && other.exponent == exponent

    override fun hashCode(): Int {
        var result = topStartSize.hashCode()
        result = 31 * result + topEndSize.hashCode()
        result = 31 * result + bottomEndSize.hashCode()
        result = 31 * result + bottomStartSize.hashCode()
        result = 31 * result + exponent.hashCode()
        return result
    }

    override fun toString(): String =
        "SquircleShape(TS=$topStartSize, TE=$topEndSize, BE=$bottomEndSize, BS=$bottomStartSize, n=$exponent)"

    companion object {
        const val DEFAULT_EXPONENT = 4.5f
    }
}

/**
 * 半径 → 超椭圆指数的自适应映射。
 *
 * 统一采用连续圆角，但不同半径需要各自的曲率才好看：
 * - r ≤ 8dp  → n = 2（干净退回普通圆角，小按钮/小标签不显方钝）；
 * - r ≥ 18dp → n = 4.5（完整 iOS 连续曲率观感，大卡片/面板）；
 * - 中间线性过渡；再乘全局倍率 `scale^-1.5`（方正档更方、圆润档更圆）。
 *
 * 注意：本函数只管指数，不动调用方各自的半径。
 */
internal fun squircleExponentFor(radius: Dp, scale: Float): Float {
    val baseN = 2f + 2.5f * ((radius.value - 8f) / 10f).coerceIn(0f, 1f)
    return (baseN / scale.pow(1.5f)).coerceIn(2.0f, 12f)
}

/**
 * 取一个跟随全局圆角倍率的 squircle Shape（带 remember）。
 *
 * 倍率映射（与「方正 / 默认 / 圆润」语义对应）：
 * - 半径：r' = r × scale
 * - 指数：见 [squircleExponentFor]
 */
@Composable
fun rememberSquircle(radius: Dp): Shape {
    val scale = LocalCornerScale.current
    return remember(radius, scale) {
        SquircleShape(radius * scale, squircleExponentFor(radius, scale))
    }
}

/**
 * 取一个跟随全局圆角倍率的 squircle Shape（不做 remember，可用于条件分支或极度轻量场景）。
 * Shape 构造本身只是几个浮点数，开销可忽略。
 */
@Composable
@ReadOnlyComposable
fun squircleShape(radius: Dp, topCornersOnly: Boolean = false): Shape {
    val scale = LocalCornerScale.current
    return SquircleShape(radius * scale, squircleExponentFor(radius, scale), topCornersOnly)
}

// ---------------------------------------------------------------------------
// 嵌套几何规范（输入栏 / 宫格 / 卡片嵌卡片通用）
// ---------------------------------------------------------------------------

/**
 * 同心圆角规则：**内层圆角 = 外层圆角 − 内外间距**。
 *
 * 两个嵌套圆角矩形若各自独立取值，圆心错位，角部弧线必然"打架"；
 * 且若两者独立乘倍率，(r×s − p) ≠ (r − p)×s，调一档就歪一次。
 * 因此嵌套圆角一律用本函数派生，禁止内外各自硬编码。
 *
 * 优先建议：内层元素**尽量不设自己的背景与圆角**（如 TextField 透明化），
 * 只有内外都需要独立底色时才使用本函数。
 */
fun innerRadius(outer: Dp, padding: Dp): Dp = (outer - padding).coerceAtLeast(0.dp)

/**
 * 内容区内边距与圆角挂钩：**inset = max(16dp, r × scale × 0.45)**。
 *
 * 几何底线：内容矩形若距角过近，其直角会侵入圆角的"禁入区"
 * （角半径 R 时安全下限约 0.29R，0.4~0.5R 为视觉舒适区）。
 * 圆角档位调大时内容自动离边更远，任何档位都不会出现"文字挤进弯角"。
 *
 * 需要"上松下紧"的呼吸感时（如输入栏），顶部 inset 可乘 1.2~1.3，
 * 侧面与底部保持 base——比例必须是有意的，不允许三个方向各自漂移。
 */
@Composable
fun contentInset(cornerRadius: Dp): Dp =
    max(16.dp.value, cornerRadius.value * LocalCornerScale.current * 0.45f).dp

/**
 * 聊天气泡的连续圆角形状：三角大圆角 + 一角小"尾巴"，跟随全局圆角倍率。
 * [radius] / [tailRadius] 传基准值（如 18.dp / 5.dp），由本函数乘倍率并算指数。
 */
@Composable
@ReadOnlyComposable
fun squircleBubbleShape(radius: Dp, tailRadius: Dp, tailAtEnd: Boolean): Shape {
    val scale = LocalCornerScale.current
    return SquircleShape(
        cornerRadius = radius * scale,
        exponent = squircleExponentFor(radius, scale),
        tailRadius = tailRadius * scale,
        tailAtEnd = tailAtEnd
    )
}

/** 语义化容器形状：内容卡片（默认 18dp 基准，跟随倍率）。 */
@Composable
fun squircleCardShape(): Shape = rememberSquircle(DesignTokens.radiusCard)

/** 语义化容器形状：大容器 / 底部面板（24dp 基准，跟随倍率）。 */
@Composable
fun squircleContainerShape(): Shape = rememberSquircle(DesignTokens.radiusXLarge)

/** 语义化容器形状：小内容块 / 宫格 tile（12dp 基准，跟随倍率）。 */
@Composable
fun squircleTileShape(): Shape = rememberSquircle(DesignTokens.radiusLarge)

/** 语义化容器形状：底部面板——仅顶部两角连续曲率，底部直角贴边（跟随倍率）。 */
@Composable
fun squircleSheetShape(): Shape {
    val scale = LocalCornerScale.current
    return remember(scale) {
        SquircleShape(
            cornerRadius = DesignTokens.radiusXLarge * scale,
            exponent = squircleExponentFor(DesignTokens.radiusXLarge, scale),
            topCornersOnly = true
        )
    }
}
