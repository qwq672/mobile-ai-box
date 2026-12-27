package com.aibox.ui.models

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aibox.AIBoxApp
import com.aibox.data.repo.CloudModelProfile
import com.aibox.domain.cloud.CloudBalance
import com.aibox.domain.cloud.CloudConfig
import com.aibox.domain.cloud.CloudPresets
import com.aibox.domain.cloud.CloudProbe
import com.aibox.domain.cloud.CloudProbeFailure
import com.aibox.domain.cloud.CloudProtocol
import com.aibox.domain.tool.ToolScope
import com.aibox.ui.components.BrandIcon
import com.aibox.ui.components.BrandIconResolver
import com.aibox.ui.components.unified.AIBoxSheet
import com.aibox.ui.theme.LocalReadingFontFamily
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val PAPER_BORDER_ALPHA = 0.45f

@Composable
private fun paperCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = PAPER_BORDER_ALPHA)),
        content = { content() }
    )
}

/**
 * 页面 A：添加供应商（一键预设选择 + 自定义添加入口）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProviderAddScreen(
    onBack: () -> Unit,
    onSelectPreset: (String) -> Unit,
    onCustomAdd: () -> Unit
) {
    val container = AIBoxApp.instance.container
    val profiles by container.cloudModelRepository.profiles.collectAsStateWithLifecycle(initialValue = emptyList())
    val addedIds = remember(profiles) { profiles.map { it.providerId }.toSet() }
    var moreExpanded by remember { mutableStateOf(false) }

    val primaryIds = listOf("deepseek", "moonshot", "openai", "siliconflow", "agnes", "dashscope")
    val moreIds = listOf("zhipu", "openrouter", "ollama", "stepfun", "internlm")
    val primary = primaryIds.mapNotNull { CloudPresets.byId(it) }
    val more = moreIds.mapNotNull { CloudPresets.byId(it) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                title = { Text("添加供应商", fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 18.sp) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                )
            )
        }
    ) { inner ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(inner),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item(key = "hero") {
                Column(Modifier.padding(start = 4.dp, bottom = 6.dp)) {
                    Text(
                        "添加供应商",
                        fontFamily = LocalReadingFontFamily.current,
                        fontSize = 25.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "选一套预设，填入 Key 即可使用完整体验",
                        fontFamily = FontFamily.SansSerif,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            items(count = primary.size, key = { primary[it].id }) { idx ->
                val p = primary[idx]
                PresetSelectRow(
                    presetId = p.id,
                    label = p.label,
                    summary = p.summary,
                    freeBadge = p.id == "agnes",
                    added = p.id in addedIds,
                    onClick = { onSelectPreset(p.id) }
                )
            }
            item(key = "more_toggle") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { moreExpanded = !moreExpanded }
                        .padding(horizontal = 6.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("更多预设", fontFamily = FontFamily.SansSerif, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.weight(1f))
                    Text(if (moreExpanded) "收起" else "展开", fontFamily = FontFamily.SansSerif, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                    Icon(
                        if (moreExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            if (moreExpanded) {
                items(count = more.size, key = { "more_${more[it].id}" }) { idx ->
                    val p = more[idx]
                    PresetSelectRow(
                        presetId = p.id,
                        label = p.label,
                        summary = p.summary,
                        freeBadge = false,
                        added = p.id in addedIds,
                        onClick = { onSelectPreset(p.id) }
                    )
                }
            }
            item(key = "custom_card") {
                Spacer(Modifier.height(6.dp))
                paperCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onCustomAdd)
                            .padding(horizontal = 16.dp, vertical = 15.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Outlined.Tune, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(24.dp))
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text("自定义添加", fontFamily = FontFamily.SansSerif, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                            Spacer(Modifier.height(2.dp))
                            Text("OpenAI 兼容接口、自建中转、本地服务", fontFamily = FontFamily.SansSerif, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Icon(Icons.Outlined.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun PresetSelectRow(
    presetId: String,
    label: String,
    summary: String,
    freeBadge: Boolean,
    added: Boolean,
    onClick: () -> Unit
) {
    val brandKey = BrandIconResolver.resolve(providerId = presetId)
    paperCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BrandIcon(
                brandKey = brandKey,
                size = 26.dp,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(label, fontFamily = FontFamily.SansSerif, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                    if (freeBadge) {
                        Spacer(Modifier.width(6.dp))
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f),
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                "限时免费",
                                fontFamily = FontFamily.SansSerif,
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                            )
                        }
                    }
                }
                Spacer(Modifier.height(2.dp))
                Text(summary, fontFamily = FontFamily.SansSerif, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(6.dp))
            if (added) {
                Text("已添加", fontFamily = FontFamily.SansSerif, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f))
            }
            Icon(Icons.Outlined.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        }
    }
}

/**
 * 页面 B：一键预设极简配置页（不与自定义大表单混写）。
 * 所有「一键包含的体验」开关均对应真实后端链路，保存时一次性写入并激活模型。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PresetProviderEditScreen(
    presetId: String,
    onBack: () -> Unit,
    onSaved: () -> Unit,
    onEditExisting: (Long) -> Unit,
    onOpenCloudTools: () -> Unit
) {
    val preset = CloudPresets.byId(presetId)
    val container = AIBoxApp.instance.container
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    if (preset == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }

    var isCnSite by remember { mutableStateOf(true) }
    var baseUrl by remember(preset.id) { mutableStateOf(preset.baseUrl) }
    var apiKey by remember(preset.id) { mutableStateOf("") }
    var keyVisible by remember { mutableStateOf(false) }
    var model by remember(preset.id) { mutableStateOf(preset.model) }
    var fetchedModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var fetchingModels by remember { mutableStateOf(false) }
    var modelSheetOpen by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var testText by remember { mutableStateOf<String?>(null) }
    var testOk by remember { mutableStateOf(false) }
    var probeError by remember { mutableStateOf<String?>(null) }

    val supportsBalance = preset.id in setOf("deepseek", "openrouter", "moonshot", "siliconflow") || preset.balancePath.isNotBlank()
    val defaultCurrencyUnit = if (preset.id == "openrouter") "$" else "¥"

    var visionOn by remember(preset.id) { mutableStateOf(preset.supportsVision) }
    var recToolsOn by remember(preset.id) { mutableStateOf(true) }
    var webSearchOn by remember(preset.id) { mutableStateOf(true) }
    var nativeWebOn by remember(preset.id) { mutableStateOf(false) }
    var nativeDialect by remember(preset.id) { mutableStateOf("auto") }
    var voiceOn by remember(preset.id) { mutableStateOf(true) }
    var contextAlertOn by remember(preset.id) { mutableStateOf(preset.contextWindowTokens > 0) }
    var balanceAlertOn by remember(preset.id) { mutableStateOf(supportsBalance) }
    var balanceThreshold by remember(preset.id) { mutableStateOf("10") }
    var balancePath by remember(preset.id) { mutableStateOf(preset.balancePath) }
    var contextWindow by remember(preset.id) { mutableStateOf(if (preset.contextWindowTokens > 0) preset.contextWindowTokens.toString() else "") }
    var advancedOpen by remember { mutableStateOf(false) }
    var balancePreview by remember { mutableStateOf<String?>(null) }
    var balanceLoading by remember { mutableStateOf(false) }

    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    val allProfiles by container.cloudModelRepository.profiles.collectAsStateWithLifecycle(initialValue = emptyList())
    val existingSameProvider = remember(allProfiles, preset.id) { allProfiles.filter { it.providerId == preset.id } }

    LaunchedEffect(Unit) {
        voiceOn = runCatching { container.voiceFeatureSettings.voiceInputEnabled.first() }.getOrDefault(true)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                title = { Text("添加 ${preset.label}", fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 18.sp) },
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
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 顶部品牌 + 默认型号小字
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 4.dp)) {
                BrandIcon(
                    brandKey = BrandIconResolver.resolve(providerId = preset.id),
                    size = 34.dp,
                    tint = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.width(12.dp))
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(preset.label, fontFamily = FontFamily.SansSerif, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                        if (preset.id == "agnes") {
                            Spacer(Modifier.width(8.dp))
                            Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f), shape = RoundedCornerShape(6.dp)) {
                                Text("限时免费（刊例价 $0.05/$0.15）", fontSize = 10.sp, fontFamily = FontFamily.SansSerif, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                            }
                        }
                    }
                    Text("$model · 可更换", fontFamily = FontFamily.SansSerif, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            // 已添加过同 providerId 配置提示（可编辑现有或继续保存为新配置）
            if (existingSameProvider.isNotEmpty()) {
                paperCard {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "已添加过此供应商（${existingSameProvider.size} 个模型配置），可编辑现有，或继续保存为新配置。",
                            fontFamily = FontFamily.SansSerif,
                            fontSize = 12.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            existingSameProvider.take(3).forEach { ep ->
                                OutlinedButton(onClick = { onEditExisting(ep.id) }) {
                                    Text("编辑 ${ep.model}", fontFamily = FontFamily.SansSerif, fontSize = 11.sp, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }

            // Agnes 国内 / 国际站切换
            if (preset.id == "agnes") {
                paperCard {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("接口站点", fontFamily = FontFamily.SansSerif, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                            listOf(true to "国内站 (.cn)", false to "国际站 (.com)").forEach { (cn, label) ->
                                val active = isCnSite == cn
                                Surface(
                                    modifier = Modifier.clickable {
                                        isCnSite = cn
                                        baseUrl = if (cn) CloudPresets.AGNES_CN_URL else CloudPresets.AGNES_INTL_URL
                                        testText = null
                                        probeError = null
                                    }.padding(start = 4.dp),
                                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
                                    shape = RoundedCornerShape(8.dp)
                                ) {
                                    Text(
                                        label,
                                        fontFamily = FontFamily.SansSerif,
                                        fontSize = 12.sp,
                                        color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }
                        Text("两站账号与 Key 不互通，请按你领 Key 的网站选择。", fontFamily = FontFamily.SansSerif, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable {
                            val url = if (isCnSite) "https://platform.agnes-ai.cn" else "https://platform.agnes-ai.com"
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                        }) {
                            Text("去领 Key（${if (isCnSite) "国内站" else "国际站"}控制台）", fontFamily = FontFamily.SansSerif, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.primary)
                            Icon(Icons.Outlined.OpenInNew, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
                        }
                    }
                }
            } else if (preset.keyPortalUrl.isNotBlank() && preset.needsKey) {
                Row(modifier = Modifier.padding(horizontal = 6.dp).clickable {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(preset.keyPortalUrl))) }
                }, verticalAlignment = Alignment.CenterVertically) {
                    Text("去 ${preset.label} 控制台领 Key", fontFamily = FontFamily.SansSerif, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                    Icon(Icons.Outlined.OpenInNew, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(13.dp))
                }
            }

            // Key 输入（唯一必填）
            if (preset.needsKey) {
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it; testText = null; probeError = null },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("API Key", fontFamily = FontFamily.SansSerif) },
                    placeholder = { Text("粘贴你的 API Key", fontFamily = FontFamily.SansSerif) },
                    singleLine = true,
                    visualTransformation = if (keyVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { keyVisible = !keyVisible }) {
                            Icon(if (keyVisible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, contentDescription = if (keyVisible) "隐藏 Key" else "显示 Key")
                        }
                    }
                )
            }

            // 默认模型 + 拉取列表
            OutlinedTextField(
                value = model,
                onValueChange = { model = it; testText = null },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("默认模型 ID", fontFamily = FontFamily.SansSerif) },
                singleLine = true
            )
            OutlinedButton(
                onClick = {
                    val base = baseUrl.trim().trimEnd('/')
                    if (base.isBlank()) {
                        probeError = "Base URL 不能为空"
                        return@OutlinedButton
                    }
                    fetchingModels = true
                    probeError = null
                    scope.launch {
                        try {
                            fetchedModels = CloudProbe.listModels(CloudConfig(baseUrl = base, apiKey = apiKey.trim(), model = model.trim())).distinct()
                            if (fetchedModels.isEmpty()) probeError = "接口未返回模型，可手动填写模型 ID"
                            else modelSheetOpen = true
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            probeError = (t as? CloudProbeFailure)?.error?.display ?: (t.message ?: "拉取模型失败")
                        } finally {
                            fetchingModels = false
                        }
                    }
                },
                enabled = !fetchingModels,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (fetchingModels) "正在拉取模型列表…" else "拉取模型列表 ›", fontFamily = FontFamily.SansSerif)
            }

            // 一键包含的体验（真链路，副标题明确官方接口 vs App 通道）
            paperCard {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("一键包含的体验", fontFamily = FontFamily.SansSerif, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)

                    if (preset.supportsVision) {
                        FeatureSwitchRow("视觉理解", "官方接口 · supportsVision 真实传图分析，可发图片/画面", visionOn) { visionOn = it }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        FeatureSwitchRow(
                            "推荐云端工具集",
                            "原生 function calling · 把联网搜索、网页阅读、日期时间、计算器写入「云端」独立工具集，不影响本地",
                            recToolsOn
                        ) { recToolsOn = it }
                        TextButton(onClick = onOpenCloudTools, modifier = Modifier.height(28.dp)) {
                            Text("去配置云端工具 ›", fontFamily = FontFamily.SansSerif, fontSize = 12.sp)
                        }
                    }

                    FeatureSwitchRow(
                        "APP 联网搜索（本地搜索工具）",
                        "APP 联网搜索通道（web_search + url_reader）· 可与所有本地工具共存；引擎自动优先已配 Key 的搜索源（含 DeepSeek 官方搜索），兜底 DuckDuckGo",
                        webSearchOn
                    ) { webSearchOn = it }

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        FeatureSwitchRow(
                            "供应商联网搜索（API 原生）",
                            "任意供应商均可开启：由供应商服务端执行搜索，不再限制 DeepSeek/Kimi 白名单；开启后自动让位上面的 APP 联网搜索",
                            nativeWebOn
                        ) { on -> nativeWebOn = on; if (on) webSearchOn = false }
                        WebSearchDialectSelector(selected = nativeDialect, onSelect = { nativeDialect = it })
                    }

                    FeatureSwitchRow(
                        "语音输入与朗读",
                        "App 语音通道 · 系统语音识别 + 系统 TTS 朗读（非模型官方语音接口）",
                        voiceOn
                    ) { voiceOn = it }

                    if (contextWindow.toIntOrNull()?.let { it > 0 } == true || preset.contextWindowTokens > 0) {
                        FeatureSwitchRow(
                            "上下文将满提醒",
                            "App 估算 · 按 ${formatWindowLabel(contextWindow.toIntOrNull() ?: preset.contextWindowTokens)} 窗口计算，占用 ≥85% 顶部轻提示",
                            contextAlertOn
                        ) { contextAlertOn = it }
                    }

                    if (supportsBalance) {
                        FeatureSwitchRow(
                            "余额监控与低额提醒",
                            "官方接口 · 低于阈值在模型页显示暖色提醒（模型页每 30 分钟冷却自动查询，可手动刷新）",
                            balanceAlertOn
                        ) { balanceAlertOn = it }
                        if (balanceAlertOn) {
                            OutlinedTextField(
                                value = balanceThreshold,
                                onValueChange = { balanceThreshold = it.filter { ch -> ch.isDigit() || ch == '.' } },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("低额阈值（$defaultCurrencyUnit 数值，如 10）", fontFamily = FontFamily.SansSerif) },
                                singleLine = true
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = {
                                if (apiKey.isBlank() && preset.needsKey) {
                                    balancePreview = "请先填写 API Key"
                                } else {
                                    balanceLoading = true
                                    scope.launch {
                                        val b = CloudBalance.query(preset.id, baseUrl.trim(), apiKey.trim(), preset.label, balancePath.trim())
                                        balancePreview = b?.let { if (it.reason == CloudBalance.Reason.OK) it.summary else it.hint } ?: "查询失败"
                                        balanceLoading = false
                                    }
                                }
                            }, enabled = !balanceLoading) {
                                Text(if (balanceLoading) "查询中…" else "立即查询余额", fontFamily = FontFamily.SansSerif, fontSize = 12.sp)
                            }
                            balancePreview?.let {
                                Spacer(Modifier.width(8.dp))
                                Text(it, fontFamily = FontFamily.SansSerif, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }

            // 高级设置折叠
            paperCard {
                Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { advancedOpen = !advancedOpen }.padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("高级设置（Base URL / 上下文窗口）", fontFamily = FontFamily.SansSerif, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        Icon(if (advancedOpen) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    if (advancedOpen) {
                        OutlinedTextField(
                            value = baseUrl,
                            onValueChange = { baseUrl = it },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            label = { Text("Base URL", fontFamily = FontFamily.SansSerif) },
                            singleLine = true
                        )
                        Text("协议：${CloudProtocol.OPENAI_CHAT.label}", fontFamily = FontFamily.SansSerif, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 4.dp))
                        OutlinedTextField(
                            value = contextWindow,
                            onValueChange = { contextWindow = it.filter { ch -> ch.isDigit() } },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            label = { Text("上下文窗口 tokens（0 关闭）", fontFamily = FontFamily.SansSerif) },
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = balancePath,
                            onValueChange = { balancePath = it },
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            label = { Text("自定义余额路径（可留空）", fontFamily = FontFamily.SansSerif) },
                            singleLine = true
                        )
                    }
                }
            }

            // 测试连接
            OutlinedButton(
                onClick = {
                    if (baseUrl.isBlank() || model.isBlank()) {
                        probeError = "请填写 Base URL 与模型 ID"
                        return@OutlinedButton
                    }
                    testing = true
                    testText = null
                    probeError = null
                    scope.launch {
                        val r = try {
                            CloudProbe.probe(CloudConfig(baseUrl = baseUrl.trim(), apiKey = apiKey.trim(), model = model.trim()))
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            probeError = t.message ?: "测试连接异常"
                            null
                        }
                        if (r != null) {
                            testText = r.summary
                            testOk = r.success
                        }
                        testing = false
                    }
                },
                enabled = !testing,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (testing) "正在测试连接…" else "测试连接", fontFamily = FontFamily.SansSerif)
            }
            testText?.let {
                Text(it, fontFamily = FontFamily.SansSerif, fontSize = 12.5.sp, color = if (testOk) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
            }
            probeError?.let {
                Text(it, fontFamily = FontFamily.SansSerif, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.error)
            }
            error?.let {
                Text(it, fontFamily = FontFamily.SansSerif, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.error)
            }

            Button(
                onClick = {
                    if (preset.needsKey && apiKey.trim().isBlank()) {
                        error = "请填写 API Key"
                        return@Button
                    }
                    if (baseUrl.isBlank() || model.isBlank()) {
                        error = "Base URL 与模型 ID 不能为空"
                        return@Button
                    }
                    saving = true
                    error = null
                    scope.launch {
                        runCatching {
                            withContext(Dispatchers.IO) {
                                // 1. 工具作用域：先应用推荐工具集，再应用联网单项（保证联网关时 web_search 真关闭）
                                val tRepo = container.toolSettingsRepository
                                if (recToolsOn) {
                                    val st = tRepo.scopeStateFlow.first()
                                    val cur = st.effective(ToolScope.CLOUD)
                                    tRepo.setToolsEnabled(cur + setOf("web_search", "url_reader", "datetime", "calculator"), ToolScope.CLOUD)
                                }
                                tRepo.setToolEnabled("web_search", webSearchOn, ToolScope.CLOUD)
                                if (webSearchOn) {
                                    val opts = tRepo.optionsFlow("web_search").first()
                                    val curEngine = opts["default_engine"]
                                    if (curEngine.isNullOrBlank() || curEngine == "auto") {
                                        tRepo.setOption("web_search", "default_engine", "auto")
                                        tRepo.setOption("web_search", "enable_duckduckgo", "true")
                                    }
                                }
                                // 2. 语音 App 通道开关
                                container.voiceFeatureSettings.setVoiceInputEnabled(voiceOn)
                                container.voiceFeatureSettings.setTtsReadEnabled(voiceOn)
                                // 3. 落库并设为当前模型
                                val ctxTokens = contextWindow.trim().toIntOrNull() ?: 0
                                val profile = CloudModelProfile(
                                    name = preset.label,
                                    baseUrl = baseUrl.trim(),
                                    apiKey = apiKey.trim(),
                                    model = model.trim(),
                                    protocol = CloudProtocol.OPENAI_CHAT.id,
                                    supportsVision = visionOn && preset.supportsVision,
                                    supportsAudio = false,
                                    builtinWebSearch = nativeWebOn,
                                    builtinUrlReader = nativeWebOn && baseUrl.lowercase().contains("api.deepseek.com"),
                                    webSearchDialect = nativeDialect,
                                    providerId = preset.id,
                                    providerName = preset.label,
                                    visible = true,
                                    kind = "llm",
                                    iconKey = "",
                                    balancePath = balancePath.trim(),
                                    balanceAlertEnabled = balanceAlertOn && supportsBalance,
                                    balanceAlertThreshold = balanceThreshold.toDoubleOrNull() ?: 10.0,
                                    contextWindowTokens = ctxTokens,
                                    contextAlertEnabled = contextAlertOn && ctxTokens > 0
                                )
                                val newId = container.cloudModelRepository.upsert(profile)
                                val saved = profile.copy(id = newId)
                                withContext(kotlinx.coroutines.NonCancellable) {
                                    val engine = container.inferenceEngine
                                    runCatching { engine.unload() }
                                    container.settingsRepository.saveCloud(container.cloudModelRepository.toConfig(saved, enabled = true))
                                    engine.setCloudEnabled(true, saved.name)
                                    container.cloudModelRepository.setActive(newId)
                                }
                            }
                        }.onSuccess { onSaved() }
                            .onFailure {
                                if (it is CancellationException) throw it
                                error = "保存失败：${it.message}"
                            }
                        saving = false
                    }
                },
                enabled = !saving,
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
            ) {
                Text(if (saving) "正在保存…" else "保存并设为当前模型", fontFamily = FontFamily.SansSerif, fontSize = 15.sp)
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (modelSheetOpen) {
        AIBoxSheet(onDismiss = { modelSheetOpen = false }, title = "选择默认模型") {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().height(380.dp).padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                // key 带下标：接口返回重复模型名时，重复 Lazy key 会直接崩溃
                items(count = fetchedModels.size, key = { "fetched_${it}_${fetchedModels[it]}" }) { idx ->
                    val id = fetchedModels[idx]
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { model = id; modelSheetOpen = false }.padding(vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(id, fontFamily = FontFamily.SansSerif, fontSize = 13.5.sp, modifier = Modifier.weight(1f))
                        if (id == model) Icon(Icons.Outlined.ChevronRight, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                }
            }
        }
    }
}

@Composable
private fun FeatureSwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontFamily = FontFamily.SansSerif, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(2.dp))
            Text(subtitle, fontFamily = FontFamily.SansSerif, fontSize = 11.5.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(10.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

private fun formatWindowLabel(n: Int): String = when {
    n >= 1_000_000 -> "${n / 1_000_000}M"
    n >= 1024 -> "${n / 1024}K"
    else -> n.toString()
}
