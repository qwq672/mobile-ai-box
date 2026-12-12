package com.aibox.ui.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aibox.data.model.ModelInfo
import com.aibox.ui.theme.Colors

/**
 * 本地已下载模型卡。三类模型统一骨架见 [UnifiedModelCard]。
 *
 * 副信息固定单行：参数量 / 量化 / 大小 / 格式；家族识别（qwen/lfm…）走 familyChip，
 * 功能图标由 [ModelFunctionIcons.local] 从 arch/名字推功能类型（视觉/音频/聊天），
 * 这是功能不是厂商，识别不出默认聊天图标。高度固定 88dp，不随内容增长。
 */
@Composable
fun ModelCard(
    model: ModelInfo,
    isActive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    loading: Boolean = false
) {
    val sub = buildString {
        val parts = listOfNotNull(model.params, model.quant, formatSize(model.sizeMb))
        val fmt = formatLabel(model.filePath)
        if (fmt != null) {
            append((parts + fmt).joinToString(" · "))
        } else {
            append(parts.joinToString(" · "))
        }
    }
    UnifiedModelCard(
        modifier = modifier,
        title = model.name,
        subtitle = sub,
        icon = ModelFunctionIcons.local((model.arch ?: "") + " " + model.name),
        isActive = isActive,
        familyChip = detectModelFamily(model.name, model.arch),
        loading = loading,
        onClick = onClick
    )
}

/** 保留旧的内部 chip 供可能的外部引用；新卡片已内联为统一副信息。 */
@Composable
private fun TagChip(text: String, isActive: Boolean = false) {
    AssistChip(
        onClick = {},
        label = {
            Text(
                text,
                style = MaterialTheme.typography.labelSmall,
                color = if (isActive) Colors.onPrimaryContainer
                        else Colors.onSurfaceVariant
            )
        },
        shape = MaterialTheme.shapes.small,
        colors = AssistChipDefaults.assistChipColors(
            containerColor = if (isActive) Colors.surface
                            else Colors.surfaceContainerHigh
        )
    )
}

private fun formatSize(mb: Long): String =
    if (mb >= 1024) "%.2f GB".format(mb / 1024.0) else "$mb MB"

/** 从文件名推断模型格式,返回短标签(TFLite / ONNX / MNN)。null = 默认 GGUF 不显示。 */
private fun formatLabel(filePath: String): String? {
    val lower = filePath.lowercase().trim()
    return when {
        lower.endsWith(".gguf")      -> null
        lower.endsWith(".bin")       -> null
        lower.endsWith(".tflite")    -> "TFLite"
        lower.endsWith(".litertlm")  -> "LiteRT"
        lower.endsWith(".onnx")      -> "ONNX"
        lower.endsWith(".mnn")       -> "MNN"
        else -> null
    }
}
