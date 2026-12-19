package com.aibox.ui.theme

import androidx.compose.runtime.Composable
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
import kotlin.math.min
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
 * 用途约定（AIBox 形状体系）：
 * - **容器级**（卡片 / 工作台宫格 / 聊天气泡 / 设置分组 / 底部面板）使用 squircle；
 * - **控件级**（chip / 按钮 / 输入框 / 胶囊）仍用普通圆角或全胶囊，小尺寸下 squircle 无收益。
 */
class SquircleShape(
    /** 角部伸展半径（外接圆角矩形的等效圆角半径）。 */
    private val cornerRadius: Dp,
    /** 超椭圆指数。2 = 圆；4.5 ≈ iOS 连续曲率观感；≥12 视觉上接近直角。 */
    private val exponent: Float = DEFAULT_EXPONENT,
    /** 仅顶部两角连续曲率（底部面板用），底部保持直角贴边。 */
    private val topCornersOnly: Boolean = false
) : Shape {

    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density
    ): Outline {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return Outline.Rectangle(Rect(0f, 0f, w, h))
        val r = with(density) { cornerRadius.toPx() }
            .coerceIn(0f, min(w, h) / 2f)
        if (r <= 0f || exponent >= 12f) return Outline.Rectangle(Rect(0f, 0f, w, h))

        val p = 2f / exponent
        val segments = 24 // 每个角采样段数；24 段在手机上肉眼无可辨折线

        val rBottom = if (topCornersOnly) 0f else r
        val path = Path()
        path.moveTo(r, 0f)

        // 四角（顺时针）：右上 → 右下 → 左下 → 左上；各自带独立半径（顶部模式时底角为 0）
        // 数组：cx, cy, startAngle, endAngle, cornerRadius
        val corners = arrayOf(
            floatArrayOf(w - r, r, -Math.PI.toFloat() / 2f, 0f, r),
            floatArrayOf(w - rBottom, h - rBottom, 0f, Math.PI.toFloat() / 2f, rBottom),
            floatArrayOf(rBottom, h - rBottom, Math.PI.toFloat() / 2f, Math.PI.toFloat(), rBottom),
            floatArrayOf(r, r, Math.PI.toFloat(), Math.PI.toFloat() * 1.5f, r),
        )
        for ((cx, cy, start, end, cr) in corners) {
            if (cr <= 0f) {
                // 直角角：直接连到角的转折点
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

    override fun equals(other: Any?): Boolean =
        other is SquircleShape && other.cornerRadius == cornerRadius &&
            other.exponent == exponent && other.topCornersOnly == topCornersOnly

    override fun hashCode(): Int =
        31 * (31 * cornerRadius.hashCode() + exponent.hashCode()) + topCornersOnly.hashCode()

    override fun toString(): String =
        "SquircleShape(radius=$cornerRadius, n=$exponent, topOnly=$topCornersOnly)"

    companion object {
        const val DEFAULT_EXPONENT = 4.5f
    }
}

/**
 * 取一个跟随全局圆角倍率的 squircle Shape。
 *
 * 倍率映射（与「方正 / 默认 / 圆润」语义对应）：
 * - 半径：r' = r × scale
 * - 指数：n' = 4.5 / scale^1.5 —— scale 0.5x → n≈12.7（近直角，方正档）；
 *   1.0x → 4.5（默认）；1.6x → n≈2.2（圆润档，仍不胶囊化）
 */
@Composable
fun rememberSquircle(radius: Dp): Shape {
    val scale = LocalCornerScale.current
    return remember(radius, scale) {
        val n = (SquircleShape.DEFAULT_EXPONENT / scale.pow(1.5f)).coerceIn(2.2f, 12f)
        SquircleShape(radius * scale, n)
    }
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
        val n = (SquircleShape.DEFAULT_EXPONENT / scale.pow(1.5f)).coerceIn(2.2f, 12f)
        SquircleShape(DesignTokens.radiusXLarge * scale, n, topCornersOnly = true)
    }
}
