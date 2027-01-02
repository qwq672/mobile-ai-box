package com.aibox.ui.theme

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * 全局「减弱动态效果」开关（由 [AIBoxThemeFromSettings] 从 SettingsRepository 提供）。
 * 开启时：位移/缩放类动画全部去掉，必要的状态变化只保留短暂透明度过渡。
 */
val LocalReduceMotion = staticCompositionLocalOf { false }

/**
 * 统一运动规范。
 *
 * 参考 Emil Kowalski (emilkowalski/skills) 的设计工程规则落地：
 * - 入场/出场一律 ease-out（起步快、立刻响应），绝不用 ease-in；
 * - 移动/形变（位置、尺寸、圆角曲度变化）用对称 ease-in-out 强曲线；
 * - 抽屉/大容器用 iOS 式 drawer 曲线；
 * - 时长：按压反馈 100~160ms，常规 UI < 300ms（抽屉/弹层可到 300ms）；
 *   出场比入场更快（enter 260 / exit 200）；
 * - 按压反馈 scale(0.97)（绝不用 scale(0)），140ms ease-out，不用弹簧（避免抖动）；
 * - 弹簧只用于可被中途打断/跟手的形变（如输入区胶囊↔卡片）。
 */
object MotionSpec {
    /** 按压/轻反馈 140ms（Emil：button press feedback 100–160ms）。 */
    const val pressMs = 160
    /** 短过渡 150ms。 */
    const val shortMs = 210
    /** 常规 UI 过渡 200ms（出场用同一节奏）。 */
    const val mediumMs = 280
    /** 强调入场 260ms（UI 动画保持 < 300ms）。 */
    const val emphasisMs = 320
    /** 抽屉/大容器 300ms（Emil：modals/drawers 200–500ms）。 */
    const val drawerMs = 300
    /** 卡片/区块入场 340ms（只入一次、终点即终态）。 */
    const val revealMs = 340
    /** 错峰入场步进 44ms，最多 6 步（见 EnterReveal）。 */
    const val staggerStepMs = 44
    const val maxStaggerSteps = 6
    /** 开关/滑块轨道颜色与圆钮位移 220ms。 */
    const val switchMs = 220
    /** 不确定进度的呼吸脉冲 900ms。 */
    const val breathMs = 900
    /** 兼容旧引用。 */
    const val longMs = 360

    /** 强 ease-out：cubic-bezier(0.23, 1, 0.32, 1)，入场/出场/交互反馈默认曲线。 */
    val enterEasing: Easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
    /** 强 ease-in-out：cubic-bezier(0.77, 0, 0.175, 1)，屏幕内移动/形变（输入区胶囊↔卡片等）。 */
    val moveEasing: Easing = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)
    /** iOS 式抽屉曲线：cubic-bezier(0.32, 0.72, 0, 1)。 */
    val drawerEasing: Easing = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)
    /** 退场同样用 ease-out，配合更短时长（200ms）。 */
    val exitEasing: Easing = enterEasing
    /** 兼容旧引用。 */
    val standardEasing: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    /** 按压反馈缩放（Emil：0.95–0.98，取 0.97，克制不夸张）。 */
    const val pressScale = 0.97f

    /** 输入区形变（胶囊↔卡片）：可被打断的跟手弹簧，轻微弹性不抖键盘。 */
    fun <T> morphSpring(): androidx.compose.animation.core.FiniteAnimationSpec<T> =
        spring(dampingRatio = 0.88f, stiffness = 320f)

    fun <T> expandSpring(): androidx.compose.animation.core.FiniteAnimationSpec<T> =
        spring(dampingRatio = 0.88f, stiffness = 320f)

    fun <T> pressTween(): AnimationSpec<T> = tween(pressMs, easing = enterEasing)

    fun <T> tweenShort(reduceMotion: Boolean = false): AnimationSpec<T> =
        if (reduceMotion) tween(0) else tween(shortMs, easing = enterEasing)

    fun <T> tweenMedium(reduceMotion: Boolean = false): AnimationSpec<T> =
        if (reduceMotion) tween(0) else tween(mediumMs, easing = enterEasing)

    fun <T> tweenEmphasis(reduceMotion: Boolean = false): AnimationSpec<T> =
        if (reduceMotion) tween(0) else tween(emphasisMs, easing = enterEasing)
}
