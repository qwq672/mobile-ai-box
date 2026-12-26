package com.aibox.ui.skill

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aibox.domain.skill.SkillInfo
import com.aibox.domain.skill.SkillProvider
import kotlinx.coroutines.launch

private data class SkillEditorDraft(
    val slug: String?,
    val name: String,
    val description: String,
    val body: String
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SkillScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val manager = remember { SkillProvider.manager(context) }
    val skills by manager.skills.collectAsState()
    val importing by manager.importing.collectAsState()

    var draft by remember { mutableStateOf<SkillEditorDraft?>(null) }
    var urlDialog by remember { mutableStateOf(false) }
    var urlInput by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<SkillInfo?>(null) }
    var filePreview by remember { mutableStateOf<Pair<String, String>?>(null) }

    LaunchedEffect(Unit) { manager.refresh() }

    val zipLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val r = manager.importZip(uri)
                Toast.makeText(context, r.fold({ "已导入 $it 个技能" }, { "导入失败：${it.message}" }), Toast.LENGTH_LONG).show()
            }
        }
    }
    val mdLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val r = manager.importMarkdownUri(uri)
                Toast.makeText(context, r.fold({ "已导入技能「$it」" }, { "导入失败：${it.message}" }), Toast.LENGTH_LONG).show()
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { if (draft != null) draft = null else onBack() }) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                title = {
                    Column {
                        Text(if (draft == null) "技能（Skills）" else "编辑技能", fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (draft == null) "SKILL.md 规范 · 渐进加载 · 脚本可在工作区运行" else "保存后立即生效",
                            fontFamily = FontFamily.SansSerif, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    if (draft != null) {
                        TextButton(onClick = {
                            val d = draft ?: return@TextButton
                            scope.launch {
                                val r = manager.saveSkill(d.slug, d.name, d.description, d.body)
                                r.fold(
                                    { draft = null; Toast.makeText(context, "已保存技能", Toast.LENGTH_SHORT).show() },
                                    { Toast.makeText(context, "保存失败：${it.message}", Toast.LENGTH_LONG).show() }
                                )
                            }
                        }) { Text("保存", fontFamily = FontFamily.SansSerif) }
                    }
                }
            )
        }
    ) { inner ->
        val d = draft
        if (d != null) {
            Column(
                modifier = Modifier.fillMaxSize().padding(inner).verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    value = d.name, onValueChange = { draft = d.copy(name = it) },
                    label = { Text("技能名称", fontFamily = FontFamily.SansSerif) },
                    singleLine = true, modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = d.description, onValueChange = { draft = d.copy(description = it) },
                    label = { Text("一句话描述（决定模型何时选用它）", fontFamily = FontFamily.SansSerif) },
                    modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 3
                )
                Text("SKILL.md 正文（Markdown 操作手册，脚本路径在容器内为 /skills/<slug>/...）", fontFamily = FontFamily.SansSerif, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    value = d.body, onValueChange = { draft = d.copy(body = it) },
                    modifier = Modifier.fillMaxWidth().height(420.dp),
                    textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 13.sp, lineHeight = 19.sp)
                )
                Spacer(Modifier.height(16.dp))
            }
            return@Scaffold
        }

        Column(
            modifier = Modifier.fillMaxSize().padding(inner).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                "技能 = 可复用的 Markdown 操作手册 + 可选脚本/参考资料。平时只给模型一行索引（或手动挂载正文），命中时才通过 skill_load 工具拉取全文，不占额外后台进程。",
                fontFamily = FontFamily.SansSerif, fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { zipLauncher.launch(arrayOf("application/zip", "*/*")) }, enabled = !importing) {
                    Text("导入 zip", fontFamily = FontFamily.SansSerif, fontSize = 12.sp)
                }
                OutlinedButton(onClick = { mdLauncher.launch(arrayOf("text/markdown", "text/plain", "*/*")) }, enabled = !importing) {
                    Text("导入 .md", fontFamily = FontFamily.SansSerif, fontSize = 12.sp)
                }
                OutlinedButton(onClick = { urlInput = ""; urlDialog = true }, enabled = !importing) {
                    Text("从链接导入", fontFamily = FontFamily.SansSerif, fontSize = 12.sp)
                }
                OutlinedButton(onClick = {
                    draft = SkillEditorDraft(null, "", "", "# 技能标题\n\n在这里写清晰的分步规则、约束与输出格式……\n")
                }) { Text("新建技能", fontFamily = FontFamily.SansSerif, fontSize = 12.sp) }
            }

            if (importing) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.width(18.dp).height(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("正在导入并解析 SKILL.md…", fontFamily = FontFamily.SansSerif, fontSize = 12.sp)
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("共 ${skills.size} 个技能 · ${skills.count { it.enabled }} 个已启用", fontFamily = FontFamily.SansSerif, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                TextButton(onClick = { scope.launch { manager.refresh() } }) { Text("刷新", fontFamily = FontFamily.SansSerif, fontSize = 12.sp) }
            }

            skills.forEach { s ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(s.name, fontFamily = FontFamily.SansSerif, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                                Text("目录：${s.slug}" + if (s.builtin) " · 内置" else "", fontFamily = FontFamily.SansSerif, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(checked = s.enabled, onCheckedChange = { scope.launch { manager.setEnabled(s.slug, it) } })
                        }
                        Text(s.description, fontFamily = FontFamily.SansSerif, fontSize = 12.5.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (s.bundledFiles.size > 1) {
                            Text("附带文件：${s.bundledFiles.filter { it != "SKILL.md" }.joinToString("、")}", fontFamily = FontFamily.SansSerif, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = {
                                draft = SkillEditorDraft(s.slug, s.name, s.description, s.body)
                            }) { Text("编辑手册", fontFamily = FontFamily.SansSerif, fontSize = 12.sp) }
                            if (s.bundledFiles.size > 1) {
                                OutlinedButton(onClick = {
                                    val firstRel = s.bundledFiles.firstOrNull { it != "SKILL.md" } ?: "SKILL.md"
                                    val f = manager.resolveSkillFile(s.slug, firstRel)
                                    val content = f?.let { runCatching { it.readText(Charsets.UTF_8).take(20_000) }.getOrDefault("") } ?: ""
                                    filePreview = "$firstRel（/skills/${s.slug}/$firstRel）" to content
                                }) { Text("查看附带脚本/文件", fontFamily = FontFamily.SansSerif, fontSize = 12.sp) }
                            }
                            TextButton(onClick = { deleteTarget = s }) {
                                Text("删除", fontFamily = FontFamily.SansSerif, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (urlDialog) {
        AlertDialog(
            onDismissRequest = { urlDialog = false },
            title = { Text("从链接导入 SKILL.md 或技能 zip", fontFamily = FontFamily.SansSerif) },
            text = {
                OutlinedTextField(
                    value = urlInput, onValueChange = { urlInput = it },
                    placeholder = { Text("https://.../SKILL.md 或 https://.../skill.zip", fontSize = 12.sp) },
                    singleLine = true, modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val u = urlInput
                    urlDialog = false
                    scope.launch {
                        val r = manager.importFromUrl(u)
                        Toast.makeText(context, r.fold({ if (it.startsWith("已从")) it else "已导入技能：$it" }, { "导入失败：${it.message}" }), Toast.LENGTH_LONG).show()
                    }
                }) { Text("导入") }
            },
            dismissButton = { TextButton(onClick = { urlDialog = false }) { Text("取消") } }
        )
    }

    deleteTarget?.let { s ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除技能「${s.name}」？") },
            text = { Text(if (s.builtin) "内置技能删除后不会再自动恢复；仅删除本地手册与脚本，不影响工作区文件。" else "将删除本地技能目录（含附带脚本），不影响工作区文件。") },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    scope.launch { manager.deleteSkill(s.slug) }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("取消") } }
        )
    }

    filePreview?.let { (title, content) ->
        AlertDialog(
            onDismissRequest = { filePreview = null },
            title = { Text(title, fontFamily = FontFamily.SansSerif, fontSize = 13.sp) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(content, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 16.sp)
                }
            },
            confirmButton = { TextButton(onClick = { filePreview = null }) { Text("关闭") } }
        )
    }
}
