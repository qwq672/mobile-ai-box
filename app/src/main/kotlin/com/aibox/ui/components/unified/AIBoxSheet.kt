package com.aibox.ui.components.unified

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aibox.ui.theme.Colors
import com.aibox.ui.theme.DesignTokens
import com.aibox.ui.theme.hairlineBrush
import com.aibox.ui.theme.squircleSheetShape

/**
 * AIBox 统一底部面板。
 *
 * 层级体系定位：**页面（沉浸配置）→ 面板（就地完成的一件小事）→ 玻璃悬浮层 → 内容卡片**。
 * 适合：模型切换、加号菜单、快捷方式编辑、单项设置详情、工具调用详情、
 * 思维过程长文（可拉全屏）、ask user 提问、确认类操作。
 * 不适合：多项完整设置页、模型下载管理、导入导出流程（这些用整页）。
 *
 * 统一规格（所有面板必须用本组件，禁止各处自写 ModalBottomSheet）：
 * - 容器：[squircleSheetShape]，仅顶部两角连续曲率、跟随全局圆角倍率，底部直角贴边
 * - 底色：实色 [Colors.surfaceContainerHigh]（面板是不透明层级，**不用玻璃**）
 * - 无拖动条（dragHandle = null）：黑白极简里小横杠过于显眼，顶部圆角本身已暗示可拖
 * - 头部结构统一：标题 + 右侧操作区（[actions]），不要各面板发明自己的头部
 * - 内容水平边距统一 [DesignTokens.spacing20]
 *
 * @param onDismiss 关闭回调（上滑关 / 点遮罩 / 返回键）
 * @param title 面板标题；为 null 时不渲染头部（纯内容面板，如加号菜单）
 * @param actions 头部右侧操作（如"完成"按钮），仅在 [title] 非空时有效
 * @param content 面板主体内容
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AIBoxSheet(
    onDismiss: () -> Unit,
    title: String? = null,
    modifier: Modifier = Modifier,
    actions: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = modifier,
        shape = squircleSheetShape(),
        dragHandle = null,
        containerColor = Colors.surfaceContainerHigh,
        contentColor = Colors.onSurface,
        tonalElevation = 0.dp
    ) {
        // 顶部受光描边：面板从底部升起，顶边是唯一的受光面。
        // 当前 M3 版本的 ModalBottomSheet 没有 border 参数，描边画在内容根上（内侧 1dp）。
        Column(
            Modifier
                .fillMaxWidth()
                .border(1.dp, hairlineBrush(), squircleSheetShape())
        ) {
            if (title != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = DesignTokens.spacing20,
                            end = DesignTokens.spacing20,
                            top = DesignTokens.spacing16,
                            bottom = DesignTokens.spacing8
                        ),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = title,
                        fontFamily = com.aibox.ui.theme.NotoSerifScFamily,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Colors.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    actions?.invoke(this)
                }
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = DesignTokens.spacing20)
            ) {
                content()
            }
        }
    }
}
