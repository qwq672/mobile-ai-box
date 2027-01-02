package com.aibox.ui.workspace

import com.aibox.ui.theme.TypeScale

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import com.aibox.ui.components.AIBoxCircularProgress
import com.aibox.ui.components.AIBoxLinearProgress
import com.aibox.ui.theme.LocalReduceMotion
import com.aibox.ui.theme.MotionSpec

import com.aibox.ui.ds.DsTopBar

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Switch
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
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.viewinterop.AndroidView
import android.annotation.SuppressLint
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aibox.AIBoxApp
import com.aibox.domain.linux.LinuxDistroSpec
import com.aibox.domain.linux.LinuxRuntimeProvider
import com.aibox.domain.module.ModuleDiscoveryService
import com.aibox.domain.linux.ProotLinuxRuntime
import com.aibox.domain.linux.LinuxDesktopService
import com.aibox.domain.tool.ToolScope
import com.aibox.domain.tool.ToolScopeState
import com.aibox.domain.tool.ToolSettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private data class TerminalRun(
    val command: String,
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val elapsedMs: Long,
    val modeLabel: String,
    val timedOut: Boolean
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LinuxWorkspaceScreen(
    onBack: () -> Unit,
    onOpenModules: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val container = AIBoxApp.instance.container
    val ws = remember { LinuxRuntimeProvider.workspace(context) }
    val runtime = remember { LinuxRuntimeProvider.runtime(context) }
    val status by runtime.status.collectAsStateWithLifecycle()

    var selectedTab by remember { mutableIntStateOf(0) }
    var reloadTick by remember { mutableIntStateOf(0) }
    var uninstallTarget by remember { mutableStateOf<LinuxDistroSpec?>(null) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            DsTopBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                title = {
                    Column {
                        Text("Linux 沙盒与工作区", fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold)
                        Text("内置 proot · 上传文件自动同步 · 通用插件适配", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.meta, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                actions = {
                    IconButton(onClick = { reloadTick++ }) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "刷新")
                    }
                }
            )
        }
    ) { inner ->
        Column(Modifier.fillMaxSize().padding(inner)) {
            ScrollableTabRow(selectedTabIndex = selectedTab, containerColor = MaterialTheme.colorScheme.background, edgePadding = 8.dp) {
                listOf("概览与底座", "组件中心", "终端", "文件工作区", "桌面").forEachIndexed { idx, title ->
                    Tab(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        text = { Text(title, fontFamily = FontFamily.SansSerif, fontSize = TypeScale.label) }
                    )
                }
            }
            val reduceMotion = LocalReduceMotion.current
            AnimatedContent(
                targetState = selectedTab,
                transitionSpec = {
                    val dir = if (targetState > initialState) 1 else -1
                    val enter = fadeIn(
                        tween(if (reduceMotion) 0 else MotionSpec.mediumMs, easing = MotionSpec.enterEasing)
                    ) + slideInHorizontally(
                        tween(if (reduceMotion) 0 else MotionSpec.mediumMs, easing = MotionSpec.enterEasing)
                    ) { it * dir / 14 }
                    val exit = fadeOut(
                        tween(if (reduceMotion) 0 else 160, easing = MotionSpec.exitEasing)
                    )
                    enter togetherWith exit
                },
                label = "linuxWorkspaceTab",
                modifier = Modifier.weight(1f).fillMaxWidth()
            ) { tab ->
                when (tab) {
                    0 -> OverviewTab(
                        status = status,
                        reloadTick = reloadTick,
                        onInstall = { spec -> scope.launch { runtime.installBase(spec.id) } },
                        onUninstall = { uninstallTarget = it },
                        onSetActive = { spec ->
                            runCatching { runtime.setActiveDistro(spec.id) }
                                .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_SHORT).show() }
                        },
                        onPrepareProot = { scope.launch(Dispatchers.IO) { runCatching { runtime.prepareProotBinaries() } } },
                        onOpenModules = onOpenModules,
                        onOpenComponents = { selectedTab = 1 },
                        onReload = { reloadTick++ }
                    )
                    1 -> ComponentsTab(
                        activeDistro = status.activeDistro,
                        onOpenOverview = { selectedTab = 0 },
                        onOpenDesktop = { selectedTab = 4 }
                    )
                    2 -> TerminalTab(status = status)
                    3 -> FilesTab(ws = ws, reloadTick = reloadTick, onReload = { reloadTick++ })
                    else -> DesktopTab(
                        activeDistro = status.activeDistro,
                        onOpenComponents = { selectedTab = 1 }
                    )
                }
            }
        }
    }

    uninstallTarget?.let { spec ->
        AlertDialog(
            onDismissRequest = { uninstallTarget = null },
            title = { Text("卸载 ${spec.label} 底座？") },
            text = { Text("只删除系统 rootfs 目录，工作区里的 uploads/、outputs/ 与上传文件全部保留。") },
            confirmButton = {
                TextButton(onClick = {
                    uninstallTarget = null
                    scope.launch { runtime.uninstallBase(spec.id); reloadTick++ }
                }) { Text("卸载", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { uninstallTarget = null }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun OverviewTab(
    status: com.aibox.domain.linux.LinuxRuntimeStatus,
    reloadTick: Int,
    onInstall: (LinuxDistroSpec) -> Unit,
    onUninstall: (LinuxDistroSpec) -> Unit,
    onSetActive: (LinuxDistroSpec) -> Unit,
    onPrepareProot: () -> Unit,
    onOpenModules: () -> Unit,
    onOpenComponents: () -> Unit = {},
    onReload: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ws = remember { LinuxRuntimeProvider.workspace(context) }
    val runtime = remember { LinuxRuntimeProvider.runtime(context) }
    val container = AIBoxApp.instance.container

    var modules by remember { mutableStateOf<List<com.aibox.domain.module.DiscoveredModule>>(emptyList()) }
    var activePlugins by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pluginMsg by remember { mutableStateOf<String?>(null) }
    var importSpec by remember { mutableStateOf<LinuxDistroSpec?>(null) }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val spec = importSpec
        if (uri != null && spec != null) {
            scope.launch { runtime.importBaseArchive(spec.id, uri); onReload() }
        }
        importSpec = null
    }

    LaunchedEffect(reloadTick, status.installedIds) {
        val list = withContext(Dispatchers.IO) { runCatching { ModuleDiscoveryService(context).discoverAll() }.getOrDefault(emptyList()) }
            .filter { !it.isHost }
        modules = list
        activePlugins = container.pluginManager.listActive().toSet()
    }
    LaunchedEffect(Unit) { onPrepareProot() }
    LaunchedEffect(Unit) { runtime.ensureAllInstalledBasesHealthy() }

    val stats = remember(reloadTick, status.activeDistro, status.installedIds) { ws.workspaceStats() }
    val activeLabel = when (status.activeDistro) {
        "alpine" -> "Alpine 3.21 Linux（proot）"
        "debian" -> "Debian 12 Linux（proot）"
        else -> "宿主 Android Shell 兜底（未安装 Linux 底座）"
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("当前终端运行环境", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(activeLabel, fontFamily = FontFamily.SansSerif, fontSize = TypeScale.title, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                Text("proot 运行时：${if (status.prootReady) "已就绪" else "未释放"}", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("工作区：${ws.workspaceRoot.absolutePath}", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("工作区文件：${stats.first} 个 · ${"%.2f".format(stats.second / 1048576.0)} MB", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(4.dp))
                Button(
                    onClick = onOpenComponents,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)
                ) { Text("按需组件中心（工具 / Chromium / 桌面）", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption) }
                if (status.activeDistro == null) {
                    Text("未安装底座也可直接在「终端」页执行宿主 shell 命令；点下方一键安装 Alpine（3.8MB）即可获得完整 Linux 环境。", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, lineHeight = 17.sp, color = MaterialTheme.colorScheme.primary)
                }
            }
        }

        if (status.installing || status.stage.isNotBlank()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (status.installing) {
                            AIBoxCircularProgress(size = 16.dp, stroke = 2.dp)
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(status.stage, fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
                    }
                    if (status.installing) {
                        AIBoxLinearProgress(
                            progress = status.progress.coerceIn(0f, 1f),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }

        status.lastError?.let { err ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("安装失败详情：\n$err", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.padding(14.dp))
            }
        }

        Text("选择 Linux 底座（可共存，切换当前使用项）", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.body, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
        ProotLinuxRuntime.specs.forEach { spec ->
            val installed = spec.id in status.installedIds
            val isCurrent = status.activeDistro == spec.id
            Card(
                colors = CardDefaults.cardColors(containerColor = if (isCurrent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f) else MaterialTheme.colorScheme.surfaceContainerLow),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(spec.label, fontFamily = FontFamily.SansSerif, fontSize = TypeScale.bodyLarge, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface)
                        if (isCurrent) {
                            Text("当前使用", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.meta, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                        } else if (installed) {
                            Text("已安装", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.meta, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Text(spec.subtitle, fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            onClick = { onInstall(spec) },
                            enabled = !status.installing,
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 6.dp)
                        ) { Text(if (installed) "重新安装" else "安装", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption) }
                        if (installed && !isCurrent) {
                            OutlinedButton(
                                onClick = { onSetActive(spec) },
                                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                            ) { Text("设为当前", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption) }
                        }
                        OutlinedButton(
                            onClick = { importSpec = spec; importLauncher.launch(arrayOf("*/*")) },
                            enabled = !status.installing,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) { Text("导入本地包", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, maxLines = 1) }
                        if (installed) {
                            TextButton(onClick = { onUninstall(spec) }, enabled = !status.installing) {
                                Text("卸载底座", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Outlined.Extension, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(6.dp))
            Text("宿主通用插件接入", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.body, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            TextButton(onClick = onOpenModules) { Text("模块管理", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption) }
        }
        Text(
            "通用协议：任何插件只要实现 IModuleToolProvider（getToolProviderBinder）就会由宿主自动桥接为模型工具（mod_ 前缀），非推理插件不再因后端注册失败而解绑；声明 aibox.module.uiActivity 的插件可直接拉起自带界面。",
            fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        pluginMsg?.let { Text(it, fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, color = MaterialTheme.colorScheme.primary) }

        if (modules.isEmpty()) {
            Text("未检测到外部插件模块", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        modules.forEach { m ->
            val enabled = m.packageName in activePlugins
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.75f)),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(m.displayName, fontFamily = FontFamily.SansSerif, fontSize = TypeScale.body, fontWeight = FontWeight.Medium)
                            Text("${m.packageName} · v${m.version}", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.meta, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(if (enabled) "已启用" else "未启用", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!enabled) {
                            OutlinedButton(
                                onClick = {
                                    scope.launch(Dispatchers.IO) {
                                        val r = container.pluginManager.enablePlugin(m.packageName)
                                        withContext(kotlinx.coroutines.Dispatchers.Main) {
                                            when (r) {
                                                is com.aibox.util.outcome.Outcome.Success -> {
                                                    pluginMsg = "已启用 ${m.displayName}，其声明的工具已自动桥接"
                                                    activePlugins = container.pluginManager.listActive().toSet()
                                                }
                                                is com.aibox.util.outcome.Outcome.Failure -> {
                                                    pluginMsg = "启用 ${m.displayName} 失败：${r.reason}"
                                                }
                                            }
                                        }
                                    }
                                }
                            ) { Text("启用工具桥", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption) }
                        }
                        if (m.uiActivity != null) {
                            TextButton(onClick = {
                                runCatching {
                                    context.startActivity(
                                        Intent().setClassName(m.packageName, m.uiActivity!!)
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                }.onFailure { Toast.makeText(context, "打开插件界面失败：${it.message}", Toast.LENGTH_LONG).show() }
                            }) { Text("打开插件界面", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption) }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun TerminalTab(status: com.aibox.domain.linux.LinuxRuntimeStatus) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val runtime = remember { LinuxRuntimeProvider.runtime(context) }
    var command by remember { mutableStateOf("") }
    var cwd by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var noSeccomp by remember { mutableStateOf(runtime.isNoSeccompEnabled()) }
    val runs = remember { androidx.compose.runtime.mutableStateListOf<TerminalRun>() }

    fun runCommand(cmd: String) {
        val c = cmd.trim()
        if (c.isBlank() || busy) return
        busy = true
        scope.launch {
            val r = runtime.exec(c, cwd, 60_000L)
            runs.add(0, TerminalRun(c, r.exitCode, r.stdout, r.stderr, r.elapsedMs, r.modeLabel, r.timedOut))
            if (runs.size > 30) runs.removeAt(runs.lastIndex)
            busy = false
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("工作目录：/workspace" + if (cwd.isNotBlank()) "/$cwd" else "", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.primary)
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("" to "根目录", "uploads" to "uploads（上传）", "outputs" to "outputs（产物）").forEach { (id, label) ->
                        FilterChip(selected = cwd == id, onClick = { cwd = id }, label = { Text(label, fontFamily = FontFamily.SansSerif, fontSize = TypeScale.meta, maxLines = 1) })
                    }
                }
                val modeText = when (status.activeDistro) {
                    "alpine" -> "Alpine 3.21 proot Linux"
                    "debian" -> "Debian 12 proot Linux"
                    else -> "宿主 /system/bin/sh 兜底（可在「概览与底座」安装 Alpine 进入完整 Linux）"
                }
                Text(modeText, fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (status.activeDistro != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text("兼容模式（禁用 seccomp 加速；遇 signal 4 会自动尝试切换）", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.meta, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        Switch(checked = noSeccomp, onCheckedChange = { v -> noSeccomp = v; runtime.setNoSeccompEnabled(v) })
                    }
                }
            }
        }

        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("pwd; ls -la", "uname -a", "cat /etc/os-release", "ls -la uploads", "python3 --version").forEach { cmd ->
                FilterChip(selected = false, onClick = { command = cmd }, label = { Text(cmd, fontSize = TypeScale.meta, maxLines = 1) })
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = command,
                onValueChange = { command = it },
                placeholder = { Text("输入 shell 命令，如 ls -la uploads", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.label) },
                singleLine = false,
                maxLines = 3,
                modifier = Modifier.weight(1f)
            )
            Button(onClick = { runCommand(command) }, enabled = !busy && command.isNotBlank()) {
                Text(if (busy) "执行中…" else "执行", fontFamily = FontFamily.SansSerif)
            }
        }

        if (runs.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { runs.clear() }) { Text("清空终端记录", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption) }
            }
        }

        runs.forEach { run ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("$ ${run.command}", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.label, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                    Text(
                        "退出码 ${run.exitCode} · ${run.elapsedMs}ms · ${run.modeLabel}" + if (run.timedOut) " · 超时终止" else "",
                        fontFamily = FontFamily.SansSerif, fontSize = TypeScale.meta, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (run.stdout.isNotBlank()) {
                        SelectionContainer {
                            Text(run.stdout, fontFamily = FontFamily.Monospace, fontSize = TypeScale.caption, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                    if (run.stderr.isNotBlank()) {
                        SelectionContainer {
                            Text(run.stderr, fontFamily = FontFamily.Monospace, fontSize = TypeScale.caption, lineHeight = 17.sp, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun FilesTab(
    ws: com.aibox.domain.linux.LinuxWorkspaceManager,
    reloadTick: Int,
    onReload: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var currentDir by remember { mutableStateOf("") }
    var previewFile by remember { mutableStateOf<File?>(null) }
    var confirmDelete by remember { mutableStateOf<File?>(null) }
    var statusNote by remember { mutableStateOf("") }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                val targetDir = currentDir.ifBlank { "uploads" }
                val r = ws.importUriToWorkspace(uri, targetDir)
                withContext(kotlinx.coroutines.Dispatchers.Main) {
                    statusNote = r.fold({ "已导入到工作区：$it" }, { "导入失败：${it.message}" })
                    onReload()
                }
            }
        }
    }

    val items = remember(currentDir, reloadTick) { ws.listChildren(currentDir) }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("" to "根目录", "uploads" to "uploads", "outputs" to "outputs").forEach { (rel, label) ->
                FilterChip(selected = currentDir == rel, onClick = { currentDir = rel }, label = { Text(label, fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption) })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("/workspace" + if (currentDir.isNotBlank()) "/$currentDir" else "", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (currentDir.isNotBlank()) {
                TextButton(onClick = {
                    val idx = currentDir.lastIndexOf('/')
                    currentDir = if (idx > 0) currentDir.substring(0, idx) else ""
                }) { Text("上一级", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption) }
            }
        }

        OutlinedButton(
            onClick = { filePicker.launch(arrayOf("*/*")) },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("导入文件到${if (currentDir.isBlank()) " uploads/" else "当前目录"}", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption)
        }
        if (statusNote.isNotBlank()) {
            Text(statusNote, fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, color = MaterialTheme.colorScheme.primary)
        }

        if (items.isNullOrEmpty()) {
            Text("这个目录还没有文件。从聊天里发送的图片、文件也会自动出现在 uploads/。", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
        }
        items.orEmpty().forEach { f ->
            val isDir = f.isDirectory
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        if (isDir) currentDir = ws.relativePathOf(f) else previewFile = f
                    }
            ) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (isDir) Icons.Outlined.Folder else Icons.Outlined.Description,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(f.name, fontFamily = FontFamily.SansSerif, fontSize = TypeScale.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (isDir) "目录 · 点击进入" else formatFileSize(f.length()), fontFamily = FontFamily.SansSerif, fontSize = TypeScale.meta, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (isDir) Icon(Icons.Outlined.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    else TextButton(onClick = { shareFile(context, f) }) { Icon(Icons.Outlined.Share, contentDescription = "分享/导出", modifier = Modifier.size(17.dp)) }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    previewFile?.let { file ->
        AlertDialog(
            onDismissRequest = { previewFile = null },
            title = { Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("路径：${ws.relativePathOf(file)} · ${formatFileSize(file.length())}", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FilePreviewContent(file)
                }
            },
            confirmButton = {
                TextButton(onClick = { shareFile(context, file) }) { Text("导出 / 分享") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { previewFile = null; confirmDelete = file }) { Text("删除", color = MaterialTheme.colorScheme.error) }
                    TextButton(onClick = { previewFile = null }) { Text("关闭") }
                }
            }
        )
    }

    confirmDelete?.let { f ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("删除文件 ${f.name}？") },
            confirmButton = {
                TextButton(onClick = {
                    f.delete()
                    confirmDelete = null
                    onReload()
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("取消") } }
        )
    }
}

@Composable
private fun FilePreviewContent(file: File) {
    val ext = file.extension.lowercase()
    val isImage = ext in setOf("png", "jpg", "jpeg", "webp", "gif")
    val isText = ext in setOf("txt", "md", "markdown", "json", "csv", "tsv", "log", "yaml", "yml", "xml", "html", "sh", "py", "kt", "java", "c", "cpp", "js", "ts")
    when {
        isImage && file.length() < 32L * 1024 * 1024 -> {
            val bmp = produceState<android.graphics.Bitmap?>(null, file.absolutePath) {
                value = withContext(Dispatchers.IO) { runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull() }
            }.value
            if (bmp != null) {
                Image(bitmap = bmp.asImageBitmap(), contentDescription = file.name, modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp), contentScale = ContentScale.Fit)
            } else Text("图片解码中或无法预览…", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption)
        }
        isText && file.length() < 2L * 1024 * 1024 -> {
            val content = remember(file.absolutePath) {
                runCatching { file.inputStream().bufferedReader().use { r -> val buf = CharArray(8000); val n = r.read(buf); if (n > 0) String(buf, 0, n) else "" } }.getOrDefault("（读取失败）")
            }
            SelectionContainer {
                Box(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    Text(content, fontFamily = FontFamily.Monospace, fontSize = TypeScale.caption, lineHeight = 17.sp)
                }
            }
        }
        else -> Text(
            if (ext == "pdf") "PDF 文件已存入工作区：AI 可通过工具提取，你也可以导出到其他 PDF 应用查看。"
            else "二进制或非文本预览类型文件，可点下方「导出 / 分享」打开。",
            fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, lineHeight = 18.sp
        )
    }
}

private fun shareFile(context: android.content.Context, file: File) {
    runCatching {
        val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val mime = when (file.extension.lowercase()) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "pdf" -> "application/pdf"
            "txt", "md" -> "text/plain"
            "zip" -> "application/zip"
            else -> "*/*"
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "导出 / 分享工作区文件"))
    }.onFailure {
        Toast.makeText(context, "分享失败：${it.message}", Toast.LENGTH_LONG).show()
    }
}

private fun formatFileSize(n: Long): String = when {
    n < 1024 -> "$n B"
    n < 1024 * 1024 -> "%.1f KB".format(n / 1024.0)
    else -> "%.2f MB".format(n / 1048576.0)
}


@Composable
private fun ComponentsTab(
    activeDistro: String?,
    onOpenOverview: () -> Unit,
    onOpenDesktop: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val runtime = remember { LinuxRuntimeProvider.runtime(context) }
    val compMgr = remember { LinuxRuntimeProvider.components(context) }
    val compState by compMgr.state.collectAsStateWithLifecycle()
    val rtStatus by runtime.status.collectAsStateWithLifecycle()

    var targetDistro by remember { mutableStateOf(activeDistro ?: rtStatus.activeDistro ?: "debian") }
    var uninstallSpec by remember { mutableStateOf<com.aibox.domain.linux.LinuxComponentSpec?>(null) }

    LaunchedEffect(activeDistro, rtStatus.activeDistro) {
        if (activeDistro != null) targetDistro = activeDistro
    }
    LaunchedEffect(targetDistro, rtStatus.installedIds) {
        compMgr.syncDistro(targetDistro)
        if (targetDistro in rtStatus.installedIds && !compState.installing) {
            compMgr.verifyInstalled(targetDistro)
        }
    }

    if (rtStatus.installedIds.isEmpty()) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("先安装 Linux 系统底座", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.titleLarge, fontWeight = FontWeight.SemiBold)
            Text("工作区已内置且开箱可用；工具、Chromium 浏览器、桌面环境都属于按需组件，需要先装进一个 Linux 系统底座（Alpine 3.8MB 或 Debian 12 95MB）里。", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.label, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = onOpenOverview) { Text("去安装 Linux 底座", fontFamily = FontFamily.SansSerif) }
        }
        return
    }

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("组件安装到哪个系统底座", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ProotLinuxRuntime.specs.filter { it.id in rtStatus.installedIds }.forEach { spec ->
                FilterChip(
                    selected = targetDistro == spec.id,
                    onClick = { if (!compState.installing) targetDistro = spec.id },
                    label = { Text(spec.id, fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption) }
                )
            }
            OutlinedButton(onClick = { scope.launch { compMgr.verifyInstalled(targetDistro) } }, enabled = !compState.installing && !compState.verifying) {
                Text(if (compState.verifying) "自检中" else "自检状态", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption)
            }
        }

        Text(
            "全部组件按需在线安装，不占 APK 体积；安装过程不删工作区与上传文件。浏览器/桌面组件下载量较大，建议在 Wi-Fi 下进行。",
            fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (compState.installing || compState.stage.isNotBlank()) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(compState.stage, fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, color = MaterialTheme.colorScheme.onSurface)
                    if (compState.installing) {
                        AIBoxLinearProgress(progress = compState.progress.coerceIn(0f, 1f), modifier = Modifier.fillMaxWidth())
                        TextButton(onClick = { compMgr.requestCancel() }) {
                            Text("取消安装并终止进程", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, color = MaterialTheme.colorScheme.error)
                        }
                    }
                    if (compState.logTail.isNotBlank()) {
                        SelectionContainer {
                            Text(
                                compState.logTail.takeLast(1800),
                                fontFamily = FontFamily.Monospace, fontSize = TypeScale.meta, lineHeight = 14.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp).verticalScroll(rememberScrollState())
                            )
                        }
                    }
                }
            }
        }

        compState.lastError?.let { err ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                SelectionContainer {
                    Text("失败详情：\n$err", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.padding(14.dp))
                }
            }
        }

        com.aibox.domain.linux.LinuxComponentManager.specs.forEach { spec ->
            val installed = spec.id in compState.installedIds
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (installed) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f) else MaterialTheme.colorScheme.surfaceContainerLow
                ),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(spec.title, fontFamily = FontFamily.SansSerif, fontSize = TypeScale.bodyLarge, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        Text(
                            if (installed) "已安装 · 自检通过" else "未安装",
                            fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption,
                            color = if (installed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(spec.subtitle, fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("包体积参考：" + spec.downloadLabel(targetDistro), fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, color = MaterialTheme.colorScheme.primary)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (!installed) {
                            Button(
                                onClick = { scope.launch { compMgr.installComponents(listOf(spec.id), targetDistro) } },
                                enabled = !compState.installing,
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)
                            ) { Text("按需安装", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption) }
                        } else {
                            OutlinedButton(
                                onClick = { scope.launch { compMgr.installComponents(listOf(spec.id), targetDistro) } },
                                enabled = !compState.installing,
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                            ) { Text("重新安装/补齐", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption) }
                        }
                        if (installed) {
                            TextButton(onClick = { uninstallSpec = spec }, enabled = !compState.installing) {
                                Text("卸载组件", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, color = MaterialTheme.colorScheme.error)
                            }
                        }
                        if (spec.id == "desktop" && installed) {
                            OutlinedButton(onClick = onOpenDesktop, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                                Text("去启动桌面", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption)
                            }
                        }
                    }
                }
            }
        }
    }

    uninstallSpec?.let { spec ->
        AlertDialog(
            onDismissRequest = { uninstallSpec = null },
            title = { Text("卸载「${spec.title}」？") },
            text = { Text("只通过包管理器移除这些软件包，不删除工作区目录里的用户文件。") },
            confirmButton = {
                TextButton(onClick = {
                    uninstallSpec = null
                    scope.launch { compMgr.uninstallComponent(spec.id, targetDistro) }
                }) { Text("卸载", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { uninstallSpec = null }) { Text("取消") } }
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun DesktopTab(
    activeDistro: String?,
    onOpenComponents: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val session = remember { LinuxRuntimeProvider.desktop(context) }
    val dState by session.state.collectAsStateWithLifecycle()
    var reloadTick by remember { mutableIntStateOf(0) }
    var lastLoadedUrl by remember { mutableStateOf("") }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var showDiag by remember { mutableStateOf(false) }
    var webDiag by remember { mutableStateOf("") }
    val toolRepo = remember { ToolSettingsRepository(context) }
    val scopeState by toolRepo.scopeStateFlow.collectAsStateWithLifecycle(initialValue = ToolScopeState())
    val cloudToolIds = scopeState.effective(ToolScope.CLOUD)
    val localToolIds = scopeState.effective(ToolScope.LOCAL)
    val aiEnabled = listOf("desktop_observe", "desktop_act").all {
        it in cloudToolIds && it in localToolIds
    }

    Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(dState.statusText, fontFamily = FontFamily.SansSerif, fontSize = TypeScale.label, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                if (dState.starting) {
                    AIBoxLinearProgress(progress = null, modifier = Modifier.fillMaxWidth())
                }
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { LinuxDesktopService.start(context, activeDistro) },
                        enabled = !dState.starting,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                    ) { Text(if (dState.running) "重启桌面" else "启动桌面", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption) }
                    OutlinedButton(
                        onClick = { session.stop() },
                        enabled = dState.running || dState.starting,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) { Text("停止桌面", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption) }
                    if (dState.running) {
                        OutlinedButton(onClick = { reloadTick++ }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                            Text("重载画面", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption)
                        }
                    }
                    if (dState.diagnostics.isNotBlank() || dState.lastError != null || webDiag.isNotBlank()) {
                        TextButton(
                            onClick = { showDiag = !showDiag },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) { Text(if (showDiag) "收起诊断" else "诊断", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption) }
                    }
                    TextButton(onClick = onOpenComponents) { Text("组件中心", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption) }
                }
                if (dState.running) {
                    Text(
                        "noVNC 仅本机回环监听：127.0.0.1:${dState.webPort} · 连接密码 ${dState.password} · Chromium CDP 9222（仅回环）",
                        fontFamily = FontFamily.SansSerif, fontSize = TypeScale.meta, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                dState.lastError?.let {
                    Text(it, fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, lineHeight = 16.sp, color = MaterialTheme.colorScheme.error)
                }
                if (showDiag) {
                    val diagText = buildString {
                        if (dState.diagnostics.isNotBlank()) append(dState.diagnostics)
                        if (webDiag.isNotBlank()) {
                            if (isNotEmpty()) append('\n')
                            append("== WebView ==\n").append(webDiag)
                        }
                    }
                    if (diagText.isNotBlank()) {
                        SelectionContainer {
                            Text(
                                diagText,
                                fontFamily = FontFamily.Monospace,
                                fontSize = TypeScale.meta,
                                lineHeight = 14.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 220.dp)
                                    .verticalScroll(rememberScrollState())
                            )
                        }
                    }
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("AI 操控桌面（实验）", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.label, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                    Text(
                        if (aiEnabled) "已启用" else "未启用",
                        fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption,
                        color = if (aiEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    "启用后模型可调用 desktop_observe 查看屏幕与窗口（只读自动执行），desktop_act 点击/拖动/输入/按键（每步都会弹窗确认）。仅作用于本沙盒桌面，不影响手机系统；使用时桌面需保持运行。首次截图若缺少 scrot 会自动尝试安装，也可在组件中心重装「轻桌面环境」补齐。",
                    fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!aiEnabled) {
                        Button(
                            onClick = {
                                scope.launch {
                                    toolRepo.setToolsEnabledForAllScopes(listOf("desktop_observe", "desktop_act"), true)
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) { Text("启用 AI 操控", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption) }
                    } else {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    toolRepo.setToolsEnabledForAllScopes(listOf("desktop_observe", "desktop_act"), false)
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) { Text("关闭 AI 操控", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption) }
                    }
                }
            }
        }

        if (dState.running && dState.url.isNotBlank()) {
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.weight(1f).fillMaxWidth()
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false
                            webViewClient = object : WebViewClient() {
                                override fun onReceivedError(
                                    view: WebView?,
                                    request: android.webkit.WebResourceRequest?,
                                    error: android.webkit.WebResourceError?
                                ) {
                                    webDiag = "load error ${error?.errorCode}: ${error?.description} ${request?.url}"
                                    super.onReceivedError(view, request, error)
                                }
                            }
                            webChromeClient = object : android.webkit.WebChromeClient() {
                                override fun onConsoleMessage(
                                    consoleMessage: android.webkit.ConsoleMessage
                                ): Boolean {
                                    if (consoleMessage.messageLevel() == android.webkit.ConsoleMessage.MessageLevel.ERROR) {
                                        webDiag = (webDiag + "\nJS: " + consoleMessage.message()).takeLast(1500)
                                    }
                                    return super.onConsoleMessage(consoleMessage)
                                }
                            }
                            webViewRef = this
                        }
                    },
                    update = { wv ->
                        val key = "${dState.url}#$reloadTick"
                        if (lastLoadedUrl != key) {
                            lastLoadedUrl = key
                            wv.loadUrl(dState.url)
                        }
                    }
                )
                androidx.compose.runtime.DisposableEffect(Unit) {
                    onDispose {
                        runCatching { webViewRef?.stopLoading(); webViewRef?.destroy() }
                        webViewRef = null
                    }
                }
            }
        } else {
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center
            ) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("桌面按需运行 · 用完可停", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.bodyLarge, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                    Text("1. 首次使用先到「组件中心」安装「Chromium 浏览器栈」与「轻桌面环境 + 远程画面」；\n2. 回到本页点「启动桌面」（自动拉起前台服务保活）；\n3. 下方内嵌 WebView 直接显示 Linux 桌面，支持触控操作。", fontFamily = FontFamily.SansSerif, fontSize = TypeScale.caption, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
