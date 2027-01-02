package com.aibox.ui.audio

import com.aibox.ui.ds.DsTopBar

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aibox.AIBoxApp
import com.aibox.domain.audio.CloudVoiceSettings
import com.aibox.infra.plugin.FieldType
import com.aibox.infra.plugin.SettingField
import com.aibox.infra.plugin.SettingOption
import com.aibox.ui.components.unified.UnifiedCard
import com.aibox.ui.components.unified.UnifiedCardTone
import com.aibox.ui.components.unified.UnifiedDropdown
import com.aibox.ui.components.unified.UnifiedSection
import com.aibox.ui.theme.Colors
import com.aibox.ui.theme.DesignTokens
import com.aibox.ui.theme.Type

/**
 * 语音识别页（D1 + v24 云端 HTTP ASR）：支持系统识别与云端 `/audio/transcriptions` 识别。
 * 长报错以页面内错误卡完整展示并支持复制，不再一闪而过。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AsrScreen(
    onBack: () -> Unit,
    vm: AsrViewModel = viewModel(
        factory = AsrViewModelFactory(AIBoxApp.instance.container.audioProviderRegistry)
    )
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val providers by vm.providers.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val isCloud = ui.providerId == CloudVoiceSettings.CLOUD_ASR_ID
    val providerOptions = providers.map {
        SettingOption(it.id, it.displayName + if (it.available) "" else "（不可用）")
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) vm.start()
        else Toast.makeText(context, "需要录音权限才能进行语音识别", Toast.LENGTH_SHORT).show()
    }

    LaunchedEffect(Unit) { vm.refreshCloudSources() }

    Scaffold(
        topBar = {
            DsTopBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                title = { Text("语音识别", style = Type.titleLarge) }
            )
        }
    ) { inner ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(inner),
            contentPadding = PaddingValues(vertical = DesignTokens.spacing16),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.spacing8)
        ) {
            item {
                UnifiedSection(title = "识别引擎", showTopDivider = false) {
                    UnifiedDropdown(
                        field = SettingField(
                            key = "asr_provider",
                            type = FieldType.DROPDOWN,
                            title = "语音识别引擎",
                            description = "选择后持久化为首选引擎，聊天麦克风也会同步使用",
                            defaultValue = ui.providerId,
                            options = providerOptions
                        ),
                        value = ui.providerId,
                        onValueChange = vm::selectProvider
                    )
                }
            }

            if (isCloud) {
                item {
                    UnifiedSection(title = "云端识别配置") {
                        UnifiedDropdown(
                            field = SettingField(
                                key = "asr_cloud_profile",
                                type = FieldType.DROPDOWN,
                                title = "来源供应商（复用模型页已填 Key）",
                                description = "支持 OpenAI whisper-1 或硅基流动 SenseVoiceSmall",
                                defaultValue = ui.cloudProfileId.toString(),
                                options = listOf(SettingOption("0", "自动选择（优先硅基流动，其次其他）")) +
                                    ui.cloudSources.map { SettingOption(it.id.toString(), it.label) }
                            ),
                            value = ui.cloudProfileId.toString(),
                            onValueChange = { vm.selectCloudProfile(it.toLongOrNull() ?: 0L) }
                        )
                        Column(modifier = Modifier.padding(horizontal = DesignTokens.spacing16)) {
                            OutlinedTextField(
                                value = ui.cloudModel,
                                onValueChange = vm::setCloudModel,
                                label = { Text("ASR 模型", fontFamily = FontFamily.SansSerif) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 6.dp).horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                ui.suggestedModels.forEach { m ->
                                    FilterChip(
                                        selected = ui.cloudModel == m,
                                        onClick = { vm.setCloudModel(m) },
                                        label = { Text(m, fontSize = Type.labelSmall.fontSize, fontFamily = FontFamily.SansSerif) }
                                    )
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = "非流式识别说明：点击开始后说话，说完点击停止，App 将录音封装 WAV 上传识别。硅基 SenseVoiceSmall 只上传 file+model 两个字段；其余返回具体错误信息。",
                                style = Type.bodySmall,
                                color = Colors.onSurfaceVariant
                            )
                            Spacer(Modifier.height(DesignTokens.spacing4))
                        }
                    }
                }
            }

            item {
                UnifiedSection(title = "语言") {
                    UnifiedDropdown(
                        field = SettingField(
                            key = "asr_language",
                            type = FieldType.DROPDOWN,
                            title = "识别语言",
                            description = if (ui.providerId.isEmpty()) "无可用 provider"
                                else if (isCloud && ui.cloudModel.contains("SenseVoice", true)) "SenseVoice 按模型自动判别语言"
                                else "Provider: ${ui.providerId}",
                            defaultValue = ui.language,
                            options = LANGUAGE_OPTIONS
                        ),
                        value = ui.language,
                        onValueChange = vm::setLanguage
                    )
                }
            }
            if (ui.providerId == "onnx") {
                item {
                    val modelPicker = androidx.activity.compose.rememberLauncherForActivityResult(
                        contract = androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
                    ) { uri -> if (uri != null) vm.importOnnxModel(uri) }
                    UnifiedSection(title = "离线 ONNX 模型") {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(vertical = DesignTokens.spacing12),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                if (ui.modelReadyFlag) "状态：已安装模型（流式中英文识别）" else "状态：尚未安装模型（点击下方下载或导入即可使用）",
                                style = Type.bodyMedium,
                                color = if (ui.modelReadyFlag) MaterialTheme.colorScheme.primary else Colors.error
                            )
                            Text(
                                "位置：内部存储 files/sherpa-asr",
                                style = Type.labelSmall,
                                color = Colors.onSurfaceVariant
                            )
                            androidx.compose.material3.Button(
                                onClick = { vm.downloadOnnxModel() },
                                enabled = !ui.modelBusy,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(if (ui.modelBusy) "正在处理模型…" else "一键下载离线中文模型（约 52MB）")
                            }
                            OutlinedButton(
                                onClick = { modelPicker.launch(arrayOf("*/*")) },
                                enabled = !ui.modelBusy,
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("导入本地模型包（.tar.bz2 / .zip）") }
                            if (ui.modelBusy) {
                                Text(
                                    if (ui.modelProgress > 0) "正在下载… ${ui.modelProgress}%（解压与安装会自动完成）" else "正在解压并安装模型文件…",
                                    style = Type.bodySmall,
                                    color = Colors.onSurfaceVariant
                                )
                            }
                            ui.modelNotice?.let {
                                Text(it, style = Type.bodySmall, color = Colors.onSurfaceVariant)
                            }
                        }
                    }
                }
            }

            item {
                UnifiedSection(title = "录音") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = DesignTokens.spacing16),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.spacing12)
                    ) {
                        FilledIconButton(
                            onClick = {
                                if (ui.isListening) {
                                    vm.stop()
                                } else if (ContextCompat.checkSelfPermission(
                                        context, Manifest.permission.RECORD_AUDIO
                                    ) == PackageManager.PERMISSION_GRANTED
                                ) {
                                    vm.start()
                                } else {
                                    permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            },
                            modifier = Modifier.size(96.dp),
                            enabled = ui.available && !ui.isTranscribing
                        ) {
                            Icon(
                                imageVector = if (ui.isListening) Icons.Outlined.Stop else Icons.Outlined.Mic,
                                contentDescription = if (ui.isListening) "停止" else "开始录音",
                                modifier = Modifier.size(36.dp)
                            )
                        }
                        Text(
                            text = when {
                                !ui.available -> "当前引擎不可用"
                                ui.isTranscribing -> "正在上传并识别中，请稍候…"
                                ui.isListening -> "正在录音…（说完点击停止）"
                                else -> "点击开始录音"
                            },
                            style = Type.bodyMedium,
                            color = Colors.onSurfaceVariant
                        )
                    }
                }
            }

            if (ui.error != null) {
                item {
                    UnifiedSection(title = "错误详情") {
                        UnifiedCard(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = DesignTokens.spacing16),
                            tone = UnifiedCardTone.SURFACE_LOW
                        ) {
                            Text(
                                text = ui.error.orEmpty(),
                                style = Type.bodySmall,
                                color = Colors.error
                            )
                            Spacer(Modifier.height(8.dp))
                            Row {
                                TextButton(onClick = {
                                    clipboard.setText(AnnotatedString(ui.error.orEmpty()))
                                    Toast.makeText(context, "已复制完整报错", Toast.LENGTH_SHORT).show()
                                }) { Text("复制报错") }
                                Spacer(Modifier.width(8.dp))
                                TextButton(onClick = vm::clearError) { Text("关闭") }
                            }
                        }
                    }
                }
            }

            item {
                UnifiedSection(title = "识别结果") {
                    UnifiedCard(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = DesignTokens.spacing16),
                        tone = UnifiedCardTone.SURFACE_LOW
                    ) {
                        Text(
                            text = ui.finalText.ifBlank { "（暂无识别结果）" },
                            style = Type.bodyLarge,
                            color = if (ui.finalText.isBlank()) Colors.onSurfaceVariant else Colors.onSurface
                        )
                    }
                    Spacer(Modifier.height(DesignTokens.spacing8))
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = DesignTokens.spacing16),
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.spacing12)
                    ) {
                        OutlinedButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(ui.finalText))
                                Toast.makeText(context, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
                            },
                            enabled = ui.finalText.isNotBlank(),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(DesignTokens.spacing8))
                            Text("复制")
                        }
                        OutlinedButton(
                            onClick = vm::clearText, enabled = ui.finalText.isNotBlank(),
                            modifier = Modifier.weight(1f)
                        ) { Text("清空") }
                    }
                }
            }
        }
    }
}
