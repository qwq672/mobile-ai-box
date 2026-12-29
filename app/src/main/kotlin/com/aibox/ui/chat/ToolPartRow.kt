package com.aibox.ui.chat

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.Schedule
import com.aibox.ui.theme.squircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aibox.data.model.MsgPart
import com.aibox.domain.tool.builtin.SearchResultItem
import com.aibox.ui.theme.Colors
import com.aibox.ui.tool.ImageThumbGrid
import com.aibox.ui.tool.SearchHits
import com.aibox.ui.tool.toolIcon

/**
 * 消息时间线里的工具调用行。
 *
 * 与 [com.aibox.ui.tool.ToolInvocationBubble] 同一视觉语言：图标 + 暗色文字，
 * 点开看参数 / 搜索结果 / 输出。搜索结果默认也在折叠区里，避免长输出打断正文。
 */
@Composable
fun ToolPartRow(part: MsgPart) {
    // 有图时默认展开：之前图在折叠区里、默认收起，等于"搜到了但没显示出来"。
    // 图片是最直观的结果，默认可见；纯文本工具结果仍保持收起，不打断正文。
    var expanded by remember(part.toolName, part.output, part.images) {
        mutableStateOf(part.images.isNotEmpty())
    }
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    val hits = remember(part.hits) {
        part.hits.map { SearchResultItem(it.title, it.url, it.snippet) }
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
                toolIcon(part.toolId),
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = dim.copy(alpha = 0.75f)
            )
            Text(
                part.toolName.ifBlank { part.toolId },
                style = MaterialTheme.typography.labelLarge,
                color = dim,
                maxLines = 1
            )
            Text(
                summarizeArgs(part.args),
                style = MaterialTheme.typography.labelSmall,
                color = dim.copy(alpha = 0.5f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            when {
                part.running -> CircularProgressIndicator(
                    modifier = Modifier.size(13.dp),
                    strokeWidth = 1.5.dp,
                    color = dim
                )
                else -> {
                    // 去逐行下拉箭头：仅保留失败/跳过状态文字，点击整行即可展开收起
                    if (!part.success) {
                        val isDenied = part.output.contains("User declined", ignoreCase = true) ||
                            part.output.contains("用户拒绝") || part.output.contains("用户主动拒绝")
                        Text(
                            if (isDenied) "已跳过" else "失败",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isDenied) dim.copy(alpha = 0.75f) else Colors.error
                        )
                    }
                }
            }
        }

        if (expanded) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 24.dp, bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val argSummary = summarizeArgs(part.args)
                if (argSummary.isNotBlank()) {
                    Text(
                        "参数：$argSummary",
                        style = MaterialTheme.typography.bodySmall,
                        color = dim.copy(alpha = 0.8f)
                    )
                }
                // note：设备感知卡（坐标→地图、时间→日历）——AIBox 独特设备能力的可视化
                DeviceContextCard(part)

                if (part.images.isNotEmpty()) {
                    ImageThumbGrid(part.images, part.imageCredits, large = part.toolId == "generate_image" || part.toolId == "edit_image")
                }
                if (hits.isNotEmpty()) {
                    SearchHits(hits)
                } else if (part.output.isNotBlank()) {
                    ToolBody(part, dim)
                }
            }
        }
    }
}

/**
 * 行内参数摘要：不再把截断 JSON 直接挂在行内（乱的主要来源），
 * 只提取最常见关键参数的值（query / reason / url / text 等），完整 JSON 留在展开区。
 * 无匹配时回退原文（保持兼容非 JSON 参数）。
 */
internal fun summarizeArgs(args: String): String {
    val trimmed = args.trim()
    if (trimmed.isBlank()) return ""
    if (trimmed.startsWith("{")) {
        return runCatching {
            val obj = org.json.JSONObject(trimmed)
            // format 参数人性化：日期时间工具不再裸露 {"format": "yyyy-MM-dd HH:mm:ss"}
            val fmt = obj.optString("format", "")
            if (fmt.isNotBlank()) {
                return@runCatching if (fmt.contains("HH") || fmt.contains("mm")) "当前日期与时间" else "当前日期"
            }
            val keys = listOf(
                "command", "cmd", "query", "keyword", "q", "location", "address", "city", "url",
                "path", "name", "action", "reason", "text", "content", "old_string"
            )
            for (k in keys) {
                val v = obj.optString(k, "")
                if (v.isNotBlank()) {
                    // 命令 / 代码片段只取首行，避免多行 shell 把行内摘要撑成一片
                    val oneLine = v.lineSequence().firstOrNull()?.trim().orEmpty().ifBlank { v }
                    return@runCatching if (oneLine.length > 48) oneLine.take(48) + "…" else oneLine
                }
            }
            val lat = obj.optDouble("lat", Double.NaN).let {
                if (it.isNaN()) obj.optDouble("latitude", Double.NaN) else it
            }
            val lon = obj.optDouble("lon", Double.NaN).let {
                if (it.isNaN()) obj.optDouble("lng", Double.NaN) else it
            }
            if (!lat.isNaN() && !lon.isNaN()) return@runCatching "%.2f, %.2f".format(lat, lon)
            // 无已知键时绝不回退裸露原始 JSON
            ""
        }.getOrDefault("")
    }
    if (trimmed.startsWith("[")) return ""
    return if (trimmed.length <= 32) trimmed else trimmed.take(32) + "…"
}

/**
 * 设备感知卡：把设备类工具的结果做成可操作的轻卡（Agent 愿景 §3）。
 * - GPS：显示坐标 + "在地图打开"（高德 URI，线性图标、弱化灰阶）
 * - 日期时间：显示时间摘要
 * 用 output 文本解析，不改消息数据链路；无匹配则不显示。
 */
@Composable
private fun DeviceContextCard(part: MsgPart) {
    val context = LocalContext.current
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    if (part.toolId.contains("gps", ignoreCase = true) ||
        part.toolId.contains("location", ignoreCase = true)
    ) {
        // 从 "GCJ-02（国内地图）：lat, lon" 提取坐标
        val regex = Regex("""GCJ-02[^：:]*[：:]\s*(-?\d+\.\d+)\s*,\s*(-?\d+\.\d+)""")
        val m = regex.find(part.output)
        if (m != null) {
            val lat = m.groupValues[1]
            val lon = m.groupValues[2]
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(
                        MaterialTheme.colorScheme.surfaceContainerLow,
                        squircleShape(10.dp)
                    )
                    .clickable {
                        runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lon?q=$lat,$lon"))
                            )
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Outlined.Map, contentDescription = null, modifier = Modifier.size(16.dp), tint = dim)
                Column(Modifier.weight(1f)) {
                    Text("当前位置", style = MaterialTheme.typography.labelLarge, color = dim)
                    Text("$lat, $lon", style = MaterialTheme.typography.labelSmall, color = dim.copy(alpha = 0.7f))
                }
                Text("在地图打开", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
            androidx.compose.foundation.layout.Spacer(Modifier.size(2.dp))
        }
    } else if (part.toolId.contains("date", ignoreCase = true) ||
        part.toolId.contains("time", ignoreCase = true)
    ) {
        val firstLine = part.output.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
        if (firstLine.isNotBlank()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(
                        MaterialTheme.colorScheme.surfaceContainerLow,
                        squircleShape(10.dp)
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Outlined.Schedule, contentDescription = null, modifier = Modifier.size(16.dp), tint = dim)
                Text(
                    firstLine,
                    style = MaterialTheme.typography.labelMedium,
                    color = dim,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            androidx.compose.foundation.layout.Spacer(Modifier.size(2.dp))
        }
    }
}


// ---------------------------------------------------------------------------
// 工具结果详情渲染（按 toolId 分流）
//
// 之前展开区只有一个 `Text(part.output)`：命令行、stdout、退出码全糊在一坨灰字里，
// 修改文件只看到「写入完成」四个字。这里按工具分流出可读结构：
//   linux_exec → 命令块 + 退出码 chip + stdout/stderr 分段（各自折叠）
//   file_write → 路径/模式/字节 chip + 内容预览
//   file_read  → 路径/大小 chip + 带行号等宽正文
//   url_reader → URL + 字数
//   其它       → key-value 网格兜底
// ---------------------------------------------------------------------------

@Composable
internal fun ToolBody(part: MsgPart, dim: Color) {
    when (part.toolId) {
        "linux_exec", "shell" -> ExecBody(part, dim)
        "file_write" -> FileWriteBody(part, dim)
        "file_read" -> FileReadBody(part, dim)
        "url_reader" -> UrlReaderBody(part, dim)
        else -> GenericBody(part, dim)
    }
}

/** 小圆角标签：退出码 / 模式 / 字节数之类。 */
@Composable
internal fun ToolChip(text: String, tint: Color, bg: Color) {
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = tint,
        fontFamily = FontFamily.Monospace,
        modifier = Modifier
            .background(bg, RoundedCornerShape(8.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    )
}

/** 等宽代码块：可横向滚动，超长折叠（默认最多 [maxLines] 行）。 */
@Composable
private fun MonoBlock(
    text: String,
    dim: Color,
    maxLines: Int = 7,
    isError: Boolean = false
) {
    var expandedBlock by remember(text) { mutableStateOf(false) }
    val lines = remember(text) { text.trimEnd().split("\n") }
    val shown = if (expandedBlock || lines.size <= maxLines) lines else lines.take(maxLines)
    val bodyColor = if (isError) Colors.error else dim
    Column(
        Modifier
            .fillMaxWidth()
            .background(
                MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.7f),
                RoundedCornerShape(10.dp)
            )
            .padding(horizontal = 9.dp, vertical = 7.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp)
    ) {
        Column(Modifier.horizontalScroll(rememberScrollState())) {
            shown.forEach { line ->
                Text(
                    line,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = bodyColor,
                    lineHeight = 17.sp,
                    softWrap = false
                )
            }
        }
        if (lines.size > maxLines) {
            Text(
                if (expandedBlock) "收起" else "展开全部 ${lines.size} 行",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickable { expandedBlock = !expandedBlock }
            )
        }
    }
}

@Composable
private fun ExecBody(part: MsgPart, dim: Color) {
    // 输出头：[运行环境] Debian 12（proot）  [退出码] 0  [耗时] 606ms
    val headerRe = remember { Regex("""\[运行环境\]\s*(.*?)\s+\[退出码\]\s*(-?\d+)\s+\[耗时\]\s*(\d+)ms""") }
    val head = remember(part.output) { headerRe.find(part.output) }
    val env = head?.groupValues?.getOrNull(1)?.trim().orEmpty()
    val exitCode = head?.groupValues?.getOrNull(2)?.toIntOrNull()
    val elapsedMs = head?.groupValues?.getOrNull(3)?.toLongOrNull()
    val rest = remember(part.output) {
        if (head != null) part.output.substring(head.range.last + 1).trimStart('\n', ' ') else part.output
    }
    val timedOut = rest.contains("[超时已强制终止]")
    val cleaned = rest.replace("[超时已强制终止]", "").trim()
    val stderrIdx = cleaned.indexOf("[stderr]")
    val stdout = if (stderrIdx >= 0) cleaned.substring(0, stderrIdx).trim() else cleaned
    val stderr = if (stderrIdx >= 0) cleaned.substring(stderrIdx + 8).trim() else ""
    val args = remember(part.args) { parseArgsObject(part.args) }
    val command = args?.optString("command", "").orEmpty().ifBlank { args?.optString("cmd", "").orEmpty() }
    val cwd = args?.optString("cwd", "").orEmpty()

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (command.isNotBlank()) {
            MonoBlock("$ $command", dim, maxLines = 4)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (exitCode != null) {
                val ok = exitCode == 0
                ToolChip(
                    if (ok) "exit 0" else "exit $exitCode",
                    if (ok) MaterialTheme.colorScheme.primary else Colors.error,
                    (if (ok) MaterialTheme.colorScheme.primary else Colors.error).copy(alpha = 0.12f)
                )
            }
            if (elapsedMs != null) ToolChip("${elapsedMs}ms", dim, dim.copy(alpha = 0.10f))
            if (env.isNotBlank()) ToolChip(env, dim, dim.copy(alpha = 0.10f))
            if (timedOut) ToolChip("超时终止", Colors.error, Colors.error.copy(alpha = 0.12f))
        }
        if (cwd.isNotBlank()) {
            Text("cwd: $cwd", style = MaterialTheme.typography.labelSmall, color = dim.copy(alpha = 0.7f), fontFamily = FontFamily.Monospace)
        }
        if (stdout.isNotBlank()) {
            val outLines = stdout.split("\n").size
            Text("stdout ($outLines 行)", style = MaterialTheme.typography.labelSmall, color = dim.copy(alpha = 0.75f))
            MonoBlock(stdout, dim)
        }
        if (stderr.isNotBlank()) {
            Text("stderr", style = MaterialTheme.typography.labelSmall, color = Colors.error)
            MonoBlock(stderr, dim, isError = true)
        }
        if (stdout.isBlank() && stderr.isBlank() && command.isBlank()) {
            MonoBlock(part.output, dim)
        }
    }
}

@Composable
private fun FileWriteBody(part: MsgPart, dim: Color) {
    val args = remember(part.args) { parseArgsObject(part.args) }
    val path = args?.optString("path", "").orEmpty().ifBlank { firstLineValue(part.output, "写入完成") }
    val mode = args?.optString("mode", "").orEmpty().ifBlank { firstLineValue(part.output, "模式") }
    val bytes = firstLineValue(part.output, "写入字节数")
    val content = args?.optString("content", "").orEmpty()
    val oldStr = args?.optString("old_string", "").orEmpty()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (mode.isNotBlank()) ToolChip(mode, dim, dim.copy(alpha = 0.10f))
            if (bytes.isNotBlank()) ToolChip("$bytes 字节", dim, dim.copy(alpha = 0.10f))
            if (oldStr.isNotBlank()) ToolChip("局部编辑", MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
        }
        if (path.isNotBlank()) {
            Text(path, style = MaterialTheme.typography.labelSmall, color = dim.copy(alpha = 0.85f), fontFamily = FontFamily.Monospace)
        }
        if (oldStr.isNotBlank()) {
            Text("- 旧片段", style = MaterialTheme.typography.labelSmall, color = Colors.error)
            MonoBlock(oldStr, dim, maxLines = 7, isError = true)
        }
        if (content.isNotBlank()) {
            Text(
                if (oldStr.isNotBlank()) "+ 新内容" else "+ 写入内容",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
            MonoBlock(content, dim, maxLines = 14)
        }
    }
}

@Composable
private fun FileReadBody(part: MsgPart, dim: Color) {
    val args = remember(part.args) { parseArgsObject(part.args) }
    val path = args?.optString("path", "").orEmpty().ifBlank { firstLineValue(part.output, "文件") }
    val size = firstLineValue(part.output, "大小")
    // 正文在头部若干元信息行之后
    val body = remember(part.output) {
        val lines = part.output.split("\n")
        val idx = lines.indexOfFirst { it.startsWith("文件:") }
        if (idx >= 0) {
            var i = idx + 1
            while (i < lines.size && (lines[i].startsWith("大小:") || lines[i].startsWith("(已截断") || lines[i].isBlank())) i++
            lines.drop(i).joinToString("\n")
        } else part.output
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (size.isNotBlank()) ToolChip(size, dim, dim.copy(alpha = 0.10f))
            val truncated = part.output.contains("(已截断")
            if (truncated) ToolChip("已截断", Colors.error, Colors.error.copy(alpha = 0.12f))
        }
        if (path.isNotBlank()) {
            Text(path, style = MaterialTheme.typography.labelSmall, color = dim.copy(alpha = 0.85f), fontFamily = FontFamily.Monospace)
        }
        if (body.isNotBlank()) MonoBlock(body, dim, maxLines = 16)
    }
}

@Composable
private fun UrlReaderBody(part: MsgPart, dim: Color) {
    val args = remember(part.args) { parseArgsObject(part.args) }
    val url = args?.optString("url", "").orEmpty()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            ToolChip("${part.output.length} 字", dim, dim.copy(alpha = 0.10f))
        }
        if (url.isNotBlank()) {
            Text(url, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, fontFamily = FontFamily.Monospace, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        MonoBlock(part.output, dim, maxLines = 12)
    }
}

@Composable
private fun GenericBody(part: MsgPart, dim: Color) {
    val args = remember(part.args) { parseArgsObject(part.args) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (args != null && args.length() > 0) {
            val keys = args.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = args.optString(k, "").lineSequence().firstOrNull().orEmpty()
                if (v.isBlank()) continue
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(k, style = MaterialTheme.typography.labelSmall, color = dim.copy(alpha = 0.6f), fontFamily = FontFamily.Monospace)
                    Text(
                        if (v.length > 120) v.take(120) + "…" else v,
                        style = MaterialTheme.typography.bodySmall,
                        color = dim,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
        if (part.output.isNotBlank()) MonoBlock(part.output, dim, maxLines = 10)
    }
}

/** 解析工具入参 JSON（失败返回 null，绝不抛）。 */
private fun parseArgsObject(args: String): org.json.JSONObject? {
    val t = args.trim()
    if (!t.startsWith("{")) return null
    return runCatching { org.json.JSONObject(t) }.getOrNull()
}

/** 从输出里取 "键: 值" 行的值。 */
private fun firstLineValue(output: String, key: String): String {
    val line = output.lineSequence().firstOrNull { it.trimStart().startsWith(key) } ?: return ""
    return line.substringAfter(':', "").substringAfter('：', "").trim()
}
