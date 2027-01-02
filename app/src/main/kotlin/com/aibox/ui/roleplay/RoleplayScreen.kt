package com.aibox.ui.roleplay

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aibox.AIBoxApp
import com.aibox.data.db.AppDatabase
import com.aibox.data.db.CharacterEntity
import com.aibox.data.db.MemoryEntryEntity
import com.aibox.data.db.effectiveAvatarUri
import com.aibox.data.repo.CloudModelProfile
import com.aibox.ui.components.unified.AIBoxSheet
import com.aibox.ui.ds.DsTopBar
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive

private fun blankCharacter() = CharacterEntity(
    name = "",
    emoji = "",
    description = "",
    avatarUseCard = true
)

private val MONAGRAM_GRADIENTS = listOf(
    listOf(Color(0xFF5B2B35), Color(0xFF231820)),
    listOf(Color(0xFF4B3824), Color(0xFF1F1A18)),
    listOf(Color(0xFF2F3A34), Color(0xFF1C1B1E)),
    listOf(Color(0xFF3D2B48), Color(0xFF1E1722))
)

@Composable
fun RoleplayScreen(
    onBack: () -> Unit,
    onStartChat: (characterId: Long, personaId: Long) -> Unit,
    @Suppress("UNUSED_PARAMETER") initialFocusPersona: Boolean = false,
    onOpenIdentity: () -> Unit = {},
    onStartGroupChat: (groupId: Long) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val app = AIBoxApp.instance.container
    val repo = app.roleplayRepository
    val db = remember { AppDatabase.get(context) }

    val characters by repo.characters.collectAsStateWithLifecycle(initialValue = emptyList())
    val personas by repo.personas.collectAsStateWithLifecycle(initialValue = emptyList())
    val allLore by repo.loreDao.observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val localModels by db.modelDao().observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val cloudProfiles by app.cloudModelRepository.profiles.collectAsStateWithLifecycle(initialValue = emptyList())
    val savedDefaultPersona by app.settingsRepository.defaultPersonaId.collectAsStateWithLifecycle(initialValue = 0L)

    var editorTarget by remember { mutableStateOf<CharacterEntity?>(null) }
    var detailTarget by remember { mutableStateOf<CharacterEntity?>(null) }
    var importOpen by remember { mutableStateOf(false) }
    var loreOpen by remember { mutableStateOf(false) }
    var groupOpen by remember { mutableStateOf(false) }
    var loreFocusCharId by remember { mutableStateOf<Long?>(null) }
    var query by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        runCatching { repo.ensureDefaults() }
        // 清理无头像默认占位角色上的默认 emoji 兜底值仅展示层处理，不改库
    }

    val effectivePersonaId: Long = when {
        personas.isEmpty() -> 0L
        personas.none { it.id == savedDefaultPersona } -> personas.first().id
        else -> savedDefaultPersona
    }
    val defaultPersonaName = personas.firstOrNull { it.id == effectivePersonaId }?.name ?: "我"

    if (importOpen) {
        CardImportPage(onBack = { importOpen = false })
        return
    }
    if (groupOpen) {
        GroupManagePage(
            onBack = { groupOpen = false },
            onStartGroupChat = { gid ->
                groupOpen = false
                onStartGroupChat(gid)
            }
        )
        return
    }
    if (loreOpen) {
        LorebookManagerPage(
            characters = characters,
            initialCharacterId = loreFocusCharId,
            onBack = { loreOpen = false }
        )
        return
    }
    editorTarget?.let { target ->
        CharacterEditorPage(
            initial = target,
            localModels = localModels.map { Triple(it.id, it.name, it.filePath) },
            cloudProfiles = cloudProfiles,
            onBack = { editorTarget = null },
            onSave = { c ->
                scope.launch { runCatching { repo.upsertCharacter(c) } }
                editorTarget = null
            },
            onDelete = { c ->
                scope.launch {
                    runCatching { repo.deleteCharacter(c) }
                    runCatching { repo.loreDao.deleteForCharacter(c.id) }
                }
                editorTarget = null
            }
        )
        return
    }

    detailTarget?.let { c ->
        CharacterPreviewSheet(
            character = c,
            loreCount = allLore.count { it.characterId == c.id },
            cloudProfiles = cloudProfiles,
            onDismiss = { detailTarget = null },
            onOpenLore = { cid ->
                detailTarget = null
                loreFocusCharId = cid
                loreOpen = true
            },
            onStartChat = {
                detailTarget = null
                onStartChat(c.id, effectivePersonaId)
            },
            onEdit = {
                detailTarget = null
                editorTarget = c
            }
        )
    }

    val filtered = characters.filter { c ->
        val q = query.trim()
        q.isEmpty() || c.name.contains(q, ignoreCase = true) || c.description.contains(q, ignoreCase = true) ||
            c.personality.contains(q, ignoreCase = true) || c.worldview.contains(q, ignoreCase = true)
    }

    Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        DsTopBar(
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                }
            },
            title = {
                Column {
                    Text("角色扮演", fontWeight = FontWeight.SemiBold)
                    Text("${characters.size} 位角色 · 立绘与设定各自独立", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            actions = {
                TextButton(onClick = { groupOpen = true }) { Text("群聊", fontSize = 13.sp) }
                TextButton(onClick = { loreFocusCharId = null; loreOpen = true }) { Text("世界书", fontSize = 13.sp) }
            }
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "top_actions") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // 统一导入横幅卡：图标徽章 + 单行标题 + 副说明 + 右箭头，不再是大色块换行按钮
                    com.aibox.ui.components.AIBoxCard(
                        onClick = { importOpen = true },
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(com.aibox.ui.theme.squircleShape(12.dp))
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(com.aibox.ui.components.AIBoxIcons.CloudDownload, contentDescription = null, modifier = Modifier.size(21.dp), tint = MaterialTheme.colorScheme.primary)
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("导入角色卡", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
                                Text("Chub 在线搜索 · PNG 立绘卡 · 链接解析", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            }
                            Icon(com.aibox.ui.components.AIBoxIcons.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f))
                        }
                    }
                    com.aibox.ui.components.AIBoxTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = "搜索角色、性格或世界观…",
                        leadingIcon = com.aibox.ui.components.AIBoxIcons.Search
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(onClick = onOpenIdentity).padding(vertical = 4.dp, horizontal = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(com.aibox.ui.components.AIBoxIcons.Info, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("默认身份「$defaultPersonaName」可在 设置 → 我的身份 中管理与更换头像", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f), lineHeight = 16.sp)
                    }
                }
            }

            item(key = "section_header") {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("角色库", fontFamily = com.aibox.ui.theme.NotoSerifScFamily, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.width(8.dp))
                    com.aibox.ui.components.AIBoxBadge("${filtered.size}")
                    Spacer(Modifier.weight(1f))
                    com.aibox.ui.components.AIBoxButton(
                        text = "手动新建", onClick = { editorTarget = blankCharacter() },
                        compact = true, style = com.aibox.ui.components.AIBoxButtonStyle.TONAL,
                        leadingIcon = com.aibox.ui.components.AIBoxIcons.Add
                    )
                }
            }

            if (filtered.isEmpty()) {
                item(key = "empty_state") {
                    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        Column(modifier = Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(if (characters.isEmpty()) "还没有角色" else "没有匹配的角色", fontWeight = FontWeight.SemiBold)
                            Text("点上方「在线搜索 / 导入角色卡」从 Chub 或本地文件获取角色，或手动新建。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            items(count = filtered.chunked(2).size, key = { "pair_$it" }) { rowIdx ->
                val pair = filtered.chunked(2)[rowIdx]
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                    pair.forEach { c ->
                        RolePosterCard(
                            character = c,
                            loreCount = allLore.count { it.characterId == c.id },
                            onClick = { onStartChat(c.id, effectivePersonaId) },
                            onInfo = { detailTarget = c },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun RolePosterCard(
    character: CharacterEntity,
    loreCount: Int,
    onClick: () -> Unit,
    onInfo: () -> Unit,
    modifier: Modifier = Modifier
) {
    val coverUri = character.cardImageUri.ifBlank { character.avatarImageUri }
    val bmp = rememberRoleplayBitmap(coverUri, maxDim = 900)
    val cardShape = com.aibox.ui.theme.squircleShape(16.dp)
    Box(
        modifier = modifier
            .aspectRatio(3f / 4f)
            .shadow(3.dp, cardShape)
            .clip(cardShape)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .border(0.8.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f), cardShape)
            .clickable(onClick = onClick)
    ) {
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = character.name,
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            val palette = MONAGRAM_GRADIENTS[(character.id.toInt() and 0x7fffffff) % MONAGRAM_GRADIENTS.size]
            Box(modifier = Modifier.fillMaxSize().background(Brush.verticalGradient(palette))) {
                // 纸刊封面式衬线首字 + 细圆环水印，替代生硬的大字占位
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(92.dp)
                        .offset(y = (-14).dp)
                        .clip(CircleShape)
                        .border(1.dp, Color.White.copy(alpha = 0.18f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        character.name.trim().take(1).ifBlank { "角" },
                        fontFamily = com.aibox.ui.theme.NotoSerifScFamily,
                        fontSize = 48.sp,
                        fontWeight = FontWeight.Normal,
                        color = Color.White.copy(alpha = 0.72f),
                        modifier = Modifier.offset(y = (-2).dp)
                    )
                }
                Text(
                    "CHARACTER",
                    fontSize = 9.sp,
                    letterSpacing = 2.sp,
                    color = Color.White.copy(alpha = 0.36f),
                    modifier = Modifier.align(Alignment.TopStart).padding(start = 12.dp, top = 12.dp)
                )
            }
        }
        Box(
            modifier = Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    listOf(Color(0x00000000), Color(0x30000000), Color(0xE61A1216)),
                    startY = 120f
                )
            )
        )
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(10.dp)
                .size(28.dp)
                .clip(CircleShape)
                .background(Color(0x66000000))
                .clickable(onClick = onInfo),
            contentAlignment = Alignment.Center
        ) {
            Icon(com.aibox.ui.components.AIBoxIcons.Info, contentDescription = "角色详情", modifier = Modifier.size(14.dp), tint = Color.White.copy(alpha = 0.92f))
        }

        Column(modifier = Modifier.align(Alignment.BottomStart).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(character.name.ifBlank { "未命名" }, fontFamily = com.aibox.ui.theme.NotoSerifScFamily, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val sub = character.description.ifBlank { character.personality }
            if (sub.isNotBlank()) {
                Text(sub, fontSize = 11.5.sp, color = Color(0xE0FFFFFF), maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 16.sp)
            }
            if (loreCount > 0 || character.boundModelType.isNotBlank()) {
                val bits = mutableListOf<String>()
                if (loreCount > 0) bits.add("世界书 $loreCount")
                if (character.boundModelType.isNotBlank()) bits.add("专属模型")
                Text(bits.joinToString(" · "), fontSize = 10.sp, color = Color(0xFFEAB8A4), maxLines = 1)
            }
        }
    }
}

@Composable
private fun CharacterPreviewSheet(
    character: CharacterEntity,
    loreCount: Int,
    cloudProfiles: List<CloudModelProfile>,
    onDismiss: () -> Unit,
    onOpenLore: (Long) -> Unit,
    onStartChat: () -> Unit,
    onEdit: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val memDao = remember { AppDatabase.get(context).memoryEntryDao() }
    val memFlow = remember(character.id) { memDao.observeForCharacter(character.id) }
    val memItems by memFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    var newMemText by remember(character.id) { mutableStateOf("") }
    var editingMemId by remember(character.id) { mutableStateOf<Long?>(null) }
    var editingMemText by remember(character.id) { mutableStateOf("") }

    AIBoxSheet(onDismiss = onDismiss, title = character.name) {
        Column(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                RoleplayCircleAvatar(character.effectiveAvatarUri(), character.name, size = 56.dp)
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (character.description.isNotBlank()) Text(character.description, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(if (loreCount > 0) "世界书 $loreCount 条 · 已导入" else "无专属世界书", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.primary)
                }
            }
            val bindLabel = when (character.boundModelType) {
                "local" -> "绑定本地模型：${character.boundModelRef.substringAfterLast('/')}"
                "cloud" -> "绑定云端模型：" + (cloudProfiles.firstOrNull { it.id.toString() == character.boundModelRef }?.name ?: character.boundModelRef)
                else -> "模型：跟随当前模型"
            }
            Text("$bindLabel · 总记忆读取${if (character.readGlobalMemory) "开" else "关"} / 写入${if (character.writeGlobalMemory) "开" else "关"}", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (character.personality.isNotBlank()) {
                Text("性格", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text(character.personality, fontSize = 12.5.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (character.worldview.isNotBlank()) {
                Text("世界观", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text(character.worldview, fontSize = 12.5.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            OutlinedButton(onClick = { onOpenLore(character.id) }, modifier = Modifier.fillMaxWidth()) {
                Text("管理世界书（专属 $loreCount 条 / 全局也可共享）", fontSize = 12.sp)
            }

            Spacer(Modifier.height(4.dp))
            Text("角色专属记忆（L2 · 只注入这个角色，与总记忆互不污染）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            if (memItems.isEmpty()) {
                Text("还没有专属记忆。可以在这里手动记录你们之间发生过的事。", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            memItems.forEach { m ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (editingMemId == m.id) {
                            OutlinedTextField(
                                value = editingMemText,
                                onValueChange = { editingMemText = it },
                                minLines = 2,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = {
                                    scope.launch { memDao.upsert(m.copy(content = editingMemText.trim(), updatedAt = System.currentTimeMillis())) }
                                    editingMemId = null
                                }) { Text("保存修改", fontSize = 12.sp) }
                                TextButton(onClick = { editingMemId = null }) { Text("取消", fontSize = 12.sp) }
                            }
                        } else {
                            Text(
                                m.content,
                                fontSize = 12.5.sp, lineHeight = 18.sp,
                                color = if (m.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.clickable { editingMemId = m.id; editingMemText = m.content }
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(m.category.ifBlank { "记忆" } + if (m.pinned) " · 置顶" else "", fontSize = 10.sp, color = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = { scope.launch { memDao.upsert(m.copy(pinned = !m.pinned, updatedAt = System.currentTimeMillis())) } }) {
                                Text(if (m.pinned) "取消置顶" else "置顶", fontSize = 11.sp)
                            }
                            Switch(checked = m.enabled, onCheckedChange = { v -> scope.launch { memDao.upsert(m.copy(enabled = v, updatedAt = System.currentTimeMillis())) } })
                            IconButton(onClick = { scope.launch { memDao.delete(m) } }) {
                                Icon(Icons.Outlined.Delete, contentDescription = "删除专属记忆", modifier = Modifier.size(17.dp), tint = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
            OutlinedTextField(
                value = newMemText,
                onValueChange = { newMemText = it },
                placeholder = { Text("添加一条角色专属记忆…", fontSize = 12.sp) },
                minLines = 1, maxLines = 3,
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        if (newMemText.isBlank()) return@OutlinedButton
                        val txt = newMemText.trim()
                        scope.launch {
                            memDao.upsert(
                                MemoryEntryEntity(
                                    scope = "CHARACTER",
                                    characterId = character.id,
                                    category = "专属记忆",
                                    content = txt,
                                    pinned = true,
                                    enabled = true,
                                    sourceLabel = "角色记忆页手动添加"
                                )
                            )
                            newMemText = ""
                        }
                    },
                    enabled = newMemText.isNotBlank()
                ) { Text("添加专属记忆", fontSize = 12.sp) }
            }

            Spacer(Modifier.height(4.dp))
        }
        Row(modifier = Modifier.fillMaxWidth().navigationBarsPadding(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = onEdit, modifier = Modifier.weight(1f)) {
                Icon(Icons.Outlined.Edit, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text("编辑设定")
            }
            Button(onClick = onStartChat, modifier = Modifier.weight(1.4f)) { Text("开始对话") }
        }
    }
}

@Composable
private fun CharacterEditorPage(
    initial: CharacterEntity,
    localModels: List<Triple<Long, String, String>>,
    cloudProfiles: List<CloudModelProfile>,
    onBack: () -> Unit,
    onSave: (CharacterEntity) -> Unit,
    onDelete: (CharacterEntity) -> Unit
) {
    val context = LocalContext.current
    val repo = AIBoxApp.instance.container.roleplayRepository
    val scope = rememberCoroutineScope()
    val isNew = initial.id == 0L

    var name by remember(initial) { mutableStateOf(initial.name) }
    var emoji by remember(initial) { mutableStateOf(initial.emoji) }
    var description by remember(initial) { mutableStateOf(initial.description) }
    var personality by remember(initial) { mutableStateOf(initial.personality) }
    var worldview by remember(initial) { mutableStateOf(initial.worldview) }
    var systemPrompt by remember(initial) { mutableStateOf(initial.systemPrompt) }
    var greeting by remember(initial) { mutableStateOf(initial.greeting) }
    var cardImageUri by remember(initial) { mutableStateOf(initial.cardImageUri) }
    var avatarImageUri by remember(initial) { mutableStateOf(initial.avatarImageUri) }
    var avatarUseCard by remember(initial) { mutableStateOf(initial.avatarUseCard) }
    var boundModelType by remember(initial) { mutableStateOf(initial.boundModelType) }
    var boundModelRef by remember(initial) { mutableStateOf(initial.boundModelRef) }
    var readGlobalMemory by remember(initial) { mutableStateOf(initial.readGlobalMemory) }
    var writeGlobalMemory by remember(initial) { mutableStateOf(initial.writeGlobalMemory) }
    var systemPromptOverride by remember(initial) { mutableStateOf(initial.systemPromptOverride) }
    var postHistoryInstructions by remember(initial) { mutableStateOf(initial.postHistoryInstructions) }
    var advancedOpen by remember { mutableStateOf(false) }

    val altGreetings = remember(initial) {
        runCatching {
            val arr = Json.parseToJsonElement(initial.alternateGreetingsJson) as? kotlinx.serialization.json.JsonArray
            arr?.mapNotNull { runCatching { it.jsonPrimitive.content }.getOrNull() } ?: emptyList()
        }.getOrDefault(emptyList())
    }
    var altIdx by remember { mutableIntStateOf(0) }

    val coverPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val local = repo.copyImageToLocal(uri, "cards")
            if (local != null) cardImageUri = local
        }
    }
    val avatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val local = repo.copyImageToLocal(uri, "avatars")
            if (local != null) { avatarImageUri = local; avatarUseCard = false }
        }
    }

    val coverPreviewUri = cardImageUri.ifBlank { avatarImageUri }
    val coverBmp = rememberRoleplayBitmap(coverPreviewUri, maxDim = 800)
    val avatarPreviewUri = if (avatarUseCard) coverPreviewUri else avatarImageUri.ifBlank { coverPreviewUri }

    Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        DsTopBar(
            navigationIcon = {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回") }
            },
            title = { Text(if (isNew) "新建角色" else "编辑角色", fontWeight = FontWeight.SemiBold) },
            actions = {
                TextButton(onClick = {
                    if (name.isNotBlank()) {
                        onSave(
                            initial.copy(
                                name = name.trim(),
                                emoji = emoji.trim(),
                                description = description.trim(),
                                personality = personality.trim(),
                                worldview = worldview.trim(),
                                systemPrompt = systemPrompt.trim(),
                                greeting = greeting.trim(),
                                cardImageUri = cardImageUri,
                                avatarImageUri = avatarImageUri,
                                avatarUseCard = avatarUseCard,
                                boundModelType = boundModelType,
                                boundModelRef = boundModelRef,
                                readGlobalMemory = readGlobalMemory,
                                writeGlobalMemory = writeGlobalMemory,
                                systemPromptOverride = systemPromptOverride.trim(),
                                postHistoryInstructions = postHistoryInstructions.trim()
                            )
                        )
                    }
                }, enabled = name.isNotBlank()) { Text("保存", fontWeight = FontWeight.SemiBold) }
            }
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item(key = "art_section") {
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(modifier = Modifier.fillMaxWidth().height(170.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                            if (coverBmp != null) Image(bitmap = coverBmp, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            else Text("未设置封面立绘", color = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            RoleplayCircleAvatar(avatarPreviewUri, name.ifBlank { "角" }, size = 52.dp)
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = { coverPicker.launch(arrayOf("image/*")) }) { Text("封面立绘", fontSize = 12.sp) }
                                    OutlinedButton(onClick = { avatarPicker.launch(arrayOf("image/*")) }) { Text("圆头像", fontSize = 12.sp) }
                                }
                                if (cardImageUri.isNotBlank() || avatarImageUri.isNotBlank()) {
                                    TextButton(onClick = { cardImageUri = ""; avatarImageUri = "" }, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) { Text("清除图片", fontSize = 11.sp) }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "basic_fields") {
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(value = name, onValueChange = { name = it }, modifier = Modifier.fillMaxWidth(), label = { Text("角色名 *") }, singleLine = true)
                        OutlinedTextField(value = description, onValueChange = { description = it }, modifier = Modifier.fillMaxWidth(), label = { Text("一句话简介（卡片副标题）") }, singleLine = true)
                        OutlinedTextField(value = personality, onValueChange = { personality = it }, modifier = Modifier.fillMaxWidth(), label = { Text("性格") }, minLines = 2)
                        OutlinedTextField(value = worldview, onValueChange = { worldview = it }, modifier = Modifier.fillMaxWidth(), label = { Text("所属世界观 / 场景") }, minLines = 2)
                        OutlinedTextField(value = systemPrompt, onValueChange = { systemPrompt = it }, modifier = Modifier.fillMaxWidth(), label = { Text("角色设定（说话方式 / 规则）") }, minLines = 3)
                        OutlinedTextField(value = greeting, onValueChange = { greeting = it }, modifier = Modifier.fillMaxWidth(), label = { Text("开场白") }, minLines = 3)
                        if (altGreetings.isNotEmpty()) {
                            TextButton(onClick = {
                                val pick = altGreetings[altIdx % altGreetings.size]
                                greeting = pick
                                altIdx++
                            }) { Text("换用备选开场白（共 ${altGreetings.size} 条）") }
                        }
                    }
                }
            }

            item(key = "bound_model_section") {
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("角色绑定模型", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text("默认跟随当前模型；指定后在本角色会话发消息时自动切到该模型（本地 / 云端均可）。", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(4.dp))
                        RadioRow("跟随当前模型（不自动切换）", boundModelType.isEmpty()) { boundModelType = ""; boundModelRef = "" }
                        if (localModels.isNotEmpty()) {
                            Text("本地模型", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp))
                            localModels.forEach { (id, mName, path) ->
                                val sel = boundModelType == "local" && boundModelRef == path
                                RadioRow(mName.ifBlank { path.substringAfterLast('/') }, sel) { boundModelType = "local"; boundModelRef = path }
                            }
                        }
                        if (cloudProfiles.isNotEmpty()) {
                            Text("云端模型", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp))
                            cloudProfiles.filter { !it.isImage }.forEach { p ->
                                val sel = boundModelType == "cloud" && boundModelRef == p.id.toString()
                                RadioRow("${p.name}（${p.model}）", sel) { boundModelType = "cloud"; boundModelRef = p.id.toString() }
                            }
                        }
                    }
                }
            }

            item(key = "global_memory_perm") {
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("本角色对总记忆的权限", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text("总记忆在「设置 → 总记忆」统一管理，助手、Agent 与角色通用；下面两个开关只控制当前这个角色。", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("能否读取总记忆", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                Text("开启后，与本角色对话会注入总记忆（受字数预算限制）", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(checked = readGlobalMemory, onCheckedChange = { readGlobalMemory = it })
                        }
                        Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("能否写入总记忆", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                Text("开启后，本角色可调用记忆工具把长期事实写进总记忆（默认关闭防误写）", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(checked = writeGlobalMemory, onCheckedChange = { writeGlobalMemory = it })
                        }
                    }
                }
            }

            item(key = "advanced_card") {
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(modifier = Modifier.fillMaxWidth().clickable { advancedOpen = !advancedOpen }, verticalAlignment = Alignment.CenterVertically) {
                            Text("高级与卡片原始字段", modifier = Modifier.weight(1f), fontWeight = FontWeight.Medium)
                            Icon(if (advancedOpen) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null)
                        }
                        if (advancedOpen) {
                            OutlinedTextField(value = emoji, onValueChange = { emoji = it }, modifier = Modifier.fillMaxWidth(), label = { Text("旧版 Emoji 兜底（可留空）") }, singleLine = true)
                            OutlinedTextField(value = systemPromptOverride, onValueChange = { systemPromptOverride = it }, modifier = Modifier.fillMaxWidth(), label = { Text("卡片专用 System Prompt（Chub system_prompt）") }, minLines = 2)
                            OutlinedTextField(value = postHistoryInstructions, onValueChange = { postHistoryInstructions = it }, modifier = Modifier.fillMaxWidth(), label = { Text("历史尾部指令（Chub post_history_instructions）") }, minLines = 2)
                        }
                    }
                }
            }

            if (!isNew) {
                item(key = "delete_btn") {
                    OutlinedButton(onClick = { onDelete(initial) }, modifier = Modifier.fillMaxWidth().navigationBarsPadding()) {
                        Icon(Icons.Outlined.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("删除角色（不删除历史会话）", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            item(key = "bottom_pad") { Spacer(Modifier.height(28.dp).navigationBarsPadding()) }
        }
    }
}

@Composable
private fun RadioRow(title: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onSelect).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onSelect)
        Spacer(Modifier.width(4.dp))
        Text(title, fontSize = 13.sp, color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
    }
}
