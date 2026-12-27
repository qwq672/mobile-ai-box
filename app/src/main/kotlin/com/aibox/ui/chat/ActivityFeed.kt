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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aibox.data.model.MsgPart
import com.aibox.ui.components.unified.AIBoxSheet
import com.aibox.ui.theme.Colors
import com.aibox.ui.tool.ImageThumbGrid

/**
 * 助手消息「活动流」容器：把连续的思维过程 / 工具调用合并成一条左侧细竖线时间线。
 * 正文在竖线外正常字级字色，失败用低饱和信号色外露。
 */
@Composable
fun ActivityFeed(content: @Composable ColumnScope.() -> Unit) {
    val lineColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
    Column(
        Modifier
            .fillMaxWidth()
            // 竖线用 drawBehind 画在容器自身上，不能用 Row + height(IntrinsicSize.Min) + fillMaxHeight：
            // 后者会向子项索取 intrinsic 测量，而工具卡里的 ImageThumbGrid（LazyRow）和正文里的表格
            // （BoxWithConstraints）都是 SubcomposeLayout，被 intrinsic 测量时直接抛异常闪退。
            .drawBehind {
                val stroke = 1.dp.toPx()
                val inset = 5.dp.toPx()
                drawLine(
                    color = lineColor,
                    start = Offset(stroke / 2f, inset),
                    end = Offset(stroke / 2f, (size.height - inset).coerceAtLeast(inset)),
                    strokeWidth = stroke
                )
            }
            .padding(start = 11.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        content()
    }
}

/**
 * 过程聚合行（主列表极简 + Sheet 看完整详情）：
 * - 主列表只留一行浅灰小字：`已思考 · N 个工具`；右侧独立的「详情」打开底部弹层阅读完整思考；
 * - 点击聚合行就地展开精简时间线：思考只显示统一「思考过程」短标签（不刷英文 CoT 碎片、无逐行箭头），
 *   工具行显示中文可读参数摘要（不露原始 JSON）。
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
    var sheetOpen by remember { mutableStateOf(false) }

    val thinks = items.count { it.second.kind == MsgPart.KIND_THINK }
    val tools = items.count { it.second.kind == MsgPart.KIND_TOOL }
    val failures = items.count { it.second.kind == MsgPart.KIND_TOOL && !it.second.success }
    val running = items.any { it.second.running }

    val summary = when {
        running -> "正在思考与执行工具…"
        thinks > 0 && tools > 0 -> "已思考 · $tools 个工具"
        thinks > 0 -> "已完成思考"
        tools > 0 -> "调用了 $tools 个工具"
        else -> "过程"
    }
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    val foldSpec: FiniteAnimationSpec<IntSize> = if (reduceMotion) {
        tween(0)
    } else {
        spring(dampingRatio = 0.88f, stiffness = Spring.StiffnessMediumLow)
    }

    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                Icons.Outlined.Psychology,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = dim.copy(alpha = 0.65f)
            )
            Text(
                summary,
                fontFamily = FontFamily.SansSerif,
                fontSize = 12.5.sp,
                color = dim.copy(alpha = 0.85f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (failures > 0) {
                Text(
                    if (failures == 1) "· 1 失败" else "· $failures 失败",
                    fontFamily = FontFamily.SansSerif,
                    fontSize = 11.5.sp,
                    color = Colors.error
                )
            }
            if (running) {
                CircularProgressIndicator(
                    modifier = Modifier.size(12.dp),
                    strokeWidth = 1.2.dp,
                    color = dim
                )
            }
            Spacer(Modifier.weight(1f))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { sheetOpen = true }
                    .padding(horizontal = 6.dp, vertical = 4.dp)
            ) {
                Text(
                    "详情",
                    fontFamily = FontFamily.SansSerif,
                    fontSize = 12.sp,
                    color = dim
                )
            }
            val arrowRotation by animateFloatAsState(
                targetValue = if (expanded) 90f else 0f,
                animationSpec = if (reduceMotion) tween(0) else tween(200),
                label = "processGroupChevron"
            )
            Icon(
                Icons.Outlined.ChevronRight,
                contentDescription = if (expanded) "收起过程" else "展开过程",
                modifier = Modifier
                    .size(16.dp)
                    .rotate(arrowRotation),
                tint = dim.copy(alpha = 0.5f)
            )
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(animationSpec = foldSpec),
            exit = shrinkVertically(animationSpec = foldSpec)
        ) {
            ActivityFeed {
                items.forEach { (_, part) ->
                    if (part.kind == MsgPart.KIND_THINK) {
                        if (part.text.isNotBlank()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { sheetOpen = true }
                                    .padding(vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    Modifier
                                        .size(4.dp)
                                        .clip(CircleShape)
                                        .background(dim.copy(alpha = 0.45f))
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    "思考过程",
                                    fontFamily = FontFamily.SansSerif,
                                    fontSize = 12.5.sp,
                                    color = dim.copy(alpha = 0.85f)
                                )
                            }
                        }
                    } else {
                        ToolPartRow(part)
                    }
                }
            }
        }
    }

    if (sheetOpen) {
        ProcessDetailSheet(
            items = items,
            onDismiss = { sheetOpen = false }
        )
    }
}

private fun cleanThinkForDisplay(raw: String): String =
    raw.replace(Regex("</?think[^>]*>", RegexOption.IGNORE_CASE), "").trim()

/**
 * 完整过程底部弹层：宽松时间线 + 中文小标题 + 整段正常排版正文（学 TRAE / Kimi 详情弹层），
 * 避免在主聊天流里挤看推理碎片。
 */
@Composable
private fun ProcessDetailSheet(
    items: List<Pair<Int, MsgPart>>,
    onDismiss: () -> Unit
) {
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    var thinkNo = 0
    AIBoxSheet(
        onDismiss = onDismiss,
        title = "过程详情",
        actions = {
            IconButton(onClick = onDismiss) {
                Icon(Icons.Outlined.Close, contentDescription = "关闭", modifier = Modifier.size(20.dp))
            }
        }
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 520.dp)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            items.forEach { (_, part) ->
                if (part.kind == MsgPart.KIND_THINK) {
                    val body = cleanThinkForDisplay(part.text)
                    if (body.isNotBlank()) {
                        thinkNo++
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                "思考 $thinkNo",
                                fontFamily = FontFamily.SansSerif,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = dim
                            )
                            MarkdownText(
                                text = body,
                                baseFontSize = 14,
                                lineHeight = 23,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                } else {
                    val argSummary = summarizeArgs(part.args)
                    val title = buildString {
                        append(part.toolName.ifBlank { part.toolId })
                        if (argSummary.isNotBlank()) append(" · $argSummary")
                    }
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            title,
                            fontFamily = FontFamily.SansSerif,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = dim
                        )
                        if (part.images.isNotEmpty()) {
                            ImageThumbGrid(part.images, part.imageCredits, large = part.toolId == "generate_image" || part.toolId == "edit_image")
                        }
                        if (part.output.isNotBlank()) {
                            SelectionContainer {
                                Text(
                                    part.output,
                                    fontFamily = FontFamily.SansSerif,
                                    fontSize = 13.5.sp,
                                    lineHeight = 21.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
