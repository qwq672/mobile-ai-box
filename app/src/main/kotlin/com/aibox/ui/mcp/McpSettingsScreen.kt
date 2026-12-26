package com.aibox.ui.mcp

import android.widget.Toast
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
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.mutableIntStateOf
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
import com.aibox.domain.mcp.McpProvider
import com.aibox.domain.mcp.McpServerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class ServerDraft(
    val id: String?,
    val name: String,
    val url: String,
    val transport: String,
    val headersText: String,
    val enabled: Boolean,
    val timeoutText: String
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun McpSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val mgr = remember { McpProvider.manager(context) }
    val servers by mgr.servers.collectAsState()
    val statusMap by mgr.status.collectAsState()

    var draft by remember { mutableStateOf<ServerDraft?>(null) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var testOk by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<McpServerConfig?>(null) }
    var expandedServerId by remember { mutableStateOf<String?>(null) }
    var roundLimit by remember { mutableIntStateOf(mgr.getToolRoundLimit()) }
    var limitText by remember { mutableStateOf(roundLimit.toString()) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回") }
                },
                title = {
                    Column {
                        Text("MCP 服务器", fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold)
                        Text("远程工具接入 · Streamable HTTP / 传统 SSE", fontFamily = FontFamily.SansSerif, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            )
        }
    ) { inner ->
        Column(
            modifier = Modifier.fillMaxSize().padding(inner).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                "把远程 MCP 服务器的工具直接注册进宿主工具表：云端走原生 function calling、本地走文本工具协议，默认每次调用弹确认（可在「工具管理」里按工具开自动确认）。请求头中的 Token/Key 使用系统 Keystore 加密存储。",
                fontFamily = FontFamily.SansSerif, fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("单次回复的工具调用次数上限", fontFamily = FontFamily.SansSerif, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    Text(
                        "一次回复里累计能调用多少次工具：默认 200，最大 100000，填 0 表示不限制。" +
                            "到上限后不再弹窗询问，直接基于已有信息收尾。",
                        fontFamily = FontFamily.SansSerif, fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = limitText,
                            onValueChange = { raw ->
                                val digits = raw.filter { it.isDigit() }.take(6)
                                limitText = digits
                                val n = digits.toIntOrNull() ?: 0
                                val clamped = n.coerceIn(0, com.aibox.domain.mcp.McpManager.TOOL_CALL_LIMIT_MAX)
                                roundLimit = clamped
                                mgr.setToolRoundLimit(clamped)
                            },
                            singleLine = true,
                            modifier = Modifier.width(120.dp),
                            label = { Text("次数", fontFamily = FontFamily.SansSerif, fontSize = 12.sp) }
                        )
                        Text(
                            if (roundLimit <= 0) "不限制" else "当前：$roundLimit 次",
                            fontFamily = FontFamily.SansSerif, fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(50, 200, 1000, 0).forEach { n ->
                            FilterChip(
                                selected = roundLimit == n,
                                onClick = {
                                    roundLimit = n
                                    limitText = n.toString()
                                    mgr.setToolRoundLimit(n)
                                },
                                label = {
                                    Text(
                                        if (n == 0) "不限" else "$n 次",
                                        fontFamily = FontFamily.SansSerif, fontSize = 12.sp
                                    )
                                }
                            )
                        }
                    }
                }
            }

            Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    draft = ServerDraft(null, "", "", "auto", "", true, "60")
                    testResult = null
                }) { Text("添加 MCP 服务器", fontFamily = FontFamily.SansSerif, fontSize = 12.sp) }
            }

            if (servers.isEmpty()) {
                Text("尚未添加 MCP 服务器。填入服务商给的 MCP 地址（如 https://.../mcp 或 https://.../sse）即可连接。本地 npx/python stdio 型后续接入 Linux 底座运行环境。", fontFamily = FontFamily.SansSerif, fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            servers.forEach { s ->
                val st = statusMap[s.id]
                val tools = remember(s.id, st?.toolCount) { mgr.getCachedTools(s.id) }
                val expanded = expandedServerId == s.id
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(s.name, fontFamily = FontFamily.SansSerif, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                                Text(
                                    s.url, fontFamily = FontFamily.SansSerif, fontSize = 11.5.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                            }
                            Switch(
                                checked = s.enabled,
                                onCheckedChange = { on ->
                                    scope.launch { mgr.setServerEnabled(s.id, on) }
                                }
                            )
                        }
                        Text(
                            "协议：${when (s.transport) { "http" -> "Streamable HTTP"; "sse" -> "传统 SSE"; else -> "自动识别" }} · 超时 ${s.timeoutSec}s",
                            fontFamily = FontFamily.SansSerif, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        when {
                            st?.connecting == true -> Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(modifier = Modifier.width(14.dp).height(14.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(6.dp))
                                Text("正在连接拉取工具…", fontFamily = FontFamily.SansSerif, fontSize = 12.sp)
                            }
                            st?.connected == true -> Text("已连接 · ${st.toolCount} 个工具可用", fontFamily = FontFamily.SansSerif, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                            !st?.error.isNullOrBlank() -> Text("连接失败：${st?.error}", fontFamily = FontFamily.SansSerif, fontSize = 11.5.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.error)
                            else -> Text("未连接 · 本地缓存 ${tools.size} 个工具（调用时会自动重连）", fontFamily = FontFamily.SansSerif, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }

                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        val r = mgr.refreshServer(s.id)
                                        val msg = r.fold(
                                            { defs -> "连接成功，共 ${defs.size} 个工具" + if (defs.isNotEmpty()) "：${defs.take(5).joinToString("、") { d -> d.name }}" else "" },
                                            { "刷新失败：${it.message ?: "未知错误"}" }
                                        )
                                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                    }
                                },
                                enabled = st?.connecting != true
                            ) { Text("测试并拉取工具", fontFamily = FontFamily.SansSerif, fontSize = 12.sp) }
                            OutlinedButton(onClick = {
                                expandedServerId = if (expanded) null else s.id
                            }) { Text(if (expanded) "收起工具" else "工具勾选(${tools.size})", fontFamily = FontFamily.SansSerif, fontSize = 12.sp) }
                            TextButton(onClick = {
                                scope.launch(Dispatchers.IO) {
                                    val h = mgr.decryptHeadersText(s)
                                    withContext(Dispatchers.Main) {
                                        draft = ServerDraft(s.id, s.name, s.url, s.transport, h, s.enabled, s.timeoutSec.toString())
                                        testResult = null
                                    }
                                }
                            }) { Text("编辑", fontFamily = FontFamily.SansSerif, fontSize = 12.sp) }
                            TextButton(onClick = { deleteTarget = s }) {
                                Text("删除", fontFamily = FontFamily.SansSerif, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                            }
                        }

                        if (expanded) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = { scope.launch { mgr.setAllServerToolsEnabled(s.id, true) } }) {
                                    Text("全部开启", fontFamily = FontFamily.SansSerif, fontSize = 12.sp)
                                }
                                TextButton(onClick = { scope.launch { mgr.setAllServerToolsEnabled(s.id, false) } }) {
                                    Text("全部关闭", fontFamily = FontFamily.SansSerif, fontSize = 12.sp)
                                }
                            }
                            if (tools.isEmpty()) {
                                Text("暂无缓存工具，请先点「测试并拉取工具」。", fontFamily = FontFamily.SansSerif, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            } else {
                                tools.forEach { def ->
                                    val tid = mgr.toolIdFor(s.id, def.name)
                                    var enabled by remember(tid) { mutableStateOf(true) }
                                    LaunchedEffect(tid) { enabled = mgr.isToolEnabledSnapshot(tid) }
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                        Column(Modifier.weight(1f)) {
                                            Text(def.name, fontFamily = FontFamily.Monospace, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(def.description, fontFamily = FontFamily.SansSerif, fontSize = 11.sp, maxLines = 2, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        Switch(checked = enabled, onCheckedChange = { on ->
                                            enabled = on
                                            scope.launch { mgr.setMcpToolEnabled(tid, on) }
                                        })
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    draft?.let { d ->
        AlertDialog(
            onDismissRequest = { if (!testing && !saving) draft = null },
            title = { Text(if (d.id == null) "添加 MCP 服务器" else "编辑 MCP 服务器", fontFamily = FontFamily.SansSerif) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = d.name, onValueChange = { draft = d.copy(name = it) },
                        label = { Text("名称（如 高德 / 搜索）", fontFamily = FontFamily.SansSerif, fontSize = 12.sp) },
                        singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = d.url, onValueChange = { draft = d.copy(url = it) },
                        label = { Text("MCP 地址 URL", fontFamily = FontFamily.SansSerif, fontSize = 12.sp) },
                        singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("auto" to "自动", "http" to "HTTP", "sse" to "SSE").forEach { (id, label) ->
                            FilterChip(
                                selected = d.transport == id,
                                onClick = { draft = d.copy(transport = id) },
                                label = { Text(label, fontFamily = FontFamily.SansSerif, fontSize = 11.sp) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = d.headersText, onValueChange = { draft = d.copy(headersText = it) },
                        label = { Text("请求头（可选，每行 Key: Value）", fontFamily = FontFamily.SansSerif, fontSize = 12.sp) },
                        placeholder = { Text("Authorization: Bearer xxx", fontFamily = FontFamily.Monospace, fontSize = 11.sp) },
                        minLines = 2, maxLines = 4, modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = d.timeoutText, onValueChange = { draft = d.copy(timeoutText = it.filter { ch -> ch.isDigit() }.take(4)) },
                        label = { Text("超时秒数（5~600）", fontFamily = FontFamily.SansSerif, fontSize = 12.sp) },
                        singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                    testResult?.let { msg ->
                        Text(
                            msg, fontFamily = FontFamily.SansSerif, fontSize = 11.5.sp, lineHeight = 16.sp,
                            color = if (testOk) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                        )
                    }
                    if (testing) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Row {
                    TextButton(
                        enabled = !testing && d.url.isNotBlank(),
                        onClick = {
                            testing = true; testResult = null
                            scope.launch {
                                val r = mgr.testConnection(d.url, d.transport, d.headersText, d.timeoutText.toIntOrNull() ?: 60)
                                testOk = r.isSuccess
                                testResult = r.fold(
                                    { (count, names) -> "连接成功：发现 $count 个工具" + if (names.isNotBlank()) "\n例如：$names" else "" },
                                    { "测试失败：${it.message ?: it.javaClass.simpleName}" }
                                )
                                testing = false
                            }
                        }
                    ) { Text("测试连接", fontSize = 12.sp) }
                    Spacer(Modifier.width(4.dp))
                    TextButton(
                        enabled = !testing && !saving && d.url.isNotBlank(),
                        onClick = {
                            saving = true
                            scope.launch {
                                val r = mgr.saveServer(
                                    d.id, d.name, d.url, d.transport, d.headersText, d.enabled, d.timeoutText.toIntOrNull() ?: 60
                                )
                                saving = false
                                r.fold(
                                    { id ->
                                        draft = null
                                        scope.launch { mgr.refreshServer(id) }
                                    },
                                    { msg -> testOk = false; testResult = "保存失败：${msg.message ?: msg}" }
                                )
                            }
                        }
                    ) { Text(if (saving) "保存中" else "保存", fontSize = 12.sp) }
                }
            },
            dismissButton = {
                TextButton(enabled = !testing && !saving, onClick = { draft = null }) { Text("取消", fontSize = 12.sp) }
            }
        )
    }

    deleteTarget?.let { s ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除 MCP 服务器「${s.name}」？") },
            text = { Text("会断开连接、注销它的全部远端工具并移除加密保存的请求头，不影响本地其他工具与工作区文件。") },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    scope.launch { mgr.deleteServer(s.id) }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("取消") } }
        )
    }
}
