package com.aibox.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aibox.AIBoxApp
import com.aibox.data.db.MemoryEntryEntity
import com.aibox.data.db.PersonaEntity
import com.aibox.ui.components.unified.AIBoxSheet
import com.aibox.ui.roleplay.RoleplayCircleAvatar
import kotlinx.coroutines.launch

@Composable
fun IdentitySettingsContent() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val app = AIBoxApp.instance.container
    val repo = app.roleplayRepository
    val settings = app.settingsRepository
    val personas by repo.personas.collectAsStateWithLifecycle(initialValue = emptyList())
    val defaultId by settings.defaultPersonaId.collectAsStateWithLifecycle(initialValue = 0L)

    var editing by remember { mutableStateOf<PersonaEntity?>(null) }
    var isNew by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<PersonaEntity?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(
            "你的身份用于角色扮演中的用户自称与设定；圆形头像显示在对话气泡旁。设为默认的身份会在每次进入角色时自动使用。",
            fontSize = 12.5.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
        ) {
            Column(modifier = Modifier.padding(vertical = 6.dp)) {
                personas.forEach { p ->
                    val isDefault = p.id == defaultId || (defaultId == 0L && personas.firstOrNull()?.id == p.id)
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        RoleplayCircleAvatar(p.avatarImageUri, p.name, size = 44.dp)
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(p.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                if (isDefault) {
                                    Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                                        Text("默认", fontSize = 10.sp, color = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp))
                                    }
                                }
                            }
                            if (p.description.isNotBlank()) {
                                Text(p.description, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                            }
                        }
                        TextButton(onClick = {
                            scope.launch { settings.setDefaultPersonaId(p.id); repo.touchPersona(p.id) }
                        }) { Text(if (isDefault) "默认中" else "设默认", fontSize = 12.sp) }
                        IconButton(onClick = { editing = p; isNew = false }) {
                            Icon(Icons.Outlined.Edit, contentDescription = "编辑身份", modifier = Modifier.size(18.dp))
                        }
                        if (personas.size > 1) {
                            IconButton(onClick = { deleting = p }) {
                                Icon(Icons.Outlined.Delete, contentDescription = "删除身份", modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
        OutlinedButton(onClick = { editing = PersonaEntity(name = ""); isNew = true }, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("新建我的身份")
        }
    }

    editing?.let { target ->
        var name by remember(target.id, isNew) { mutableStateOf(target.name) }
        var desc by remember(target.id, isNew) { mutableStateOf(target.description) }
        var avatar by remember(target.id, isNew) { mutableStateOf(target.avatarImageUri) }
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) {
                scope.launch { repo.copyImageToLocal(uri, "avatars")?.let { avatar = it } }
            }
        }
        AIBoxSheet(onDismiss = { editing = null }, title = if (isNew) "新建我的身份" else "编辑我的身份") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    RoleplayCircleAvatar(avatar, name.ifBlank { "我" }, size = 60.dp)
                    Column(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { picker.launch("image/*") }) { Text("选择头像", fontSize = 12.sp) }
                        if (avatar.isNotBlank()) {
                            TextButton(onClick = { avatar = "" }) { Text("清除头像", fontSize = 12.sp) }
                        }
                    }
                }
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("名字 / 称呼") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = desc, onValueChange = { desc = it }, label = { Text("身份设定（外貌、性格、背景等）") }, minLines = 3, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = {
                            if (name.isBlank()) return@Button
                            scope.launch {
                                val id = repo.upsertPersona(target.copy(name = name.trim(), description = desc.trim(), avatarImageUri = avatar))
                                if (defaultId == 0L || isNew && personas.size <= 1) settings.setDefaultPersonaId(if (target.id == 0L) id else target.id)
                                editing = null
                            }
                        },
                        enabled = name.isNotBlank()
                    ) { Text("保存") }
                    TextButton(onClick = { editing = null }) { Text("取消") }
                }
            }
        }
    }

    deleting?.let { target ->
        AIBoxSheet(onDismiss = { deleting = null }, title = "删除身份「${target.name}」？") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("已开聊的历史会话不会删除，只是之后不再套用该身份设定。", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = {
                        scope.launch {
                            repo.deletePersona(target)
                            if (defaultId == target.id) settings.setDefaultPersonaId(0L)
                            deleting = null
                        }
                    }) { Text("确认删除") }
                    TextButton(onClick = { deleting = null }) { Text("取消") }
                }
            }
        }
    }
}

@Composable
fun GlobalMemorySettingsContent() {
    val scope = rememberCoroutineScope()
    val app = AIBoxApp.instance.container
    val settings = app.settingsRepository
    val db = remember { com.aibox.data.db.AppDatabase.get(app.appContext) }
    val dao = db.memoryEntryDao()
    val items by dao.observeGlobal().collectAsStateWithLifecycle(initialValue = emptyList())
    val allowWrite by settings.allowGlobalMemoryWrite.collectAsStateWithLifecycle(initialValue = true)

    var addOpen by remember { mutableStateOf(false) }
    var newContent by remember { mutableStateOf("") }
    var newCategory by remember { mutableStateOf("偏好") }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(
            "总记忆对普通对话、Agent 与角色扮演通用。角色是否读取或写入总记忆，由每个角色编辑页里的独立开关决定。",
            fontSize = 12.5.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
        ) {
            Row(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("允许助手 / Agent 写入总记忆", fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                    Text("开启后模型可通过 memory_write 工具保存偏好与事实；角色仍需单独开启写入开关", fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = allowWrite, onCheckedChange = { v -> scope.launch { settings.setAllowGlobalMemoryWrite(v) } })
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("已记住 ${items.size} 条", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { addOpen = true }) {
                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("手动添加")
            }
        }

        if (items.isEmpty()) {
            Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                Text("还没有总记忆。你可以在对话里让 AI 记住某件事，或点上方手动添加。", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(20.dp))
            }
        }

        items.forEach { m ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(m.category.ifBlank { "通用" }, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text(m.sourceLabel, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { scope.launch { dao.upsert(m.copy(enabled = !m.enabled, updatedAt = System.currentTimeMillis())) } }) {
                            Text(if (m.enabled) "停用" else "启用", fontSize = 12.sp)
                        }
                        IconButton(onClick = { scope.launch { dao.delete(m) } }) {
                            Icon(Icons.Outlined.Delete, contentDescription = "删除记忆", modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                        }
                    }
                    Text(m.content, fontSize = 13.5.sp, lineHeight = 20.sp, color = if (m.enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }

    if (addOpen) {
        AIBoxSheet(onDismiss = { addOpen = false }, title = "添加总记忆") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(value = newCategory, onValueChange = { newCategory = it }, label = { Text("分类（如：偏好、事实）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = newContent, onValueChange = { newContent = it }, label = { Text("要记住的内容") }, minLines = 3, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = {
                        if (newContent.isBlank()) return@Button
                        scope.launch {
                            dao.upsert(MemoryEntryEntity(category = newCategory.trim(), content = newContent.trim(), sourceLabel = "手动添加 · 总记忆"))
                            newContent = ""
                            addOpen = false
                        }
                    }, enabled = newContent.isNotBlank()) { Text("保存") }
                    TextButton(onClick = { addOpen = false }) { Text("取消") }
                }
            }
        }
    }
}
