package com.aibox.ui.models

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aibox.domain.inference.qnn.QnnHtpBackend
import com.aibox.domain.inference.qnn.QnnModelBundle
import com.aibox.domain.inference.qnn.QnnRuntimeManager

/**
 * 模型页的 QNN（HTP AOT）管理卡片。
 * 遵循纸感与单色线性图标规范：surfaceContainerLow、零 elevation、FilterChip 横向滚动、无装饰 emoji。
 */
@Composable
fun QnnPanelCard(vm: ModelsViewModel) {
    val qnn by vm.qnn.collectAsStateWithLifecycle()
    val ui by vm.ui.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current

    val pickRuntimeZip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let { vm.qnnImportRuntimeZip(it) }
    }
    val pickRuntimeTree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        uri?.let { vm.qnnImportRuntimeTree(it) }
    }
    val pickModelTree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        uri?.let { vm.qnnImportModelTree(it) }
    }
    val pickModelZip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let { vm.qnnImportModelZip(it) }
    }
    val pickSingleBin = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let { vm.qnnImportSingleBin(it) }
    }
    val pickTokenizer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let { vm.qnnAttachTokenizer(it) }
    }
    val pickInspectBins = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (uris.isNotEmpty()) vm.qnnInspectPickedFiles(uris)
    }
    val pickProbeBins = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (uris.isNotEmpty()) vm.qnnHtpProbePickedFiles(uris)
    }

    val context = LocalContext.current
    val qnnPrefs = remember { QnnHtpBackend.prefs(context) }
    var forceStepPrefill by remember { mutableStateOf(qnnPrefs.getString("prefill_strategy", "auto") == "step") }
    var forceGreedy by remember { mutableStateOf(qnnPrefs.getBoolean("force_greedy", false)) }
    val qnnModelCount = ui.models.count { QnnModelBundle.isQnnBundleModel(it.filePath) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Outlined.Memory,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "QNN · HTP AOT 推理",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    if (qnn.runtimeReady) "v${qnn.arch} 运行时就绪" else "v${qnn.arch} 运行时未安装",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Text(
                "支持 Qwen3.5-2B W8A16 的 v75 AOT context binary（.bin 分片）。运行时不打进 APK：" +
                    "一键按 HTTP Range 从 QAIRT ${QnnRuntimeManager.VERSION} 官方包只抽取所需 7 个 .so（约 31MB 网络传输，SHA-256 校验）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Arch 选择（横向滚动）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                QnnRuntimeManager.SUPPORTED_ARCHS.forEach { a ->
                    val label = when (a) {
                        75 -> "v75 (8 Gen 3)"
                        79 -> "v79 (8 Elite)"
                        73 -> "v73 (8 Gen 2)"
                        81 -> "v81"
                        69 -> "v69"
                        else -> "v$a"
                    }
                    FilterChip(
                        selected = qnn.arch == a,
                        onClick = { vm.qnnSelectArch(a) },
                        enabled = !qnn.busy,
                        label = { Text(label) }
                    )
                }
            }

            if (qnn.busy || qnn.progress in 1..99) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    LinearProgressIndicator(
                        progress = { (qnn.progress.coerceIn(0, 100) / 100f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (qnn.stage.isNotBlank()) {
                        Text(
                            "${qnn.stage} · ${qnn.progress}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // 运行时导入按钮
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    onClick = { vm.qnnDownloadRuntime() },
                    enabled = !qnn.busy,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Outlined.CloudDownload, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("下载运行时", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                }
                OutlinedButton(
                    onClick = { pickRuntimeZip.launch(arrayOf("*/*")) },
                    enabled = !qnn.busy,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("导入 ZIP", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { pickRuntimeTree.launch(null) },
                    enabled = !qnn.busy,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("从 SDK 解压目录导入运行时", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Text("执行诊断开关", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("预填充强制 s1 逐 token", style = MaterialTheme.typography.bodyMedium)
                    Text("跳过 s64 预填充图（重载模型生效）；关闭为自动，卡死/超时自动回退 s1", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(
                    checked = forceStepPrefill,
                    onCheckedChange = { v ->
                        forceStepPrefill = v
                        qnnPrefs.edit().putString("prefill_strategy", if (v) "step" else "auto").apply()
                    }
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("强制 greedy 自检（temperature=0）", style = MaterialTheme.typography.bodyMedium)
                    Text("即时生效；排除采样随机性干扰，配合 greedy 对照输出", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(
                    checked = forceGreedy,
                    onCheckedChange = { v ->
                        forceGreedy = v
                        qnnPrefs.edit().putBoolean("force_greedy", v).apply()
                    }
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Text("导入已编译模型包", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
            Text(
                "推荐直接导入模型输出目录：免复制挂载所有 .bin（含 embed / lm_head / seg 分段），自动复制 tokenizer.json 与各段 JSON/README 配置。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { pickModelTree.launch(null) },
                    enabled = !qnn.busy,
                    modifier = Modifier.weight(1f)
                ) { Text("导入模型目录", style = MaterialTheme.typography.labelMedium) }
                OutlinedButton(
                    onClick = { pickModelZip.launch(arrayOf("*/*")) },
                    enabled = !qnn.busy,
                    modifier = Modifier.weight(1f)
                ) { Text("导入模型 ZIP", style = MaterialTheme.typography.labelMedium) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { pickSingleBin.launch(arrayOf("*/*")) },
                    enabled = !qnn.busy,
                    modifier = Modifier.weight(1f)
                ) { Text("导入单个 .bin", style = MaterialTheme.typography.labelMedium) }
                OutlinedButton(
                    onClick = { pickTokenizer.launch(arrayOf("application/json", "*/*")) },
                    enabled = !qnn.busy && qnn.targetModelPath != null,
                    modifier = Modifier.weight(1f)
                ) { Text("补充分词器", style = MaterialTheme.typography.labelMedium) }
            }

            // 执行模式 chips（横向滚动）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    "auto" to "模式: 自动(智能识别)",
                    "genie" to "模式: Genie",
                    "graph" to "模式: 原生Graph"
                ).forEach { (id, label) ->
                    FilterChip(
                        selected = qnn.mode == id,
                        onClick = { vm.qnnSetMode(id) },
                        label = { Text(label) }
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("HTP Burst 性能扩展", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
                    Text(
                        "开启时注入 perf_profile=burst；如遇发热或电压报错可关闭",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = qnn.burst, onCheckedChange = { vm.qnnSetBurst(it) })
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // 图签名 inspect
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { pickInspectBins.launch(arrayOf("*/*")) },
                    enabled = !qnn.busy,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                ) {
                    Icon(Icons.Outlined.Search, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("查看图签名", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                }
                if (qnn.targetModelPath != null) {
                    OutlinedButton(
                        onClick = { vm.qnnInspectBundle(qnn.targetModelPath!!) },
                        enabled = !qnn.busy,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                    ) {
                        Text("已导入模型签名", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { pickProbeBins.launch(arrayOf("*/*")) },
                    enabled = !qnn.busy && qnn.runtimeReady,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                ) {
                    Text("HTP 试加载文件", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                }
                if (qnn.targetModelPath != null) {
                    OutlinedButton(
                        onClick = { vm.qnnHtpProbeBundle(qnn.targetModelPath!!) },
                        enabled = !qnn.busy && qnn.runtimeReady,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                    ) {
                        Text("已导入包试加载", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                    }
                }
            }

            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    Icons.Outlined.Info,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    buildString {
                        append("已导入 ").append(qnnModelCount).append(" 个 QNN 模型包。点下方列表「加载」即走 QNN。")
                        append("若是从 v35 导入的旧包（曾漏拷 embed 分片和 JSON），请先删除下方该旧模型，再重新「导入模型目录」（新版免复制、秒完成）。")
                        append("若报错，点「已导入模型签名」→「复制完整报告」把文本发回即可精确适配。")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    if (qnn.inspectDialogVisible) {
        AlertDialog(
            onDismissRequest = { vm.dismissQnnInspect() },
            title = { Text(qnn.inspectTitle.ifBlank { "QNN 诊断报告" }) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(
                        qnn.inspectPretty,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.SansSerif,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { clipboard.setText(AnnotatedString(qnn.inspectReport.ifBlank { qnn.inspectRaw })) }) {
                        Text("复制完整报告")
                    }
                    TextButton(onClick = { clipboard.setText(AnnotatedString(qnn.inspectRaw)) }) {
                        Text("复制 JSON")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { vm.dismissQnnInspect() }) {
                    Text("关闭")
                }
            }
        )
    }
}
