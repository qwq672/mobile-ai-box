package com.aibox.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * AIBox 宿主唯一的 Design Token 资产。
 *
 * 这是 P0.2 UI 统一基础的核心契约：**所有插件 UI 必须通过本 object 取色/字/间距/圆角等，
 * 不允许直接硬编码颜色（`Color(0xFF...)`）或字号 `dp/sp` 字面量。**
 *
 * 设计原则：
 * 1. 静态 token（spacing / radius / elevation / duration / motion / shape）—— 直接 `val`，不依赖主题。
 * 2. 动态 token（color / typography）—— 通过 [Colors] / [Type] 这两个 object 上的
 *    `@Composable @ReadOnlyComposable` 属性读取 [MaterialTheme.colorScheme] / [MaterialTheme.typography]，
 *    自动适配深色 / 浅色主题。
 *
 * 与现有 [Theme.kt] / [Color.kt] / [Type.kt] 的关系：
 * - 颜色 / 字体的具体值仍由 [Theme.kt] 注入 MaterialTheme；本文件不重复定义色值，
 *   只做"命名 token → MaterialTheme 资产"的桥接，确保组件层不需要直接 `MaterialTheme.colorScheme.X`。
 * - 间距 / 圆角 / 阴影 / 动画时长等"非动态"维度，在此集中声明，作为全局唯一来源。
 *
 * @see Colors
 * @see Type
 */
object DesignTokens {

    // ---------- 间距 ----------
    /** 4dp。最小间距，用于 chip 内边距、图标与文字紧贴场景。 */
    val spacing4: Dp = 4.dp
    /** 8dp。常规小间距，用于卡片内元素之间。 */
    val spacing8: Dp = 8.dp
    /** 12dp。中等间距，用于卡片内边距、行内图标与标题间距。 */
    val spacing12: Dp = 12.dp
    /** 16dp。基础间距，用于页面水平边距、ListItem 主体缩进。 */
    val spacing16: Dp = 16.dp
    /** 20dp。概念稿全局左右边距基准——正文/输入区/页脚/顶栏对齐到同一条竖线（note 15）。 */
    val spacing20: Dp = 20.dp
    /** 24dp。段落间距，用于 section 之间。 */
    val spacing24: Dp = 24.dp
    /** 32dp。大间距，用于页面分区之间。 */
    val spacing32: Dp = 32.dp

    // ---------- 圆角 ----------
    /** 4dp。小圆角，用于 chip / 标签。 */
    val radiusSmall: Dp = 4.dp
    /** 8dp。中等圆角，用于按钮 / 输入框。 */
    val radiusMedium: Dp = 8.dp
    /** 12dp。大圆角，用于卡片 / 容器。 */
    val radiusLarge: Dp = 12.dp
    /** 24dp。超大圆角，用于底部弹片 / 大圆卡片。 */
    val radiusXLarge: Dp = 24.dp

    /**
     * 预先实例化的连续圆角 Shape，避免每帧重建。
     * 静态 token 不跟随全局圆角倍率；需要响应「方正/默认/圆润」设置时请改用
     * [squircleShape] 或 [rememberSquircle]。
     */
    val shapeSmall: androidx.compose.ui.graphics.Shape =
        SquircleShape(radiusSmall, squircleExponentFor(radiusSmall, 1f))
    val shapeMedium: androidx.compose.ui.graphics.Shape =
        SquircleShape(radiusMedium, squircleExponentFor(radiusMedium, 1f))
    val shapeLarge: androidx.compose.ui.graphics.Shape =
        SquircleShape(radiusLarge, squircleExponentFor(radiusLarge, 1f))
    val shapeXLarge: androidx.compose.ui.graphics.Shape =
        SquircleShape(radiusXLarge, squircleExponentFor(radiusXLarge, 1f))

    // ---------- 阴影 ----------
    /** 0dp。无阴影（用于扁平卡片）。 */
    val elevation0: Dp = 0.dp
    /** 1dp。低阴影（默认卡片）。 */
    val elevation1: Dp = 1.dp
    /** 2dp。中阴影（悬停态）。 */
    val elevation2: Dp = 2.dp
    /** 4dp。较高阴影（弹出层 / Dialog）。 */
    val elevation4: Dp = 4.dp
    /** 8dp。高阴影（悬浮按钮 / 模态底部弹片）。 */
    val elevation8: Dp = 8.dp

    // ---------- 动画时长（毫秒） ----------
    /** 150ms。短动画，用于 ripple / state 切换。 */
    const val durationShort: Int = 200
    /** 250ms。中等动画，用于展开 / 折叠。 */
    const val durationMedium: Int = 280
    /** 400ms。长动画，用于页面过渡。 */
    const val durationLong: Int = 400
    /** 340ms。概念稿统一动效时长（只入一次、终点即终态），用于 chip / 卡片 / 容器入场。 */
    const val durationEmphasis: Int = 320

    // ---------- 圆角（概念稿：交互控件胶囊、内容块 18dp） ----------
    /** 全胶囊圆角：仅用于 50% 半圆控件（Switch 轨道 / SegmentedButton），不参与 squircle。 */
    val radiusControl: Dp = 999.dp
    val shapeControl = RoundedCornerShape(radiusControl)
    /** 18dp。内容块 / 卡片圆角（概念稿 --r-card）。 */
    val radiusCard: Dp = 18.dp
    val shapeCard: androidx.compose.ui.graphics.Shape =
        SquircleShape(radiusCard, squircleExponentFor(radiusCard, 1f))
    /** v2 规范 5 档阶梯的语义别名：chip 10 / 控件·输入 14 / 分组卡 18 / 弹层 24 / 胶囊 999。 */
    val radiusChip: Dp = 10.dp
    val radiusButton: Dp = 14.dp
    val radiusInput: Dp = 14.dp
    val radiusGroup: Dp = radiusCard

    // ---------- 缓动函数 ----------
    /** Material 标准缓动。多数场景默认使用。 */
    val easingStandard: Easing = FastOutSlowInEasing
    /** Material Emphasized 缓动，强调入场 / 强动效。 */
    val easingEmphasized: Easing = CubicBezierEasing(0.2f, 0.0f, 0.0f, 1.0f)
    /** 减速缓动，用于入场。 */
    val easingDecelerate: Easing = CubicBezierEasing(0.0f, 0.0f, 0.0f, 1.0f)
    /** 加速缓动，用于退场。 */
    val easingAccelerate: Easing = CubicBezierEasing(0.3f, 0.0f, 1.0f, 1.0f)
    /** 概念稿统一 ease-out 曲线（easeOutQuad），配合 [durationEmphasis]。 */
    val easingOut: Easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
}

/**
 * 颜色 token。**所有 UI 颜色必须从这里取，禁止直接 `Color(0xFF...)`。**
 *
 * 每个 token 都桥接到当前 [MaterialTheme.colorScheme] 对应角色，
 * 因此深色 / 浅色主题自动适配，无需在调用方判断 `isSystemInDarkTheme()`。
 *
 * 用法示例：
 * ```
 * Text(text = "...", color = Colors.primary)
 * Box(modifier = Modifier.background(Colors.surfaceContainerLow))
 * ```
 */
object Colors {
    val primary: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.primary
    val onPrimary: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onPrimary
    val primaryContainer: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.primaryContainer
    val onPrimaryContainer: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onPrimaryContainer

    val secondary: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.secondary
    val onSecondary: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onSecondary
    val tertiary: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.tertiary
    val onTertiary: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onTertiary

    val background: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.background
    val onBackground: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onBackground

    val surface: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surface
    val onSurface: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onSurface
    val onSurfaceVariant: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onSurfaceVariant
    val surfaceVariant: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceVariant
    val surfaceContainerLow: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceContainerLow
    val surfaceContainer: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceContainer
    val surfaceContainerHigh: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceContainerHigh
    val surfaceContainerHighest: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.surfaceContainerHighest

    val error: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.error
    val onError: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onError
    val errorContainer: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.errorContainer
    val onErrorContainer: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.onErrorContainer

    val outline: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.outline
    val outlineVariant: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.outlineVariant

    // ---------- 语义状态色 ----------
    // 供状态徽章/标签使用：思考、工具、成功、警告。
    // 统一桥接到现有色role，深浅主题自动适配，避免各页面硬编码状态色。
    /**
     * 思考/推理态：tertiary 系。
     * 中性主题下 tertiary 已是灰阶，这里保持不变（思考态无需彩色）。
     */
    val stateThinking: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.tertiary
    /** 工具调用态：secondary 系。中性主题下 secondary 已是灰阶，保持不变。 */
    val stateTool: Color
        @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.secondary
    /** 成功/就绪态：普通主题走 primary；中性主题走固定绿点缀（primary 已灰化）。 */
    val stateSuccess: Color
        @Composable @ReadOnlyComposable get() = LocalNeutralAccents.current?.success
            ?: MaterialTheme.colorScheme.primary
    /** 警告/注意态：普通主题走 error（红）；中性主题走固定黄点缀。 */
    val stateWarning: Color
        @Composable @ReadOnlyComposable get() = LocalNeutralAccents.current?.warning
            ?: MaterialTheme.colorScheme.error
    /** 危险/停止态：始终红色。中性主题走固定红点缀，普通主题走 error。 */
    val stateDanger: Color
        @Composable @ReadOnlyComposable get() = LocalNeutralAccents.current?.danger
            ?: MaterialTheme.colorScheme.error
}

/**
 * 字体 token。直接桥到 [MaterialTheme.typography]（实际值见 [Type.kt] / [PocketTypography]）。
 *
 * 命名采用语义化角色（heading / title / body / label）+ 尺寸（Large / Medium / Small），
 * 组件层禁止再 `fontSize = 14.sp` 这种字面量。
 */
object Type {
    val headingLarge: TextStyle
        @Composable @ReadOnlyComposable get() = MaterialTheme.typography.headlineLarge
    val headingMedium: TextStyle
        @Composable @ReadOnlyComposable get() = MaterialTheme.typography.headlineMedium
    val headingSmall: TextStyle
        @Composable @ReadOnlyComposable get() = MaterialTheme.typography.headlineSmall

    val titleLarge: TextStyle
        @Composable @ReadOnlyComposable get() = MaterialTheme.typography.titleLarge
    val titleMedium: TextStyle
        @Composable @ReadOnlyComposable get() = MaterialTheme.typography.titleMedium
    val titleSmall: TextStyle
        @Composable @ReadOnlyComposable get() = MaterialTheme.typography.titleSmall

    val bodyLarge: TextStyle
        @Composable @ReadOnlyComposable get() = MaterialTheme.typography.bodyLarge
    val bodyMedium: TextStyle
        @Composable @ReadOnlyComposable get() = MaterialTheme.typography.bodyMedium
    val bodySmall: TextStyle
        @Composable @ReadOnlyComposable get() = MaterialTheme.typography.bodySmall

    val labelLarge: TextStyle
        @Composable @ReadOnlyComposable get() = MaterialTheme.typography.labelLarge
    val labelMedium: TextStyle
        @Composable @ReadOnlyComposable get() = MaterialTheme.typography.labelMedium
    val labelSmall: TextStyle
        @Composable @ReadOnlyComposable get() = MaterialTheme.typography.labelSmall
}

/**
 * v2 字阶（9 档）：页面层禁止再写 `fontSize = 13.5.sp` 这类即兴值。
 * 详见 docs/UI_DESIGN_SYSTEM.md §3；层级靠 weight / color / 间距区分，而不是靠 0.5sp 的漂移。
 */
object TypeScale {
    /** 11sp｜仪表注脚、角标 */
    val meta: TextUnit = 11.sp
    /** 12sp｜辅助说明、分区小标题 */
    val caption: TextUnit = 12.sp
    /** 13sp｜行副标题、标签 */
    val label: TextUnit = 13.sp
    /** 14sp｜正文、列表行标题 */
    val body: TextUnit = 14.sp
    /** 15sp｜强调行标题、主按钮文案 */
    val bodyLarge: TextUnit = 15.sp
    /** 16sp｜卡片标题 */
    val title: TextUnit = 16.sp
    /** 18sp｜页面 / 弹层标题 */
    val titleLarge: TextUnit = 18.sp
    /** 20sp｜一级页大标题 */
    val headline: TextUnit = 20.sp
    /** 24sp｜刊头、空态主视觉（hero 可到 32sp） */
    val display: TextUnit = 24.sp
    val hero: TextUnit = 32.sp
}
