package com.aibox.ui.modules

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aibox.domain.module.DiscoveredModule
import com.aibox.ui.components.unified.SettingsListRenderer

/**
 * 模块设置面板：从模块管理页进入单个模块的设置。
 *
 * 内容：
 *  - 模块基本信息（名称 / 版本 / 包名 / 类型）
 *  - 启用开关（启用后才能绑定服务 / 使用其工具）
 *  - 打开模块界面（插件声明 aibox.module.uiActivity 时）、添加到主页、系统应用详情
 *  - 插件通过 IPluginDescriptor.getSettingsSchema 声明的设置项（SchemaRenderer 统一渲染，
 *    值存 PluginStore 的插件独立 namespace）
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModuleSettingsSheet(
    module: DiscoveredModule,
    viewModel: ModulesViewModel,
    onDismiss: () -> Unit
) {
    val ctx = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val modules by viewModel.modules.collectAsState()
    val latest = modules.firstOrNull { it.packageName == module.packageName } ?: module
    val enabled = viewModel.isEnabled(module.packageName)

    val schema = remember(module.packageName, enabled) { viewModel.settingsSchema(module.packageName) }
    val saved = remember(module.packageName, enabled) { viewModel.moduleSettings(module.packageName) }
    val values = remember(schema, saved) {
        mutableStateMapOf<String, Any>().apply {
            schema.forEach { f -> put(f.key, saved[f.key] ?: f.defaultValue) }
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                "模块设置",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    latest.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    "v${latest.version} · ${latest.packageName}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "类型：${latest.type.label}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("启用模块", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        if (enabled) "已启用" else "未启用（启用后可打开界面 / 使用工具）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = { viewModel.togglePlugin(module.packageName, it) }
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!latest.isHost && !latest.uiActivity.isNullOrBlank()) {
                    OutlinedButton(onClick = {
                        runCatching {
                            ctx.startActivity(
                                Intent().setClassName(module.packageName, latest.uiActivity)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }) { Text("打开模块界面") }
                }
                if (!latest.isHost) {
                    OutlinedButton(onClick = { viewModel.addToHome(latest) }) { Text("添加到主页") }
                    TextButton(onClick = {
                        runCatching {
                            ctx.startActivity(
                                Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                    data = Uri.parse("package:${module.packageName}")
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                            )
                        }
                    }) { Text("系统应用详情") }
                }
            }

            HorizontalDivider()

            if (!latest.isHost) {
                if (schema.isEmpty()) {
                    Text(
                        "该模块没有声明可配置项" +
                            if (!latest.uiActivity.isNullOrBlank()) "，可在「打开模块界面」中管理。" else "。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        "模块设置项",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    SettingsListRenderer(
                        fields = schema,
                        currentValues = values,
                        onValueChange = { key, value ->
                            values[key] = value
                            viewModel.saveModuleSetting(module.packageName, key, value)
                        }
                    )
                }
            }
        }
    }
}
