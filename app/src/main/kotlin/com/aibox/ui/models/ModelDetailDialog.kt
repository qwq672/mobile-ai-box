package com.aibox.ui.models

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aibox.data.model.ModelInfo
import com.aibox.domain.inference.GgufInfoReader
import com.aibox.domain.inference.GgufModelMeta
import com.aibox.domain.inference.MmprojStore
import com.aibox.ui.components.AIBoxBadge
import com.aibox.ui.components.AIBoxButton
import com.aibox.ui.components.AIBoxButtonStyle
import com.aibox.ui.components.AIBoxCard
import com.aibox.ui.theme.NotoSerifScFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 本地模型详情与视觉组件绑定弹窗：展示量化、架构、大小、参数量、上下文等 GGUF 真实元数据，
 * 并支持为该模型绑定/更换/解除视觉组件（mmproj 与模型一一绑定，不再共用乱挂）。
 */
@Composable
fun LocalModelInfoDialog(model: ModelInfo, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var meta by remember(model.filePath) { mutableStateOf<GgufModelMeta?>(null) }
    var boundFile by remember(model.filePath) { mutableStateOf<File?>(null) }
    var explicitBound by remember(model.filePath) { mutableStateOf(false) }
    var refreshTick by remember(model.filePath) { mutableStateOf(0) }

    LaunchedEffect(model.filePath, refreshTick) {
        val (m, f) = withContext(Dispatchers.IO) {
            val info = GgufInfoReader.read(model.filePath)
            val bf = MmprojStore.findForModel(context, model.filePath)
            info to bf
        }
        meta = m
        boundFile = f
        explicitBound = MmprojStore.getBoundMmprojFile(context, model.filePath) != null
    }

    val mmPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        val dir = File(context.filesDir, "mmproj_bound").apply { mkdirs() }
                        val stem = model.filePath.substringAfterLast('/').substringBeforeLast('.').take(48)
                        val dest = File(dir, "$stem.bound_mmproj.gguf")
                        val tmp = File(dir, "$stem.bound_mmproj.tmp")
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            tmp.outputStream().use { output -> input.copyTo(output, bufferSize = 256 * 1024) }
                        } ?: return@runCatching false
                        if (tmp.length() == 0L) { tmp.delete(); return@runCatching false }
                        if (dest.exists()) dest.delete()
                        tmp.renameTo(dest)
                        MmprojStore.bindMmproj(context, model.filePath, dest.absolutePath)
                        true
                    }.getOrDefault(false)
                }
                if (ok) {
                    refreshTick++
                    Toast.makeText(context, "已绑定视觉组件（重新加载模型后生效）", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(context, "导入视觉组件失败，请检查文件是否完整", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text("模型信息", fontFamily = NotoSerifScFamily, fontWeight = FontWeight.SemiBold, fontSize = 19.sp)
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    model.name,
                    fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis
                )

                AIBoxCard(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)) {
                    Column {
                        InfoLine("架构", meta?.arch ?: model.arch ?: "—", mono = true)
                        InfoLine("量化档位", meta?.quant ?: model.quant ?: "—", mono = true)
                        InfoLine("文件大小", GgufInfoReader.formatFileSize(meta?.sizeBytes ?: (model.sizeMb * 1024 * 1024)))
                        InfoLine("参数量", GgufInfoReader.formatParamCount(meta?.paramCount) ?: model.params ?: "—")
                        if (meta?.contextLength != null) InfoLine("训练上下文", "${meta?.contextLength} tokens")
                        if (meta?.blockCount != null) InfoLine("网络层数", "${meta?.blockCount} 层")
                        if (meta?.embeddingLength != null) InfoLine("隐藏维度", "${meta?.embeddingLength}")
                        InfoLine("文件名", model.filePath.substringAfterLast('/'), mono = true, last = true)
                    }
                }

                // 视觉组件绑定卡片
                AIBoxCard(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("视觉组件（mmproj）", fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            AIBoxBadge(if (boundFile != null) "已绑定" else "未绑定", accent = boundFile != null)
                        }
                        if (boundFile != null) {
                            Text(
                                boundFile!!.name,
                                fontSize = 11.5.sp, color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "大小 " + GgufInfoReader.formatFileSize(boundFile!!.length()) + (if (explicitBound) " · 手动绑定" else " · 严格型号匹配"),
                                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            Text(
                                "未绑定视觉组件，模型将作为纯文本运行。仅支持同型号视觉模型绑定；不支持视觉的模型请勿绑定。",
                                fontSize = 11.5.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            AIBoxButton(
                                text = if (boundFile != null) "更换绑定" else "选择视觉组件",
                                onClick = { mmPicker.launch(arrayOf("*/*")) },
                                compact = true, style = AIBoxButtonStyle.TONAL
                            )
                            if (explicitBound) {
                                AIBoxButton(
                                    text = "解除绑定",
                                    onClick = {
                                        MmprojStore.unbindMmproj(context, model.filePath)
                                        refreshTick++
                                        Toast.makeText(context, "已解除视觉组件绑定", Toast.LENGTH_SHORT).show()
                                    },
                                    compact = true, style = AIBoxButtonStyle.GHOST
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}

@Composable
private fun InfoLine(label: String, value: String, mono: Boolean = false, last: Boolean = false) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(label, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(76.dp))
        Spacer(Modifier.width(4.dp))
        Text(
            value,
            fontSize = 12.sp,
            fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
            maxLines = 2, overflow = TextOverflow.Ellipsis,
            lineHeight = 17.sp
        )
    }
}
