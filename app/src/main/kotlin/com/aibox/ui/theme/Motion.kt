package com.aibox.ui.theme

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * 全局「减弱动态效果」开关（由 [AIBoxThemeFromSettings] 从 SettingsRepository 提供）。
 * 任何页面/组件在决定动画 spec 前都应先读它：开启时全部退化为瞬时（或极短纯淡入）。
 */
val LocalReduceMotion = staticCompositionLocalOf { false }

/**
 * 统一运动规范：收口此前散落在各页面的 120~400ms 十几种硬编码 tween 与 FastOutSlowIn 混用。
 * - 入场用减速（easeOut / decelerate），退场用加速，避免「起步黏、收尾拖」。
 * - 跟手展开/形态切换用低刚度弹簧（无过冲或轻微过冲），不跳动。
 */
object MotionSpec {
    const val shortMs = 150
    const val mediumMs = 250
    const val emphasisMs = 300
    const val longMs = 360

    /** 入场曲线：easeOutQuart 变体，落位干净不拖尾。 */
    val enterEasing = CubicBezierEasing(0.0f, 0.0f, 0.2f, 1.0f)
    /** 退场曲线：加速离场，给新内容让位。 */
    val exitEasing = CubicBezierEasing(0.4f, 0.0f, 1.0f, 1.0f)
    /** 形态变化：对称柔和。 */
    val standardEasing = FastOutSlowInEasing

    /** 折叠/展开：稍弹的弹簧（与 ActivityFeed 一致的手感）。 */
    fun <T> expandSpring(): androidx.compose.animation.core.FiniteAnimationSpec<T> =
        spring(dampingRatio = 0.88f, stiffness = Spring.StiffnessMediumLow)

    /** 输入区形态变化：阻尼 0.86 轻微弹性，刚度 MediumLow，绝不抖键盘。 */
    fun <T> morphSpring(): androidx.compose.animation.core.FiniteAnimationSpec<T> =
        spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow)

    fun <T> tweenMedium(reduceMotion: Boolean = false): AnimationSpec<T> =
        if (reduceMotion) tween(0) else tween(mediumMs, easing = enterEasing)

    fun <T> tweenShort(reduceMotion: Boolean = false): AnimationSpec<T> =
        if (reduceMotion) tween(0) else tween(shortMs, easing = standardEasing)

    fun <T> tweenEmphasis(reduceMotion: Boolean = false): AnimationSpec<T> =
        if (reduceMotion) tween(0) else tween(emphasisMs, easing = enterEasing)
}

/** 包装 FiniteAnimationSpec 的轻类型别名，避免调用点引入复杂泛型推断。 */
typealias SpringSpecCompat<T> = androidx.compose.animation.core.FiniteAnimationSpec<T>
