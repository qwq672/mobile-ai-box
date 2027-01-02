package com.aibox.ui.skill

import com.aibox.ui.ds.DsTopBar
import com.aibox.ui.components.AIBoxBadge
import com.aibox.ui.components.AIBoxButton
import com.aibox.ui.components.AIBoxButtonStyle
import com.aibox.ui.components.AIBoxCard
import com.aibox.ui.components.AIBoxIconButton
import com.aibox.ui.components.AIBoxIcons
import com.aibox.ui.components.AIBoxSwitch
import com.aibox.ui.components.AIBoxTextField
import com.aibox.ui.theme.NotoSerifScFamily
import com.aibox.ui.theme.squircleShape

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.style.TextOverflow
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
            DsTopBar(
                navigationIcon = {
                    AIBoxIconButton(
                        icon = AIBoxIcons.ArrowLeft,
                        onClick = { if (draft != null) draft = null else onBack() },
                        contentDescription = "返回"
                    )
                },
                title = {
                    Column {
                        Text(
                            if (draft == null) "技能" else "编辑技能",
                            fontFamily = NotoSerifScFamily,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 20.sp
                        )
                        Text(
                            if (draft == null) "按需加载的手册与脚本" else "保存后立即生效",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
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
                        }) { Text("保存", color = MaterialTheme.colorScheme.primary) }
                    }
                }
            )
        }
    ) { inner ->
        val d = draft
        if (d != null) {
            Column(
                modifier = Modifier.fillMaxSize().padding(inner).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                AIBoxTextField(
                    value = d.name, onValueChange = { draft = d.copy(name = it) },
                    label = "技能名称", modifier = Modifier.fillMaxWidth()
                )
                AIBoxTextField(
                    value = d.description, onValueChange = { draft = d.copy(description = it) },
                    label = "一句话描述（决定模型何时选用它）",
                    singleLine = false, minLines = 2, maxLines = 3, modifier = Modifier.fillMaxWidth()
                )
                Text("SKILL.md 正文", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                AIBoxTextField(
                    value = d.body, onValueChange = { draft = d.copy(body = it) },
                    singleLine = false, minLines = 14, maxLines = 40,
                    textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp),
                    modifier = Modifier.fillMaxWidth().height(400.dp)
                )
                Spacer(Modifier.height(24.dp))
            }
            return@Scaffold
        }

        Column(
            modifier = Modifier.fillMaxSize().padding(inner).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 说明卡：比纯灰小字段落更有层次，篇幅克制
            AIBoxCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 13.dp)) {
                Text("技能 = 可复用的 Markdown 操作手册 + 可选脚本。", fontFamily = NotoSerifScFamily, fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(4.dp))
                Text(
                    "平时只给模型一行索引，命中时再按需拉取全文，不占额外后台进程。",
                    fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // 2x2 均衡网格：四个动作全部完整落在屏幕内，不再横向溢出裁切
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AIBoxButton(
                        text = "导入 zip", onClick = { zipLauncher.launch(arrayOf("application/zip", "*/*")) },
                        enabled = !importing, compact = true,
                        style = AIBoxButtonStyle.PRIMARY, leadingIcon = AIBoxIcons.Download,
                        modifier = Modifier.weight(1f)
                    )
                    AIBoxButton(
                        text = "导入 .md", onClick = { mdLauncher.launch(arrayOf("text/markdown", "text/plain", "*/*")) },
                        enabled = !importing, compact = true,
                        style = AIBoxButtonStyle.SECONDARY,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AIBoxButton(
                        text = "从链接导入", onClick = { urlInput = ""; urlDialog = true },
                        enabled = !importing, compact = true,
                        style = AIBoxButtonStyle.SECONDARY,
                        modifier = Modifier.weight(1f)
                    )
                    AIBoxButton(
                        text = "新建技能", onClick = {
                            draft = SkillEditorDraft(null, "", "", "# 技能标题\n\n在这里写清晰的分步规则、约束与输出格式……\n")
                        },
                        compact = true, style = AIBoxButtonStyle.TONAL, leadingIcon = AIBoxIcons.Add,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            if (importing) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("正在导入并解析 SKILL.md…", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 0.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "角色库外 · 共 ${skills.size} 个技能 · ${skills.count { it.enabled }} 已启用".replace("角色库外 · ", ""),
                    fontFamily = NotoSerifScFamily, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f)
                )
                AIBoxIconButton(
                    icon = AIBoxIcons.Refresh,
                    onClick = { scope.launch { manager.refresh() } },
                    contentDescription = "刷新", boxSize = 30.dp, iconSize = 17.dp
                )
            }

            skills.forEach { s ->
                AIBoxCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(s.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("目录 ${s.slug}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                    if (s.builtin) AIBoxBadge("内置")
                                }
                            }
                            Spacer(Modifier.width(10.dp))
                            AIBoxSwitch(checked = s.enabled, onCheckedChange = { scope.launch { manager.setEnabled(s.slug, it) } })
                        }
                        Text(s.description, fontSize = 12.5.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (s.bundledFiles.size > 1) {
                            Text(
                                "附带文件：${s.bundledFiles.filter { it != "SKILL.md" }.joinToString("、")}",
                                fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, maxLines = 2, overflow = TextOverflow.Ellipsis
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AIBoxButton(
                                text = "编辑手册", onClick = {
                                    draft = SkillEditorDraft(s.slug, s.name, s.description, s.body)
                                }, compact = true, style = AIBoxButtonStyle.SECONDARY
                            )
                            if (s.bundledFiles.size > 1) {
                                AIBoxButton(
                                    text = "附带文件", onClick = {
                                        val firstRel = s.bundledFiles.firstOrNull { it != "SKILL.md" } ?: "SKILL.md"
                                        val f = manager.resolveSkillFile(s.slug, firstRel)
                                        val content = f?.let { runCatching { it.readText(Charsets.UTF_8).take(20_000) }.getOrDefault("") } ?: ""
                                        filePreview = "$firstRel（/skills/${s.slug}/$firstRel）" to content
                                    }, compact = true, style = AIBoxButtonStyle.TONAL
                                )
                            }
                            Spacer(Modifier.weight(1f))
                            AIBoxButton(
                                text = "删除", onClick = { deleteTarget = s },
                                compact = true, style = AIBoxButtonStyle.GHOST
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }

    if (urlDialog) {
        AlertDialog(
            onDismissRequest = { urlDialog = false },
            title = { Text("从链接导入 SKILL.md 或技能 zip", fontFamily = NotoSerifScFamily, fontSize = 17.sp) },
            text = {
                AIBoxTextField(
                    value = urlInput, onValueChange = { urlInput = it },
                    placeholder = "https://.../SKILL.md 或 skill.zip",
                    modifier = Modifier.fillMaxWidth()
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
            title = { Text("删除技能「${s.name}」？", fontFamily = NotoSerifScFamily, fontSize = 17.sp) },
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
            title = { Text(title, fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(content, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 16.sp)
                }
            },
            confirmButton = { TextButton(onClick = { filePreview = null }) { Text("关闭") } }
        )
    }
}
