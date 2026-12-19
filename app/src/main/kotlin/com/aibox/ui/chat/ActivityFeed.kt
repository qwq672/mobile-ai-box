package com.aibox.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.aibox.data.model.MsgPart
import com.aibox.ui.theme.Colors

/**
 * 助手消息「活动流」容器：把连续的思维过程 / 工具调用合并成一条左侧竖线时间线。
 *
 * 设计动机：思考、工具调用、正文是三种不同性质的信息，若全部平铺同一视觉待遇，
 * 长回答会像日志流一样"乱"。活动流用一条 1.5dp 竖线把过程类信息穿起来：
 * - 过程（思考 / 工具）在竖线内，字号小一档、次级色、行高压紧；
 * - 正文在竖线外，正常字级字色——边界即竖线终止，不加分割线；
 * - 失败是流内唯一的彩色（低饱和红），一眼定位。
 *
 * 由 ChatScreen.AssistantParts 按"连续 think/tool 段"自动分组调用，
 * 正文段落会打断分组（新段落另起一条流）。
 */
@Composable
fun ActivityFeed(content: @Composable ColumnScope.() -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
    ) {
        // 竖线：outlineVariant 弱对比，圆角端头；上下各留 6dp 不顶到分组边缘
        Box(
            Modifier
                .padding(vertical = 6.dp)
                .width(1.5.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(1.dp))
                .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
        )
        Column(
            Modifier
                .weight(1f)
                .padding(start = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            content()
        }
    }
}

/**
 * 流内的单个过程条目（思考段 / 工具调用行）。
 * 光标与进行态只挂在整条时间线的最后一个条目上。
 */
@Composable
private fun ActivityItem(
    index: Int,
    part: MsgPart,
    totalParts: Int,
    streaming: Boolean
) {
    when (part.kind) {
        MsgPart.KIND_THINK -> ThinkingSection(
            thinking = part.text,
            streaming = streaming && index == totalParts - 1
        )
        else -> ToolPartRow(part)
    }
}

/**
 * 一段「已完成的过程」的聚合行：正文到达后，连续思考/工具收为一行摘要，
 * 点击就地展开还原竖线时间线（不进底部面板——展开权交给用户，不替用户收纳）。
 *
 * 摘要保留可扫读信息：思考/工具计数 + 失败数（红色外露，不埋进展开区）。
 * 流式进行中、且本段仍是时间线末尾时由 AssistantParts 直接渲染 [ActivityFeed]，
 * 不经过本组件（进行中的过程必须保持实时可见）。
 */
@Composable
fun ProcessGroup(
    items: List<Pair<Int, MsgPart>>,
    totalParts: Int,
    streaming: Boolean,
    reduceMotion: Boolean = false
) {
    val firstIndex = items.first().first
    var expanded by rememberSaveable(firstIndex, items.size) { mutableStateOf(false) }

    val thinks = items.count { it.second.kind == MsgPart.KIND_THINK }
    val tools = items.count { it.second.kind == MsgPart.KIND_TOOL }
    val failures = items.count { it.second.kind == MsgPart.KIND_TOOL && !it.second.success }
    val running = items.any { it.second.running }

    val summary = buildString {
        if (thinks > 0) append("${thinks} 次思考")
        if (tools > 0) {
            if (isNotEmpty()) append(" · ")
            append("$tools 个工具")
        }
    }
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    val animDuration = com.aibox.ui.theme.DesignTokens.durationEmphasis
    // 展开用轻 spring 的"折叠"感；箭头旋转用同期 tween。减弱动效时两者都瞬时。
    val foldSpec: FiniteAnimationSpec<IntSize> = if (reduceMotion) {
        tween(0)
    } else {
        spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow)
    }

    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                Icons.Outlined.Psychology,
                contentDescription = null,
                modifier = Modifier.size(15.dp),
                tint = dim.copy(alpha = 0.75f)
            )
            Text(
                "过程",
                style = MaterialTheme.typography.labelLarge,
                color = dim
            )
            Text(
                summary,
                style = MaterialTheme.typography.labelSmall,
                color = dim.copy(alpha = 0.5f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            // 失败是整个过程段里唯一的彩色，聚合行上也要一眼可见
            if (failures > 0) {
                Text(
                    if (failures == 1) "失败" else "$failures 失败",
                    style = MaterialTheme.typography.labelSmall,
                    color = Colors.error
                )
            }
            if (running) {
                CircularProgressIndicator(
                    modifier = Modifier.size(13.dp),
                    strokeWidth = 1.5.dp,
                    color = dim
                )
            }
            val arrowRotation by animateFloatAsState(
                targetValue = if (expanded) 180f else 0f,
                animationSpec = if (reduceMotion) tween(0) else tween(animDuration),
                label = "processGroupArrow"
            )
            Icon(
                Icons.Outlined.ExpandMore,
                contentDescription = if (expanded) "收起过程" else "展开过程",
                modifier = Modifier
                    .size(16.dp)
                    .rotate(arrowRotation),
                tint = dim.copy(alpha = 0.6f)
            )
        }

        // 就地展开为竖线时间线；expand/shrink 让聚合行与正文之间的过渡不生硬
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(animationSpec = foldSpec),
            exit = shrinkVertically(animationSpec = foldSpec)
        ) {
            ActivityFeed {
                items.forEach { (index, part) ->
                    ActivityItem(index, part, totalParts, streaming)
                }
            }
        }
    }
}
