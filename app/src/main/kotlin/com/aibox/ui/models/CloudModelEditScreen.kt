package com.aibox.ui.models

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.aibox.AIBoxApp
import com.aibox.data.repo.CloudModelProfile
import com.aibox.domain.cloud.CloudBalance
import com.aibox.domain.cloud.CloudConfig
import com.aibox.domain.cloud.CloudPresets
import com.aibox.domain.cloud.CloudProtocol
import com.aibox.domain.cloud.CloudProbe
import com.aibox.domain.cloud.CloudProbeFailure
import com.aibox.domain.cloud.CloudProbeResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * 添加 / 编辑模型供应商（Provider 化）。
 *
 * 一个供应商 = 一份 Key + 一组模型：
 * - 选内置供应商或自定义名 → 填 Key → 自动拉模型列表（也可手动填模型 ID）
 * - 测试连接（验 Key + 验对话）、查余额（支持则显示，不支持静默降级）
 * - 保存后该供应商下的模型出现在模型列表，可按类别/供应商分组、显示/隐藏。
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
    var providerId by remember { mutableStateOf("deepseek") }
    var providerName by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var baseUrl by remember { mutableStateOf("") }
    // 多模型列表：一个供应商可配多个模型，保存时展开成多条 profile（共享 Key/协议/能力）。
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

    LaunchedEffect(profileId) {
        if (profileId > 0L) {
            repo.get(profileId)?.let { p ->
                providerId = p.providerId
                providerName = p.providerName
                name = p.name
                baseUrl = p.baseUrl
                protocol = CloudProtocol.fromId(p.protocol)
                apiKey = p.apiKey
                vision = p.supportsVision
                audio = p.supportsAudio
                builtinWeb = p.builtinWebSearch
                builtinUrl = p.builtinUrlReader
                // 回填该供应商下所有模型（一个供应商 = 一组模型）
                modelIds = repo.listByGroup(p.providerId, p.baseUrl).map { it.model }
            }
            loaded = true
        }
    }

    // 选供应商预设：填 baseUrl / 默认模型 / 供应商名 / 能力默认值
    fun applyPreset(presetId: String) {
        val preset = CloudPresets.byId(presetId) ?: return
        providerId = preset.id
        baseUrl = preset.baseUrl
        protocol = CloudProtocol.OPENAI_CHAT
        if (modelIds.isEmpty()) modelIds = listOf(preset.model)
        if (providerName.isBlank()) providerName = preset.label
        if (name.isBlank()) name = preset.label
        builtinWeb = preset.builtinWeb
        balance = null
        probeResult = null
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                title = { Text(if (profileId > 0L) "编辑模型供应商" else "添加模型供应商") }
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
                "选择供应商",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CloudPresets.all.forEach { preset ->
                    FilterChip(
                        selected = providerId == preset.id,
                        onClick = { applyPreset(preset.id) },
                        label = { Text(preset.label) }
                    )
                }
                FilterChip(
                    selected = providerId == "custom",
                    onClick = {
                        providerId = "custom"
                        balance = null
                    },
                    label = { Text("自定义") }
                )
            }

            OutlinedTextField(
                value = providerName,
                onValueChange = { providerName = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("供应商名称（可自定义）") },
                placeholder = { Text("例：主力 DS / 公司的中转") },
                singleLine = true
            )
            Text(
                "名称只用于分组展示，不会改变接口协议；协议在下方单独选择。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            OutlinedTextField(
                value = baseUrl,
                onValueChange = { baseUrl = it; probeResult = null; balance = null },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Base URL") },
                placeholder = { Text("https://api.deepseek.com/v1") },
                singleLine = true
            )
            Text(
                "接口格式",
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
                        label = { Text(p.label) }
                    )
                }
            }
            if (!protocol.supported) {
                Text(
                    "该格式尚未实现，保存后无法用于对话；请先选择 OpenAI Chat Completions。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it; probeResult = null; probeMessage = null; balance = null },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("API Key") },
                placeholder = { Text("sk-…（本地 Ollama 可留空）") },
                singleLine = true,
                visualTransformation = if (keyVisible) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                trailingIcon = {
                    IconButton(onClick = { keyVisible = !keyVisible }) {
                        Icon(
                            if (keyVisible) Icons.Outlined.VisibilityOff
                            else Icons.Outlined.Visibility,
                            contentDescription = if (keyVisible) "隐藏 API Key" else "显示 API Key"
                        )
                    }
                }
            )

            Text(
                "模型列表（可添加多个）",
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
                    label = { Text("模型 ID") },
                    placeholder = { Text("deepseek-chat") },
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
                ) { Text("添加") }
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
                            if (fetchedModels.isEmpty()) probeMessage = "接口没有返回模型列表，可手动添加模型 ID"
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
                    Text("从接口获取模型列表")
                }
            }

            // 已加入的模型（点 × 移除），可删除
            if (modelIds.isNotEmpty()) {
                Text(
                    "已添加 ${modelIds.size} 个模型",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                modelIds.forEach { id ->
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            id,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                            maxLines = 1
                        )
                        IconButton(onClick = { modelIds = modelIds - id }) {
                            Icon(Icons.Outlined.Close, contentDescription = "移除 $id", modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }

            // 接口拉回的候选模型：点 + 追加（不自动全加，避免 OpenRouter 上百个模型灌满）
            if (fetchedModels.isNotEmpty()) {
                Text(
                    "接口返回 ${fetchedModels.size} 个候选（点 + 添加）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    fetchedModels.forEach { id ->
                        FilterChip(
                            selected = id in modelIds,
                            onClick = {
                                modelIds = if (id in modelIds) modelIds - id else modelIds + id
                            },
                            label = { Text(id, maxLines = 1) },
                            leadingIcon = if (id in modelIds) {
                                { Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                            } else null
                        )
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
                    if (testing) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text("测试连接")
                    }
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
                                providerName = providerName.trim()
                            )
                            balanceLoading = false
                        }
                    },
                    enabled = !balanceLoading,
                    modifier = Modifier.weight(1f)
                ) {
                    if (balanceLoading) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text("查询余额")
                    }
                }
            }
            probeResult?.let { r ->
                Text(
                    r.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (r.success) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.error
                )
            }
            balance?.let { b ->
                Text(
                    if (b.reason == com.aibox.domain.cloud.CloudBalance.Reason.OK) b.summary else b.hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (b.available) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            probeMessage?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }

            Text(
                "能力与内置工具",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp)
            )
            CapabilitySwitch("支持图片输入（多模态）", vision) { vision = it }
            Text(
                "✓ 图片输入已接入：开启后本 App 会真正把图片喂给该模型。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
            CapabilitySwitch("支持音频输入（暂未接入，仅记录）", audio) { audio = it }
            CapabilitySwitch("供应商自带联网（暂未接入，仅记录）", builtinWeb) { builtinWeb = it }
            CapabilitySwitch("供应商自带 URL 阅读（暂未接入，仅记录）", builtinUrl) { builtinUrl = it }
            Text(
                "以上三项当前仅保存声明，App 暂未接入对应链路，不会作为可用能力展示；" +
                    "联网/URL 阅读统一走受控工具层（白名单 / 脱敏 / 审计）。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }

            Spacer(Modifier.height(8.dp))
            Button(
                onClick = {
                    // 输入框里若有未添加的内容，保存时一并带上
                    val finalIds = (modelIds + modelInput.trim()).map { it.trim() }
                        .filter { it.isNotBlank() }.distinct()
                    if (name.isBlank() || baseUrl.isBlank() || finalIds.isEmpty()) {
                        error = "名称、Base URL 不能为空，且至少添加一个模型"
                        return@Button
                    }
                    scope.launch {
                        runCatching {
                            repo.saveGroup(
                                CloudModelProfile(
                                    id = profileId,
                                    name = name.trim(),
                                    baseUrl = baseUrl.trim(),
                                    apiKey = apiKey.trim(),
                                    model = "", // saveGroup 按 list 逐条写入
                                    protocol = protocol.id,
                                    supportsVision = vision,
                                    supportsAudio = audio,
                                    builtinWebSearch = builtinWeb,
                                    builtinUrlReader = builtinUrl,
                                    providerId = providerId,
                                    providerName = providerName.trim(),
                                    visible = true,
                                    kind = "llm"
                                ),
                                finalIds
                            )
                        }.onSuccess { onBack() }
                            .onFailure { error = "保存失败：${it.message}" }
                    }
                },
                enabled = loaded,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) { Text("保存供应商") }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun CapabilitySwitch(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Normal,
            modifier = Modifier.weight(1f)
        )
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
