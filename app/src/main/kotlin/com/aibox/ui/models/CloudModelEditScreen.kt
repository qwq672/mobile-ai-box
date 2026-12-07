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
    var model by remember { mutableStateOf("") }
    var protocol by remember { mutableStateOf(CloudProtocol.OPENAI_CHAT) }
    var apiKey by remember { mutableStateOf("") }
    var keyVisible by remember { mutableStateOf(false) }
    var models by remember { mutableStateOf<List<String>>(emptyList()) }
    var fetchingModels by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var probeResult by remember { mutableStateOf<CloudProbeResult?>(null) }
    var probeMessage by remember { mutableStateOf<String?>(null) }
    var balance by remember { mutableStateOf<CloudBalance.Balance?>(null) }
    var balanceLoading by remember { mutableStateOf(false) }
    var balanceUnsupported by remember { mutableStateOf(false) }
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
                model = p.model
                protocol = CloudProtocol.fromId(p.protocol)
                apiKey = p.apiKey
                vision = p.supportsVision
                audio = p.supportsAudio
                builtinWeb = p.builtinWebSearch
                builtinUrl = p.builtinUrlReader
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
        if (model.isBlank()) model = preset.model
        if (providerName.isBlank()) providerName = preset.label
        if (name.isBlank()) name = preset.label
        builtinWeb = preset.builtinWeb
        balance = null
        balanceUnsupported = false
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
                        balanceUnsupported = false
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
                "模型",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it; probeResult = null; probeMessage = null },
                    modifier = Modifier.weight(1f),
                    label = { Text("模型 ID（可手动添加）") },
                    placeholder = { Text("deepseek-v4-flash") },
                    singleLine = true
                )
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
                                models = CloudProbe.listModels(
                                    CloudConfig(baseUrl = base, apiKey = apiKey.trim(), model = model.trim())
                                )
                                if (models.isEmpty()) probeMessage = "接口没有返回模型列表，可手动填写模型 ID"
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
                    enabled = !fetchingModels
                ) {
                    if (fetchingModels) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text("获取列表")
                    }
                }
            }
            if (models.isNotEmpty()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    models.forEach { id ->
                        FilterChip(
                            selected = model == id,
                            onClick = { model = id; probeResult = null },
                            label = { Text(id) }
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
                        if (base.isBlank() || model.isBlank()) {
                            probeMessage = "Base URL 与模型 ID 不能为空"
                            return@OutlinedButton
                        }
                        testing = true
                        probeResult = null
                        probeMessage = null
                        scope.launch {
                            val result = try {
                                CloudProbe.probe(
                                    CloudConfig(baseUrl = base, apiKey = apiKey.trim(), model = model.trim())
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
                        balanceUnsupported = false
                        balance = null
                        scope.launch {
                            balance = CloudBalance.query(providerId, base, apiKey.trim())
                            if (balance == null) balanceUnsupported = true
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
                    b.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (b.available) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.error
                )
            }
            if (balanceUnsupported) {
                Text(
                    "该供应商暂不支持余额查询（或接口不可达），不影响保存与对话。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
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
            CapabilitySwitch("支持音频输入", audio) { audio = it }
            CapabilitySwitch("供应商自带联网搜索", builtinWeb) { builtinWeb = it }
            CapabilitySwitch("供应商自带 URL 阅读", builtinUrl) { builtinUrl = it }
            Text(
                "后两项表示该服务自己会联网；开启后仍保留本地工具开关，但可减少重复注入。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }

            Spacer(Modifier.height(8.dp))
            Button(
                onClick = {
                    if (name.isBlank() || baseUrl.isBlank() || model.isBlank()) {
                        error = "名称、Base URL、模型 ID 都不能为空"
                        return@Button
                    }
                    scope.launch {
                        runCatching {
                            repo.upsert(
                                CloudModelProfile(
                                    id = profileId,
                                    name = name.trim(),
                                    baseUrl = baseUrl.trim(),
                                    apiKey = apiKey.trim(),
                                    model = model.trim(),
                                    protocol = protocol.id,
                                    supportsVision = vision,
                                    supportsAudio = audio,
                                    builtinWebSearch = builtinWeb,
                                    builtinUrlReader = builtinUrl,
                                    providerId = providerId,
                                    providerName = providerName.trim(),
                                    visible = true,
                                    kind = "llm"
                                )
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
