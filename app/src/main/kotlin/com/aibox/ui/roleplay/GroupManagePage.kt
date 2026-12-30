package com.aibox.ui.roleplay

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aibox.AIBoxApp
import com.aibox.data.db.CharacterEntity
import com.aibox.data.db.RoleplayGroupEntity
import com.aibox.data.db.effectiveAvatarUri
import com.aibox.data.db.memberIds
import com.aibox.data.db.buildGroupMemberIdsJson
import com.aibox.ui.components.unified.AIBoxSheet
import com.aibox.ui.ds.DsTopBar
import kotlinx.coroutines.launch

@Composable
fun GroupManagePage(
    onBack: () -> Unit,
    onStartGroupChat: (Long) -> Unit
) {
    val scope = rememberCoroutineScope()
    val repo = AIBoxApp.instance.container.roleplayRepository
    val groups by repo.observeGroups().collectAsStateWithLifecycle(initialValue = emptyList())
    val characters by repo.characters.collectAsStateWithLifecycle(initialValue = emptyList())

    var editorTarget by remember { mutableStateOf<RoleplayGroupEntity?>(null) }

    Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        DsTopBar(
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                }
            },
            title = {
                Column {
                    Text("AI 群聊 · Groups", fontWeight = FontWeight.SemiBold)
                    Text("智能邀请接话、角色自主潜水与有限互聊", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            actions = {
                TextButton(onClick = { editorTarget = RoleplayGroupEntity(name = "", speakMode = "auto") }) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("新建", fontSize = 13.sp)
                }
            }
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "group_intro") {
                Text(
                    "群成员统一用当前对话模型发言（避免本地模型反复加载）。新建群默认「智能群聊」：按相关度、@点名和话痨度挑候选，角色可通过隐藏工具 stay_silent 选择不发言，AI 之间也能有限接话。每位成员的人设与记忆独立。",
                    fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 2.dp)
                )
            }
            if (groups.isEmpty()) {
                item(key = "empty_groups") {
                    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("还没有群聊", fontWeight = FontWeight.SemiBold)
                            Text("新建一个群，勾选至少两位角色并给群起个名字就能开聊。点右上角「新建」开始。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Button(onClick = { editorTarget = RoleplayGroupEntity(name = "", speakMode = "auto") }) { Text("新建第一个群") }
                        }
                    }
                }
            }
            items(count = groups.size, key = { "group_${groups[it].id}" }) { idx ->
                val g = groups[idx]
                val mIds = g.memberIds()
                val mChars = mIds.mapNotNull { id -> characters.firstOrNull { it.id == id } }
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(g.name, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text(when (g.speakMode) { "round" -> "全员接龙"; "auto" -> "智能群聊"; else -> "轮流接话" }, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                            IconButton(onClick = { editorTarget = g }) {
                                Icon(Icons.Outlined.Edit, contentDescription = "编辑群", modifier = Modifier.size(18.dp))
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            mChars.take(5).forEach { c -> RoleplayCircleAvatar(c.effectiveAvatarUri(), c.name, size = 30.dp) }
                            Spacer(Modifier.width(4.dp))
                            Text(
                                mChars.joinToString("、") { it.name }.ifBlank { "成员已被删除，请编辑群重新选人" },
                                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2, overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (g.scenario.isNotBlank()) {
                            Text(g.scenario, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        Button(onClick = { onStartGroupChat(g.id) }, enabled = mChars.size >= 2, modifier = Modifier.fillMaxWidth()) {
                            Text(if (mChars.size >= 2) "进入群聊（自动接上上次对话）" else "至少需要 2 位在场成员才能开聊", fontSize = 12.5.sp)
                        }
                    }
                }
            }
        }
    }

    editorTarget?.let { target ->
        GroupEditSheet(
            initial = target,
            allCharacters = characters,
            onDismiss = { editorTarget = null },
            onSave = { g ->
                scope.launch {
                    repo.upsertGroup(g)
                    editorTarget = null
                }
            },
            onDelete = { g ->
                scope.launch {
                    repo.deleteGroup(g)
                    editorTarget = null
                }
            }
        )
    }
}

@Composable
private fun GroupEditSheet(
    initial: RoleplayGroupEntity,
    allCharacters: List<CharacterEntity>,
    onDismiss: () -> Unit,
    onSave: (RoleplayGroupEntity) -> Unit,
    onDelete: (RoleplayGroupEntity) -> Unit
) {
    var name by remember(initial.id) { mutableStateOf(initial.name) }
    var scenario by remember(initial.id) { mutableStateOf(initial.scenario) }
    var speakMode by remember(initial.id) { mutableStateOf(initial.speakMode) }
    var talkativeness by remember(initial.id) { mutableStateOf(initial.talkativeness) }
    var maxReplies by remember(initial.id) { mutableStateOf(initial.maxRepliesPerTurn) }
    var observeMode by remember(initial.id) { mutableStateOf(initial.observeMode) }
    var memberIds by remember(initial.id) { mutableStateOf(initial.memberIds()) }

    AIBoxSheet(onDismiss = onDismiss, title = if (initial.id == 0L) "新建 AI 群聊" else "编辑 AI 群聊") {
        Column(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("群名称（如：宿舍夜话 / 冒险小队）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = scenario, onValueChange = { scenario = it }, label = { Text("群背景 / 当前场景（可选）") }, minLines = 2, modifier = Modifier.fillMaxWidth())

            Text("发言调度方式", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Row(modifier = Modifier.fillMaxWidth().clickable { speakMode = "auto" }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = speakMode == "auto", onClick = { speakMode = "auto" })
                Column(modifier = Modifier.padding(start = 6.dp)) {
                    Text("智能群聊（新建群默认）", fontSize = 14.sp)
                    Text("挑 2~3 位候选角色被邀请接话；角色可用隐藏工具 stay_silent 保持沉默，AI 之间也能互相接梗，@点名优先", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(modifier = Modifier.fillMaxWidth().clickable { speakMode = "rotate" }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = speakMode == "rotate", onClick = { speakMode = "rotate" })
                Column(modifier = Modifier.padding(start = 6.dp)) {
                    Text("轮流接话", fontSize = 14.sp)
                    Text("每次用户发言后由下一位成员接一句（仍可自主沉默）；@某人则优先让被点名的人回", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Row(modifier = Modifier.fillMaxWidth().clickable { speakMode = "round" }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = speakMode == "round", onClick = { speakMode = "round" })
                Column(modifier = Modifier.padding(start = 6.dp)) {
                    Text("全员接龙", fontSize = 14.sp)
                    Text("每次发言后所有成员按顺序依次各说一句；若 @ 了人则只让被点名的人回", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            if (speakMode == "auto") {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("话痨度（影响候选打分，角色仍可沉默）", fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(Triple("安静", 0.6f, "安静"), Triple("适中", 1.0f, "适中"), Triple("热闹", 1.6f, "热闹")).forEach { item ->
                                val selected = kotlin.math.abs(talkativeness - item.second) < 0.05f
                                if (selected) {
                                    Button(onClick = { talkativeness = item.second }) { Text(item.first, fontSize = 12.sp) }
                                } else {
                                    OutlinedButton(onClick = { talkativeness = item.second }) { Text(item.first, fontSize = 12.sp) }
                                }
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("单轮最多发言人数：$maxReplies", fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                                Text("达到上限或一轮候选全部沉默时，本轮立即停止", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            OutlinedButton(onClick = { maxReplies = (maxReplies - 1).coerceIn(1, 12) }) { Text("-") }
                            Spacer(Modifier.width(6.dp))
                            OutlinedButton(onClick = { maxReplies = (maxReplies + 1).coerceIn(1, 12) }) { Text("+") }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("自由围观模式（默认关）", fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                                Text("关闭时最多 2 波候选邀请（含一轮 AI 互接）；开启后允许多波互聊，直到全员沉默或达到人数上限", fontSize = 11.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(checked = observeMode, onCheckedChange = { observeMode = it })
                        }
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("群成员（已选 ${memberIds.size} 位，序号即候选顺序）", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                if (memberIds.isNotEmpty()) TextButton(onClick = { memberIds = emptyList() }) { Text("清空", fontSize = 12.sp) }
            }
            if (allCharacters.isEmpty()) {
                Text("还没有角色，请先在角色库导入或新建角色。", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            allCharacters.forEach { c ->
                val orderIdx = memberIds.indexOf(c.id)
                val selected = orderIdx >= 0
                Row(
                    modifier = Modifier.fillMaxWidth().clickable {
                        memberIds = if (selected) memberIds.filter { it != c.id } else memberIds + c.id
                    }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    RoleplayCircleAvatar(c.effectiveAvatarUri(), c.name, size = 38.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(c.name, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                            if (selected) {
                                Surface(shape = RoundedCornerShape(5.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                                    Text("#${orderIdx + 1}", fontSize = 10.sp, color = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.padding(horizontal = 4.dp))
                                }
                            }
                        }
                        if (c.description.isNotBlank()) {
                            Text(c.description, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Checkbox(checked = selected, onCheckedChange = null)
                }
            }
            Text("模型说明：群聊统一使用当前对话模型生成所有成员，不逐人切换角色绑定的模型（避免本地模型反复加载）。被删掉的群不会删历史聊天记录。", fontSize = 11.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = {
                        if (name.isBlank() || memberIds.size < 2) return@Button
                        onSave(
                            initial.copy(
                                name = name.trim(),
                                scenario = scenario.trim(),
                                speakMode = speakMode,
                                talkativeness = talkativeness,
                                maxRepliesPerTurn = maxReplies,
                                observeMode = observeMode,
                                memberIdsJson = buildGroupMemberIdsJson(memberIds),
                            )
                        )
                    },
                    enabled = name.isNotBlank() && memberIds.size >= 2
                ) { Text("保存群聊") }
                if (initial.id != 0L) {
                    OutlinedButton(onClick = { onDelete(initial) }) { Text("删除群") }
                }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        }
    }
}
