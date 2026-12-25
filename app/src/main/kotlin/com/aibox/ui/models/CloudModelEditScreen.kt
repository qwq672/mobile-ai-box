package com.aibox.ui.models

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aibox.AIBoxApp
import com.aibox.data.repo.CloudModelProfile
import com.aibox.domain.cloud.CloudBalance
import com.aibox.domain.cloud.CloudConfig
import com.aibox.domain.cloud.CloudProtocol
import com.aibox.domain.cloud.CloudProbe
import com.aibox.domain.cloud.CloudProbeFailure
import com.aibox.domain.cloud.CloudProbeResult
import com.aibox.ui.components.BrandIcon
import com.aibox.ui.components.BrandIconResolver
import com.aibox.ui.components.unified.AIBoxSheet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * 自定义添加 / 完整编辑模型供应商（Provider 化）。
 *
 * - 添加预设请走 [ProviderAddScreen] / [PresetProviderEditScreen]；这里不再重复顶部预设 FilterChip 行。
 * - 保留名称、Base URL、协议、Key、多模型列表 + 拉取、测试连接、查余额与高级提醒项。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CloudModelEditScreen(
    profileId: Long = 0L,
    onBack: () -> Unit
) {
    val repo = AIBoxApp.instance.container.cloudModelRepository
    val scope = rememberCoroutineScope()

    var loaded by remember { mutableStateOf(profileId <= 0L) }
    var providerId by remember { mutableStateOf("custom") }
    var providerName by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var baseUrl by remember { mutableStateOf("") }
    var modelIds by remember { mutableStateOf<List<String>>(emptyList()) }
    var modelInput by remember { mutableStateOf("") }
    var protocol by remember { mutableStateOf(CloudProtocol.OPENAI_CHAT) }
    var apiKey by remember { mutableStateOf("") }
    var keyVisible by remember { mutableStateOf(false) }
    var fetchedModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var fetchingModels by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var probeResult by remember { mutableStateOf<CloudProbeResult?>(null) }
    var probeMessage by remember { mutableStateOf<String?>(null) }
    var balance by remember { mutableStateOf<CloudBalance.Balance?>(null) }
    var balanceLoading by remember { mutableStateOf(false) }
    var vision by remember { mutableStateOf(false) }
    var audio by remember { mutableStateOf(false) }
    var builtinWeb by remember { mutableStateOf(false) }
    var builtinUrl by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    var iconKey by remember { mutableStateOf("") }
    var iconSheetOpen by remember { mutableStateOf(false) }
    var advancedOpen by remember { mutableStateOf(false) }
    var balancePath by remember { mutableStateOf("") }
    var balanceAlert by remember { mutableStateOf(false) }
    var balanceThreshold by remember { mutableStateOf("10") }
    var contextWindow by remember { mutableStateOf("") }
    var contextAlert by remember { mutableStateOf(false) }

    LaunchedEffect(profileId) {
        if (profileId > 0L) {
            repo.get(profileId)?.let { p ->
                providerId = p.providerId
                providerName = p.providerName.ifBlank { p.name }
                name = p.name
                baseUrl = p.baseUrl
                protocol = CloudProtocol.fromId(p.protocol)
                apiKey = p.apiKey
                vision = p.supportsVision
                audio = p.supportsAudio
                builtinWeb = p.builtinWebSearch
                builtinUrl = p.builtinUrlReader
                iconKey = p.iconKey
                balancePath = p.balancePath
                balanceAlert = p.balanceAlertEnabled
                balanceThreshold = p.balanceAlertThreshold.toString().removeSuffix(".0")
                contextWindow = if (p.contextWindowTokens > 0) p.contextWindowTokens.toString() else ""
                contextAlert = p.contextAlertEnabled
                modelIds = repo.listByGroup(p.providerId, p.baseUrl).map { it.model }
            }
            loaded = true
        }
    }

    val autoBrandKey = BrandIconResolver.resolve(providerId, protocol.id, baseUrl, providerName, modelIds.firstOrNull() ?: modelInput, "")

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                title = {
                    Text(
                        if (profileId > 0L) "编辑模型供应商" else "自定义添加供应商",
                        fontFamily = FontFamily.SansSerif,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 19.sp
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                )
            )
        }
    ) { inner ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(inner)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                if (profileId > 0L) "修改 Key、Base URL 或模型列表后保存，同组配置会同步更新。"
                else "支持 OpenAI 兼容接口、自建中转与本地服务；如需一键预设请返回选择预设。",
                fontFamily = FontFamily.SansSerif,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // 品牌图标（自动 / 手动）
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { iconSheetOpen = true }
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BrandIcon(
                        brandKey = if (iconKey.isNotBlank()) iconKey else autoBrandKey,
                        size = 24.dp,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("品牌图标", fontFamily = FontFamily.SansSerif, fontSize = 14.sp)
                        Text(
                            if (iconKey.isBlank()) "自动识别（按接口地址与名称匹配）"
                            else "手动指定：${BrandIconResolver.selectable.firstOrNull { it.first == iconKey }?.second ?: iconKey}",
                            fontFamily = FontFamily.SansSerif,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(Icons.Outlined.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            OutlinedTextField(
                value = providerName,
                onValueChange = { providerName = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("供应商名称（用于分组展示）", fontFamily = FontFamily.SansSerif) },
                placeholder = { Text("例：DeepSeek / 公司的中转", fontFamily = FontFamily.SansSerif) },
                singleLine = true
            )

            OutlinedTextField(
                value = baseUrl,
                onValueChange = { baseUrl = it; probeResult = null; balance = null },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Base URL", fontFamily = FontFamily.SansSerif) },
                placeholder = { Text("https://api.deepseek.com/v1", fontFamily = FontFamily.SansSerif) },
                singleLine = true
            )
            Text(
                "接口格式",
                fontFamily = FontFamily.SansSerif,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CloudProtocol.entries.forEach { p ->
                    FilterChip(
                        selected = protocol == p,
                        onClick = { protocol = p },
                        enabled = p.supported,
                        label = { Text(p.label, fontFamily = FontFamily.SansSerif) }
                    )
                }
            }

            OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it; probeResult = null; probeMessage = null; balance = null },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("API Key", fontFamily = FontFamily.SansSerif) },
                placeholder = { Text("sk-…（本地 Ollama 可留空）", fontFamily = FontFamily.SansSerif) },
                singleLine = true,
                visualTransformation = if (keyVisible) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { keyVisible = !keyVisible }) {
                        Icon(
                            if (keyVisible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            contentDescription = if (keyVisible) "隐藏 API Key" else "显示 API Key"
                        )
                    }
                }
            )

            Text(
                "模型列表（可添加多个）",
                fontFamily = FontFamily.SansSerif,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = modelInput,
                    onValueChange = { modelInput = it },
                    modifier = Modifier.weight(1f),
                    label = { Text("模型 ID", fontFamily = FontFamily.SansSerif) },
                    placeholder = { Text("deepseek-flash", fontFamily = FontFamily.SansSerif) },
                    singleLine = true
                )
                OutlinedButton(
                    onClick = {
                        val id = modelInput.trim()
                        if (id.isNotBlank()) {
                            if (id !in modelIds) modelIds = modelIds + id
                            modelInput = ""
                        }
                    },
                    enabled = modelInput.isNotBlank()
                ) { Text("添加", fontFamily = FontFamily.SansSerif) }
            }
            OutlinedButton(
                onClick = {
                    val base = baseUrl.trim().trimEnd('/')
                    if (base.isBlank()) {
                        probeMessage = "请先填写 Base URL"
                        return@OutlinedButton
                    }
                    fetchingModels = true
                    probeMessage = null
                    scope.launch {
                        try {
                            val probeModel = modelIds.firstOrNull() ?: modelInput.trim()
                            fetchedModels = CloudProbe.listModels(
                                CloudConfig(baseUrl = base, apiKey = apiKey.trim(), model = probeModel)
                            )
                            if (fetchedModels.isEmpty()) probeMessage = "接口没有返回可用聊天模型，可手动添加模型 ID"
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            probeMessage = (t as? CloudProbeFailure)?.error?.display
                                ?: (t.message ?: "获取模型列表失败")
                        } finally {
                            fetchingModels = false
                        }
                    }
                },
                enabled = !fetchingModels,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (fetchingModels) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Text("从接口获取模型列表", fontFamily = FontFamily.SansSerif)
                }
            }

            if (modelIds.isNotEmpty()) {
                modelIds.forEach { id ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(id, fontFamily = FontFamily.SansSerif, fontSize = 13.sp, modifier = Modifier.weight(1f), maxLines = 1)
                        IconButton(onClick = { modelIds = modelIds - id }) {
                            Icon(Icons.Outlined.Close, contentDescription = "移除 $id", modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }

            if (fetchedModels.isNotEmpty()) {
                Text(
                    "接口返回 ${fetchedModels.size} 个候选（点选添加/移除）",
                    fontFamily = FontFamily.SansSerif,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                fetchedModels.chunked(2).forEach { pair ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        pair.forEach { id ->
                            FilterChip(
                                modifier = Modifier.weight(1f),
                                selected = id in modelIds,
                                onClick = { modelIds = if (id in modelIds) modelIds - id else modelIds + id },
                                label = { Text(id, maxLines = 1, fontSize = 11.sp, fontFamily = FontFamily.SansSerif) },
                                leadingIcon = if (id in modelIds) {
                                    { Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(14.dp)) }
                                } else null
                            )
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        val base = baseUrl.trim().trimEnd('/')
                        val probeModel = modelIds.firstOrNull() ?: modelInput.trim()
                        if (base.isBlank() || probeModel.isBlank()) {
                            probeMessage = "请填 Base URL，并至少添加一个模型"
                            return@OutlinedButton
                        }
                        testing = true
                        probeResult = null
                        probeMessage = null
                        scope.launch {
                            val result = try {
                                CloudProbe.probe(
                                    CloudConfig(baseUrl = base, apiKey = apiKey.trim(), model = probeModel)
                                )
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (t: Throwable) {
                                CloudProbeResult(
                                    error = com.aibox.domain.cloud.CloudProbeError(
                                        com.aibox.domain.cloud.CloudProbeErrorKind.OTHER,
                                        null,
                                        (t.message ?: t.javaClass.simpleName).take(300)
                                    )
                                )
                            }
                            probeResult = result
                            result.detectedProtocol?.let { protocol = it }
                            testing = false
                        }
                    },
                    enabled = !testing,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (testing) "测试中…" else "测试连接", fontFamily = FontFamily.SansSerif)
                }
                OutlinedButton(
                    onClick = {
                        val base = baseUrl.trim()
                        if (base.isBlank() || apiKey.isBlank()) {
                            probeMessage = "余额查询需要填写 Base URL 与 API Key"
                            return@OutlinedButton
                        }
                        balanceLoading = true
                        balance = null
                        scope.launch {
                            balance = CloudBalance.query(
                                profileId = providerId,
                                baseUrl = base,
                                apiKey = apiKey.trim(),
                                providerName = providerName.trim(),
                                balancePath = balancePath.trim()
                            )
                            balanceLoading = false
                        }
                    },
                    enabled = !balanceLoading,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (balanceLoading) "查询中…" else "查询余额", fontFamily = FontFamily.SansSerif)
                }
            }
            probeResult?.let { r ->
                Text(
                    r.summary,
                    fontFamily = FontFamily.SansSerif,
                    fontSize = 12.sp,
                    color = if (r.success) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                )
            }
            balance?.let { b ->
                Text(
                    if (b.reason == CloudBalance.Reason.OK) b.summary else b.hint,
                    fontFamily = FontFamily.SansSerif,
                    fontSize = 12.sp,
                    color = if (b.available) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            probeMessage?.let {
                Text(it, fontFamily = FontFamily.SansSerif, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
            }

            Text("能力与内置工具", fontFamily = FontFamily.SansSerif, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            CapabilitySwitch("支持图片输入（多模态）", vision) { vision = it }
            Text("已接通真实图片输入链路；非视觉模型请勿开启。", fontFamily = FontFamily.SansSerif, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            CapabilitySwitch("支持音频输入（暂未接入，仅记录）", audio) { audio = it }
            val nativeKind = remember(baseUrl, modelIds, modelInput) {
                com.aibox.domain.cloud.NativeWebSearch.detectAny(baseUrl, (modelIds + listOf(modelInput)).filter { it.isNotBlank() })
                    ?: com.aibox.domain.cloud.NativeWebSearch.detectForHostHint(baseUrl)
            }
            if (nativeKind != null) {
                CapabilitySwitch("模型自带联网（官方 API）", builtinWeb) { builtinWeb = it }
                Text(
                    if (builtinWeb) {
                        "已接通：${nativeKind.detailLabel}。${nativeKind.billingNote}；开启后请求会自动关闭本地同名 web_search 工具防冲突（DeepSeek 等不支持模型会自动跳过）。"
                    } else "已接通真实参数（${nativeKind.detailLabel}）。开启后走官方原生联网；也可在聊天页「联网」面板临时切换。",
                    fontFamily = FontFamily.SansSerif, fontSize = 11.5.sp, lineHeight = 16.sp,
                    color = if (builtinWeb) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                CapabilitySwitch("模型自带联网（仅支持 Kimi / 通义 DashScope / 智谱）", checked = false, enabled = false) {}
                Text(
                    "当前 Base URL 不属于已接通原生联网的三家官方接口（不支持厂商绝不虚标原生联网）。请用下方「联网搜索（App 搜索工具）」获取网页信息。",
                    fontFamily = FontFamily.SansSerif, fontSize = 11.5.sp, lineHeight = 16.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            CapabilitySwitch("供应商自带 URL 阅读（暂未接入，仅记录）", builtinUrl) { builtinUrl = it }

            // 折叠高级项：余额路径 / 低额提醒 / 上下文窗口与提醒
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
            ) {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { advancedOpen = !advancedOpen }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("高级设置与提醒", fontFamily = FontFamily.SansSerif, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        Icon(if (advancedOpen) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null, modifier = Modifier.size(20.dp))
                    }
                    if (advancedOpen) {
                        OutlinedTextField(
                            value = balancePath,
                            onValueChange = { balancePath = it },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            label = { Text("自定义余额路径（可留空）", fontFamily = FontFamily.SansSerif) },
                            singleLine = true
                        )
                        Spacer(Modifier.height(8.dp))
                        CapabilitySwitch("余额监控与低额提醒", balanceAlert) { balanceAlert = it }
                        if (balanceAlert) {
                            OutlinedTextField(
                                value = balanceThreshold,
                                onValueChange = { balanceThreshold = it.filter { ch -> ch.isDigit() || ch == '.' } },
                                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                                label = { Text("低额阈值（如 10）", fontFamily = FontFamily.SansSerif) },
                                singleLine = true
                            )
                        }
                        OutlinedTextField(
                            value = contextWindow,
                            onValueChange = { contextWindow = it.filter { ch -> ch.isDigit() } },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            label = { Text("上下文窗口 tokens（如 128000）", fontFamily = FontFamily.SansSerif) },
                            singleLine = true
                        )
                        CapabilitySwitch("上下文占用 ≥85% 提醒", contextAlert) { contextAlert = it }
                    }
                }
            }

            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.SansSerif) }

            Spacer(Modifier.height(8.dp))
            Button(
                onClick = {
                    val finalIds = (modelIds + modelInput.trim()).map { it.trim() }.filter { it.isNotBlank() }.distinct()
                    val resolvedName = name.ifBlank { providerName }.ifBlank {
                        runCatching { java.net.URI(baseUrl.trim()).host.orEmpty() }.getOrDefault("").ifBlank { "自定义供应商" }
                    }
                    val displayProvider = providerName.trim().ifBlank { resolvedName }
                    if (baseUrl.isBlank() || finalIds.isEmpty()) {
                        error = "Base URL 不能为空，且至少添加一个模型"
                        return@Button
                    }
                    scope.launch {
                        runCatching {
                            repo.saveGroup(
                                CloudModelProfile(
                                    id = profileId,
                                    name = resolvedName.trim(),
                                    baseUrl = baseUrl.trim(),
                                    apiKey = apiKey.trim(),
                                    model = "",
                                    protocol = protocol.id,
                                    supportsVision = vision,
                                    supportsAudio = audio,
                                    builtinWebSearch = builtinWeb && nativeKind != null,
                                    builtinUrlReader = builtinUrl,
                                    providerId = providerId,
                                    providerName = displayProvider,
                                    visible = true,
                                    kind = "llm",
                                    iconKey = iconKey,
                                    balancePath = balancePath.trim(),
                                    balanceAlertEnabled = balanceAlert,
                                    balanceAlertThreshold = balanceThreshold.toDoubleOrNull() ?: 10.0,
                                    contextWindowTokens = contextWindow.toIntOrNull() ?: 0,
                                    contextAlertEnabled = contextAlert && (contextWindow.toIntOrNull() ?: 0) > 0
                                ),
                                finalIds
                            )
                        }.onSuccess { onBack() }
                            .onFailure { error = "保存失败：${it.message}" }
                    }
                },
                enabled = loaded,
                modifier = Modifier.fillMaxWidth().height(48.dp)
            ) { Text("保存供应商", fontFamily = FontFamily.SansSerif) }
            Spacer(Modifier.height(16.dp))
        }
    }

    if (iconSheetOpen) {
        AIBoxSheet(onDismiss = { iconSheetOpen = false }, title = "选择品牌图标") {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { iconKey = ""; iconSheetOpen = false }.padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(10.dp))
                    Text("自动识别（当前：${autoBrandKey ?: "无，回退通用图标"}）", fontFamily = FontFamily.SansSerif, fontSize = 14.sp)
                }
                HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                BrandIconResolver.selectable.chunked(4).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { (key, label) ->
                            val selected = iconKey == key
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .background(
                                        if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
                                        else MaterialTheme.colorScheme.surfaceContainerLow,
                                        RoundedCornerShape(10.dp)
                                    )
                                    .clickable { iconKey = key; iconSheetOpen = false }
                                    .padding(vertical = 10.dp, horizontal = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                BrandIcon(key, size = 22.dp, tint = MaterialTheme.colorScheme.onSurface)
                                Text(label, fontSize = 10.sp, fontFamily = FontFamily.SansSerif, maxLines = 1)
                            }
                        }
                        repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun CapabilitySwitch(title: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, fontFamily = FontFamily.SansSerif, fontSize = 13.sp, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f), modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}
