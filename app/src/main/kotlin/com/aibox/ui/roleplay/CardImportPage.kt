package com.aibox.ui.roleplay

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aibox.AIBoxApp
import com.aibox.data.db.CharacterEntity
import com.aibox.domain.roleplay.ChubOnlineClient
import com.aibox.domain.tool.builtin.ChubCardParser
import com.aibox.ui.ds.DsTopBar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private fun buildCharacterEntity(
    card: ChubCardParser.ParsedCard,
    localImageUri: String?,
    taglineHint: String = ""
): CharacterEntity {
    val sys = buildString {
        append(card.description.trim())
        if (card.exampleDialogue.isNotBlank()) {
            if (isNotEmpty()) append("\n\n")
            append("【示例对话风格参考】\n").append(card.exampleDialogue.trim())
        }
    }.trim()
    val brief = taglineHint.ifBlank { card.description.ifBlank { card.personality } }.replace('\n', ' ').trim().take(90)
    val altJson = Json.encodeToString(card.alternateGreetings)
    return CharacterEntity(
        name = card.name.trim().ifBlank { "未命名角色" },
        emoji = "",
        description = brief,
        systemPrompt = sys,
        greeting = card.firstMes.trim(),
        cardImageUri = localImageUri.orEmpty(),
        avatarImageUri = "",
        avatarUseCard = true,
        personality = card.personality.trim(),
        worldview = card.scenario.trim(),
        systemPromptOverride = card.systemPrompt.trim(),
        postHistoryInstructions = card.postHistoryInstructions.trim(),
        alternateGreetingsJson = altJson
    )
}

private suspend fun persistDownloaded(
    dl: ChubOnlineClient.DownloadedCard,
    taglineHint: String = ""
): Long {
    val app = AIBoxApp.instance
    val repo = app.container.roleplayRepository
    val localUri = dl.pngBytes?.let { repo.saveCardImageBytes(it) }
    val entity = buildCharacterEntity(dl.card, localUri, taglineHint)
    return repo.upsertCharacterWithLore(entity, dl.card.loreEntries)
}

@Composable
fun CardImportPage(
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = AIBoxApp.instance.container.settingsRepository
    val client = remember { ChubOnlineClient { runCatching { settings.chubApiBase.let { kotlinx.coroutines.runBlocking { it.first() } } }.getOrDefault("https://api.chub.ai") } }

    var mode by remember { mutableStateOf(0) } // 0 在线搜索, 1 链接/粘贴, 2 本地文件
    var apiBase by remember { mutableStateOf("https://api.chub.ai") }
    var advancedOpen by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<ChubOnlineClient.OnlineCardSummary>>(emptyList()) }
    val importPrefs = remember { context.getSharedPreferences("rp_chub_imports", android.content.Context.MODE_PRIVATE) }
    var importedPaths by remember { mutableStateOf(importPrefs.getStringSet("fullPaths", emptySet()).orEmpty().toSet()) }
    var page by remember { mutableStateOf(1) }
    var hasMore by remember { mutableStateOf(false) }
    var selectedTag by remember { mutableStateOf<String?>(null) }
    var importingKey by remember { mutableStateOf<String?>(null) }
    var linkInput by remember { mutableStateOf("") }
    var parsingLink by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<ChubOnlineClient.DownloadedCard?>(null) }
    var previewTagline by remember { mutableStateOf("") }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        apiBase = runCatching { settings.chubApiBase.first() }.getOrDefault("https://api.chub.ai")
    }

    fun doSearch(reset: Boolean = true) {
        if (query.isBlank() || searching) return
        val targetPage = if (reset) 1 else page + 1
        searching = true
        statusMsg = null
        if (reset) selectedTag = null
        scope.launch {
            client.search(query, page = targetPage, first = 20, apiBase = apiBase).onSuccess { list ->
                page = targetPage
                hasMore = list.size >= 20
                results = if (reset) list else (results + list).distinctBy { it.fullPath }
                if (results.isEmpty()) {
                    statusIsError = false
                    statusMsg = "没有找到匹配的角色卡，换个关键词试试（默认仅搜索 SFW 公开卡）。"
                }
            }.onFailure {
                statusIsError = true
                statusMsg = it.message ?: "搜索失败"
            }
            searching = false
        }
    }

    fun markImportedPath(fullPath: String) {
        val next = HashSet(importPrefs.getStringSet("fullPaths", emptySet()).orEmpty())
        next.add(fullPath)
        importPrefs.edit().putStringSet("fullPaths", next).apply()
        importedPaths = next.toSet()
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val parsedPair = withContext(Dispatchers.IO) {
                    runCatching {
                        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@runCatching null
                        val c = ChubCardParser.parseBytes(bytes) ?: return@runCatching null
                        ChubOnlineClient.DownloadedCard(c, if (bytes.size >= 8 && bytes[0] == 0x89.toByte()) bytes else null, uri.lastPathSegment ?: "本地文件")
                    }.getOrNull()
                }
                if (parsedPair == null) {
                    statusIsError = true
                    statusMsg = "本地文件解析失败：请选择含内嵌 chara/ccv3 数据的角色卡 PNG 或角色卡 JSON。"
                } else {
                    preview = parsedPair
                    previewTagline = ""
                    statusMsg = null
                }
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "import_topbar") {
            DsTopBar(
                navigationIcon = {
                    androidx.compose.material3.IconButton(onClick = onBack) {
                        androidx.compose.material3.Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                title = { Text("导入角色卡", fontWeight = FontWeight.SemiBold) }
            )
        }

        item(key = "mode_tabs") {
            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("在线搜索", "链接 / JSON", "本地文件").forEachIndexed { idx, label ->
                    val active = mode == idx
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow)
                            .clickable { mode = idx; statusMsg = null }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(label, fontSize = MaterialTheme.typography.bodyMedium.fontSize, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal, color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        item(key = "api_base_cfg") {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .padding(12.dp)
            ) {
                Row(modifier = Modifier.fillMaxWidth().clickable { advancedOpen = !advancedOpen }, verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.Icon(Icons.Outlined.Language, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("来源：Chub.ai（支持反代前缀）", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    androidx.compose.material3.Icon(if (advancedOpen) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                if (advancedOpen) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(value = apiBase, onValueChange = { apiBase = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Chub API 基础地址") }, singleLine = true)
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text("若官方接口被网络风控拦截，可填自己的反代地址；立绘 CDN 会直连尝试。", fontSize = MaterialTheme.typography.labelSmall.fontSize, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        TextButton(onClick = { scope.launch { settings.setChubApiBase(apiBase); statusIsError = false; statusMsg = "API 基础地址已保存" } }) { Text("保存") }
                    }
                }
            }
        }

        if (mode == 0) {
            item(key = "search_input") {
                Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("搜索角色名、题材、作者…") },
                        singleLine = true,
                        leadingIcon = { androidx.compose.material3.Icon(Icons.Outlined.Search, contentDescription = null) }
                    )
                    Button(onClick = { doSearch() }, enabled = !searching && query.isNotBlank()) { Text("搜索") }
                }
            }
            if (searching) {
                item(key = "search_loading") { LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) }
            }
            val tagOptions = results.flatMap { it.tags }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(12).map { it.key }
            if (tagOptions.isNotEmpty()) {
                item(key = "tag_filter_row") {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(selected = selectedTag == null, onClick = { selectedTag = null }, label = { Text("全部标签", fontSize = 11.sp) })
                        tagOptions.forEach { tg ->
                            FilterChip(selected = selectedTag == tg, onClick = { selectedTag = if (selectedTag == tg) null else tg }, label = { Text(tg, fontSize = 11.sp) })
                        }
                    }
                }
            }
            val visibleResults = results.filter { selectedTag == null || selectedTag in it.tags }
            items(visibleResults, key = { it.fullPath }) { item ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .padding(11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(11.dp)
                ) {
                    RoleplayCircleAvatar(item.avatarUrl, item.name, size = 48.dp)
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(item.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("by ${item.author}", fontSize = MaterialTheme.typography.labelSmall.fontSize, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        }
                        if (item.tagline.isNotBlank()) Text(item.tagline, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (item.tags.isNotEmpty()) Text(item.tags.take(3).joinToString(" · ") + (if (item.tokens > 0) "  · 约 ${item.tokens} tok" else ""), fontSize = MaterialTheme.typography.labelSmall.fontSize, color = MaterialTheme.colorScheme.primary)
                    }
                    val already = item.fullPath in importedPaths
                    OutlinedButton(
                        enabled = importingKey == null,
                        onClick = {
                            importingKey = item.fullPath
                            statusMsg = null
                            scope.launch {
                                client.importOnlineSummary(item, apiBase).onSuccess { dl ->
                                    runCatching { persistDownloaded(dl, item.tagline) }
                                    markImportedPath(item.fullPath)
                                    statusIsError = false
                                    statusMsg = (if (already) "已再次导入一份「${dl.card.name}」" else "已导入「${dl.card.name}」：立绘已自动设为封面与头像") + (if (dl.card.loreEntries.isNotEmpty()) "，并导入 ${dl.card.loreEntries.size} 条世界书" else "")
                                }.onFailure {
                                    statusIsError = true
                                    statusMsg = it.message ?: "导入失败"
                                }
                                importingKey = null
                            }
                        }
                    ) { Text(if (already) "已导入·再导" else "导入", fontSize = 11.sp) }
                }
            }
            if (hasMore) {
                item(key = "load_more_row") {
                    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.Center) {
                        OutlinedButton(onClick = { doSearch(reset = false) }, enabled = !searching) {
                            Text(if (searching) "加载中…" else "加载更多（第 ${page + 1} 页）", fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        if (mode == 1) {
            item(key = "link_box") {
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("支持粘贴：chub.ai/characters/作者/slug 页面链接、PNG 立绘直链、JSON 直链、或完整的角色卡 JSON 文本。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(
                        value = linkInput,
                        onValueChange = { linkInput = it },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 3,
                        maxLines = 6,
                        placeholder = { Text("https://chub.ai/characters/author/name-123456 或 PNG/JSON 直链…") }
                    )
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !parsingLink && linkInput.isNotBlank(),
                        onClick = {
                            parsingLink = true
                            statusMsg = null
                            scope.launch {
                                client.importFromInput(linkInput, apiBase).onSuccess { dl ->
                                    preview = dl
                                    previewTagline = ""
                                }.onFailure {
                                    statusIsError = true
                                    statusMsg = it.message ?: "解析失败"
                                }
                                parsingLink = false
                            }
                        }
                    ) {
                        if (parsingLink) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp) else Text("解析预览")
                    }
                }
            }
        }

        if (mode == 2) {
            item(key = "local_box") {
                Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("选择设备里的角色卡文件", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text("支持 Chub / SillyTavern 的 PNG 立绘卡（含 chara / ccv3 / zTXt 内嵌数据）以及 JSON 角色卡。PNG 图片本身会自动保存为封面。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(onClick = { filePicker.launch(arrayOf("image/png", "application/json", "text/plain", "*/*")) }) {
                        androidx.compose.material3.Icon(Icons.Outlined.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("选择 PNG / JSON 文件")
                    }
                }
            }
        }

        statusMsg?.let { msg ->
            item(key = "status_msg") {
                Text(msg, color = if (statusIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 18.dp))
            }
        }

        preview?.let { dl ->
            item(key = "preview_card") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        val thumbBytes = remember(dl.pngBytes) { dl.pngBytes }
                        val bmp = remember(thumbBytes) { thumbBytes?.let { bytes -> decodeSampledBytes(bytes, 200)?.asImageBitmap() } }
                        Box(modifier = Modifier.size(64.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                            if (bmp != null) {
                                Image(bitmap = bmp, contentDescription = dl.card.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().clip(CircleShape))
                            } else {
                                Text(dl.card.name.take(1))
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(dl.card.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Text(dl.sourceLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (dl.card.description.isNotBlank()) Text(dl.card.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    val info = buildList {
                        add(if (dl.pngBytes != null) "封面立绘：已提取 PNG 原图" else "封面立绘：该来源无内嵌图片")
                        if (dl.card.alternateGreetings.isNotEmpty()) add("备选开场白 ${dl.card.alternateGreetings.size} 条")
                        if (dl.card.loreEntries.isNotEmpty()) add("世界书 ${dl.card.loreEntries.size} 条")
                        if (dl.card.systemPrompt.isNotBlank() || dl.card.postHistoryInstructions.isNotBlank()) add("专用提示/尾插指令已保留")
                    }.joinToString(" · ")
                    Text(info, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            scope.launch {
                                runCatching { persistDownloaded(dl, previewTagline) }
                                    .onSuccess { newId ->
                                        statusIsError = false
                                        statusMsg = "已导入「${dl.card.name}」，返回角色馆即可开始聊天"
                                        preview = null
                                        linkInput = ""
                                        importedPaths = importedPaths
                                        onBack()
                                    }
                                    .onFailure {
                                        statusIsError = true
                                        statusMsg = it.message ?: "保存角色失败"
                                    }
                            }
                        }
                    ) { Text("确认导入角色馆") }
                }
            }
        }

        item(key = "bottom_space") { Spacer(Modifier.height(24.dp)) }
    }
}
