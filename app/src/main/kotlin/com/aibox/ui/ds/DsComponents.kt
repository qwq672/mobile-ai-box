package com.aibox.ui.ds

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aibox.ui.theme.GLASS_STANDARD
import com.aibox.ui.theme.LocalGlassMode
import com.aibox.ui.theme.LocalNeutralAccents
import dev.chrisbanes.haze.HazeState

/* ==================== 导航注入（AppNav 提供，业务组件零传参） ==================== */

/** 底部主 Tab 点击回调，参数为路由字符串（"home" / "models" / "benchmark" / "settings"）。 */
val LocalMainTabNavigator = staticCompositionLocalOf<(String) -> Unit> { {} }

/** 当前顶层路由（用于底部 Tab 高亮）。 */
val LocalCurrentMainRoute = staticCompositionLocalOf { "" }

/* ==================== 信号点与基础容器 ==================== */

/**
 * 仪器信号点：常亮（就绪/成功）、呼吸（推理中/待确认/警告）、空心（未启动）。
 * 颜色默认走全局语义信号色（苔绿 / 琥珀），不跟主色乱跑。
 */
@Composable
fun DsSignalDot(
    modifier: Modifier = Modifier,
    kind: SignalKind = SignalKind.Ready
) {
    val accents = LocalNeutralAccents.current
    val baseColor = when (kind) {
        SignalKind.Ready -> accents?.success ?: Color(0xFF5F7355)
        SignalKind.Busy -> accents?.warning ?: Color(0xFFB87B24)
        SignalKind.Error -> accents?.danger ?: Color(0xFFBA1A1A)
        SignalKind.Idle -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
    }
    val reduceMotion = com.aibox.ui.theme.LocalReduceMotion.current
    if (kind == SignalKind.Busy && reduceMotion) {
        Box(
            modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(baseColor)
        )
        return
    }
    if (kind == SignalKind.Busy) {
        val transition = rememberInfiniteTransition(label = "dsBreath")
        val alpha by transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
            label = "dsBreathAlpha"
        )
        Box(
            modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(baseColor.copy(alpha = alpha))
        )
    } else {
        Box(
            modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(if (kind == SignalKind.Idle) Color.Transparent else baseColor)
                .then(
                    if (kind == SignalKind.Idle) Modifier.border(1.dp, baseColor, CircleShape)
                    else Modifier
                )
        )
    }
}

enum class SignalKind { Ready, Busy, Error, Idle }

/** 纸感统一卡片容器：微阴影（2dp）+ 柔和 hairline，跟随全局 squircle 与圆角倍率，全站 Ds 页面自动绑定。 */
@Composable
fun DsGroupCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    androidx.compose.material3.Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shadowElevation = 2.dp,
        tonalElevation = 0.dp,
        border = androidx.compose.foundation.BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.42f))
    ) {
        Column(modifier = Modifier.fillMaxWidth(), content = content)
    }
}

/**
 * 自动缩进分割线：左缘严格对齐文字而非图标中心（Material 规范对齐法）。
 * 有图标行传 indented=true（缩进 54dp），无图标行传 false（缩进 16dp）。
 */
@Composable
fun DsDivider(indented: Boolean = true) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = if (indented) 54.dp else 16.dp, end = 16.dp)
            .height(0.5.dp)
            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.42f))
    )
}

/** 分区小标题：浅灰黑体小字（参考成熟设置面板，去图标与赤陶装饰，保持仪器面板克制感）。 */
@Composable
fun DsSectionLabel(title: String, index: String? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, top = 2.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (index != null) {
            Text(
                text = index,
                fontFamily = FontFamily.SansSerif,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                letterSpacing = 0.5.sp
            )
        }
        Text(
            text = title,
            fontFamily = com.aibox.ui.theme.NotoSerifScFamily,
            fontSize = 13.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.Medium
        )
    }
}

/** 统一行样式：20dp 细图标 + 黑体单行标题 + 可选右侧当前值 + 细 ›（或自定义尾部槽）。 */
@Composable
fun DsRow(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    subtitle: String? = null,
    value: String? = null,
    onClick: (() -> Unit)? = null,
    showArrow: Boolean = onClick != null,
    trailing: (@Composable () -> Unit)? = null
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val rowAlpha by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (isPressed) 0.68f else 1f,
        animationSpec = androidx.compose.animation.core.tween(
            com.aibox.ui.theme.MotionSpec.pressMs,
            easing = com.aibox.ui.theme.MotionSpec.enterEasing
        ),
        label = "dsRowPressAlpha"
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = if (subtitle != null) 56.dp else 52.dp)
            .then(if (onClick != null) Modifier.clickable(interactionSource = interactionSource, indication = androidx.compose.foundation.LocalIndication.current, onClick = onClick) else Modifier)
            .graphicsLayer { alpha = rowAlpha }
            .padding(horizontal = 16.dp, vertical = if (subtitle != null) 12.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (icon != null) {
            Icon(
                icon,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.9f)
            )
        }
        Column(
            Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    fontFamily = FontFamily.SansSerif,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (!value.isNullOrBlank()) {
            Text(
                text = value,
                fontFamily = FontFamily.SansSerif,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                modifier = Modifier.widthIn(max = 136.dp)
            )
        }
        if (trailing != null) {
            trailing()
        } else if (showArrow && onClick != null) {
            Icon(
                com.aibox.ui.components.AIBoxIcons.ChevronRight,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
            )
        }
    }
}

/** 纸感单选圆点（配合 DsRow 的 trailing 槽）。 */
@Composable
fun DsRadio(selected: Boolean) {
    val color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
    Box(
        Modifier
            .size(20.dp)
            .border(1.5.dp, color, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        if (selected) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(color))
        }
    }
}

/**
 * 纸感分段器（替代 M3 粗边框分段按钮）：灰底槽 + 浮起白/亮纸滑块，选中态干净明确。
 */
@Composable
fun DsSegmented(
    options: List<Pair<String, String>>,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        options.forEach { (id, label) ->
            val active = id == selected
            val bg by androidx.compose.animation.animateColorAsState(
                targetValue = if (active) MaterialTheme.colorScheme.surfaceContainerLowest else Color.Transparent,
                animationSpec = androidx.compose.animation.core.tween(
                    com.aibox.ui.theme.MotionSpec.shortMs,
                    easing = com.aibox.ui.theme.MotionSpec.enterEasing
                ),
                label = "dsSegBg"
            )
            val fgColor by androidx.compose.animation.animateColorAsState(
                targetValue = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                animationSpec = androidx.compose.animation.core.tween(
                    com.aibox.ui.theme.MotionSpec.shortMs,
                    easing = com.aibox.ui.theme.MotionSpec.enterEasing
                ),
                label = "dsSegFg"
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(9.dp))
                    .background(bg)
                    .then(
                        if (active) Modifier.border(
                            0.5.dp,
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                            RoundedCornerShape(9.dp)
                        ) else Modifier
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { onSelect(id) }
                    .padding(vertical = 8.dp, horizontal = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    fontSize = 12.5.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    color = fgColor,
                    maxLines = 1
                )
            }
        }
    }
}

/* ==================== 底部 4 Tab 渐进玻璃坞 ==================== */

data class DsBottomItem(val route: String, val label: String, val icon: ImageVector)

val DefaultMainBottomItems = listOf(
    DsBottomItem("home", "工作台", Icons.Outlined.Home),
    DsBottomItem("models", "模型", Icons.Outlined.Memory),
    DsBottomItem("benchmark", "实验室", Icons.Outlined.Analytics),
    DsBottomItem("settings", "设置", Icons.Outlined.Settings)
)

/**
 * 底部 4 Tab 玻璃坞：放在各一级页 Scaffold 的 `bottomBar` 槽位，
 * 复用该页唯一的 [hazeState] 做 `hazeChild`（不新增模糊源，规避重影）。
 * 内容通过 `inner.calculateBottomPadding()` 滚入坞底，被渐进模糊柔和吞没。
 */
@Composable
fun DsBottomBar(
    hazeState: HazeState? = null,
    modifier: Modifier = Modifier,
    items: List<DsBottomItem> = DefaultMainBottomItems,
    currentRoute: String = LocalCurrentMainRoute.current,
    onSelect: (String) -> Unit = LocalMainTabNavigator.current
) {
    val glassMode = LocalGlassMode.current
    val bg = MaterialTheme.colorScheme.background
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (hazeState != null) {
                    Modifier.dsProgressiveGlass(hazeState, bg, glassMode, isTop = false)
                } else {
                    Modifier.background(bg.copy(alpha = 0.96f))
                }
            )
            .navigationBarsPadding()
    ) {
        Spacer(Modifier.height(4.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp)
        ) {
            items.forEach { item ->
                val selected = currentRoute == item.route
                val tint = if (selected) MaterialTheme.colorScheme.primary
                           else MaterialTheme.colorScheme.onSurfaceVariant
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { onSelect(item.route) }
                        .padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Box(
                        Modifier
                            .width(46.dp)
                            .height(26.dp)
                            .clip(RoundedCornerShape(13.dp))
                            .background(
                                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                                else Color.Transparent
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(item.icon, contentDescription = item.label, modifier = Modifier.size(20.dp), tint = tint)
                    }
                    Text(
                        item.label,
                        fontFamily = FontFamily.SansSerif,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = tint
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}
