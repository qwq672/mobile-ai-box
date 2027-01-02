package com.aibox.ui.models

import com.aibox.ui.components.AIBoxLinearProgress
import com.aibox.ui.components.EnterReveal
import com.aibox.ui.ds.DsTopBar

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.ui.graphics.Color
import com.aibox.ui.ds.dsProgressiveGlass
import com.aibox.ui.theme.GLASS_OFF
import com.aibox.ui.theme.LocalGlassMode
import com.aibox.ui.theme.glassSource
import com.aibox.ui.theme.rememberAIBoxHazeState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aibox.data.model.ModelInfo
import com.aibox.domain.download.RemoteGgufFile
import com.aibox.ui.components.UnifiedModelCard
import com.aibox.ui.download.DownloadViewModel
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ModelsScreen(
    vm: ModelsViewModel = viewModel(),
    dl: DownloadViewModel = viewModel(),
    onAddCloudModel: () -> Unit = {},
    onEditCloudModel: (Long) -> Unit = {},
    onOpenNetworkDownload: () -> Unit = {},
    onOpenLogs: () -> Unit = {}
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val dlUi by dl.ui.collectAsStateWithLifecycle()
    val snackbarHost = remember { SnackbarHostState() }

    val settingsRepo = remember { com.aibox.AIBoxApp.instance.container.settingsRepository }
    val scope = rememberCoroutineScope()
    var localInfoTarget by remember { mutableStateOf<ModelInfo?>(null) }
    var providerInfoTarget by remember { mutableStateOf<Pair<String, List<com.aibox.data.repo.CloudModelProfile>>?>(null) }

    var addSheetOpen by remember { mutableStateOf(false) }

    val pickFile = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? -> uri?.let { vm.importFromUri(it) } }

    val launchImport = {
        pickFile.launch(arrayOf("application/octet-stream", "*/*"))
    }

    var deleteTarget by remember { mutableStateOf<ModelInfo?>(null) }
    // note 10：重命名目标与输入
    var renameTarget by remember { mutableStateOf<ModelInfo?>(null) }
    var renameText by remember { mutableStateOf("") }

    // 云端供应商卡的"选模型"底部面板：值为点开的供应商显示名；null=关闭
    var modelPickerProvider by remember { mutableStateOf<String?>(null) }
    // 待删除的云端供应商（显示名 + 组），确认后整组删除
    var cloudDeleteGroup by remember { mutableStateOf<Pair<String, List<com.aibox.data.repo.CloudModelProfile>>?>(null) }
    val balanceStates by vm.balances.collectAsStateWithLifecycle()
    LaunchedEffect(ui.cloudModels) { vm.checkBalancesAuto() }

    // P4-A：批量管理态。仅作用于已下载的本地模型（云端模型结构不同，保持单删）。
    var manageMode by remember { mutableStateOf(false) }
    var selectedLocalIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var batchDeleteConfirm by remember { mutableStateOf(false) }

    // 模型侧错误用 snackbar
    LaunchedEffect(ui.error) {
        ui.error?.let { msg ->
            snackbarHost.showSnackbar(msg)
            vm.clearError()
        }
    }
    // 下载侧错误用 snackbar
    LaunchedEffect(dlUi.error) {
        dlUi.error?.let { msg ->
            snackbarHost.showSnackbar(msg)
            dl.clearError()
        }
    }

    val drawerState = com.aibox.ui.nav.LocalDrawerState.current

    val hazeState = rememberAIBoxHazeState()
    val glassMode = LocalGlassMode.current

    Scaffold(
        topBar = {
            DsTopBar(
                modifier = Modifier.dsProgressiveGlass(hazeState, MaterialTheme.colorScheme.background, glassMode, isTop = true),
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent),
                navigationIcon = {
                    IconButton(onClick = { scope.launch { drawerState.open() } }) {
                        Icon(com.aibox.ui.components.AIBoxIcons.Menu, contentDescription = "菜单")
                    }
                },
                title = { Text("模型", fontFamily = com.aibox.ui.theme.NotoSerifScFamily, fontSize = 21.sp, fontWeight = FontWeight.SemiBold) },
                actions = {
                    if (!manageMode) {
                        IconButton(onClick = { addSheetOpen = true }) {
                            Icon(Icons.Outlined.Add, contentDescription = "添加模型/供应商")
                        }
                    }
                    // P4-A：管理态切换。退出管理时清空选中集。
                    IconButton(onClick = {
                        manageMode = !manageMode
                        if (!manageMode) selectedLocalIds = emptySet()
                    }) {
                        Icon(
                            if (manageMode) Icons.Outlined.Check else Icons.Outlined.Edit,
                            contentDescription = if (manageMode) "退出管理" else "管理模型"
                        )
                    }
                    IconButton(onClick = onOpenLogs) {
                        Icon(Icons.Outlined.ReceiptLong, contentDescription = "运行日志")
                    }
                }
            )
        },
        floatingActionButton = {},
        bottomBar = {
          Column {
            // P4-A：管理态底部批量操作栏
            if (manageMode) {
                Surface(
                    modifier = Modifier.navigationBarsPadding(),
                    tonalElevation = 3.dp,
                    color = MaterialTheme.colorScheme.surfaceContainerLow
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "已选 ${selectedLocalIds.size} 项",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = {
                            selectedLocalIds = if (selectedLocalIds.size == ui.models.size) {
                                emptySet()
                            } else {
                                ui.models.map { it.id }.toSet()
                            }
                        }) {
                            Text(if (selectedLocalIds.size == ui.models.size && ui.models.isNotEmpty()) "取消全选" else "全选")
                        }
                        FilledTonalButton(
                            onClick = { if (selectedLocalIds.isNotEmpty()) batchDeleteConfirm = true },
                            enabled = selectedLocalIds.isNotEmpty()
                        ) {
                            Icon(Icons.Outlined.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.size(6.dp))
                            Text("删除")
                        }
                    }
                }
            }
          }
        },
        snackbarHost = { SnackbarHost(snackbarHost) }
    ) { inner ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .glassSource(hazeState, glassMode != GLASS_OFF),
            contentPadding = PaddingValues(
                start = com.aibox.ui.theme.DesignTokens.spacing20,
                end = com.aibox.ui.theme.DesignTokens.spacing20,
                top = inner.calculateTopPadding() + 8.dp,
                bottom = inner.calculateBottomPadding() + 24.dp
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // ===== 顶部进度条（导入 / 加载时） =====
            if (ui.importing || ui.loading) {
                item(key = "top_progress") {
                    EnterReveal(index = 0) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        AIBoxLinearProgress(progress = null, modifier = Modifier.fillMaxWidth())
                        Text(
                            if (ui.importing) "正在导入…" else "正在加载模型…",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    }
                }
            }

            // ===== Section 0: 云端 LLM（按供应商分组，Provider 化）=====
            item(key = "header_cloud") {
                EnterReveal(index = 1) {
                SectionHeader(
                    icon = Icons.Outlined.Cloud,
                    title = "云端 LLM",
                    count = ui.cloudModels.filter { !it.isImage }.map { it.displayProviderName }.distinct().size
                )
                }
            }
            val llmByProvider = ui.cloudModels.filter { !it.isImage }
                .groupBy { it.displayProviderName }
            if (llmByProvider.isEmpty()) {
                item(key = "empty_cloud") {
                    EnterReveal(index = 2) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        ),
                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
                    ) {
                        Column(
                            Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text("还没有云端供应商", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "添加一个模型供应商（DeepSeek / OpenRouter / OpenAI 等），填一次 Key 即可拉出模型列表，和本地模型一起切换。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            FilledTonalButton(onClick = onAddCloudModel) {
                                Icon(Icons.Outlined.Add, contentDescription = null)
                                Spacer(Modifier.size(6.dp))
                                Text("添加模型供应商")
                            }
                        }
                    }
                    }
                }
            } else {
                // 一个供应商一张卡（模型页共识 §2/§3）：
                // 卡片只表达"这个供应商"，点卡片打开底部面板列出它名下的模型供选择当前使用。
                // 不再把每个模型平铺成一张卡——那会把 DeepSeek 的 flash / pro 拆成两行，
                // 既和供应商概念重复，也让列表变长、卡片看起来"各玩各的"。
                items(items = llmByProvider.toList(), key = { "provider_${it.first}" }) { (providerName, profiles) ->
                    EnterReveal(index = 1) {
                    CloudProviderCard(
                        providerName = providerName,
                        profiles = profiles,
                        activeCloudId = ui.activeCloudId,
                        lowBalanceText = profiles.firstOrNull()?.let {
                            balanceStates["${it.providerId}|${it.baseUrl.trim()}"]?.lowBadge
                        },
                        onOpenPicker = { modelPickerProvider = providerName },
                        onInfo = { providerInfoTarget = providerName to profiles },
                        onEdit = { profiles.firstOrNull()?.let { onEditCloudModel(it.id) } },
                        onDelete = { cloudDeleteGroup = providerName to profiles }
                    )
                    }
                }
            }

            // 生图分组本期不接管线，按共识隐藏：不做就别占版面、不暴露内部排期说明。
            // 保留 isImage 的数据（编辑页仍可存 kind=image），只是不在主列表渲染。

            // ===== QNN (HTP AOT) 运行时与模型包面板 =====
            item(key = "qnn_panel") {
                EnterReveal(index = 2) { QnnPanelCard(vm = vm) }
            }

            // ===== Section 1: 本地 LLM（已下载模型）=====
            item(key = "header_local") {
                EnterReveal(index = 3) {
                SectionHeader(
                    icon = Icons.Outlined.Memory,
                    title = "本地 LLM · 已下载",
                    count = ui.models.size
                )
                }
            }

            if (ui.models.isEmpty() && !ui.importing) {
                item(key = "empty_local") {
                    EnterReveal(index = 3) { EmptyDownloadedState(onImport = launchImport) }
                }
            } else {
                items(items = ui.models, key = { it.id }) { m ->
                    val active = ui.activeId == m.id
                    if (manageMode) {
                        // P4-A：管理态——独立行 + 长按/点击切换选中，不触发激活
                        val selected = m.id in selectedLocalIds
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .combinedClickable(
                                    onClick = {
                                        selectedLocalIds = if (selected) selectedLocalIds - m.id
                                        else selectedLocalIds + m.id
                                    },
                                    onLongClick = {
                                        selectedLocalIds = if (selected) selectedLocalIds - m.id
                                        else selectedLocalIds + m.id
                                    }
                                ),
                            shape = MaterialTheme.shapes.medium,
                            colors = CardDefaults.cardColors(
                                containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer
                                else MaterialTheme.colorScheme.surfaceContainerLow
                            ),
                            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                // 点击/长按统一由外层 combinedClickable 处理；Checkbox 只做状态显示，
                                // 避免内外两层都 toggle 导致点勾选框等于没点。
                                Checkbox(checked = selected, onCheckedChange = {})
                                Spacer(Modifier.size(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        m.name,
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        buildString {
                                            append(listOfNotNull(m.params, m.quant, formatSize(m.sizeMb)).joinToString(" · "))
                                            if (ui.visionCompanions.containsKey(m.id)) append(" · 附带视觉组件")
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    } else {
                        // 普通态——与云端卡同一骨架：UnifiedModelCard + 固定操作槽。
                        // 重命名/删除两个图标放进 actions，卡片高度不再被内容顶变。
                        UnifiedModelCard(
                            title = m.name,
                            subtitle = buildString {
                                append(listOfNotNull(m.arch?.takeIf { it.isNotBlank() }, m.quant?.uppercase(), m.params, formatSize(m.sizeMb)).joinToString(" · "))
                            },
                            icon = com.aibox.ui.components.ModelFunctionIcons.local((m.arch ?: "") + " " + m.name),
                            isActive = active,
                            familyChip = com.aibox.ui.components.detectModelFamily(m.name, m.arch),
                            statusChip = if (ui.visionCompanions.containsKey(m.id)) "视觉组件" else null,
                            loading = ui.loading && ui.activeId == m.id,
                            onInfo = { localInfoTarget = m },
                            onClick = { vm.activate(m.id) },
                            onLongClick = { renameTarget = m; renameText = m.name },
                            actions = {
                                IconButton(
                                    onClick = { renameTarget = m; renameText = m.name },
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(
                                        Icons.Outlined.Edit,
                                        contentDescription = "重命名",
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        )
                    }
                }
            }

            // ===== Section 2: 推荐一键下载 =====
            item(key = "header_prefab") {
                EnterReveal(index = 4) {
                SectionHeader(
                    icon = Icons.Outlined.Verified,
                    title = "推荐一键下载",
                    count = dl.prefabs.size
                )
                }
            }

            items(items = dl.prefabs, key = { it.file }) { p ->
                PrefabRow(
                    label = p.label,
                    note = p.note,
                    task = dlUi.tasks[p.file],
                    onDownload = { dl.downloadPrefab(p) },
                    onPause = { dl.pausePrefab(p) },
                    onResume = { dl.downloadPrefab(p) },
                    onStop = { dl.stopPrefab(p) }
                )
            }

            // 本地生图分组本期不接管线，按共识隐藏（同云端生图）。

            // ===== Section 3: 下载设置 =====
            stickyHeader(key = "header_dl") {
                SectionHeader(
                    icon = Icons.Outlined.CloudDownload,
                    title = "下载设置"
                )
            }

            item(key = "dl_settings") {
                EnterReveal(index = 5) {
                DownloadSourceCard(
                    sources = dlUi.sources,
                    currentSourceId = dlUi.currentSourceId,
                    fallback = dlUi.hfMirrorFallback,
                    onSelectSource = dl::selectSource,
                    onFallbackChange = { on ->
                        scope.launch { settingsRepo.setHfMirrorFallback(on) }
                    }
                )
                }
            }

            item(key = "network_download") {
                EnterReveal(index = 6) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onOpenNetworkDownload)
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Outlined.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.size(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("搜索并下载模型", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "按关键词搜索仓库，选择量化版本后下载",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            Icons.AutoMirrored.Outlined.ArrowForward,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                }
            }

            item(key = "bottom_spacer") {
                Spacer(Modifier.height(8.dp))
            }
        }
    }

    // 统一「添加模型」入口：云端 / 本地 / 网络下载
    if (addSheetOpen) {
        ModalBottomSheet(
            onDismissRequest = { addSheetOpen = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(Modifier.padding(bottom = 16.dp)) {
                Text(
                    "添加模型",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
                )
                AddModelAction(
                    icon = Icons.Outlined.Cloud,
                    title = "添加模型供应商",
                    subtitle = "DeepSeek / OpenRouter / OpenAI 等，一次配好自动拉模型"
                ) {
                    addSheetOpen = false
                    onAddCloudModel()
                }
                AddModelAction(
                    icon = Icons.Outlined.Memory,
                    title = "添加已下载的本地模型",
                    subtitle = "导入手机里的 .gguf 文件"
                ) {
                    addSheetOpen = false
                    launchImport()
                }
                AddModelAction(
                    icon = Icons.Outlined.CloudDownload,
                    title = "从网络下载模型",
                    subtitle = "通过 Hugging Face / HF-Mirror / 魔搭搜索并下载"
                ) {
                    addSheetOpen = false
                    onOpenNetworkDownload()
                }
            }
        }
    }

    // note 10：重命名对话框（单例）
    renameTarget?.let { m ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("重命名模型") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("显示名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (renameText.trim().isNotEmpty()) vm.rename(m, renameText)
                    renameTarget = null
                }) { Text("保存") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        renameTarget = null
                        deleteTarget = m
                    }) { Text("删除模型", color = MaterialTheme.colorScheme.error) }
                    Spacer(Modifier.size(4.dp))
                    TextButton(onClick = { renameTarget = null }) { Text("取消") }
                }
            }
        )
    }

    // 删除确认对话框
    deleteTarget?.let { m ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除模型？") },
            text = { Text("将永久删除 ${m.name}（${formatSize(m.sizeMb)}）。此操作不可撤销。") },
            confirmButton = {
                TextButton(onClick = {
                    vm.delete(m)
                    deleteTarget = null
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("取消") }
            }
        )
    }

    // P4-A：批量删除确认对话框
    if (batchDeleteConfirm) {
        val count = selectedLocalIds.size
        AlertDialog(
            onDismissRequest = { batchDeleteConfirm = false },
            title = { Text("批量删除模型？") },
            text = { Text("将永久删除已选的 $count 个模型。此操作不可撤销。") },
            confirmButton = {
                TextButton(onClick = {
                    ui.models.filter { it.id in selectedLocalIds }.forEach { vm.delete(it) }
                    selectedLocalIds = emptySet()
                    manageMode = false
                    batchDeleteConfirm = false
                }) { Text("删除 $count 项", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { batchDeleteConfirm = false }) { Text("取消") }
            }
        )
    }

    // 云端供应商卡 → 选模型底部面板：列出该供应商名下所有模型，点选即设为当前使用
    modelPickerProvider?.let { providerName ->
        val group = ui.cloudModels.filter { !it.isImage && it.displayProviderName == providerName }
        ModalBottomSheet(
            onDismissRequest = { modelPickerProvider = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = 24.dp)
            ) {
                Text(
                    "$providerName · 选择模型",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
                )
                Text(
                    "点选后即设为当前使用的模型；隐藏的模型仍保留配置，可随时恢复。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 2.dp)
                )
                val rep = group.firstOrNull()
                if (rep != null) {
                    val bKey = "${rep.providerId}|${rep.baseUrl.trim()}"
                    val bState = balanceStates[bKey]
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            bState?.text?.takeIf { it.isNotBlank() } ?: "余额查询（支持 DeepSeek / OpenRouter / Kimi / 硅基流动）",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (bState?.lowBadge != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = { vm.refreshGroupBalance(rep) },
                            enabled = bState?.loading != true
                        ) {
                            Text(if (bState?.loading == true) "查询中" else "查询/刷新", fontSize = 12.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.SansSerif)
                        }
                    }
                }
                group.forEach { profile ->
                    val active = ui.activeCloudId == profile.id
                    val rowBrand = com.aibox.ui.components.BrandIconResolver.resolve(
                        providerId = profile.providerId,
                        protocol = profile.protocol,
                        baseUrl = profile.baseUrl,
                        providerName = profile.displayProviderName,
                        model = profile.model,
                        iconKey = profile.iconKey
                    )
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                vm.activateCloud(profile)
                                modelPickerProvider = null
                            }
                            .padding(horizontal = 24.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        com.aibox.ui.components.BrandIcon(
                            brandKey = rowBrand,
                            size = 18.dp,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.size(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                profile.model,
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (active) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (!profile.visible) {
                                Text(
                                    "已隐藏",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        if (active) {
                            Icon(
                                Icons.Outlined.Check,
                                contentDescription = "使用中",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        } else {
                            IconButton(onClick = { vm.setCloudVisible(profile.id, !profile.visible) }) {
                                Icon(
                                    if (profile.visible) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
                                    contentDescription = if (profile.visible) "隐藏" else "显示",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    localInfoTarget?.let { target ->
        LocalModelInfoDialog(model = target, onDismiss = { localInfoTarget = null })
    }
    providerInfoTarget?.let { (pname, list) ->
        AlertDialog(
            onDismissRequest = { providerInfoTarget = null },
            title = { Text(pname, fontFamily = com.aibox.ui.theme.NotoSerifScFamily, fontSize = 18.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val first = list.firstOrNull()
                    Text("共 ${list.size} 个已配置模型 · ${list.count { it.visible }} 个已显示", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (first != null) {
                        Text("协议：${first.protocol}", fontSize = 12.5.sp)
                        Text("接口：${first.baseUrl}", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Text("模型列表：" + list.take(6).joinToString("、") { it.model } + if (list.size > 6) " 等" else "", fontSize = 12.sp, lineHeight = 18.sp)
                }
            },
            confirmButton = { TextButton(onClick = { providerInfoTarget = null }) { Text("关闭") } }
        )
    }

    // 云端供应商整组删除确认
    cloudDeleteGroup?.let { (providerName, profiles) ->
    AlertDialog(
            onDismissRequest = { cloudDeleteGroup = null },
            title = { Text("删除供应商「$providerName」？") },
            text = {
                Text(
                    "将删除该供应商下全部 ${profiles.size} 个模型配置；当前若正在使用，会同时关闭云端。" +
                        "此操作不影响历史会话记录。"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    profiles.firstOrNull()?.let { vm.deleteCloudGroup(it.providerId, it.baseUrl) }
                    cloudDeleteGroup = null
                }) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { cloudDeleteGroup = null }) { Text("取消") }
            }
        )
    }
}

/* ---------------- Section Header ---------------- */

@Composable
private fun SectionHeader(
    icon: ImageVector,
    title: String,
    count: Int? = null
) {
    // 轻量分组头：不再做成“大按钮”，保证和卡片分层；sticky 时用背景色挡住内容
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.background
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, top = 10.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.SemiBold
            )
            if (count != null) {
                Text(
                    count.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                )
            }
        }
    }
}

/* ---------------- Empty States ---------------- */

@Composable
private fun EmptyDownloadedState(onImport: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Outlined.Memory,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(36.dp)
                )
            }
            Text(
                "还没有模型",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                "从下方「推荐一键下载」拉一个，或点右下角按钮导入已下载的 .gguf 文件",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(onClick = onImport) {
                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text("导入本地模型")
            }
        }
    }
}

/* ---------------- 下载源设置 ---------------- */

@Composable
private fun DownloadSourceCard(
    sources: List<com.aibox.domain.download.ModelSource>,
    currentSourceId: String,
    fallback: Boolean,
    onSelectSource: (String) -> Unit,
    onFallbackChange: (Boolean) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("下载源", style = MaterialTheme.typography.titleSmall)
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                sources.forEach { src ->
                    val short = when (src.id) {
                        "hf" -> "Hugging Face"
                        "hf_mirror" -> "HF-Mirror"
                        "modelscope" -> "魔搭"
                        else -> src.displayNameZh
                    }
                    FilterChip(
                        selected = src.id == currentSourceId,
                        onClick = { onSelectSource(src.id) },
                        modifier = Modifier.weight(1f),
                        label = {
                            Text(
                                short,
                                maxLines = 1,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    )
                }
            }
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            )
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("HF-Mirror 失败时改用 .net", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "hf-mirror.com 下载失败时自动重试 hf-mirror.net",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = fallback, onCheckedChange = onFallbackChange)
            }
        }
    }
}

/* ---------------- 添加模型入口 ---------------- */

@Composable
private fun AddModelAction(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Box(
            Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/* ---------------- Download Rows ---------------- */

@Composable
private fun PrefabRow(
    label: String,
    note: String,
    task: DownloadViewModel.DownloadTask?,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit
) {
    val state = task?.state ?: DownloadViewModel.TaskState.IDLE
    val pct = task?.percent ?: 0

    // 待下载/下载中模型：三类统一骨架之一（模型页共识 §2）
    val (subtitle, status, statusWarn) = when (state) {
        DownloadViewModel.TaskState.RUNNING -> {
            val total = task?.total ?: -1
            val speed = task?.speed ?: 0L
            val s = buildString {
                if (total > 0) append("${formatBytes(task?.downloaded ?: 0)} / ${formatBytes(total)}")
                if (speed > 0) { if (isNotEmpty()) append(" · "); append(formatSpeed(speed)) }
                if (isEmpty()) append("正在下载")
            }
            Triple(s, "$pct%", false)
        }
        DownloadViewModel.TaskState.PAUSED -> Triple("已暂停", "$pct%", false)
        DownloadViewModel.TaskState.FAILED -> Triple("下载失败，点重试", "失败", true)
        DownloadViewModel.TaskState.DONE -> Triple("已下载到本地", "完成", false)
        else -> Triple(note, null, false)
    }
    UnifiedModelCard(
        title = label,
        subtitle = subtitle,
        icon = Icons.Outlined.Memory,
        statusChip = status,
        statusIsWarning = statusWarn,
        actions = {
            when (state) {
                DownloadViewModel.TaskState.RUNNING -> {
                    SmallIconButton(Icons.Outlined.Pause, "暂停", onPause)
                    SmallIconButton(Icons.Outlined.Close, "停止", onStop)
                }
                DownloadViewModel.TaskState.PAUSED -> {
                    SmallIconButton(Icons.Outlined.PlayArrow, "继续", onResume)
                    SmallIconButton(Icons.Outlined.Close, "停止", onStop)
                }
                DownloadViewModel.TaskState.DONE -> SmallIconButton(Icons.Outlined.Verified, "已下载", onDownload)
                else -> SmallIconButton(
                    Icons.Outlined.Download,
                    if (state == DownloadViewModel.TaskState.FAILED) "重试" else "下载",
                    onDownload
                )
            }
        }
    )
}

@Composable
private fun SmallIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    onClick: () -> Unit
) {
    IconButton(onClick = onClick, modifier = Modifier.size(36.dp)) {
        Icon(
            icon,
            contentDescription = description,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
internal fun RemoteFileRow(file: RemoteGgufFile, progress: Int, onDownload: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Outlined.Download,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.size(8.dp))
                Text(
                    file.path.substringAfterLast('/'),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                if (file.sizeBytes > 0) {
                    Text(
                        formatBytes(file.sizeBytes),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            when {
                progress in 1..99 -> {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AIBoxLinearProgress(
                            progress = progress / 100f,
                            modifier = Modifier.weight(1f),
                            height = 6.dp
                        )
                        Spacer(Modifier.size(10.dp))
                        Text(
                            "$progress%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                progress >= 100 -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Outlined.Verified,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.size(6.dp))
                        Text("已下载", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                    }
                }
                else -> {
                    FilledTonalButton(
                        onClick = onDownload,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(8.dp))
                        Text("下载")
                    }
                }
            }
        }
    }
}

/* ---------------- Utils ---------------- */

private fun formatSize(mb: Long): String =
    if (mb >= 1024) "%.2f GB".format(mb / 1024.0) else "$mb MB"

internal fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> "%.2f GB".format(bytes / 1024.0 / 1024.0 / 1024.0)
    bytes >= 1024L * 1024 -> "%.1f MB".format(bytes / 1024.0 / 1024.0)
    else -> "$bytes B"
}

internal fun formatSpeed(bytesPerSecond: Long): String = when {
    bytesPerSecond >= 1024L * 1024 -> "%.1f MB/s".format(bytesPerSecond / 1024.0 / 1024.0)
    bytesPerSecond >= 1024L -> "%.0f KB/s".format(bytesPerSecond / 1024.0)
    else -> "$bytesPerSecond B/s"
}

/**
 * 云端供应商卡：一个供应商一张卡（模型页共识 §2/§3）。
 *
 * 与旧的 [CloudModelCard] 区别：旧版把同一供应商展开的每个模型平铺成一张卡，
 * 列表又长又重复；新版一张卡代表一个供应商，点卡片打开底部面板选"当前使用的模型"。
 * 卡内仍走 [UnifiedModelCard] 骨架，只换槽内内容：
 * - 副信息槽：模型数 + 当前模型摘要；
 * - 状态槽：该组有激活模型则"使用中" chip（不独占行）；
 * - 操作槽：编辑 / 删除整组。
 */
@Composable
private fun CloudProviderCard(
    providerName: String,
    profiles: List<com.aibox.data.repo.CloudModelProfile>,
    activeCloudId: Long,
    lowBalanceText: String? = null,
    onOpenPicker: () -> Unit,
    onInfo: (() -> Unit)? = null,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val activeInGroup = profiles.firstOrNull { it.id == activeCloudId }
    val allHidden = profiles.isNotEmpty() && profiles.all { !it.visible }
    val subtitle = buildString {
        append("${profiles.size} 个模型")
        if (activeInGroup != null) {
            append(" · 当前 ").append(activeInGroup.model)
        } else if (profiles.isNotEmpty()) {
            append(" · ").append(profiles.first().model)
        }
    }
    // 「使用中」不再重复画 chip（选中卡已有赤陶细描边 + 右侧对勾，避免挤掉「当前 xxx」副标题）；
    // 删除收进长按卡片确认，行尾只留一枚低干扰编辑图标，避免红垃圾桶误触与标题截断。
    val rep = profiles.firstOrNull()
    val brandKey = if (rep != null) com.aibox.ui.components.BrandIconResolver.resolve(
        providerId = rep.providerId,
        protocol = rep.protocol,
        baseUrl = rep.baseUrl,
        providerName = rep.displayProviderName,
        model = rep.model,
        iconKey = rep.iconKey
    ) else null
    val brandRes = com.aibox.ui.components.BrandIconResolver.resId(brandKey)
    val status = lowBalanceText ?: (if (allHidden) "已隐藏" else null)
    UnifiedModelCard(
        title = providerName,
        subtitle = subtitle,
        icon = Icons.Outlined.Cloud,
        iconPainter = brandRes?.let { androidx.compose.ui.res.painterResource(id = it) },
        isActive = activeInGroup != null,
        statusChip = status,
        statusIsWarning = lowBalanceText != null,
        onClick = onOpenPicker,
        onInfo = onInfo,
        onLongClick = onDelete,
        actions = {
            IconButton(onClick = onEdit, modifier = Modifier.size(34.dp)) {
                Icon(
                    Icons.Outlined.Edit,
                    contentDescription = "编辑供应商",
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    )
}

/**
 * 云端模型卡片（保留：供需要"单模型直接展示"的场景复用；当前主列表已改用 [CloudProviderCard]）。
 *
 * 假能力徽章修复（模型页共识 §5）：supportsAudio / builtinWebSearch / builtinUrlReader
 * 运行时全链路无消费，不再作为"能力"展示；只有 supportsVision 是真实契约，
 * 但它也不画成能力 chip，而是用来选"功能图标"（视觉/聊天）。这样卡片高度固定，
 * 且不会承诺 App 没兑现的能力。已隐藏是本地状态，降级为状态 chip。
 */
@Composable
private fun CloudModelCard(
    profile: com.aibox.data.repo.CloudModelProfile,
    isActive: Boolean,
    onActivate: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onToggleVisible: () -> Unit = {}
) {
    val subtitle = buildString {
        append(profile.model)
        if (profile.baseUrl.isNotBlank()) append(" · ").append(profile.baseUrl)
    }
    val status = when {
        isActive -> "使用中"
        !profile.visible -> "已隐藏"
        else -> null
    }
    UnifiedModelCard(
        title = profile.name,
        subtitle = subtitle,
        icon = com.aibox.ui.components.ModelFunctionIcons.cloud(profile.supportsVision),
        isActive = isActive,
        statusChip = status,
        statusIsWarning = !profile.visible,
        onClick = onActivate,
        actions = {
            IconButton(onClick = onToggleVisible, modifier = Modifier.size(34.dp)) {
                Icon(
                    if (profile.visible) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
                    contentDescription = if (profile.visible) "隐藏此模型" else "显示此模型",
                    modifier = Modifier.size(18.dp)
                )
            }
            IconButton(onClick = onEdit, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Outlined.Edit, contentDescription = "编辑", modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(34.dp)) {
                Icon(
                    Icons.Outlined.Delete,
                    contentDescription = "删除",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    )
}
