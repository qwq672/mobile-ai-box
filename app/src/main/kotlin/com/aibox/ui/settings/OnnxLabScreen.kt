package com.aibox.ui.settings

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.aibox.domain.inference.onnx.OnnxModelStore
import com.aibox.domain.inference.onnx.OnnxRuntimeLoader
import com.aibox.domain.inference.onnx.PcmMicRecorder
import com.aibox.domain.inference.onnx.SileroVadEngine
import com.aibox.domain.inference.runtime.RuntimePackageManager
import com.aibox.ui.ds.DsDivider
import com.aibox.ui.ds.DsGroupCard
import com.aibox.ui.ds.DsSectionLabel
import com.aibox.ui.ds.DsTopBar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * ONNX 语音实验室（ASR / TTS / VAD 按需运行库的地基验证页）。
 *
 * 已落地能力：
 * - 按需安装的 libonnxruntime.so + 内置预编译 DEX 类容器动态类加载与真实会话创建；
 * - 任意 .onnx 文件 / 整个模型文件夹导入与真实输入输出签名读取；
 * - 内置 Silero VAD 麦克风端到端推理测试（同时作为后续本地 ASR 与「电话」语音通道的前端）。
 */
@Composable
fun OnnxLabScreen(onBack: () -> Unit, onOpenFrameworks: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { OnnxModelStore(context.applicationContext) }
    val pkgMgr = remember { RuntimePackageManager(context.applicationContext) }

    var refreshTick by remember { mutableIntStateOf(0) }
    var models by remember { mutableStateOf(emptyList<OnnxModelStore.ModelEntry>()) }
    var ortStatus by remember { mutableStateOf("读取中…") }
    var engineTest by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var ioTitle by remember { mutableStateOf("") }
    var ioReport by remember { mutableStateOf<String?>(null) }
    var importTask by remember { mutableStateOf("asr") }
    var urlDialog by remember { mutableStateOf(false) }
    var urlInput by remember { mutableStateOf("") }
    var nameInput by remember { mutableStateOf("") }

    var vadBusy by remember { mutableStateOf(false) }
    var vadStage by remember { mutableStateOf("") }
    var vadResult by remember { mutableStateOf<SileroVadEngine.VadResult?>(null) }
    var vadError by remember { mutableStateOf<String?>(null) }
    var recordAfterPerm by remember { mutableStateOf(false) }

    LaunchedEffect(refreshTick) {
        withContext(Dispatchers.IO) {
            runCatching { store.ensureBuiltinSilero() }
            models = store.listModels()
            val info = pkgMgr.installedInfo("onnx")
            val soOk = info != null &&
                java.io.File(info.dir, OnnxRuntimeLoader.MAIN_SO).isFile &&
                java.io.File(info.dir, OnnxRuntimeLoader.JNI_SO).isFile
            ortStatus = when {
                info == null -> "未安装按需 ONNX Runtime 运行库（请在下方前往下载官方 AAR）"
                !soOk -> "已安装目录缺少 libonnxruntime.so / libonnxruntime4j_jni.so（请重新下载或改用官方 AAR 包安装）"
                else -> "运行库已安装：${info.versionLabel} · ${info.files.size} 个 .so · ${info.totalBytes / (1024 * 1024)} MB"
            }
        }
    }

    fun doImport(taskName: String, block: suspend () -> OnnxModelStore.ModelEntry) {
        if (busy) return
        scope.launch {
            busy = true; statusMsg = "正在导入模型包（$taskName）…"
            runCatching { withContext(Dispatchers.IO) { block() } }
                .onSuccess { e -> statusMsg = "已导入「${e.name}」（${e.mainModel}，${e.totalBytes / (1024 * 1024)} MB）" }
                .onFailure { t -> statusMsg = "导入失败：${t.message ?: t.javaClass.simpleName}" }
            busy = false
            refreshTick++
        }
    }

    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val t = importTask
            doImport(t) { store.importOnnxFile(uri, "", t) }
        }
    }
    val folderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            val t = importTask
            doImport(t) { store.importFolder(uri, "", t) }
        }
    }

    fun runVadTest() {
        if (vadBusy) return
        scope.launch {
            vadBusy = true; vadError = null; vadResult = null
            try {
                vadStage = "准备内置 VAD 模型与运行库…"
                val entry = withContext(Dispatchers.IO) {
                    store.findModel(OnnxModelStore.BUILTIN_SILERO_ID) ?: store.ensureBuiltinSilero()
                }
                val loader = withContext(Dispatchers.IO) { OnnxRuntimeLoader.get(context) }
                vadStage = "加载 VAD 会话…"
                withContext(Dispatchers.IO) { loader.openSession(entry.modelFile.absolutePath).close() }
                vadStage = "正在录音 2.5 秒，请对着麦克风说话…"
                val rec = PcmMicRecorder.recordFixed(context, 2500) { p ->
                    vadStage = "录音中 ${(p * 100).toInt()}%（请说话）…"
                }
                vadStage = "执行 ONNX VAD 推理…"
                val res = withContext(Dispatchers.IO) {
                    SileroVadEngine(loader).runPcm(entry.modelFile, rec.samples16k, 16000)
                }
                vadResult = res
                vadStage = "完成（麦克风采样率 ${rec.hardwareSampleRate} Hz，有效时长 ${"%.2f".format(res.audioDurationSec)} 秒）"
            } catch (t: Throwable) {
                vadError = t.message ?: t.javaClass.simpleName
                vadStage = ""
            } finally {
                vadBusy = false
            }
        }
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val shouldRun = recordAfterPerm
        recordAfterPerm = false
        if (granted) {
            if (shouldRun) runVadTest()
        } else {
            vadError = "未授予麦克风权限（RECORD_AUDIO），无法采集语音测试"
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            DsTopBar(
                title = { Text("ONNX 与语音实验室") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Outlined.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        }
    ) { inner ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(inner),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                DsSectionLabel("ONNX Runtime 按需引擎", "01")
                Spacer(Modifier.height(6.dp))
                DsGroupCard {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(ortStatus, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface)
                        Text(
                            "通过按需安装的 libonnxruntime.so + 官方 Java 类动态创建推理会话，不占用 APK 内置体积，也不需要 -Paibox.asr.sherpa 编译开关。运行库下载在「推理框架与运行库」页（Maven 主源失败会自动回退阿里云镜像）。",
                            fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = onOpenFrameworks, modifier = Modifier.weight(1f)) {
                                Text("运行库下载 / 导入")
                            }
                            OutlinedButton(
                                onClick = {
                                    if (busy) return@OutlinedButton
                                    scope.launch {
                                        busy = true
                                        engineTest = withContext(Dispatchers.IO) {
                                            runCatching { OnnxRuntimeLoader.get(context).runtimeInfo() }
                                                .getOrElse { "加载失败：${it.message ?: it.javaClass.simpleName}" }
                                        }
                                        busy = false
                                    }
                                },
                                enabled = !busy,
                                modifier = Modifier.weight(1f)
                            ) { Text("测试引擎动态加载") }
                        }
                        if (!engineTest.isNullOrBlank()) {
                            Text(engineTest!!, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }

            item {
                DsSectionLabel("Silero VAD 端到端语音实测", "02")
                Spacer(Modifier.height(6.dp))
                DsGroupCard {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("内置 Silero VAD（随包内置 2.2MB，无需下载）", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text(
                            "点击后录制 2.5 秒麦克风声音并切成 32ms 小窗逐窗推理语音概率。这是离线 ASR 的端点检测（VAD）前端，也是未来「电话」免手动打断判定的第一块积木。",
                            fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            onClick = {
                                val granted = ContextCompat.checkSelfPermission(
                                    context, Manifest.permission.RECORD_AUDIO
                                ) == PackageManager.PERMISSION_GRANTED
                                if (granted) runVadTest() else {
                                    recordAfterPerm = true
                                    permLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            },
                            enabled = !vadBusy,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(if (vadBusy) "正在执行…" else "录音 2.5 秒并检测语音概率") }
                        if (vadStage.isNotBlank()) {
                            Text(vadStage, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (!vadError.isNullOrBlank()) {
                            Text(vadError!!, fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.error)
                        }
                        val vr = vadResult
                        if (vr != null) {
                            Text(
                                "语音判定：${if (vr.maxProb >= 0.5f) "检测到说话声" else "基本静音/背景音"} · 峰值概率 ${"%.3f".format(vr.maxProb)} · 平均 ${"%.3f".format(vr.meanProb)} · 有声窗占比 ${"%.0f".format(vr.speechRatio * 100)}%",
                                fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                "窗口 ${vr.windowMs}ms × ${vr.windowProbs.size} 窗 · 推理耗时 ${vr.elapsedMs}ms · 输入契约 ${vr.inputSummary}",
                                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(
                                Modifier.fillMaxWidth().height(34.dp),
                                horizontalArrangement = Arrangement.spacedBy(1.dp),
                                verticalAlignment = Alignment.Bottom
                            ) {
                                vr.windowProbs.forEach { p ->
                                    Box(
                                        Modifier
                                            .weight(1f)
                                            .height((6f + 28f * p.coerceIn(0f, 1f)).dp)
                                            .background(
                                                MaterialTheme.colorScheme.primary.copy(alpha = (0.2f + 0.8f * p).coerceIn(0f, 1f))
                                            )
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item {
                DsSectionLabel("ONNX 模型包导入与 IO 契约检查（ASR / TTS / 其他）", "03")
                Spacer(Modifier.height(6.dp))
                DsGroupCard {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("导入任务类型（导入前选择）", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val tasks = listOf("asr" to "ASR 识别", "tts" to "TTS 合成", "vad" to "VAD", "other" to "通用")
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            tasks.forEach { (id, label) ->
                                val selected = importTask == id
                                OutlinedButton(
                                    onClick = { importTask = id },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = PaddingValues(horizontal = 2.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        label, fontSize = 11.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { fileLauncher.launch("*/*") },
                                enabled = !busy,
                                modifier = Modifier.weight(1f)
                            ) { Text("导入 .onnx 文件") }
                            OutlinedButton(
                                onClick = { folderLauncher.launch(null) },
                                enabled = !busy,
                                modifier = Modifier.weight(1f)
                            ) { Text("导入模型文件夹") }
                        }
                        Text(
                            "带外部权重（.onnx_data）、tokens.txt、词表或 espeak 数据的模型请用「导入模型文件夹」完整保留同级文件。「IO 签名」会真实创建 ORT 会话并列出输入输出张量名、形状和类型。",
                            fontSize = 11.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(
                            onClick = { urlDialog = true },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("通过 URL 下载单个 .onnx 模型") }
                        if (!statusMsg.isNullOrBlank()) {
                            Text(statusMsg!!, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                        }

                        models.filter { !it.isBuiltin }.forEach { m ->
                            DsDivider(indented = false)
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("「${m.task.uppercase()}」${m.name}", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                Text(
                                    "主模型：${m.mainModel} · 大小 ${m.totalBytes / (1024 * 1024)} MB（含附属文件）",
                                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(
                                        onClick = {
                                            if (busy) return@OutlinedButton
                                            scope.launch {
                                                busy = true; ioTitle = m.name; ioReport = "正在创建会话读取 IO…"
                                                ioReport = withContext(Dispatchers.IO) {
                                                    runCatching { OnnxRuntimeLoader.get(context).inspectSession(m.modelFile.absolutePath) }
                                                        .getOrElse { "检查失败：${it.message ?: it.javaClass.simpleName}" }
                                                }
                                                busy = false
                                            }
                                        },
                                        enabled = !busy,
                                        modifier = Modifier.weight(1f)
                                    ) { Text("IO 签名（真实建会话）") }
                                    TextButton(
                                        onClick = {
                                            if (busy) return@TextButton
                                            scope.launch {
                                                busy = true
                                                store.deleteModel(m.id)
                                                busy = false
                                                if (ioTitle == m.name) { ioTitle = ""; ioReport = null }
                                                refreshTick++
                                            }
                                        },
                                        enabled = !busy
                                    ) { Text("删除") }
                                }
                            }
                        }
                        if (!ioReport.isNullOrBlank()) {
                            DsDivider(indented = false)
                            Text(ioTitle, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text(
                                ioReport!!, fontSize = 11.sp, lineHeight = 16.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            item {
                DsSectionLabel("下一步接入路线（如实说明）", "04")
                Spacer(Modifier.height(6.dp))
                DsGroupCard {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "1. ASR：在已打通的 VAD 端点之后接声学特征（fbank/CMVN）与对应模型的 CTC / 编码器-解码器后处理（如 SenseVoice、Paraformer、Zipformer，模型特征契约不同，按具体模型逐个对齐，不盲猜通用转换）。",
                            fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "2. TTS：接入文本前端（音素/分词与词表）与声码器或端到端 VITS 波形输出，再复用 AIBox 播放器播放 PCM。上方「导入模型文件夹 + IO 签名」可直接用来检查目标 TTS/ASR 模型的真实输入契约。",
                            fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "3. 现有 sherpa 编译期路径（OnnxAsrProvider，-Paibox.asr.sherpa=true）保持原样未动，与这里的按需 libonnxruntime.so 路径互不冲突。",
                            fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    if (urlDialog) {
        AlertDialog(
            onDismissRequest = { urlDialog = false },
            title = { Text("URL 下载 ONNX 模型") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        label = { Text(".onnx 下载直链") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = nameInput,
                        onValueChange = { nameInput = it },
                        label = { Text("模型名称（可选）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val u = urlInput.trim()
                        urlDialog = false
                        if (u.isNotEmpty() && !busy) {
                            val t = importTask
                            scope.launch {
                                busy = true; statusMsg = "开始下载…"
                                runCatching {
                                    store.downloadModel(u, nameInput, t) { p, s -> statusMsg = "$s ($p%)" }
                                }.onSuccess { e ->
                                    statusMsg = "下载完成：${e.name}（${e.totalBytes / (1024 * 1024)} MB）"
                                    refreshTick++
                                }.onFailure { err ->
                                    statusMsg = "下载失败：${err.message ?: err.javaClass.simpleName}"
                                }
                                busy = false
                            }
                        }
                    }
                ) { Text("下载") }
            },
            dismissButton = { TextButton(onClick = { urlDialog = false }) { Text("取消") } }
        )
    }
}
