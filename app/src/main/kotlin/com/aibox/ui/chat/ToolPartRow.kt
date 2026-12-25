package com.aibox.ui.chat

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.platform.LocalContext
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
                else -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    // 失败是活动流里唯一的彩色：低饱和红 + "失败"文字，
                    // 一眼定位且与正文/过程严格分层。
                    if (!part.success) {
                        val isDenied = part.output.contains("User declined", ignoreCase = true) ||
                            part.output.contains("用户拒绝") || part.output.contains("用户主动拒绝")
                        Text(
                            if (isDenied) "已跳过" else "失败",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isDenied) dim.copy(alpha = 0.75f) else Colors.error
                        )
                    }
                    Icon(
                        if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        contentDescription = if (expanded) "收起" else "展开",
                        modifier = Modifier.size(16.dp),
                        tint = dim.copy(alpha = 0.6f)
                    )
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
                if (part.args.isNotBlank()) {
                    Text(
                        "参数: ${part.args}",
                        style = MaterialTheme.typography.bodySmall,
                        color = dim.copy(alpha = 0.8f)
                    )
                }
                // note：设备感知卡（坐标→地图、时间→日历）——AIBox 独特设备能力的可视化
                DeviceContextCard(part)

                if (part.images.isNotEmpty()) {
                    ImageThumbGrid(part.images, part.imageCredits)
                }
                if (hits.isNotEmpty()) {
                    SearchHits(hits)
                } else if (part.output.isNotBlank()) {
                    Text(
                        part.output,
                        style = MaterialTheme.typography.bodySmall,
                        color = dim,
                        lineHeight = 18.sp
                    )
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
private fun summarizeArgs(args: String): String {
    if (args.isBlank()) return ""
    val keys = listOf("query", "reason", "url", "text", "action", "path", "content")
    for (k in keys) {
        val m = Regex("\"$k\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(args)
        if (m != null) {
            val v = m.groupValues[1].replace("\\\"", "\"")
            return if (v.length > 36) v.take(36) + "…" else v
        }
    }
    return args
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
