package com.aibox.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aibox.ui.theme.Colors
import com.aibox.ui.theme.DesignTokens

/**
 * 统一模型卡：待下载 / 云端供应商 / 本地模型三类共用同一骨架。
 *
 * 设计铁律（见 AIBox_模型页重构共识 §2）：
 * - 固定高度，由固定槽位撑开，绝不让内容文本自由增长；
 * - 五个槽：① 主图标（功能，契约驱动） ② 标题单行 ③ 副信息单行 ④ 状态（chip/角标，不独占行）⑤ 操作（固定宽度）；
 * - 家族识别（qwen/lfm/gemma…）只做辅助 chip，识别不出就不显示。
 *
 * 功能图标由 [functionIcon] 决定，调用方必须传"运行时真正接入的能力"，
 * 不从模型名猜测——否则就退回"假能力徽章"。
 */
@Composable
@OptIn(ExperimentalFoundationApi::class)
fun UnifiedModelCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    iconPainter: Painter? = null,
    isActive: Boolean = false,
    familyChip: String? = null,
    statusChip: String? = null,
    statusIsWarning: Boolean = false,
    loading: Boolean = false,
    onInfo: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    actions: (@Composable () -> Unit)? = null
) {
    // 选中态不铺大面积暗红 primaryContainer，改纸卡底 + 赤陶细描边 + 图标淡染
    val container = Colors.surfaceContainerLow
    val onContainer = Colors.onSurface
    val cardShape = com.aibox.ui.theme.squircleShape(16.dp)
    val borderStroke = BorderStroke(
        0.8.dp,
        if (isActive) Colors.primary.copy(alpha = 0.55f)
        else Colors.outlineVariant.copy(alpha = 0.4f)
    )
    val card = @Composable {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(78.dp)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // ① 紧凑图标徽章 38dp（信息密度优先，不让大图标喧宾夺主）
            Box(
                modifier = Modifier
                    .size(38.dp)
                    // 图标盒跟随全局圆角（原 DesignTokens.shapeSmall 固定 4dp 显方）
                    .clip(MaterialTheme.shapes.medium)
                    .background(
                        if (isActive) Colors.primary.copy(alpha = 0.13f)
                        else Colors.surfaceContainerHigh
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (iconPainter != null) {
                    Icon(
                        painter = iconPainter,
                        contentDescription = null,
                        tint = if (isActive) Colors.primary else Colors.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                } else {
                    Icon(
                        icon,
                        contentDescription = null,
                        tint = if (isActive) Colors.primary else Colors.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Spacer(Modifier.size(11.dp))

            // ②③ 标题 + 副信息，固定单行；④ 状态 chip 放副信息行，不独占行
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleSmall,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = onContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = Colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (!familyChip.isNullOrBlank()) {
                        Spacer(Modifier.size(6.dp))
                        MiniChip(text = familyChip, warning = false)
                    }
                    if (!statusChip.isNullOrBlank()) {
                        Spacer(Modifier.size(6.dp))
                        MiniChip(text = statusChip, warning = statusIsWarning)
                    }
                }
            }

            Spacer(Modifier.size(8.dp))

            // ⑤ 信息详情入口（量化/架构/大小/视觉组件）+ 状态 + 操作
            if (onInfo != null) {
                AIBoxIconButton(
                    icon = AIBoxIcons.Info,
                    onClick = onInfo,
                    contentDescription = "模型详情",
                    boxSize = 32.dp,
                    iconSize = 17.dp
                )
            }
            when {
                loading -> CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.2.dp,
                    color = Colors.primary
                )
                isActive -> Icon(
                    Icons.Outlined.Check,
                    contentDescription = "使用中",
                    tint = Colors.primary,
                    modifier = Modifier.size(18.dp)
                )
                else -> Unit
            }
            if (actions != null) actions()
        }
    }
    if (onClick != null || onLongClick != null) {
        Card(
            modifier = modifier.fillMaxWidth().combinedClickable(
                onClick = { onClick?.invoke() },
                onLongClick = onLongClick
            ),
            shape = cardShape,
            colors = CardDefaults.cardColors(containerColor = container),
            border = borderStroke,
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
        ) { card() }
    } else {
        Card(
            modifier = modifier.fillMaxWidth(),
            shape = cardShape,
            colors = CardDefaults.cardColors(containerColor = container),
            border = borderStroke,
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
        ) { card() }
    }
}

@Composable
private fun MiniChip(text: String, warning: Boolean) {
    Surface(
        color = if (warning) Colors.stateWarning.copy(alpha = 0.18f) else Colors.surfaceContainerHighest,
        shape = DesignTokens.shapeSmall
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = if (warning) Colors.stateWarning else Colors.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
        )
    }
}

/** 功能图标：由"已接入的能力契约"映射，identified-from-name 一律不许进这里。 */
object ModelFunctionIcons {
    val chat: ImageVector = Icons.Outlined.ChatBubbleOutline
    val vision: ImageVector = Icons.Outlined.Image
    val audio: ImageVector = Icons.Outlined.Mic
    val generic: ImageVector = Icons.Outlined.Memory

    /**
     * 云端模型：只有 supportsVision 为真（且喂图链路已接）才给视觉图标，否则聊天。
     * supportsAudio / builtinWeb / builtinUrl 运行时未消费，绝不据此改图标。
     */
    fun cloud(supportsVision: Boolean): ImageVector = if (supportsVision) vision else chat

    /** 本地模型：arch/文件名含视觉或音频家族标识时给对应图标，否则聊天/通用。 */
    fun local(archOrName: String?): ImageVector {
        val s = archOrName?.lowercase() ?: return chat
        return when {
            s.contains("vl") || s.contains("vision") || s.contains("mmproj") -> vision
            s.contains("whisper") || s.contains("asr") || s.contains("tts") -> audio
            else -> generic
        }
    }
}

/**
 * 家族识别（纯规则、零推理）：从模型名/arch 猜家族，用于辅助 chip。
 * 命中多个家族（合并/蒸馏模型）或识别不出 → 返回 null，不硬猜。
 */
fun detectModelFamily(name: String?, arch: String? = null): String? {
    val s = ((name ?: "") + " " + (arch ?: "")).lowercase()
    val families = listOf(
        "qwen" to "qwen", "千问" to "qwen",
        "deepseek" to "deepseek",
        "llama" to "llama",
        "gemma" to "gemma",
        "mistral" to "mistral",
        "phi" to "phi",
        "internlm" to "internlm", "书生" to "internlm",
        "glm" to "glm", "chatglm" to "glm",
        "lfm" to "lfm", "liquid" to "lfm",
        "yi-" to "yi", "01.ai" to "yi",
        "gpt" to "gpt", "openai" to "gpt"
    )
    val hits = families.filter { s.contains(it.first) }.map { it.second }.toSet()
    return if (hits.size == 1) hits.first() else null
}
