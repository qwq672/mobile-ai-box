package com.aibox.ui.roleplay

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aibox.AIBoxApp
import com.aibox.data.db.AppDatabase
import com.aibox.data.db.CharacterEntity
import com.aibox.data.db.LoreEntryEntity
import com.aibox.ui.components.unified.AIBoxSheet
import com.aibox.ui.ds.DsTopBar
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private fun parseLoreKeys(keysJson: String): List<String> =
    runCatching {
        val arr = org.json.JSONArray(keysJson)
        (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }
    }.getOrDefault(emptyList())

@Composable
fun LorebookManagerPage(
    characters: List<CharacterEntity>,
    initialCharacterId: Long? = null,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dao = remember { AppDatabase.get(context).loreEntryDao() }
    val allEntries by dao.observeAll().collectAsStateWithLifecycle(initialValue = emptyList())

    // filter: -1L = 全部，0L = 全局（characterId == null），其他 = 指定角色 id
    var filter by remember { mutableStateOf(initialCharacterId ?: -1L) }
    var editing by remember { mutableStateOf<LoreEntryEntity?>(null) }

    val filtered = allEntries.filter { e ->
        when {
            filter == -1L -> true
            filter == 0L -> e.characterId == null
            else -> e.characterId == filter
        }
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
                    Text("世界书 · Lorebook", fontWeight = FontWeight.SemiBold)
                    Text("关键词命中时注入角色提示，不影响未命中轮次", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            actions = {
                TextButton(onClick = {
                    editing = LoreEntryEntity(
                        characterId = if (filter > 0L) filter else initialCharacterId,
                        keysJson = "[]",
                        content = ""
                    )
                }) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Text("新建", fontSize = 13.sp)
                }
            }
        )

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(selected = filter == -1L, onClick = { filter = -1L }, label = { Text("全部 ${allEntries.size}") })
                FilterChip(selected = filter == 0L, onClick = { filter = 0L }, label = { Text("全局世界书") })
                characters.forEach { c ->
                    FilterChip(selected = filter == c.id, onClick = { filter = c.id }, label = { Text(c.name.ifBlank { "角色#${c.id}" }, maxLines = 1) })
                }
            }

            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 14.dp, end = 14.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (filtered.isEmpty()) {
                    item(key = "empty_lore") {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                        ) {
                            Text(
                                "这里还没有世界书条目。可以从 Chub 角色卡自动带入（character_book），也可以点右上角「新建」手动添加。",
                                fontSize = 12.5.sp, lineHeight = 19.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(20.dp)
                            )
                        }
                    }
                }
                items(count = filtered.size, key = { "lore_${filtered[it].id}" }) { idx ->
                    val e = filtered[idx]
                    val keys = parseLoreKeys(e.keysJson)
                    val ownerName = if (e.characterId == null) "全局" else characters.firstOrNull { it.id == e.characterId }?.name ?: "角色#${e.characterId}"
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(e.title.ifBlank { "未命名条目" }, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("$ownerName · ${if (keys.isEmpty()) "常驻" else "${keys.size} 个关键词"}", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                                }
                                Switch(checked = e.enabled, onCheckedChange = { v -> scope.launch { dao.upsert(e.copy(enabled = v)) } })
                                IconButton(onClick = { editing = e }) {
                                    Icon(Icons.Outlined.Edit, contentDescription = "编辑条目", modifier = Modifier.size(20.dp))
                                }
                            }
                            if (keys.isNotEmpty()) {
                                Text(keys.joinToString(" / "), fontSize = 11.5.sp, color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            Text(e.content, fontSize = 12.5.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 4, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }

    editing?.let { target ->
        LoreEditSheet(
            entry = target,
            characters = characters,
            onDismiss = { editing = null },
            onSave = { updated ->
                scope.launch {
                    dao.upsert(updated)
                    editing = null
                }
            },
            onDelete = { toDelete ->
                scope.launch {
                    dao.delete(toDelete)
                    editing = null
                }
            }
        )
    }
}

@Composable
private fun LoreEditSheet(
    entry: LoreEntryEntity,
    characters: List<CharacterEntity>,
    onDismiss: () -> Unit,
    onSave: (LoreEntryEntity) -> Unit,
    onDelete: (LoreEntryEntity) -> Unit
) {
    var title by remember(entry.id) { mutableStateOf(entry.title) }
    var keysText by remember(entry.id) { mutableStateOf(parseLoreKeys(entry.keysJson).joinToString(", ")) }
    var content by remember(entry.id) { mutableStateOf(entry.content) }
    var enabled by remember(entry.id) { mutableStateOf(entry.enabled) }
    var ownerId by remember(entry.id) { mutableStateOf(entry.characterId ?: 0L) }

    AIBoxSheet(onDismiss = onDismiss, title = if (entry.id == 0L) "新建世界书条目" else "编辑世界书条目") {
        Column(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("归属范围", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = ownerId == 0L, onClick = { ownerId = 0L }, label = { Text("全局（所有角色可用）") })
                characters.forEach { c ->
                    FilterChip(selected = ownerId == c.id, onClick = { ownerId = c.id }, label = { Text(c.name, maxLines = 1) })
                }
            }
            OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("标题 / 备注名（可选）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(
                value = keysText,
                onValueChange = { keysText = it },
                label = { Text("触发关键词（用逗号分隔；留空则常驻注入）") },
                minLines = 1,
                maxLines = 3,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(value = content, onValueChange = { content = it }, label = { Text("世界设定正文") }, minLines = 4, modifier = Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("启用此条目", fontSize = 14.sp, modifier = Modifier.weight(1f))
                Switch(checked = enabled, onCheckedChange = { enabled = it })
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = {
                        if (content.isBlank()) return@Button
                        val keys = keysText.split(',', '，', '\n').map { it.trim() }.filter { it.isNotBlank() }.distinct().take(24)
                        onSave(
                            entry.copy(
                                characterId = if (ownerId == 0L) null else ownerId,
                                title = title.trim(),
                                keysJson = Json.encodeToString(keys),
                                content = content.trim(),
                                enabled = enabled
                            )
                        )
                    },
                    enabled = content.isNotBlank()
                ) { Text("保存") }
                if (entry.id != 0L) {
                    OutlinedButton(onClick = { onDelete(entry) }) {
                        Icon(Icons.Outlined.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("删除")
                    }
                }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        }
    }
}
