package com.aibox.ui.chat

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.InfiniteRepeatableSpec
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.painterResource
import com.aibox.R
import com.aibox.data.model.MsgPart
import com.aibox.domain.tool.builtin.SearchResultItem
import com.aibox.ui.components.unified.AIBoxSheet
import com.aibox.ui.theme.Colors
import com.aibox.ui.tool.ImageThumbGrid
import com.aibox.ui.tool.SearchHits
import kotlinx.coroutines.delay

private data class TimelineNode(
    val key: String,
    val isThink: Boolean,
    val entries: List<Pair<Int, MsgPart>>,
    val isNarration: Boolean = false
)

private fun cleanThinkText(raw: String): String =
    raw.replace(Regex("</?think[^>]*>", RegexOption.IGNORE_CASE), "").trim()

/**
 * 新助手过程块（L0 折叠摘要 + 图片外露 + L1 单导轨时间线 + L2 详情面板）。
 * 手动展开状态只用稳定块 key 记忆，绝不因 items.size 变化被流式更新重置。
 */
@Composable
internal fun ProcessTimelineBlock(
    items: List<Pair<Int, MsgPart>>,
    isLiveTail: Boolean,
    isLastActivity: Boolean,
    processMode: String,
    reduceMotion: Boolean
) {
    if (items.isEmpty()) return
    val blockKey = remember(items.first().first) { "proc_blk_${items.first().first}" }
    var manualExpanded by remember(blockKey) { mutableStateOf<Boolean?>(null) }
    val nodeExpanded = remember(blockKey) { mutableStateMapOf<String, Boolean>() }
    val fullThinkOpen = remember(blockKey) { mutableStateMapOf<String, Boolean>() }

    val tools = remember(items) { items.filter { it.second.kind == MsgPart.KIND_TOOL } }
    val thinkCount = remember(items) { items.count { it.second.kind == MsgPart.KIND_THINK } }
    val toolCount = tools.size
    val failCount = tools.count { !it.second.success && !it.second.stopped }

    val lastTool = tools.lastOrNull()?.second
    val unrecovered = failCount > 0 && isLastActivity && !isLiveTail && lastTool != null && !lastTool.success
    val running = isLiveTail
    val autoExpanded = when (processMode) {
        "expanded" -> true
        "minimal" -> false
        else -> running || unrecovered
    }
    val expanded = manualExpanded ?: autoExpanded

    // 运行态计时：从过程块首次组合开始计时；完成态仅在「本次会话亲眼看着跑完」或有完整工具耗时数据时显示用时
    val liveStartMs = remember(blockKey) { System.currentTimeMillis() }
    var wasLive by remember(blockKey) { mutableStateOf(false) }
    var observedDoneMs by remember(blockKey) { mutableStateOf(0L) }
    if (isLiveTail) wasLive = true
    LaunchedEffect(isLiveTail, running, unrecovered) {
        if (wasLive && !isLiveTail && observedDoneMs == 0L) {
            val span = System.currentTimeMillis() - liveStartMs
            if (span >= 600L) observedDoneMs = span
        }
    }
    val toolDurationSum = tools.sumOf { it.second.durationMs }
    val completedMs = when {
        observedDoneMs > 0L -> observedDoneMs
        thinkCount == 0 && toolCount > 0 && toolDurationSum > 0L && tools.all { it.second.durationMs > 0L } -> toolDurationSum
        else -> 0L
    }
    val nowTick by produceState(initialValue = System.currentTimeMillis(), running) {
        while (running) {
            delay(1000)
            value = System.currentTimeMillis()
        }
    }
    val runningSec = ((nowTick - liveStartMs).coerceAtLeast(0L) / 1000L).toInt()

    val runningTool = remember(tools, running) { tools.lastOrNull { it.second.running } ?: if (running) tools.lastOrNull() else null }
    val currentAction = if (runningTool != null) {
        val t = runningTool.second
        val arg = summarizeArgs(t.args)
        val verb = processToolVerb(t.toolId)
        if (arg.isNotBlank()) "正在$verb：$arg" else "正在$verb…"
    } else {
        "正在思考…"
    }

    var sheetOpen by remember { mutableStateOf(false) }
    var sheetFocus by remember { mutableStateOf<Int?>(null) }
    val openSheet: (Int?) -> Unit = { focus ->
        sheetFocus = focus
        sheetOpen = true
    }

    val nodes = remember(items) {
        val out = mutableListOf<TimelineNode>()
        items.forEach { entry ->
            val (idx, p) = entry
            if (p.kind == MsgPart.KIND_THINK) {
                val last = out.lastOrNull()
                if (last != null && last.isThink) {
                    out[out.lastIndex] = last.copy(entries = last.entries + entry)
                } else {
                    out.add(TimelineNode("think_$idx", true, listOf(entry)))
                }
            } else if (p.kind == MsgPart.KIND_TOOL) {
                out.add(TimelineNode("tool_$idx", false, listOf(entry)))
            } else if (p.kind == MsgPart.KIND_TEXT) {
                out.add(TimelineNode("narr_$idx", false, listOf(entry), isNarration = true))
            }
        }
        out
    }

    // 图片列表以 images 非空判断（running 期间尚未落盘 images 自然为空）
    val visibleImageTools = remember(tools) { tools.filter { it.second.images.isNotEmpty() && !it.second.running } }

    if (processMode == "minimal") {
        if (unrecovered || visibleImageTools.isNotEmpty()) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (unrecovered) {
                    Row(
                        Modifier.fillMaxWidth().clickable { openSheet(tools.last().first) }.heightIn(min = 44.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            "过程里有 $failCount 次工具执行未成功",
                            fontSize = 12.5.sp,
                            color = Colors.error,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text("查看原因", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                    }
                }
                visibleImageTools.forEach { (idx, part) ->
                    ImageToolGallery(part, onOpenParams = { openSheet(idx) })
                }
            }
        }
        return
    }

    Column(Modifier.fillMaxWidth()) {
        ProcessSummaryRow(
            running = running,
            title = if (running) currentAction else buildDoneSummary(thinkCount, toolCount, completedMs),
            failCount = failCount,
            runningSec = runningSec,
            showRunningSec = running,
            expanded = expanded,
            reduceMotion = reduceMotion,
            onToggle = { manualExpanded = !expanded }
        )

        if (visibleImageTools.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                visibleImageTools.forEach { (idx, part) ->
                    ImageToolGallery(part, onOpenParams = { openSheet(idx) })
                }
            }
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(animationSpec = tween(if (reduceMotion) 0 else 240, easing = com.aibox.ui.theme.MotionSpec.enterEasing)) + fadeIn(animationSpec = tween(if (reduceMotion) 0 else 210, easing = com.aibox.ui.theme.MotionSpec.enterEasing)),
            exit = shrinkVertically(animationSpec = tween(if (reduceMotion) 0 else 210, easing = com.aibox.ui.theme.MotionSpec.enterEasing)) + fadeOut(animationSpec = tween(if (reduceMotion) 0 else 190, easing = com.aibox.ui.theme.MotionSpec.enterEasing))
        ) {
            ProcessRailTimeline(
                nodes = nodes,
                nodeExpanded = nodeExpanded,
                fullThinkOpen = fullThinkOpen,
                isLiveTail = isLiveTail,
                lastPartIsInLastThink = (nodes.lastOrNull()?.entries?.lastOrNull()?.first == items.last().first),
                unrecovered = unrecovered,
                reduceMotion = reduceMotion,
                onOpenSheet = openSheet
            )
        }
    }

    if (sheetOpen) {
        ProcessDetailSheet(
            items = items,
            focusIndex = sheetFocus,
            onDismiss = { sheetOpen = false }
        )
    }
}

private fun buildDoneSummary(thinkCount: Int, toolCount: Int, durationMs: Long): String {
    val secText = if (durationMs >= 1000L) "用时 ${(durationMs + 500L) / 1000L} 秒" else ""
    return when {
        toolCount == 0 -> if (secText.isNotEmpty()) "已思考（$secText）" else "已思考"
        thinkCount > 0 -> "思考与 $toolCount 次工具调用" + if (secText.isNotEmpty()) " · $secText" else ""
        else -> "$toolCount 次工具调用" + if (secText.isNotEmpty()) " · $secText" else ""
    }
}

@Composable
private fun ProcessSummaryRow(
    running: Boolean,
    title: String,
    failCount: Int,
    runningSec: Int,
    showRunningSec: Boolean,
    expanded: Boolean,
    reduceMotion: Boolean,
    onToggle: () -> Unit
) {
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    val rot by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = tween(if (reduceMotion) 0 else 140),
        label = "procChevron"
    )
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onToggle)
            .heightIn(min = 44.dp)
            .padding(horizontal = 2.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(Modifier.width(20.dp), contentAlignment = Alignment.Center) {
            if (running) {
                WarmPulseDots(reduceMotion = reduceMotion, color = processWarmAccent())
            } else {
                Icon(
                    painter = painterResource(id = if (title.startsWith("已思考")) R.drawable.ic_proc_clock else R.drawable.ic_proc_spark),
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                    tint = dim.copy(alpha = 0.72f)
                )
            }
        }
        Text(
            title,
            fontFamily = FontFamily.SansSerif,
            fontSize = 12.8.sp,
            color = dim.copy(alpha = 0.95f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (failCount > 0) {
            Text("$failCount 失败", fontSize = 11.5.sp, color = Colors.error, maxLines = 1)
        }
        if (showRunningSec) {
            Text("${runningSec}s", fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = dim.copy(alpha = 0.6f), maxLines = 1)
        }
        Icon(
            Icons.Outlined.ChevronRight,
            contentDescription = if (expanded) "收起过程" else "展开过程",
            modifier = Modifier.size(15.dp).rotate(rot),
            tint = dim.copy(alpha = 0.5f)
        )
    }
}

/** 暖色三小点（纯思考 / 等待开始时）：减弱动态时静态显示。 */
@Composable
internal fun WarmPulseDots(reduceMotion: Boolean, color: androidx.compose.ui.graphics.Color) {
    if (reduceMotion) {
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
            repeat(3) {
                Box(Modifier.size(4.dp).clip(CircleShape).background(color.copy(alpha = 0.85f)))
            }
        }
        return
    }
    val trans = rememberInfiniteTransition(label = "warmPulse")
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(3) { idx ->
            val a by trans.animateFloat(
                initialValue = 0.3f,
                targetValue = 1f,
                animationSpec = InfiniteRepeatableSpec(
                    animation = keyframes {
                        durationMillis = 1080
                        delayMillis = idx * 160
                        0.3f at 0
                        1f at 240
                        0.3f at 560
                        0.3f at 1080
                    },
                    repeatMode = RepeatMode.Restart
                ),
                label = "warmDot$idx"
            )
            Box(Modifier.size(4.dp).alpha(a).clip(CircleShape).background(color))
        }
    }
}

/** 图片直接外露，参数收进底部详情面板，不把图藏在折叠开关里。 */
@Composable
private fun ImageToolGallery(part: MsgPart, onOpenParams: () -> Unit) {
    val isGen = part.toolId == "generate_image" || part.toolId == "edit_image"
    Column(Modifier.fillMaxWidth()) {
        ImageThumbGrid(
            paths = part.images,
            credits = part.imageCredits,
            large = isGen
        )
        Row(
            Modifier.fillMaxWidth().padding(top = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                "图片 · ${part.images.size} 张",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
            )
            Text(
                "提示词与参数",
                fontSize = 11.5.sp,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickable(onClick = onOpenParams).padding(vertical = 4.dp)
            )
        }
    }
}

/**
 * L1 导轨时间线：不用 IntrinsicSize.Min（避免 LazyRow/表格 SubcomposeLayout 测量崩溃）。
 * 每行外层 Column 用 drawBehind 按自身真实高度画分段竖线：图标处断开、展开正文左侧连续延伸。
 */
@Composable
private fun processWarmAccent(): Color {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val warm = if (isDark) Color(0xFFDC8D72) else Color(0xFFB4593F)
    return lerp(MaterialTheme.colorScheme.primary, warm, 0.55f)
}

@Composable
private fun ProcessRailTimeline(
    nodes: List<TimelineNode>,
    nodeExpanded: MutableMap<String, Boolean>,
    fullThinkOpen: MutableMap<String, Boolean>,
    isLiveTail: Boolean,
    lastPartIsInLastThink: Boolean,
    unrecovered: Boolean,
    reduceMotion: Boolean,
    onOpenSheet: (Int?) -> Unit
) {
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    val isDarkSurface = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val railColor = (if (isDarkSurface) Color(0xFFDABCAE) else Color(0xFF694A3E)).copy(alpha = if (isDarkSurface) 0.25f else 0.26f)
    val accent = processWarmAccent()
    val animMs = if (reduceMotion) 0 else com.aibox.ui.theme.MotionSpec.shortMs

    Column(Modifier.fillMaxWidth().padding(top = 2.dp)) {
        nodes.forEachIndexed { ni, node ->
            val isFirst = ni == 0
            val isLast = ni == nodes.lastIndex
            val nOpen = nodeExpanded[node.key] ?: false
            Column(
                Modifier
                    .fillMaxWidth()
                    .drawBehind {
                        val x = 11.dp.toPx()
                        val sw = 1.dp.toPx()
                        val cy = 20.dp.toPx()
                        val half = (if (node.isNarration) 5.dp else if (node.isThink) 4.dp else 8.dp).toPx()
                        if (!isFirst) {
                            drawLine(railColor, Offset(x, 0f), Offset(x, (cy - half).coerceAtLeast(0f)), sw)
                        }
                        if (!isLast) {
                            drawLine(railColor, Offset(x, cy + half), Offset(x, size.height), sw)
                        }
                    }
            ) {
                if (node.isNarration) {
                    val part = node.entries.first().second
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 40.dp)
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.width(22.dp), contentAlignment = Alignment.Center) {
                            Box(
                                Modifier
                                    .size(width = 6.dp, height = 1.5.dp)
                                    .clip(RoundedCornerShape(1.dp))
                                    .background(dim.copy(alpha = 0.75f))
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        Box(Modifier.weight(1f)) {
                            MarkdownText(
                                text = part.text,
                                color = dim,
                                baseFontSize = 12,
                                lineHeight = 18,
                                choicesEnabled = false,
                                showCaret = false
                            )
                        }
                    }
                } else if (node.isThink) {
                    val firstPart = node.entries.first().second
                    val lastEntry = node.entries.last()
                    val text = remember(node.entries) {
                        node.entries.joinToString("\n\n") { cleanThinkText(it.second.text) }.trim()
                    }
                    val nodeStreaming = isLiveTail && lastPartIsInLastThink && ni == nodes.lastIndex
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 40.dp)
                            .clickable { nodeExpanded[node.key] = !nOpen },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.width(22.dp), contentAlignment = Alignment.Center) {
                            Box(
                                Modifier
                                    .size(if (nodeStreaming) 5.dp else 4.dp)
                                    .clip(CircleShape)
                                    .background(if (nodeStreaming) accent else dim.copy(alpha = 0.5f))
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (nodeStreaming) "正在思考…" else "思考过程",
                            fontSize = 12.8.sp,
                            color = if (nodeStreaming) accent else dim.copy(alpha = 0.95f),
                            maxLines = 1
                        )
                        if (node.entries.size > 1) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "${node.entries.size} 段已合并",
                                fontSize = 11.sp,
                                color = dim.copy(alpha = 0.58f),
                                maxLines = 1
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        ChevronSmall(nOpen, animMs, dim)
                    }
                    AnimatedVisibility(
                        visible = nOpen,
                        enter = expandVertically(animationSpec = tween(animMs)) + fadeIn(animationSpec = tween(animMs)),
                        exit = shrinkVertically(animationSpec = tween(animMs)) + fadeOut(animationSpec = tween(animMs))
                    ) {
                        Column(Modifier.fillMaxWidth().padding(start = 28.dp, end = 4.dp, bottom = 10.dp)) {
                            val openAll = fullThinkOpen[node.key] == true
                            val tooLong = text.length > 320
                            val clamped = tooLong && !openAll
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(if (clamped) Modifier.height(216.dp).clipToBounds() else Modifier)
                            ) {
                                Column(
                                    modifier = if (clamped) Modifier.fillMaxWidth().verticalScroll(rememberScrollState()) else Modifier
                                ) {
                                    MarkdownText(
                                        text = text.ifBlank { firstPart.text },
                                        color = dim,
                                        baseFontSize = 13,
                                        lineHeight = 20,
                                        choicesEnabled = false,
                                        showCaret = false
                                    )
                                }
                                if (clamped) {
                                    Box(
                                        Modifier
                                            .align(Alignment.BottomCenter)
                                            .fillMaxWidth()
                                            .height(36.dp)
                                            .background(
                                                Brush.verticalGradient(
                                                    listOf(Color.Transparent, MaterialTheme.colorScheme.surface)
                                                )
                                            )
                                    )
                                }
                            }
                            if (tooLong) {
                                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                    Text(
                                        if (openAll) "收起思考正文" else "展开这段思考全文",
                                        fontSize = 12.sp,
                                        color = accent,
                                        modifier = Modifier.clickable { fullThinkOpen[node.key] = !openAll }.padding(vertical = 6.dp)
                                    )
                                    Text(
                                        "详情面板阅读",
                                        fontSize = 12.sp,
                                        color = dim,
                                        modifier = Modifier.clickable { onOpenSheet(node.entries.first().first) }.padding(vertical = 6.dp)
                                    )
                                }
                            }
                        }
                    }
                } else {
                    val part = node.entries.first().second
                    val iconRes = processToolIconRes(part.toolId)
                    val summary = summarizeArgs(part.args)
                    val verb = processToolVerb(part.toolId)
                    val isFailDefaultOpen = unrecovered && !part.success && !part.stopped && !nodeExpanded.containsKey(node.key)
                    val effectiveOpen = if (isFailDefaultOpen) true else nOpen

                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 40.dp)
                            .clickable { nodeExpanded[node.key] = !effectiveOpen },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(Modifier.width(22.dp), contentAlignment = Alignment.Center) {
                            Icon(
                                painter = painterResource(id = iconRes),
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                                tint = when {
                                    part.running -> accent
                                    !part.success && !part.stopped -> Colors.error
                                    else -> dim.copy(alpha = 0.8f)
                                }
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (part.running) "正在$verb" else verb,
                            fontSize = 12.8.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (summary.isNotBlank()) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                summary,
                                fontSize = 12.sp,
                                fontFamily = if (part.toolId in setOf("linux_exec", "shell", "file_read", "file_write")) FontFamily.Monospace else FontFamily.SansSerif,
                                color = dim.copy(alpha = 0.68f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        } else {
                            Spacer(Modifier.weight(1f))
                        }
                        when {
                            part.running -> CircularProgressIndicator(
                                modifier = Modifier.size(12.dp),
                                strokeWidth = 1.2.dp,
                                color = accent
                            )
                            part.stopped -> Text("已停止", fontSize = 11.5.sp, color = dim, maxLines = 1)
                            !part.success -> Text("失败", fontSize = 11.5.sp, color = Colors.error, maxLines = 1)
                        }
                        if (!effectiveOpen && part.hits.isNotEmpty()) {
                            OverlappingSiteBadges(part.hits)
                            Spacer(Modifier.width(6.dp))
                        }
                        Spacer(Modifier.width(6.dp))
                        ChevronSmall(effectiveOpen, animMs, dim)
                    }

                    AnimatedVisibility(
                        visible = effectiveOpen,
                        enter = expandVertically(animationSpec = tween(animMs)) + fadeIn(animationSpec = tween(animMs)),
                        exit = shrinkVertically(animationSpec = tween(animMs)) + fadeOut(animationSpec = tween(animMs))
                    ) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .padding(start = 28.dp, end = 4.dp, bottom = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (part.hits.isNotEmpty() && !part.running) {
                                CompactSearchInline(part = part, onOpenAll = { onOpenSheet(node.entries.first().first) })
                            } else if (part.images.isEmpty() || part.output.isNotBlank() || summarizeArgs(part.args).isNotBlank()) {
                                // 图片已在外层直接展示，这里只展示结构化输出与参数
                                ToolBody(part = part, dim = dim)
                            }
                        }
                    }
                }
            }
        }

        // 导轨末尾的轻量「完整过程详情」入口（对齐正文 x=30dp）
        Row(
            Modifier
                .fillMaxWidth()
                .height(38.dp)
                .clickable { onOpenSheet(null) },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Spacer(Modifier.width(28.dp))
            Text("完整过程详情", fontSize = 11.8.sp, color = dim.copy(alpha = 0.78f))
            Spacer(Modifier.width(3.dp))
            Icon(
                Icons.Outlined.ChevronRight,
                contentDescription = null,
                modifier = Modifier.size(13.dp),
                tint = dim.copy(alpha = 0.55f)
            )
        }
    }
}

@Composable
private fun ChevronSmall(open: Boolean, animMs: Int, dim: androidx.compose.ui.graphics.Color) {
    val rot by animateFloatAsState(
        targetValue = if (open) 90f else 0f,
        animationSpec = tween(animMs),
        label = "nodeChevron"
    )
    Icon(
        Icons.Outlined.ChevronRight,
        contentDescription = if (open) "收起" else "展开",
        modifier = Modifier.size(15.dp).rotate(rot),
        tint = dim.copy(alpha = 0.5f)
    )
}

@Composable
private fun OverlappingSiteBadges(hits: List<com.aibox.data.model.ToolHit>) {
    val domains = hits.map { domainOf(it.url) }.distinct().take(3)
    if (domains.isEmpty()) return
    val totalWidth = 15 + 11 * (domains.size - 1)
    Box(Modifier.width(totalWidth.dp)) {
        domains.forEachIndexed { idx, dom ->
            Box(
                Modifier
                    .offset(x = (idx * 11).dp)
                    .zIndex((domains.size - idx).toFloat())
                    .size(15.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    dom.firstOrNull()?.uppercaseChar()?.toString() ?: "W",
                    fontSize = 9.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }
}

private fun domainOf(url: String): String {
    return runCatching {
        android.net.Uri.parse(url).host?.removePrefix("www.") ?: url
    }.getOrDefault(url)
}

/** 行内搜索结果：站点首字小方标 + 单行标题/域名，最多 5 条，其余进详情面板。 */
@Composable
private fun CompactSearchInline(part: MsgPart, onOpenAll: () -> Unit) {
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    val uriHandler = LocalUriHandler.current
    val hits = part.hits
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        hits.take(5).forEach { h ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { runCatching { uriHandler.openUri(h.url) } }
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    h.title.ifBlank { h.url },
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    domainOf(h.url),
                    fontSize = 11.sp,
                    color = dim.copy(alpha = 0.65f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 116.dp)
                )
            }
        }
        Text(
            "查看全部 ${hits.size} 条摘要",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.clickable(onClick = onOpenAll).padding(vertical = 5.dp)
        )
    }
}

/** L2 底部详情面板：统一 AIBoxSheet，支持过滤、复制、定位到指定步骤，复用 ToolBody。 */
@Composable
private fun ProcessDetailSheet(
    items: List<Pair<Int, MsgPart>>,
    focusIndex: Int?,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var filter by remember { mutableStateOf("all") }
    val listState = rememberLazyListState()
    val filtered = remember(items, filter) {
        items.filter { (_, p) ->
            when (filter) {
                "tool" -> p.kind == MsgPart.KIND_TOOL
                "think" -> p.kind == MsgPart.KIND_THINK
                else -> p.kind == MsgPart.KIND_THINK || p.kind == MsgPart.KIND_TOOL
            }
        }
    }

    LaunchedEffect(focusIndex, filter) {
        if (focusIndex != null) {
            val pos = filtered.indexOfFirst { it.first == focusIndex }
            if (pos >= 0) {
                delay(80)
                listState.scrollToItem(pos)
            }
        }
    }

    AIBoxSheet(
        onDismiss = onDismiss,
        title = "过程详情",
        actions = {
            IconButton(onClick = onDismiss) {
                Icon(Icons.Outlined.Close, contentDescription = "关闭", modifier = Modifier.size(20.dp))
            }
        }
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                listOf("all" to "全部", "tool" to "只看工具", "think" to "只看思考").forEach { (key, label) ->
                    val selected = filter == key
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.clickable { filter = key }.padding(top = 4.dp)
                    ) {
                        Text(
                            label,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(8.dp))
                        Box(
                            Modifier
                                .width(22.dp)
                                .height(2.dp)
                                .background(if (selected) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.Transparent)
                        )
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().heightIn(max = 540.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 36.dp)
            ) {
                itemsIndexed(filtered, key = { _, pair -> pair.first }) { _, pair ->
                    val (origIndex, part) = pair
                    SheetItem(
                        part = part,
                        onCopy = { txt ->
                            if (txt.isNotBlank()) {
                                clipboard.setText(AnnotatedString(txt))
                                Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
                            }
                        },
                        isFocused = focusIndex == origIndex
                    )
                }
            }
        }
    }
}

@Composable
private fun SheetItem(part: MsgPart, onCopy: (String) -> Unit, isFocused: Boolean) {
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    var copied by remember(part) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1400)
            copied = false
        }
    }
    val bg = if (isFocused) MaterialTheme.colorScheme.primary.copy(alpha = 0.06f) else androidx.compose.ui.graphics.Color.Transparent

    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .padding(if (isFocused) 8.dp else 0.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (part.kind == MsgPart.KIND_THINK) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(4.dp).clip(CircleShape).background(dim.copy(alpha = 0.6f)))
                Text("思考过程", fontSize = 12.5.sp, fontWeight = FontWeight.Medium, color = dim, modifier = Modifier.weight(1f))
                IconButton(
                    onClick = {
                        onCopy(part.text)
                        copied = true
                    },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                        contentDescription = "复制思考",
                        modifier = Modifier.size(15.dp),
                        tint = dim
                    )
                }
            }
            MarkdownText(
                text = cleanThinkText(part.text),
                color = MaterialTheme.colorScheme.onSurface,
                baseFontSize = 14,
                lineHeight = 23,
                choicesEnabled = false,
                showCaret = false
            )
        } else if (part.kind == MsgPart.KIND_TOOL) {
            val arg = summarizeArgs(part.args)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(painter = painterResource(id = processToolIconRes(part.toolId)), contentDescription = null, modifier = Modifier.size(16.dp), tint = dim)
                Text(
                    processToolVerb(part.toolId) + if (arg.isNotBlank()) " · $arg" else "",
                    fontSize = 12.8.sp,
                    fontWeight = FontWeight.Medium,
                    color = dim,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = {
                        onCopy(part.output.ifBlank { part.args })
                        copied = true
                    },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                        contentDescription = "复制结果",
                        modifier = Modifier.size(15.dp),
                        tint = dim
                    )
                }
            }
            if (part.images.isNotEmpty()) {
                ImageThumbGrid(part.images, part.imageCredits, large = part.toolId == "generate_image" || part.toolId == "edit_image")
            }
            if (part.hits.isNotEmpty()) {
                val hits = part.hits.map { SearchResultItem(it.title, it.url, it.snippet) }
                SearchHits(hits)
            } else {
                ToolBody(part = part, dim = dim)
            }
        }
    }
}

/** 消息刚发出还没收到任何段时的统一运行态行：取代原先另一套 8dp 弹跳点「正在生成」。 */
@Composable
internal fun ProcessIdleThinkingRow(reduceMotion: Boolean, docStyle: Boolean = true) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = if (docStyle) 0.dp else 4.dp, vertical = 4.dp)
            .heightIn(min = 40.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        WarmPulseDots(reduceMotion = reduceMotion, color = MaterialTheme.colorScheme.primary)
        Text(
            "正在思考…",
            fontSize = 12.8.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.9f)
        )
    }
}
