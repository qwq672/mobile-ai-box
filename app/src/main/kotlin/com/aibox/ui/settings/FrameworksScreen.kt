package com.aibox.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.outlined.CloudDownload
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import com.aibox.domain.inference.qnn.QnnRuntimeManager
import com.aibox.domain.inference.runtime.RuntimePackageManager
import com.aibox.ui.ds.DsDivider
import com.aibox.ui.ds.DsGroupCard
import com.aibox.ui.ds.DsSectionLabel
import com.aibox.ui.ds.DsTopBar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 推理框架与运行库管理页。
 *
 * 面向「适配层内置、.so 按需下载/导入」的既定方向，替换设置页原先那个只检测插件 APK 的弱化卡片。
 * 页面如实区分：运行库本身是否已安装并校验通过 vs 框架推理适配层是否已接入推理管线。
 */
@Composable
fun FrameworksScreen(onBack: () -> Unit, onOpenOnnxLab: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pkgMgr = remember { RuntimePackageManager(context.applicationContext) }
    val qnnMgr = remember { QnnRuntimeManager.get(context.applicationContext) }

    var refreshTick by remember { mutableIntStateOf(0) }
    var busyTarget by remember { mutableStateOf<String?>(null) }
    var progressPct by remember { mutableIntStateOf(0) }
    var progressStage by remember { mutableStateOf("") }
    var statusLine by remember { mutableStateOf<String?>(null) }

    var onnxInfo by remember { mutableStateOf<RuntimePackageManager.InstalledPackage?>(null) }
    var litertInfo by remember { mutableStateOf<RuntimePackageManager.InstalledPackage?>(null) }
    var mnnInfo by remember { mutableStateOf<RuntimePackageManager.InstalledPackage?>(null) }
    var qnnStatus by remember { mutableStateOf("读取中…") }
    var onnxLoadCheck by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(refreshTick) {
        withContext(Dispatchers.IO) {
            onnxInfo = pkgMgr.installedInfo("onnx")
            litertInfo = pkgMgr.installedInfo("litert")
            mnnInfo = pkgMgr.installedInfo("mnn")
            val arch = QnnRuntimeManager.DEFAULT_ARCH
            val ready = qnnMgr.isReady(arch)
            val inspectReady = qnnMgr.isInspectRuntimeReady(arch)
            val ver = runCatching { qnnMgr.installedVersionText(arch) }.getOrDefault("")
            val sz = pkgMgr.dirSizeBytes(qnnMgr.rootDir(arch)) / (1024 * 1024)
            qnnStatus = if (ready || inspectReady) {
                "已安装（推理就绪=$ready，诊断库就绪=$inspectReady） · ${if (ver.isNotBlank()) ver else "QAIRT 运行时"} · 目录占用 ${sz} MB"
            } else {
                "未安装推理运行时（诊断/查看图签名所需部分是否就绪：$inspectReady）"
            }
        }
    }

    // SAF 本地导入：按 pendingImportTarget 分发到 QNN zip 导入或通用 .so/zip 安装
    var pendingImportTarget by remember { mutableStateOf("onnx") }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val target = pendingImportTarget
        scope.launch {
            busyTarget = target; progressPct = 1; progressStage = "准备导入…"; statusLine = null
            runCatching {
                if (target == "qnn") {
                    qnnMgr.importFromZipUri(uri, arch = QnnRuntimeManager.DEFAULT_ARCH) { p, s ->
                        progressPct = p; progressStage = s
                    }
                    "QNN 运行时从本地 zip 导入完成"
                } else {
                    val r = pkgMgr.installFromUri(target, uri, versionLabel = "local-${System.currentTimeMillis() / 1000}") { p, s ->
                        progressPct = p; progressStage = s
                    }
                    "已安装 ${r.files.size} 个 .so（${r.totalBytes / (1024 * 1024)} MB），SHA-256 ${r.mainSoSha256.take(16)}…"
                }
            }.onSuccess { msg -> statusLine = msg }
                .onFailure { e -> statusLine = "导入失败：${e.message ?: e.javaClass.simpleName}" }
            busyTarget = null
            refreshTick++
        }
    }

    fun runDownload(target: String, url: String, versionLabel: String) {
        if (busyTarget != null) return
        scope.launch {
            busyTarget = target; progressPct = 1; progressStage = "开始下载…"; statusLine = null
            val primaryPrefix = "https://repo1.maven.org/maven2"
            val mirrorPrefix = "https://maven.aliyun.com/repository/central"
            try {
                val r = try {
                    pkgMgr.installFromUrl(target, url, versionLabel) { p, s -> progressPct = p; progressStage = s }
                } catch (e1: Throwable) {
                    if (target == "onnx" && url.startsWith(primaryPrefix)) {
                        val mirrorUrl = mirrorPrefix + url.removePrefix(primaryPrefix)
                        progressPct = 1; progressStage = "Maven 主源失败，切换阿里云镜像重试…"
                        pkgMgr.installFromUrl(target, mirrorUrl, versionLabel) { p, s -> progressPct = p; progressStage = s }
                    } else throw e1
                }
                statusLine = "已安装 ${r.files.joinToString()}（共 ${r.totalBytes / (1024 * 1024)} MB），主库 SHA-256 ${r.mainSoSha256.take(16)}…"
            } catch (err: Throwable) {
                statusLine = "下载/安装失败：${err.message ?: err.javaClass.simpleName}"
            }
            busyTarget = null
            refreshTick++
        }
    }

    // 自定义 URL 对话框状态
    var urlDialogTarget by remember { mutableStateOf<String?>(null) }
    var dialogUrl by remember { mutableStateOf("") }
    var dialogVersion by remember { mutableStateOf("") }

    val idle = busyTarget == null

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            DsTopBar(
                title = { Text("推理框架与运行库") },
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
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(14.dp)
        ) {
            item {
                DsSectionLabel("按需运行库（.so 下载与导入）", "01")
                Text(
                    "框架适配代码留在 App 内，运行库 .so 按需安装到应用私有目录（files/runtimes/）。下载与导入都会做 ELF 校验与 SHA-256 记录，安装失败不会破坏旧版本。",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
                if (!statusLine.isNullOrBlank()) {
                    Text(
                        statusLine!!,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                }
                if (!idle) {
                    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                        Text(
                            "[$busyTarget] $progressStage ($progressPct%)",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.height(4.dp))
                        androidx.compose.foundation.layout.Box(
                            Modifier.fillMaxWidth().height(4.dp).background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        ) {
                            androidx.compose.foundation.layout.Box(
                                Modifier
                                    .fillMaxWidth((progressPct.coerceIn(0, 100)) / 100f)
                                    .height(4.dp)
                                    .background(MaterialTheme.colorScheme.primary)
                            )
                        }
                    }
                }
            }

            // 1. ONNX Runtime
            item {
                val info = onnxInfo
                DsGroupCard {
                    Column(Modifier.padding(16.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                        Text("ONNX Runtime（arm64-v8a）", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        Text(
                            if (info != null) {
                                "已安装版本：${info.versionLabel}\n包含文件：${info.files.joinToString()}\n占用 ${info.totalBytes / (1024 * 1024)} MB · SHA-256 ${info.mainSoSha256.take(20)}…\n目录：${info.dir.absolutePath}"
                            } else {
                                "未安装独立 ONNX Runtime 运行库（APK 默认未内置 libonnxruntime.so）"
                            },
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "当前进度：运行库下载/导入（含阿里云镜像自动回退）与按需 libonnxruntime.so 动态加载已接入；会话层与 Silero VAD 端到端语音检测已可在「ONNX 语音实验室」实测，ASR/TTS 模型包导入与真实 IO 签名检查也已开放（声学/声学前端按模型逐个接入中）。原有 sherpa 编译期 ASR 路径保持不变。",
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f)
                        )
                        OutlinedButton(
                            onClick = onOpenOnnxLab,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("打开 ONNX 语音实验室（VAD 实测 / 模型导入与 IO 签名）") }
                        Button(
                            onClick = { runDownload("onnx", RuntimePackageManager.DEFAULT_ONNX_AAR_URL, RuntimePackageManager.DEFAULT_ONNX_VERSION) },
                            enabled = idle,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("下载官方 ONNX Runtime ${RuntimePackageManager.DEFAULT_ONNX_VERSION}（约 59 MB AAR）") }
                        Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    urlDialogTarget = "onnx"
                                    dialogUrl = RuntimePackageManager.DEFAULT_ONNX_AAR_URL
                                    dialogVersion = RuntimePackageManager.DEFAULT_ONNX_VERSION
                                },
                                enabled = idle,
                                modifier = Modifier.weight(1f)
                            ) { Text("自定义 URL") }
                            OutlinedButton(
                                onClick = {
                                    pendingImportTarget = "onnx"
                                    importLauncher.launch("*/*")
                                },
                                enabled = idle,
                                modifier = Modifier.weight(1f)
                            ) { Text("本地 .so / zip 导入") }
                        }
                        if (info != null) {
                            Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            onnxLoadCheck = "正在尝试 System.load…"
                                            onnxLoadCheck = pkgMgr.verifyLoadLibrary("onnx")
                                        }
                                    },
                                    enabled = idle,
                                    modifier = Modifier.weight(1f)
                                ) { Text("验证真实加载") }
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            pkgMgr.uninstall("onnx")
                                            onnxLoadCheck = null
                                            statusLine = "ONNX Runtime 本地运行库已删除"
                                            refreshTick++
                                        }
                                    },
                                    enabled = idle,
                                    modifier = Modifier.weight(1f)
                                ) { Text("卸载") }
                            }
                            if (!onnxLoadCheck.isNullOrBlank()) {
                                Text(onnxLoadCheck!!, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }

            // 2. QNN / QAIRT
            item {
                DsSectionLabel("NPU 运行库（现有能力）", "02")
                Spacer(Modifier.height(6.dp))
                DsGroupCard {
                    Column(Modifier.padding(16.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                        Text("Qualcomm QNN（QAIRT HTP v75 运行时）", fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        Text(qnnStatus, fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            "QNN 已接入现有推理与图签名查看路径，仍从 files/qnn_runtime/ 目录加载。",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                        )
                        Button(
                            onClick = {
                                if (!idle) return@Button
                                scope.launch {
                                    busyTarget = "qnn"; progressPct = 1; progressStage = "连接官方 QAIRT 压缩包…"; statusLine = null
                                    runCatching {
                                        qnnMgr.downloadFromOfficialZip(arch = QnnRuntimeManager.DEFAULT_ARCH) { p, s ->
                                            progressPct = p; progressStage = s
                                        }
                                        "QNN 官方运行时下载安装完成"
                                    }.onSuccess { statusLine = it }
                                        .onFailure { statusLine = "QNN 下载失败：${it.message ?: it.javaClass.simpleName}" }
                                    busyTarget = null
                                    refreshTick++
                                }
                            },
                            enabled = idle,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("下载 / 更新官方 QNN 运行时") }
                        OutlinedButton(
                            onClick = {
                                pendingImportTarget = "qnn"
                                importLauncher.launch("*/*")
                            },
                            enabled = idle,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("从本地 QAIRT zip 导入 QNN 运行时") }
                    }
                }
            }

            // 3. LiteRT / MNN
            item {
                DsSectionLabel("其他按需框架（统一存放与导入）", "03")
                Spacer(Modifier.height(6.dp))
                DsGroupCard {
                    Column(Modifier.padding(16.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)) {
                        listOf(
                            Triple("litert", "LiteRT（.tflite / .litertlm）", litertInfo),
                            Triple("mnn", "MNN", mnnInfo)
                        ).forEachIndexed { idx, (fid, label, info) ->
                            if (idx > 0) DsDivider(indented = false)
                            Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)) {
                                Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                Text(
                                    if (info != null) "已存运行库：${info.versionLabel} · ${info.files.joinToString()} · ${info.totalBytes / (1024 * 1024)} MB"
                                    else "尚未导入独立 .so 运行库。内置加载适配层尚未接入（当前 LLM 路径仍走 V2 插件绑定）；下方导入/下载先统一管理运行库文件本身。",
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(
                                        onClick = {
                                            urlDialogTarget = fid
                                            dialogUrl = ""
                                            dialogVersion = "custom"
                                        },
                                        enabled = idle,
                                        modifier = Modifier.weight(1f)
                                    ) { Text("URL 下载 .so/zip") }
                                    OutlinedButton(
                                        onClick = {
                                            pendingImportTarget = fid
                                            importLauncher.launch("*/*")
                                        },
                                        enabled = idle,
                                        modifier = Modifier.weight(1f)
                                    ) { Text("本地导入") }
                                    if (info != null) {
                                        TextButton(
                                            onClick = {
                                                scope.launch {
                                                    pkgMgr.uninstall(fid)
                                                    statusLine = "$label 运行库已删除"
                                                    refreshTick++
                                                }
                                            },
                                            enabled = idle
                                        ) { Text("删除") }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 4. llama.cpp 与 V2 插件状态（迁移自原设置页底部旧「推理框架」卡）
            item {
                DsSectionLabel("内置与旧版插件状态", "04")
                Spacer(Modifier.height(6.dp))
                DsGroupCard {
                    Column(Modifier.padding(16.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                        Text("llama.cpp / ggml", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text(
                            "随主程序 native 库内置编译打包，开箱即用，无需在此下载独立 .so。",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        DsDivider(indented = false)
                        Text("V2 插件绑定状态（旧版独立模块 APK 方式）", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        val diagnostics by produceState(
                            initialValue = emptyList<com.aibox.infra.plugin.PluginDiagnostic>()
                        ) {
                            value = withContext(Dispatchers.IO) {
                                runCatching {
                                    com.aibox.AIBoxApp.instance.container.pluginManager.diagnoseKnown()
                                }.getOrDefault(emptyList())
                            }
                        }
                        val installed = diagnostics.filter { it.installed }
                        if (installed.isEmpty()) {
                            Text(
                                "未检测到已安装的 LiteRT / ONNX / MNN 插件 APK（与上方按需 .so 运行库互不影响）。",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            installed.forEach { d ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(d.packageName, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface)
                                        if (!d.active) Text(d.reason, fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                                    }
                                    Text(
                                        if (d.active) "已启用" else "未启用",
                                        fontSize = 12.sp,
                                        color = if (d.active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val dlgTarget = urlDialogTarget
    if (dlgTarget != null) {
        AlertDialog(
            onDismissRequest = { urlDialogTarget = null },
            title = { Text("自定义 URL 下载运行库（$dlgTarget）") },
            text = {
                Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)) {
                    Text(
                        "支持 .so 直链或含 arm64-v8a 库的 .zip / .aar 链接。会真实下载并按文件魔数识别格式。",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = dialogUrl,
                        onValueChange = { dialogUrl = it },
                        label = { Text("下载 URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = dialogVersion,
                        onValueChange = { dialogVersion = it },
                        label = { Text("版本标签（用于目录命名与展示）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val url = dialogUrl.trim()
                        val ver = dialogVersion.trim()
                        urlDialogTarget = null
                        if (url.isNotEmpty()) runDownload(dlgTarget, url, ver)
                    }
                ) { Text("开始下载") }
            },
            dismissButton = {
                TextButton(onClick = { urlDialogTarget = null }) { Text("取消") }
            }
        )
    }
}
