package com.aibox.ui.roleplay

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import com.aibox.ui.theme.squircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aibox.AIBoxApp
import com.aibox.data.db.CharacterEntity
import com.aibox.data.db.PersonaEntity
import com.aibox.ui.components.unified.UnifiedCard
import com.aibox.ui.components.unified.UnifiedCardTone
import com.aibox.ui.theme.Colors
import com.aibox.ui.theme.DesignTokens
import com.aibox.ui.theme.Type
import kotlinx.coroutines.launch

/**
 * 角色扮演页。
 *
 * 两段内容：
 * 1. 我的身份（[PersonaEntity]）：选择 / 新建 / 编辑“我是谁”；
 * 2. 角色（[CharacterEntity]）：**两列 2:3 竖卡片**浏览，进入独立“添加 / 编辑角色页”创建，
 *    点卡片开始聊天。
 *
 * 角色和身份互相独立：换角色不影响身份，同一条会话同时记住两者。
 * 数据直接走 [com.aibox.data.repo.RoleplayRepository]，页面本身不持有 ViewModel，
 * 避免为两个简单列表再加一层样板。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoleplayScreen(
    onBack: () -> Unit,
    onStartChat: (characterId: Long, personaId: Long) -> Unit,
    initialFocusPersona: Boolean = false
) {
    val repo = AIBoxApp.instance.container.roleplayRepository
    val scope = rememberCoroutineScope()
    val characters by repo.characters.collectAsStateWithLifecycle(initialValue = emptyList())
    val personas by repo.personas.collectAsStateWithLifecycle(initialValue = emptyList())

    var activePersonaId by remember { mutableLongStateOf(0L) }
    // 角色编辑：null=列表页；非 null=进入全屏添加/编辑角色页（新增角色时传一个空白实体）
    var characterEditor by remember { mutableStateOf<CharacterEntity?>(null) }
    var personaEditor by remember { mutableStateOf<PersonaEntity?>(null) }
    LaunchedEffect(initialFocusPersona, personas) {
        if (initialFocusPersona && personaEditor == null) {
            // 深链直达「我的身份」：优先打开当前选中身份，没有则新建
            personaEditor = personas.firstOrNull() ?: PersonaEntity(name = "")
        }
    }

    // 首次进入补默认身份 + 示例角色（只写一次）
    LaunchedEffect(Unit) { runCatching { repo.ensureDefaults() } }
    // 选中的身份被删 / 首次加载时，自动落到第一个
    LaunchedEffect(personas) {
        if (personas.isNotEmpty() && personas.none { it.id == activePersonaId }) {
            activePersonaId = personas.first().id
        }
    }

    // ===== 全屏角色添加/编辑页（与列表页互斥）=====
    val editorTarget = characterEditor
    if (editorTarget != null) {
        CharacterEditorPage(
            initial = editorTarget,
            onBack = { characterEditor = null },
            onSave = { c ->
                scope.launch { runCatching { repo.upsertCharacter(c) } }
                characterEditor = null
            },
            onDelete = { c ->
                scope.launch { runCatching { repo.deleteCharacter(c) } }
                characterEditor = null
            }
        )
        return
    }

    val personaTarget = personaEditor
    if (personaTarget != null) {
        PersonaEditorPage(
            initial = if (personaTarget.id == 0L) null else personaTarget,
            onBack = { personaEditor = null },
            onSave = { saved ->
                scope.launch { runCatching { repo.upsertPersona(saved) } }
                personaEditor = null
            },
            onDelete = { target ->
                scope.launch { runCatching { repo.deletePersona(target) } }
                personaEditor = null
            }
        )
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                title = { Text("角色扮演", fontWeight = FontWeight.SemiBold) },
                actions = {
                    // 右上角 + 直接进“添加角色页”（空白实体）
                    IconButton(onClick = { characterEditor = blankCharacter() }) {
                        Icon(Icons.Outlined.Add, contentDescription = "添加角色")
                    }
                }
            )
        }
    ) { inner ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner),
            contentPadding = PaddingValues(vertical = DesignTokens.spacing12),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.spacing12)
        ) {
            item(key = "persona_header") {
                SectionTitle("我的身份")
                Text(
                    "“我”指你自己：角色扮演时 AI 会把你当成这里的身份；角色则是 AI 扮演的对象。",
                    style = Type.bodySmall,
                    color = Colors.onSurfaceVariant,
                    modifier = Modifier.padding(
                        start = DesignTokens.spacing16,
                        end = DesignTokens.spacing16,
                        top = DesignTokens.spacing4
                    )
                )
            }

            if (personas.isEmpty()) {
                item(key = "persona_empty") {
                    HintCard("还没有身份，新建一个“我是谁”")
                }
            } else {
                items(items = personas, key = { "persona_${it.id}" }) { p ->
                    PersonaRow(
                        persona = p,
                        selected = p.id == activePersonaId,
                        onSelect = { activePersonaId = p.id },
                        onEdit = {
                            activePersonaId = p.id
                            personaEditor = p
                        },
                        modifier = Modifier.padding(horizontal = DesignTokens.spacing16)
                    )
                }
            }
            item(key = "persona_add") {
                TextButton(
                    onClick = { personaEditor = PersonaEntity(name = "") },
                    modifier = Modifier.padding(horizontal = DesignTokens.spacing16)
                ) {
                    Text("＋ 新建身份")
                }
            }

            item(key = "character_header") { SectionTitle("角色") }

            if (characters.isEmpty()) {
                item(key = "character_empty") {
                    HintCard("还没有角色，点右上角 ＋ 添加")
                }
            } else {
                // 两列网格：手动两两分组，避免在 LazyColumn 内嵌 LazyVerticalGrid（嵌套滚动冲突）
                val rows = characters.chunked(2)
                items(items = rows, key = { "character_row_${it.first().id}" }) { pair ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = DesignTokens.spacing16),
                        horizontalArrangement = Arrangement.spacedBy(DesignTokens.spacing12)
                    ) {
                        CharacterCard(
                            character = pair[0],
                            onStart = { onStartChat(pair[0].id, activePersonaId) },
                            onEdit = { characterEditor = pair[0] },
                            modifier = Modifier.weight(1f)
                        )
                        if (pair.size > 1) {
                            CharacterCard(
                                character = pair[1],
                                onStart = { onStartChat(pair[1].id, activePersonaId) },
                                onEdit = { characterEditor = pair[1] },
                                modifier = Modifier.weight(1f)
                            )
                        } else {
                            // 奇数个时补一个等宽的占位，保持两列对齐
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }

            item(key = "bottom_spacer") { Spacer(Modifier.height(DesignTokens.spacing24)) }
        }
    }

}

/** 新增角色时的空白实体；id=0 表示未落库。 */
private fun blankCharacter() = CharacterEntity(
    name = "",
    emoji = "🙂",
    avatarUseCard = true
)

/* ============================================================
 * 列表项
 * ============================================================ */

@Composable
private fun PersonaRow(
    persona: PersonaEntity,
    selected: Boolean,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
    modifier: Modifier = Modifier
) {
    UnifiedCard(
        modifier = modifier.fillMaxWidth(),
        tone = if (selected) UnifiedCardTone.PRIMARY_CONTAINER else UnifiedCardTone.SURFACE_LOW,
        onClick = onEdit
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = persona.name,
                    style = Type.titleSmall,
                    color = Colors.onSurface,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = persona.description.ifBlank { "点击在本页编辑身份背景、性格与关系设定" },
                    style = Type.bodySmall,
                    color = Colors.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onSelect) {
                Icon(
                    Icons.Outlined.Check,
                    contentDescription = if (selected) "当前身份（已选中）" else "设为当前身份",
                    tint = if (selected) Colors.primary else Colors.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(Modifier.width(DesignTokens.spacing8))
            IconButton(onClick = onEdit) {
                Icon(
                    Icons.Outlined.Edit,
                    contentDescription = "编辑身份",
                    tint = Colors.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

/**
 * 从 content URI 加载缩略位图（零第三方依赖）。
 * 仅在 uri 非空时解码，并限制采样尺寸避免大图占内存。
 */
@Composable
private fun rememberUriBitmap(uri: String): android.graphics.Bitmap? {
    val context = LocalContext.current
    return remember(uri) {
        if (uri.isBlank()) {
            null
        } else {
            runCatching {
                val fd = context.contentResolver.openFileDescriptor(Uri.parse(uri), "r")
                if (fd == null) {
                    null
                } else {
                    fd.use {
                        val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                        BitmapFactory.decodeFileDescriptor(it.fileDescriptor, null, opts)
                    }
                }
            }.getOrNull()
        }
    }
}

/** 角色头像来源：共用卡片图 → 独立头像图 → emoji 兜底。 */
private fun avatarUriOf(c: CharacterEntity): String =
    if (c.avatarUseCard) {
        c.cardImageUri.ifBlank { c.avatarImageUri }
    } else {
        c.avatarImageUri.ifBlank { c.cardImageUri }
    }

/**
 * 两列网格中的角色竖卡片（宽:高 = 2:3）。
 *
 * 上半部为卡片图（无图则用 emoji + 主色渐变占位），下半部为头像 + 名字 + 简介 + “开始”，
 * 右下角小铅笔进编辑页。整体固定 2:3 比例，视觉上是一张竖版角色卡。
 */
@Composable
private fun CharacterCard(
    character: CharacterEntity,
    onStart: () -> Unit,
    onEdit: () -> Unit,
    modifier: Modifier = Modifier
) {
    val cardBitmap = rememberUriBitmap(character.cardImageUri)
    val avatarUri = avatarUriOf(character)
    val avatarBitmap = if (avatarUri == character.cardImageUri && cardBitmap != null) {
        cardBitmap
    } else {
        rememberUriBitmap(avatarUri)
    }
    Card(
        modifier = modifier.aspectRatio(2f / 3f),
        shape = squircleShape(DesignTokens.radiusLarge),
        colors = CardDefaults.cardColors(containerColor = Colors.surfaceContainerLow),
        onClick = onStart
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(DesignTokens.spacing8)
        ) {
            // 上半部：卡片图 / emoji 占位（约占 2:3 的六成高）
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1.6f)
                    .clip(squircleShape(DesignTokens.radiusMedium)),
                contentAlignment = Alignment.Center
            ) {
                if (cardBitmap != null) {
                    Image(
                        bitmap = cardBitmap.asImageBitmap(),
                        contentDescription = "${character.name} 的卡片图",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Colors.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = character.emoji.ifBlank { "🙂" },
                            style = Type.headingLarge
                        )
                    }
                }
            }
            Spacer(Modifier.height(DesignTokens.spacing8))
            // 下半部：头像 + 名字 + 简介 + 开始
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(Colors.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    if (avatarBitmap != null) {
                        Image(
                            bitmap = avatarBitmap.asImageBitmap(),
                            contentDescription = "${character.name} 的头像",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(32.dp).clip(CircleShape)
                        )
                    } else {
                        Text(text = character.emoji.ifBlank { "🙂" }, style = Type.titleSmall)
                    }
                }
                Spacer(Modifier.width(DesignTokens.spacing8))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = character.name.ifBlank { "未命名" },
                        style = Type.titleSmall,
                        color = Colors.onSurface,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val sub = character.personality.ifBlank { character.description }
                    if (sub.isNotBlank()) {
                        Text(
                            text = sub,
                            style = Type.labelSmall,
                            color = Colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            Spacer(Modifier.height(DesignTokens.spacing4))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = onStart,
                    modifier = Modifier.height(32.dp)
                ) { Text("开始聊天") }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onEdit, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Outlined.Edit,
                        contentDescription = "编辑角色",
                        tint = Colors.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(title: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = DesignTokens.spacing16, vertical = DesignTokens.spacing4),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DesignTokens.spacing8)
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .height(16.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(Colors.primary)
        )
        Text(
            text = title,
            style = Type.titleMedium,
            color = Colors.primary,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun HintCard(text: String) {
    UnifiedCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = DesignTokens.spacing16),
        tone = UnifiedCardTone.SURFACE_LOW
    ) {
        Text(text = text, style = Type.bodyMedium, color = Colors.onSurfaceVariant)
    }
}

/* ============================================================
 * 全屏角色添加 / 编辑页
 * ============================================================ */

/**
 * 独立的角色添加/编辑页（替代原来的 AlertDialog 弹窗）。
 *
 * 用整页滚动表单承载更多字段，并给卡片图/头像实时预览；“保存”回写仓库后退出本页。
 * 新建时 [initial].id = 0，删除按钮隐藏。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CharacterEditorPage(
    initial: CharacterEntity?,
    onBack: () -> Unit,
    onSave: (CharacterEntity) -> Unit,
    onDelete: (CharacterEntity) -> Unit
) {
    val context = LocalContext.current
    val isNew = initial == null || initial.id == 0L

    var name by remember(initial) { mutableStateOf(initial?.name.orEmpty()) }
    var emoji by remember(initial) { mutableStateOf(initial?.emoji ?: "🙂") }
    var description by remember(initial) { mutableStateOf(initial?.description.orEmpty()) }
    var systemPrompt by remember(initial) { mutableStateOf(initial?.systemPrompt.orEmpty()) }
    var greeting by remember(initial) { mutableStateOf(initial?.greeting.orEmpty()) }
    var cardImageUri by remember(initial) { mutableStateOf(initial?.cardImageUri.orEmpty()) }
    var avatarImageUri by remember(initial) { mutableStateOf(initial?.avatarImageUri.orEmpty()) }
    var avatarUseCard by remember(initial) { mutableStateOf(initial?.avatarUseCard ?: true) }
    var personality by remember(initial) { mutableStateOf(initial?.personality.orEmpty()) }
    var worldview by remember(initial) { mutableStateOf(initial?.worldview.orEmpty()) }
    var confirmDelete by remember(initial) { mutableStateOf(false) }
    var importStatus by remember { mutableStateOf("") }
    val importScope = rememberCoroutineScope()

    // SAF 选图后必须 takePersistableUriPermission，否则重启后 URI 权限失效、图片丢失
    val cardPick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            cardImageUri = uri.toString()
        }
    }
    val avatarPick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            avatarImageUri = uri.toString()
        }
    }

    // Chub / TavernAI 角色卡（PNG tEXt 或纯 JSON）：解析后填入表单，用户确认再保存。
    val cardDataPick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        importScope.launch {
            val card = com.aibox.domain.tool.builtin.ChubCardParser.parse(context, uri)
            if (card == null) {
                importStatus = "导入失败：不是有效的 Chub/TavernAI 角色卡（JSON 或 PNG）"
                return@launch
            }
            if (card.name.isNotBlank()) name = card.name
            if (card.description.isNotBlank()) description = card.description
            if (card.personality.isNotBlank()) personality = card.personality
            if (card.scenario.isNotBlank()) worldview = card.scenario
            val sys = buildString {
                append(card.description.trim())
                if (card.exampleDialogue.isNotBlank()) {
                    if (isNotEmpty()) append("\n\n")
                    append("【示例对话风格参考】\n").append(card.exampleDialogue.trim())
                }
            }.trim()
            if (sys.isNotBlank()) systemPrompt = sys
            if (card.firstMes.isNotBlank()) greeting = card.firstMes
            importStatus = "已导入角色卡：${card.name}（世界观、性格、开场白与示例对话均已保留；支持 {{user}} / {{char}} 宏）"
        }
    }

    val cardBitmap = rememberUriBitmap(cardImageUri)

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                title = { Text(if (isNew) "添加角色" else "编辑角色", fontWeight = FontWeight.SemiBold) },
                actions = {
                    TextButton(onClick = {
                        cardDataPick.launch(arrayOf("application/json", "image/png", "text/plain", "*/*"))
                    }) { Text("导入卡") }
                    TextButton(
                        enabled = name.isNotBlank(),
                        onClick = {
                            onSave(
                                CharacterEntity(
                                    id = initial?.id ?: 0L,
                                    name = name.trim(),
                                    emoji = emoji.ifBlank { "🙂" },
                                    description = description.trim(),
                                    systemPrompt = systemPrompt.trim(),
                                    greeting = greeting.trim(),
                                    cardImageUri = cardImageUri,
                                    avatarImageUri = avatarImageUri,
                                    avatarUseCard = avatarUseCard,
                                    personality = personality.trim(),
                                    worldview = worldview.trim(),
                                    createdAt = initial?.createdAt ?: System.currentTimeMillis(),
                                    lastUsedAt = initial?.lastUsedAt ?: 0L
                                )
                            )
                        }
                    ) { Text("保存") }
                }
            )
        }
    ) { inner ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DesignTokens.spacing16, vertical = DesignTokens.spacing12),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.spacing12)
        ) {
            if (importStatus.isNotBlank()) {
                Text(
                    importStatus,
                    style = Type.bodySmall,
                    color = Colors.primary
                )
            }
            // ===== 卡片预览（2:3 竖卡缩略）=====
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(2f / 3f)
                    .clip(squircleShape(DesignTokens.radiusLarge)),
                contentAlignment = Alignment.Center
            ) {
                if (cardBitmap != null) {
                    Image(
                        bitmap = cardBitmap.asImageBitmap(),
                        contentDescription = "卡片预览",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(DesignTokens.spacing8)
                    ) {
                        Text(text = emoji.ifBlank { "🙂" }, style = Type.headingLarge)
                        Text(
                            text = name.ifBlank { "角色卡片预览" },
                            style = Type.titleMedium,
                            color = Colors.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }

            // ===== 基本信息 =====
            SectionTitle("基本信息")
            Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.spacing8)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("角色名") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = emoji,
                    onValueChange = { emoji = it.take(4) },
                    label = { Text("Emoji") },
                    singleLine = true,
                    modifier = Modifier.width(96.dp)
                )
            }
            OutlinedTextField(
                value = description,
                onValueChange = { description = it },
                label = { Text("一句话简介") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = personality,
                onValueChange = { personality = it },
                label = { Text("性格（如：冷静、毒舌、乐观）") },
                minLines = 1,
                maxLines = 3,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = worldview,
                onValueChange = { worldview = it },
                label = { Text("所属世界观 / 背景设定") },
                minLines = 1,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth()
            )

            // ===== 图片 =====
            SectionTitle("图片")
            Text("卡片图片", style = Type.titleSmall, color = Colors.onSurface)
            Row(
                horizontalArrangement = Arrangement.spacedBy(DesignTokens.spacing8),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = { cardPick.launch(arrayOf("image/*")) }) {
                    Text(if (cardImageUri.isBlank()) "选择卡片图" else "更换卡片图")
                }
                if (cardImageUri.isNotBlank()) {
                    TextButton(onClick = { cardImageUri = "" }) { Text("清除") }
                }
            }
            FilterChip(
                selected = avatarUseCard,
                onClick = { avatarUseCard = !avatarUseCard },
                label = { Text("头像与卡片图共用") }
            )
            if (!avatarUseCard) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(DesignTokens.spacing8),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = { avatarPick.launch(arrayOf("image/*")) }) {
                        Text(if (avatarImageUri.isBlank()) "选择独立头像" else "更换头像")
                    }
                    if (avatarImageUri.isNotBlank()) {
                        TextButton(onClick = { avatarImageUri = "" }) { Text("清除") }
                    }
                }
            }

            // ===== 对话设定 =====
            SectionTitle("对话设定")
            OutlinedTextField(
                value = systemPrompt,
                onValueChange = { systemPrompt = it },
                label = { Text("角色设定（说话方式 / 补充约束）") },
                minLines = 3,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = greeting,
                onValueChange = { greeting = it },
                label = { Text("开场白（空会话时展示）") },
                minLines = 1,
                maxLines = 3,
                modifier = Modifier.fillMaxWidth()
            )

            // ===== 危险操作 =====
            if (!isNew && initial != null) {
                Spacer(Modifier.height(DesignTokens.spacing8))
                if (!confirmDelete) {
                    TextButton(onClick = { confirmDelete = true }) {
                        Text("删除角色", color = MaterialTheme.colorScheme.error)
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "确认删除？此操作不可撤销",
                            style = Type.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { confirmDelete = false }) { Text("取消") }
                        IconButton(onClick = { onDelete(initial) }) {
                            Icon(Icons.Outlined.Delete, contentDescription = "确认删除", tint = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
            Spacer(Modifier.height(DesignTokens.spacing24))
        }
    }
}

/* ============================================================
 * 身份编辑弹窗
 * ============================================================ */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PersonaEditorPage(
    initial: PersonaEntity?,
    onBack: () -> Unit,
    onSave: (PersonaEntity) -> Unit,
    onDelete: (PersonaEntity) -> Unit
) {
    val isNew = initial == null
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var description by remember { mutableStateOf(initial?.description.orEmpty()) }
    var confirmDelete by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                title = { Text(if (isNew) "新建我的身份" else "编辑我的身份", fontWeight = FontWeight.SemiBold) },
                actions = {
                    TextButton(
                        enabled = name.isNotBlank(),
                        onClick = {
                            onSave(
                                PersonaEntity(
                                    id = initial?.id ?: 0L,
                                    name = name.trim(),
                                    description = description.trim(),
                                    createdAt = initial?.createdAt ?: System.currentTimeMillis(),
                                    lastUsedAt = initial?.lastUsedAt ?: 0L
                                )
                            )
                        }
                    ) { Text("保存", color = Colors.primary, fontWeight = FontWeight.SemiBold) }
                }
            )
        }
    ) { inner ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = DesignTokens.spacing16),
            verticalArrangement = Arrangement.spacedBy(DesignTokens.spacing12)
        ) {
            Text(
                "身份直接保存在角色扮演模块内，所有角色会话都可复用。点击下方人设模板可快速填充再修改。",
                style = Type.bodySmall,
                color = Colors.onSurfaceVariant
            )
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("身份名字（模型会用这个名字称呼你）") },
                placeholder = { Text("例如：林晚 / 旅人 / 我") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Text("快速模板（填入后可自由改写）", style = Type.titleSmall, color = Colors.onSurface)
            val templates = listOf(
                "青梅竹马" to "我和角色从小一起长大，彼此熟悉，说话放松随意，偶尔会拌嘴但很关心对方。",
                "异乡旅人" to "我是一个刚刚来到这座陌生城市的旅人，带着简单的行李和一点戒备心，对新鲜事物好奇。",
                "搭档同事" to "我是角色工作上的搭档，做事干练靠谱，习惯直接讨论问题，也会在休息时聊点轻松话题。",
                "悬疑委托人" to "我是带着秘密来求助的委托人，知道部分内情但没有全说，语气克制、偶尔回避关键问题。"
            )
            Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.spacing8)) {
                templates.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(DesignTokens.spacing8)) {
                        pair.forEach { (label, body) ->
                            FilterChip(
                                selected = description == body,
                                onClick = { description = body },
                                label = { Text(label) }
                            )
                        }
                    }
                }
            }

            OutlinedTextField(
                value = description,
                onValueChange = { description = it },
                label = { Text("完整人设描述（背景 / 性格 / 外貌 / 与角色的关系）") },
                placeholder = { Text("详细描述你是谁、经历过什么、性格怎样、和当前角色是什么关系、平时怎么说话……模型每轮都会读到。") },
                minLines = 7,
                maxLines = 16,
                modifier = Modifier.fillMaxWidth()
            )

            UnifiedCard(modifier = Modifier.fillMaxWidth(), tone = UnifiedCardTone.SURFACE_LOW) {
                Column(verticalArrangement = Arrangement.spacedBy(DesignTokens.spacing4)) {
                    Text("模型实际看到的身份段落（实时预览）", style = Type.labelMedium, color = Colors.primary)
                    val previewName = name.ifBlank { "（未填写名字）" }
                    Text(
                        if (description.isBlank()) "名字：$previewName"
                        else "名字：$previewName\n人设与背景：$description",
                        style = Type.bodySmall,
                        color = Colors.onSurface
                    )
                }
            }

            if (!isNew) {
                TextButton(onClick = { confirmDelete = true }) {
                    Text("删除这个身份", color = MaterialTheme.colorScheme.error)
                }
            }
            Spacer(Modifier.height(DesignTokens.spacing24))
        }
    }

    if (confirmDelete && initial != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除身份「${initial.name}」？") },
            text = { Text("历史会话与消息不会被删除，只是后续不再绑定这个身份。") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; onDelete(initial) }) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("取消") }
            }
        )
    }
}
