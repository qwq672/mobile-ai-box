package com.aibox.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aibox.AIBoxApp
import com.aibox.domain.tool.ChoiceMode
import com.aibox.domain.tool.UserChoiceAnswer
import com.aibox.ui.components.unified.AIBoxSheet

/**
 * 全局工具确认 / 提问悬浮面板宿主（挂在 MainNav 根布局内，任何页面都能展示）。
 * 由 UiPromptBroker 统一持有 Deferred，关闭面板也必定完成 Deferred，不会挂起后台工具循环。
 */
@Composable
fun UiPromptHost() {
    val broker = AIBoxApp.instance.container.uiPromptBroker
    val confirm by broker.activeConfirm.collectAsState()
    val choice by broker.activeChoice.collectAsState()

    confirm?.let { p ->
        AIBoxSheet(
            onDismiss = { broker.resolveConfirm(false) },
            title = "工具执行确认",
            actions = {
                TextButton(onClick = { broker.resolveConfirm(false) }) { Text("拒绝") }
            }
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                Text(
                    if (p.sessionTitle.isNotBlank()) "来自会话：${p.sessionTitle}" else "来自会话 #${p.sessionId}",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    p.promptText,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(10.dp))
                Column(
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .weight(1f, fill = false)
                ) {
                    p.params.entries.take(8).forEach { (k, v) ->
                        val vs = v.toString().lineSequence().firstOrNull().orEmpty().let {
                            if (it.length > 120) it.take(120) + "…" else it
                        }
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 3.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(k, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                vs,
                                fontSize = 12.5.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = { broker.resolveConfirm(false) },
                        modifier = Modifier.weight(1f)
                    ) { Text("拒绝") }
                    Button(
                        onClick = { broker.resolveConfirm(true) },
                        modifier = Modifier.weight(1f)
                    ) { Text("允许执行") }
                }
            }
        }
    }

    choice?.let { p ->
        var singleSel by remember(p.id) { mutableStateOf(p.request.options.firstOrNull().orEmpty()) }
        val multiSel = remember(p.id) { mutableStateListOf<String>() }
        var extraText by remember(p.id) { mutableStateOf("") }
        AIBoxSheet(
            onDismiss = { broker.resolveChoice(null) },
            title = "模型向你提问",
            actions = {
                TextButton(onClick = { broker.resolveChoice(null) }) { Text("取消") }
            }
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp)
            ) {
                Text(
                    if (p.sessionTitle.isNotBlank()) "来自会话：${p.sessionTitle}" else "来自后台会话",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(8.dp))
                Text(p.request.question, fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.height(12.dp))
                when (p.request.mode) {
                    ChoiceMode.SINGLE -> p.request.options.forEach { opt ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { singleSel = opt }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = singleSel == opt, onClick = { singleSel = opt })
                            Spacer(Modifier.padding(start = 4.dp))
                            Text(opt, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                    ChoiceMode.MULTIPLE -> p.request.options.forEach { opt ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (multiSel.contains(opt)) multiSel.remove(opt) else multiSel.add(opt)
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = multiSel.contains(opt),
                                onCheckedChange = { checked ->
                                    if (checked) { if (opt !in multiSel) multiSel.add(opt) }
                                    else multiSel.remove(opt)
                                }
                            )
                            Text(opt, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                    ChoiceMode.TEXT -> Unit
                }
                if (p.request.mode == ChoiceMode.TEXT || p.request.allowExtra) {
                    OutlinedTextField(
                        value = extraText,
                        onValueChange = { extraText = it },
                        placeholder = { Text(p.request.extraHint.ifBlank { "补充说明（可选）" }) },
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp)
                    )
                }
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = {
                        val ans = when (p.request.mode) {
                            ChoiceMode.SINGLE -> UserChoiceAnswer(
                                selected = if (singleSel.isBlank()) emptyList() else listOf(singleSel),
                                text = extraText
                            )
                            ChoiceMode.MULTIPLE -> UserChoiceAnswer(selected = multiSel.toList(), text = extraText)
                            ChoiceMode.TEXT -> UserChoiceAnswer(selected = emptyList(), text = extraText)
                        }
                        broker.resolveChoice(ans)
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("提交回答") }
            }
        }
    }
}
