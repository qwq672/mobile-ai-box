package com.aibox.ui.audio

import com.aibox.ui.ds.DsTopBar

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
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import android.widget.Toast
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
import com.aibox.ui.components.unified.UnifiedSlider
import com.aibox.ui.theme.Colors
import com.aibox.ui.theme.DesignTokens
import com.aibox.ui.theme.Type

/**
 * 语音合成页（D2 + v24 云端 HTTP TTS）：支持系统引擎 / 云端引擎切换、云端来源供应商、模型、音色与试听。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TtsScreen(
    onBack: () -> Unit,
    vm: TtsViewModel = viewModel(
        factory = TtsViewModelFactory(AIBoxApp.instance.container.audioProviderRegistry)
    ),
    embedded: Boolean = false
) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val providers by vm.providers.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val isCloud = ui.providerId == CloudVoiceSettings.CLOUD_TTS_ID

    LaunchedEffect(Unit) { vm.refreshCloudSources() }

    Scaffold(
        topBar = {
            if (!embedded) {
                DsTopBar(
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                        }
                    },
                    title = { Text("语音合成", style = Type.titleLarge) }
                )
            }
        }
    ) { inner ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(inner),
            contentPadding = PaddingValues(vertical = DesignTokens.spacing16),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.spacing8)
        ) {
            if (ui.error != null) {
                item {
                    UnifiedSection(title = "错误详情", showTopDivider = false) {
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
                UnifiedSection(title = "合成引擎", showTopDivider = ui.error == null) {
                    UnifiedDropdown(
                        field = SettingField(
                            key = "tts_provider",
                            type = FieldType.DROPDOWN,
                            title = "语音合成引擎",
                            description = "切换后聊天页的「朗读」也会默认使用此引擎",
                            defaultValue = ui.providerId,
                            options = providers.map { SettingOption(it.id, it.displayName) }
                        ),
                        value = ui.providerId,
                        onValueChange = vm::selectProvider
                    )
                }
            }

            if (isCloud) {
                item {
                    UnifiedSection(title = "云端模型与音色") {
                        UnifiedDropdown(
                            field = SettingField(
                                key = "tts_cloud_profile",
                                type = FieldType.DROPDOWN,
                                title = "来源供应商（复用模型页已填 Key）",
                                description = "无需重复填 Key；支持 OpenAI 与硅基流动 CosyVoice2",
                                defaultValue = ui.cloudProfileId.toString(),
                                options = listOf(SettingOption("0", "自动选择（优先硅基流动，其次其他）")) +
                                    ui.cloudSources.map { SettingOption(it.id.toString(), it.label) }
                            ),
                            value = ui.cloudProfileId.toString(),
                            onValueChange = { vm.selectCloudProfile(it.toLongOrNull() ?: 0L) }
                        )
                        if (ui.cloudSources.isEmpty()) {
                            Text(
                                text = "尚未检测到已填 API Key 的供应商配置。请先到「模型」页添加 OpenAI 或硅基流动的 API Key，再回来选择。",
                                style = Type.bodySmall,
                                color = Colors.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = DesignTokens.spacing16, vertical = 6.dp)
                            )
                        }
                        Column(modifier = Modifier.padding(horizontal = DesignTokens.spacing16)) {
                            OutlinedTextField(
                                value = ui.cloudModel,
                                onValueChange = vm::setCloudModel,
                                label = { Text("TTS 模型", fontFamily = FontFamily.SansSerif) },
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
                            Spacer(Modifier.height(DesignTokens.spacing8))
                            Text("音色（硅基 CosyVoice2 自动带模型前缀）", style = Type.titleSmall, color = Colors.onSurface)
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                BoxWeightDropdown(
                                    voices = ui.voices,
                                    selectedVoice = ui.voiceId,
                                    onSelect = vm::selectVoice,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.width(DesignTokens.spacing8))
                                OutlinedButton(
                                    onClick = vm::previewVoice,
                                    enabled = ui.voices.isNotEmpty(),
                                    modifier = Modifier.padding(top = 0.dp)
                                ) { Text("试听", fontFamily = FontFamily.SansSerif) }
                            }
                            Spacer(Modifier.height(DesignTokens.spacing4))
                        }
                    }
                }
            }

            item {
                UnifiedSection(title = "文本", showTopDivider = false) {
                    Column(modifier = Modifier.padding(horizontal = DesignTokens.spacing16)) {
                        Text(text = "待合成文本", style = Type.titleSmall, color = Colors.onSurface)
                        Spacer(Modifier.height(DesignTokens.spacing4))
                        OutlinedTextField(
                            value = ui.text,
                            onValueChange = vm::setText,
                            placeholder = { Text("请输入要朗读的文本…") },
                            minLines = 4,
                            maxLines = 8,
                            textStyle = Type.bodyLarge,
                            shape = DesignTokens.shapeMedium,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = "字符数: ${ui.text.length}",
                            style = Type.labelSmall,
                            color = Colors.onSurfaceVariant,
                            modifier = Modifier.padding(top = DesignTokens.spacing4)
                        )
                    }
                }
            }
            item {
                UnifiedSection(title = "语言") {
                    UnifiedDropdown(
                        field = SettingField(
                            key = "tts_language",
                            type = FieldType.DROPDOWN,
                            title = "合成语言",
                            description = if (ui.providerId.isEmpty()) "无可用 provider" else "Provider: ${ui.providerId}",
                            defaultValue = ui.language,
                            options = LANGUAGE_OPTIONS
                        ),
                        value = ui.language,
                        onValueChange = vm::setLanguage
                    )
                }
            }
            item {
                UnifiedSection(title = "语音参数") {
                    UnifiedSlider(
                        field = SettingField(
                            key = "tts_rate", type = FieldType.SLIDER,
                            title = "语速", description = "1.0 = 正常语速（云端 0.5~2.0 已映射 speed 参数）",
                            defaultValue = 1.0f, min = 0.5f, max = 2.0f, step = 0.1f
                        ),
                        value = ui.speechRate,
                        onValueChange = vm::setSpeechRate
                    )
                    if (isCloud) {
                        Text(
                            text = "HTTP 语音合成接口不支持独立音调（pitch）参数，已隐藏音调滑块；请用音色选择改变声线。",
                            style = Type.bodySmall,
                            color = Colors.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = DesignTokens.spacing16, vertical = DesignTokens.spacing8)
                        )
                    } else {
                        UnifiedSlider(
                            field = SettingField(
                                key = "tts_pitch", type = FieldType.SLIDER,
                                title = "音调", description = "1.0 = 正常音调",
                                defaultValue = 1.0f, min = 0.5f, max = 2.0f, step = 0.1f
                            ),
                            value = ui.pitch,
                            onValueChange = vm::setPitch
                        )
                    }
                }
            }
            item {
                UnifiedSection(title = "合成与播放") {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = DesignTokens.spacing16),
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.spacing12)
                    ) {
                        Button(
                            onClick = vm::play,
                            enabled = ui.available && !ui.isPlaying && ui.text.isNotBlank(),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(DesignTokens.spacing8))
                            Text(if (ui.isPlaying) "播放中…" else "合成并播放")
                        }
                        OutlinedButton(
                            onClick = vm::stop,
                            enabled = ui.isPlaying,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Outlined.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(DesignTokens.spacing8))
                            Text("停止")
                        }
                    }
                    if (!ui.available) {
                        Text(
                            text = "当前引擎不可用，请换一个引擎",
                            style = Type.bodySmall,
                            color = Colors.error,
                            modifier = Modifier.padding(
                                horizontal = DesignTokens.spacing16,
                                vertical = DesignTokens.spacing8
                            )
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BoxWeightDropdown(
    voices: List<com.aibox.domain.audio.TtsVoice>,
    selectedVoice: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    UnifiedDropdown(
        field = SettingField(
            key = "tts_voice",
            type = FieldType.DROPDOWN,
            title = "选择音色",
            description = "",
            defaultValue = selectedVoice,
            options = voices.map { SettingOption(it.id, it.displayName) }
        ),
        value = selectedVoice,
        onValueChange = onSelect,
        modifier = modifier
    )
}
