@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.aibox.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aibox.ui.theme.LocalReduceMotion
import com.aibox.ui.theme.MotionSpec
import com.aibox.ui.theme.squircleShape

/**
 * AIBox 统一交互控件库（v270102-4）。
 *
 * 设计目标：
 * - 所有页面优先使用本库控件而非散装 Material3 默认组件；后续改视觉/圆角/动效规范只需改这里，全局自动跟随。
 * - 连续曲率 squircle（跟随全局圆角倍率）、柔和阴影 + 极细 hairline、衬线只留给标题层级。
 * - 微交互统一：按压 scale(0.975)、210ms 标准过渡曲线，不用「起步不动、突然飞完」的极端 ease-in-out。
 */
enum class AIBoxButtonStyle { PRIMARY, SECONDARY, TONAL, GHOST, DANGER }

@Composable
private fun pressScaleModifier(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = MotionSpec.pressScale
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val reduce = LocalReduceMotion.current
    val scale by animateFloatAsState(
        targetValue = if (pressed && !reduce) pressedScale else 1f,
        animationSpec = tween(MotionSpec.pressMs, easing = MotionSpec.enterEasing),
        label = "aiboxPressScale"
    )
    return Modifier.graphicsLayer { scaleX = scale; scaleY = scale }
}

@Composable
fun AIBoxButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: AIBoxButtonStyle = AIBoxButtonStyle.PRIMARY,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
    compact: Boolean = false,
    shape: Shape = squircleShape(if (compact) 11.dp else 14.dp)
) {
    val primary = MaterialTheme.colorScheme.primary
    val container: Color = when (style) {
        AIBoxButtonStyle.PRIMARY -> primary
        AIBoxButtonStyle.SECONDARY -> MaterialTheme.colorScheme.surfaceContainerLow
        AIBoxButtonStyle.TONAL -> primary.copy(alpha = 0.11f)
        AIBoxButtonStyle.GHOST -> Color.Transparent
        AIBoxButtonStyle.DANGER -> MaterialTheme.colorScheme.error.copy(alpha = 0.11f)
    }
    val content: Color = when (style) {
        AIBoxButtonStyle.PRIMARY -> MaterialTheme.colorScheme.onPrimary
        AIBoxButtonStyle.SECONDARY -> primary
        AIBoxButtonStyle.TONAL, AIBoxButtonStyle.GHOST -> primary
        AIBoxButtonStyle.DANGER -> MaterialTheme.colorScheme.error
    }
    val borderColor = when (style) {
        AIBoxButtonStyle.SECONDARY -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.75f)
        AIBoxButtonStyle.TONAL -> primary.copy(alpha = 0.22f)
        else -> Color.Transparent
    }
    val elevation by animateDpAsState(
        targetValue = if (style == AIBoxButtonStyle.PRIMARY && enabled) 2.5.dp else 0.dp,
        animationSpec = tween(MotionSpec.shortMs, easing = MotionSpec.enterEasing),
        label = "aiboxBtnElev"
    )
    val interactionSource = remember { MutableInteractionSource() }
    val pressMod = pressScaleModifier(interactionSource)

    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .then(pressMod)
            .defaultMinSize(minHeight = if (compact) 36.dp else 42.dp),
        shape = shape,
        color = container,
        contentColor = content,
        shadowElevation = elevation,
        border = if (borderColor != Color.Transparent) BorderStroke(0.8.dp, borderColor) else null,
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = if (compact) 12.dp else 16.dp,
                vertical = if (compact) 7.dp else 9.dp
            ),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (leadingIcon != null) {
                Icon(leadingIcon, contentDescription = null, modifier = Modifier.size(if (compact) 15.dp else 17.dp), tint = content)
                Spacer(Modifier.width(6.dp))
            }
            Text(
                text = text,
                fontSize = if (compact) 12.5.sp else 13.5.sp,
                fontWeight = FontWeight.Medium,
                color = content.copy(alpha = if (enabled) 1f else 0.45f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (trailingIcon != null) {
                Spacer(Modifier.width(6.dp))
                Icon(trailingIcon, contentDescription = null, modifier = Modifier.size(if (compact) 15.dp else 17.dp), tint = content)
            }
        }
    }
}

@Composable
fun AIBoxCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable () -> Unit
) {
    val shape = squircleShape(18.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val pressMod = pressScaleModifier(interactionSource, 0.988f)
    val borderStroke = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
    val color = MaterialTheme.colorScheme.surfaceContainerLow
    val inner = @Composable { Box(Modifier.padding(contentPadding)) { content() } }
    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier.then(pressMod),
            shape = shape,
            color = color,
            shadowElevation = 2.dp,
            border = borderStroke,
            tonalElevation = 0.dp
        ) { inner() }
    } else {
        Surface(
            modifier = modifier,
            shape = shape,
            color = color,
            shadowElevation = 2.dp,
            border = borderStroke,
            tonalElevation = 0.dp
        ) { inner() }
    }
}

/** 轻量纸感开关：46x28dp 轨道 + 22dp 圆钮，颜色与滑块位移平滑过渡（替换笨重的 M3 大胶囊 Switch）。 */
@Composable
fun AIBoxSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val reduce = LocalReduceMotion.current
    val spec = if (reduce) tween<Float>(0) else tween<Float>(MotionSpec.switchMs, easing = MotionSpec.enterEasing)
    val trackColor by animateColorAsState(
        targetValue = if (checked) MaterialTheme.colorScheme.primary
                      else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.24f),
        animationSpec = tween(MotionSpec.shortMs, easing = MotionSpec.enterEasing),
        label = "aiboxSwitchTrack"
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 18.dp else 0.dp,
        animationSpec = tween(MotionSpec.switchMs, easing = MotionSpec.enterEasing),
        label = "aiboxSwitchThumb"
    )
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 46.dp, minHeight = 28.dp)
            .size(width = 46.dp, height = 28.dp)
            .clip(squircleShape(999.dp))
            .background(trackColor)
            .border(0.8.dp, if (checked) Color.Transparent else MaterialTheme.colorScheme.outline.copy(alpha = 0.25f), squircleShape(999.dp))
            .then(
                if (onCheckedChange != null) Modifier.toggleable(
                    value = checked,
                    onValueChange = onCheckedChange,
                    enabled = enabled,
                    role = Role.Switch
                ) else Modifier
            ),
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .offset(x = 3.dp + thumbOffset)
                .size(22.dp)
                .shadow(if (reduce) 0.dp else 1.5.dp, androidx.compose.foundation.shape.CircleShape)
                .clip(androidx.compose.foundation.shape.CircleShape)
                .background(if (checked) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.surfaceContainerLow)
        )
    }
}

/** 统一输入框：纸感填充 + squircle 圆角 + 聚焦细线，无 M3 粗下划线。 */
@Composable
fun AIBoxTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    leadingIcon: ImageVector? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    label: String? = null,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else 5,
    enabled: Boolean = true,
    textStyle: TextStyle = MaterialTheme.typography.bodyLarge,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default
) {
    val shape = squircleShape(14.dp)
    val normalBorder = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    val colors = TextFieldDefaults.colors(
        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.6f),
        focusedIndicatorColor = Color.Transparent,
        unfocusedIndicatorColor = Color.Transparent,
        disabledIndicatorColor = Color.Transparent,
        focusedTextColor = MaterialTheme.colorScheme.onSurface,
        unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
        cursorColor = MaterialTheme.colorScheme.primary
    )
    // 视觉平衡：14dp 垂直内边距 + 无底部指示线，文字在输入框内上下居中
    Box(modifier = modifier) {
        TextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier
                .fillMaxWidth()
                .border(0.8.dp, normalBorder, shape),
            enabled = enabled,
            placeholder = if (placeholder.isNotEmpty()) {
                { Text(placeholder, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f), maxLines = 1, overflow = TextOverflow.Ellipsis) }
            } else null,
            label = label?.let { { Text(it) } },
            leadingIcon = leadingIcon?.let { { Icon(it, contentDescription = null, modifier = Modifier.size(19.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) } },
            trailingIcon = trailingIcon,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            textStyle = textStyle,
            keyboardOptions = keyboardOptions,
            shape = shape,
            colors = colors
        )
    }
}

/** 可选中胶囊筛选 Chip（平滑颜色过渡，带按压微缩放）。 */
@Composable
fun AIBoxChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val bg by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.13f)
                      else MaterialTheme.colorScheme.surfaceContainerLow,
        animationSpec = tween(MotionSpec.shortMs, easing = MotionSpec.enterEasing),
        label = "aiboxChipBg"
    )
    val fg by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = tween(MotionSpec.shortMs, easing = MotionSpec.enterEasing),
        label = "aiboxChipFg"
    )
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = squircleShape(999.dp),
        color = bg,
        shadowElevation = if (selected) 0.dp else 1.dp,
        border = BorderStroke(0.8.dp, if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.4f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    ) {
        Text(
            text,
            fontSize = 12.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 7.dp)
        )
    }
}

/** 小信息胶囊标签（量化 / 架构 / 视觉组件等元信息）。 */
@Composable
fun AIBoxBadge(
    text: String,
    modifier: Modifier = Modifier,
    accent: Boolean = false
) {
    Surface(
        modifier = modifier,
        shape = squircleShape(6.dp),
        color = if (accent) MaterialTheme.colorScheme.primary.copy(alpha = 0.11f)
                else MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.75f),
        tonalElevation = 0.dp
    ) {
        Text(
            text = text,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium,
            color = if (accent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

/** 紧凑线性图标按钮：统一点击区与视觉重心，避免 M3 默认 48dp 大圆钮把卡片撑散。 */
@Composable
fun AIBoxIconButton(
    icon: ImageVector,
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    boxSize: Dp = 34.dp,
    iconSize: Dp = 19.dp
) {
    Box(
        modifier = modifier
            .size(boxSize)
            .clip(squircleShape(10.dp))
            .clickable(onClick = onClick, role = Role.Button),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = contentDescription, tint = tint, modifier = Modifier.size(iconSize))
    }
}

/**
 * 统一圆形进度：细描边 + 圆头 + 主色淡轨，替代散落的 M3 默认菊花。
 * 减少动态效果开启时改为静态圆环（仍保留"正在进行"的语义外观）。
 */
@Composable
fun AIBoxCircularProgress(
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
    stroke: Dp = 2.2.dp,
    color: Color = MaterialTheme.colorScheme.primary
) {
    if (LocalReduceMotion.current) {
        Box(
            modifier
                .size(size)
                .clip(CircleShape)
                .border(stroke, color.copy(alpha = 0.35f), CircleShape)
        )
        return
    }
    CircularProgressIndicator(
        modifier = modifier.size(size),
        color = color,
        strokeWidth = stroke,
        trackColor = color.copy(alpha = 0.12f),
        strokeCap = StrokeCap.Round
    )
}

/**
 * 统一线性进度：4dp 圆角轨道 + 主色填充。
 * [progress] 为 null 时进入不确定态：40% 宽的色条做 0.35↔1 的呼吸，不做横向位移抖动；
 * 减少动态效果开启时改为静止半透明色条。
 */
@Composable
fun AIBoxLinearProgress(
    progress: Float?,
    modifier: Modifier = Modifier,
    height: Dp = 4.dp,
    color: Color = MaterialTheme.colorScheme.primary
) {
    val shape = RoundedCornerShape(50)
    val track = MaterialTheme.colorScheme.surfaceVariant
    if (progress != null) {
        val animated by animateFloatAsState(
            targetValue = progress.coerceIn(0f, 1f),
            animationSpec = tween(MotionSpec.mediumMs, easing = MotionSpec.enterEasing),
            label = "aiboxLinearProgress"
        )
        Box(
            modifier
                .fillMaxWidth()
                .height(height)
                .clip(shape)
                .background(track)
        ) {
            Box(
                Modifier
                    .fillMaxWidth(animated)
                    .fillMaxHeight()
                    .clip(shape)
                    .background(color)
            )
        }
        return
    }
    if (LocalReduceMotion.current) {
        Box(
            modifier
                .fillMaxWidth()
                .height(height)
                .clip(shape)
                .background(track)
        ) {
            Box(
                Modifier
                    .fillMaxWidth(0.4f)
                    .fillMaxHeight()
                    .clip(shape)
                    .background(color.copy(alpha = 0.55f))
            )
        }
        return
    }
    val transition = rememberInfiniteTransition(label = "aiboxLinearBusy")
    val pulse by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(MotionSpec.breathMs, easing = MotionSpec.enterEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "aiboxLinearPulse"
    )
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .clip(shape)
            .background(track)
    ) {
        Box(
            Modifier
                .fillMaxWidth(0.4f)
                .fillMaxHeight()
                .clip(shape)
                .background(color.copy(alpha = pulse))
        )
    }
}
