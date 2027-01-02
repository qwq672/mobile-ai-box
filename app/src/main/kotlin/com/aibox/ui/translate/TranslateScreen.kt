package com.aibox.ui.translate

import com.aibox.ui.ds.DsTopBar

import android.content.Context
import android.speech.tts.TextToSpeech
import android.widget.Toast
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aibox.AIBoxApp
import com.aibox.domain.cloud.CloudConfig
import com.aibox.domain.cloud.CloudMsg
import com.aibox.domain.cloud.OpenAiCompatibleClient
import com.aibox.infra.jni.NativeBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.coroutines.resume

data class TranslateLang(val code: String, val label: String, val promptName: String)

object TranslateLanguages {
    val all = listOf(
        TranslateLang("auto", "自动检测", "auto-detect the source language"),
        TranslateLang("zh", "简体中文", "Simplified Chinese"),
        TranslateLang("zh-TW", "繁体中文", "Traditional Chinese"),
        TranslateLang("en", "English", "English"),
        TranslateLang("ja", "日本語", "Japanese"),
        TranslateLang("ko", "한국어", "Korean"),
        TranslateLang("fr", "Français", "French"),
        TranslateLang("de", "Deutsch", "German"),
        TranslateLang("es", "Español", "Spanish"),
        TranslateLang("ru", "Русский", "Russian"),
        TranslateLang("pt", "Português", "Portuguese"),
        TranslateLang("it", "Italiano", "Italian"),
        TranslateLang("ar", "العربية", "Arabic"),
        TranslateLang("th", "ไทย", "Thai"),
        TranslateLang("vi", "Tiếng Việt", "Vietnamese"),
        TranslateLang("id", "Indonesia", "Indonesian")
    )

    fun find(code: String): TranslateLang =
        all.firstOrNull { it.code.equals(code, ignoreCase = true) }
            ?: all.firstOrNull { it.code.startsWith(code.take(2), ignoreCase = true) }
            ?: all.first { it.code == "en" }
}

/** 快捷方式点入时预填源/目标语言（仅消费一次，不写全局设置）。 */
object TranslatePresetBridge {
    @Volatile private var source: String? = null
    @Volatile private var target: String? = null
    @Volatile private var text: String? = null

    fun set(source: String?, target: String?) {
        this.source = source
        this.target = target
        this.text = null
    }

    fun setText(value: String) {
        this.source = null
        this.target = null
        this.text = value
    }

    fun consume(): Triple<String?, String?, String?> {
        val s = source
        val t = target
        val x = text
        source = null
        target = null
        text = null
        return Triple(s, t, x)
    }
}

private data class TranslateHistoryItem(val sourceText: String, val resultText: String, val fromLabel: String, val toLabel: String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TranslateScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val container = AIBoxApp.instance.container
    val settings = container.settingsRepository
    val engine = container.inferenceEngine
    val engineState by engine.state.collectAsState()

    val prefs = remember { context.getSharedPreferences("builtin_translate", Context.MODE_PRIVATE) }
    val preset = remember { TranslatePresetBridge.consume() }
    val initialFrom = preset.first?.let { TranslateLanguages.find(it) }?.code ?: "auto"
    val initialTo = preset.second?.let { TranslateLanguages.find(it) }?.code
        ?: prefs.getString("target", null)?.let { TranslateLanguages.find(it).code }
        ?: "en"

    var fromCode by remember { mutableStateOf(initialFrom) }
    var toCode by remember { mutableStateOf(initialTo) }
    var input by remember { mutableStateOf(preset.third.orEmpty()) }
    var output by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var usedBackendLabel by remember { mutableStateOf("") }
    // 0 = 跟随当前激活模型（云端或本地）；1 = 强制走当前云端 API 配置
    var engineChoice by remember { mutableStateOf(0) }
    val cloudCfg by settings.cloudConfig.collectAsState(initial = CloudConfig())
    val history = remember { mutableStateListOf<TranslateHistoryItem>() }

    // 译文朗读（直接复用系统 TTS，无需插件）
    var tts by remember { mutableStateOf<TextToSpeech?>(null) }
    DisposableEffect(Unit) {
        val holder: TextToSpeech? = runCatching {
            TextToSpeech(context.applicationContext) { status -> }
        }.getOrNull()
        tts = holder
        onDispose {
            runCatching { holder?.stop(); holder?.shutdown() }
        }
    }

    fun cleanTranslated(raw: String): String {
        var s = raw.replace(Regex("<think>[\\s\\S]*?</think>", RegexOption.IGNORE_CASE), "")
            .replace(Regex("<think>[\\s\\S]*$", RegexOption.IGNORE_CASE), "")
            .trim()
        s = s.replace(Regex("^(译文|翻译结果|Translation|Translated text)\\s*[:：]\\s*", RegexOption.IGNORE_CASE), "").trim()
        if (s.length >= 2 && ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("「") && s.endsWith("」")))) {
            // 只在整体被一对引号包裹且内部无换行多余解释时去掉外层引号
            val inner = s.substring(1, s.length - 1)
            if (!inner.contains("\n\n")) s = inner.trim()
        }
        return s
    }

    fun speakResult() {
        val t = tts
        if (t == null || output.isBlank()) {
            Toast.makeText(context, "朗读引擎未就绪", Toast.LENGTH_SHORT).show()
            return
        }
        val loc = when (toCode) {
            "zh" -> Locale.SIMPLIFIED_CHINESE
            "zh-TW" -> Locale.TRADITIONAL_CHINESE
            "ja" -> Locale.JAPAN
            "ko" -> Locale.KOREA
            "fr" -> Locale.FRANCE
            "de" -> Locale.GERMANY
            "es" -> Locale("es", "ES")
            "ru" -> Locale("ru", "RU")
            "pt" -> Locale("pt", "PT")
            "ar" -> Locale("ar")
            "th" -> Locale("th")
            "vi" -> Locale("vi")
            "it" -> Locale.ITALY
            else -> Locale.ENGLISH
        }
        t.language = loc
        t.speak(output, TextToSpeech.QUEUE_FLUSH, null, "translate-${System.currentTimeMillis()}")
    }

    var presetAutoStarted by remember { mutableStateOf(false) }

    fun doTranslate() {
        val text = input.trim()
        if (text.isBlank() || busy) return
        busy = true
        errorText = null
        output = ""
        val src = TranslateLanguages.find(fromCode)
        val dst = TranslateLanguages.find(toCode)
        val sysPrompt = buildString {
            append("You are a professional translator. ")
            if (src.code == "auto") {
                append("Detect the source language automatically, and translate the user's text into ${dst.promptName} (${dst.code}). ")
            } else {
                append("Translate from ${src.promptName} into ${dst.promptName}. ")
            }
            append("Preserve meaning, tone, formatting, line breaks, code snippets and proper nouns accurately. ")
            append("Output ONLY the translated text, with no explanations, no notes, no quotes wrapping the whole output.")
        }
        var lastUiEmit = 0L
        scope.launch {
            try {
                if (engineChoice == 1 || (engineChoice == 0 && runCatching { engine.isCloudActive() }.getOrDefault(false))) {
                    val cfg = settings.cloudConfig.first()
                    if (cfg.baseUrl.isBlank() || cfg.model.isBlank()) {
                        errorText = "云端模型尚未配置 Base URL 或模型 ID，请先在模型页配置云端模型，或切回本地模型后使用内置翻译。"
                        return@launch
                    }
                    val client = OpenAiCompatibleClient()
                    usedBackendLabel = "云端 · ${cfg.model}"
                    val msgs = listOf(
                        CloudMsg("system", sysPrompt),
                        CloudMsg("user", text)
                    )
                    val res = client.chat(
                        config = cfg.copy(builtinWebSearch = false, builtinUrlReader = false),
                        messages = msgs,
                        tools = emptyList(),
                        onToken = { tok ->
                            output = cleanTranslated(output + tok)
                        },
                        reasoningEffort = "off",
                        nativeWebKind = null
                    )
                    res.onFailure { t ->
                        if (output.isBlank()) errorText = "云端翻译失败：${t.message ?: t.javaClass.simpleName}"
                    }
                    val cleaned = cleanTranslated(res.getOrNull()?.content ?: output)
                    if (cleaned.isBlank() && errorText == null) errorText = "模型未返回译文内容，请重试或换用其他模型。"
                    output = cleaned
                } else {
                    val loadedModel = engineState.modelPath?.substringAfterLast('/')?.removeSuffix(".gguf")
                    if (loadedModel.isNullOrBlank()) {
                        errorText = "当前没有已加载的本地模型，且未处于云端模式。请先在模型页加载本地模型，或切换为云端 API 翻译。"
                        return@launch
                    }
                    usedBackendLabel = "本地 · $loadedModel"
                    val sb = StringBuilder()
                    var failure: String? = null
                    val messages = listOf(
                        NativeBridge.ChatMsg(role = "system", content = sysPrompt),
                        NativeBridge.ChatMsg(role = "user", content = text)
                    )
                    engine.completionChat(
                        messages = messages,
                        thinkingMode = false,
                        onToken = { tok ->
                            sb.append(tok)
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (now - lastUiEmit >= 50L) {
                                lastUiEmit = now
                                output = cleanTranslated(sb.toString())
                            }
                        },
                        onStop = { reason ->
                            if (reason.startsWith("exception")) failure = reason
                        },
                        onFailure = { f ->
                            failure = f.providerMessage.ifBlank { f.title }
                        }
                    )
                    output = cleanTranslated(sb.toString())
                    if (failure != null && output.isBlank()) errorText = "本地翻译失败：$failure"
                    else if (output.isBlank()) errorText = "模型未输出可见译文（可能全部消耗在思考链中），请重试或换模型。"
                }
                if (output.isNotBlank()) {
                    prefs.edit().putString("target", toCode).apply()
                    history.add(0, TranslateHistoryItem(text, output, src.label, dst.label))
                    if (history.size > 15) history.removeAt(history.lastIndex)
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (t: Throwable) {
                errorText = "翻译异常：${t.message ?: t.javaClass.simpleName}"
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(Unit) {
        if (!presetAutoStarted && preset.third?.isNotBlank() == true) {
            presetAutoStarted = true
            doTranslate()
        }
    }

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
                        Text("翻译", fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold)
                        Text("已内置 · 无需安装翻译插件", fontFamily = FontFamily.SansSerif, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            )
        }
    ) { inner ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 引擎通道选择
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("翻译引擎", fontFamily = FontFamily.SansSerif, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = engineChoice == 0,
                        onClick = { engineChoice = 0 },
                        label = { Text("当前模型", fontFamily = FontFamily.SansSerif, fontSize = 12.sp) }
                    )
                    FilterChip(
                        selected = engineChoice == 1,
                        onClick = { engineChoice = 1 },
                        label = { Text("云端 API", fontFamily = FontFamily.SansSerif, fontSize = 12.sp) }
                    )
                }
                Text(
                    if (engineChoice == 0) {
                        if (runCatching { engine.isCloudActive() }.getOrDefault(false)) "当前为云端模型：${cloudCfg.model}"
                        else "当前本地模型：${engineState.modelPath?.substringAfterLast('/') ?: "未加载本地模型"}"
                    } else "使用当前生效的云端配置：${cloudCfg.model.ifBlank { "未配置" }}",
                    fontFamily = FontFamily.SansSerif, fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // 语言选择与互换
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LangDropdown(
                    label = "源语言",
                    selectedCode = fromCode,
                    allowAuto = true,
                    onSelect = { fromCode = it },
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = {
                    if (fromCode == "auto") {
                        // 自动检测无法直接作目标，交换为 目标<->自动 时把目标设为源
                        fromCode = toCode
                        toCode = "en"
                    } else {
                        val oldFrom = fromCode
                        fromCode = toCode
                        toCode = oldFrom
                    }
                    if (input.isNotBlank() && output.isNotBlank()) {
                        val tmp = input
                        input = output
                        output = tmp
                    }
                }) {
                    Icon(Icons.Outlined.SwapHoriz, contentDescription = "互换语言", tint = MaterialTheme.colorScheme.onSurface)
                }
                LangDropdown(
                    label = "目标语言",
                    selectedCode = toCode,
                    allowAuto = false,
                    onSelect = { toCode = it },
                    modifier = Modifier.weight(1f)
                )
            }

            // 原文输入卡
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        placeholder = { Text("输入或粘贴要翻译的文字…", fontFamily = FontFamily.SansSerif) },
                        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.SansSerif),
                        minLines = 4,
                        maxLines = 12,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = {
                                clipboard.getText()?.text?.let { input = it }
                            }) { Text("粘贴", fontFamily = FontFamily.SansSerif, fontSize = 12.sp) }
                            TextButton(onClick = { input = ""; output = ""; errorText = null }, enabled = input.isNotEmpty() || output.isNotEmpty()) {
                                Text("清空", fontFamily = FontFamily.SansSerif, fontSize = 12.sp)
                            }
                            Text("${input.length} 字", fontFamily = FontFamily.SansSerif, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Button(
                            onClick = { doTranslate() },
                            enabled = !busy && input.isNotBlank(),
                            contentPadding = PaddingValues(horizontal = 22.dp, vertical = 8.dp)
                        ) {
                            if (busy) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                                Spacer(Modifier.width(6.dp))
                                Text("翻译中", fontFamily = FontFamily.SansSerif, fontSize = 13.sp)
                            } else {
                                Text("翻译", fontFamily = FontFamily.SansSerif, fontSize = 13.sp)
                            }
                        }
                    }
                }
            }

            if (errorText != null) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        errorText.orEmpty(),
                        fontFamily = FontFamily.SansSerif, fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }

            if (output.isNotBlank()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "译文" + if (usedBackendLabel.isNotBlank()) " · $usedBackendLabel" else "",
                            fontFamily = FontFamily.SansSerif, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium
                        )
                        SelectionContainer {
                            Text(
                                output,
                                fontFamily = FontFamily.SansSerif,
                                fontSize = 16.sp,
                                lineHeight = 24.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = {
                                clipboard.setText(AnnotatedString(output))
                                Toast.makeText(context, "已复制译文", Toast.LENGTH_SHORT).show()
                            }, modifier = Modifier.size(36.dp)) {
                                Icon(Icons.Outlined.ContentCopy, contentDescription = "复制译文", modifier = Modifier.size(18.dp))
                            }
                            IconButton(onClick = { speakResult() }, modifier = Modifier.size(36.dp)) {
                                Icon(Icons.AutoMirrored.Outlined.VolumeUp, contentDescription = "朗读译文", modifier = Modifier.size(19.dp))
                            }
                            Spacer(Modifier.width(4.dp))
                            TextButton(onClick = {
                                // 把译文回填为原文继续翻译（或改目标语言再译）
                                input = output
                                output = ""
                            }) { Text("回填继续改译", fontFamily = FontFamily.SansSerif, fontSize = 12.sp) }
                        }
                    }
                }
            }

            if (history.isNotEmpty()) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("本次会话翻译记录", fontFamily = FontFamily.SansSerif, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = { history.clear() }) { Text("清空", fontFamily = FontFamily.SansSerif, fontSize = 12.sp) }
                }
                history.forEach { item ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.7f)),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                input = item.sourceText
                                output = item.resultText
                            }
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("${item.fromLabel} → ${item.toLabel}", fontFamily = FontFamily.SansSerif, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(item.sourceText, fontFamily = FontFamily.SansSerif, fontSize = 13.sp, maxLines = 2, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(item.resultText, fontFamily = FontFamily.SansSerif, fontSize = 14.sp, maxLines = 3, color = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun LangDropdown(
    label: String,
    selectedCode: String,
    allowAuto: Boolean,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var open by remember { mutableStateOf(false) }
    val options = remember(allowAuto) {
        TranslateLanguages.all.filter { allowAuto || it.code != "auto" }
    }
    val current = TranslateLanguages.find(selectedCode)
    Box(modifier = modifier) {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
            Text(
                if (label == "源语言" && current.code == "auto") "自动检测" else current.label,
                fontFamily = FontFamily.SansSerif,
                fontSize = 13.sp,
                modifier = Modifier.weight(1f),
                maxLines = 1
            )
            Icon(Icons.Outlined.ExpandMore, contentDescription = label, modifier = Modifier.size(18.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { lang ->
                DropdownMenuItem(
                    text = { Text(lang.label, fontFamily = FontFamily.SansSerif) },
                    onClick = {
                        open = false
                        onSelect(lang.code)
                    }
                )
            }
        }
    }
}
