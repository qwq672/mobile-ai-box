package com.aibox.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp

/**
 * 助手消息「活动流」容器：把连续的思维过程 / 工具调用合并成一条左侧竖线时间线。
 *
 * 设计动机：思考、工具调用、正文是三种不同性质的信息，若全部平铺同一视觉待遇，
 * 长回答会像日志流一样"乱"。活动流用一条 1.5dp 竖线把过程类信息穿起来：
 * - 过程（思考 / 工具）在竖线内，字号小一档、次级色、行高压紧；
 * - 正文在竖线外，正常字级字色——边界即竖线终止，不加分割线；
 * - 失败是流内唯一的彩色（低饱和红），一眼定位。
 *
 * 由 ChatScreen.AssistantParts 按"连续 think/tool 段"自动分组调用，
 * 正文段落会打断分组（新段落另起一条流）。
 */
@Composable
fun ActivityFeed(content: @Composable ColumnScope.() -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
    ) {
        // 竖线：outlineVariant 弱对比，圆角端头；上下各留 6dp 不顶到分组边缘
        Box(
            Modifier
                .padding(vertical = 6.dp)
                .width(1.5.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(1.dp))
                .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
        )
        Column(
            Modifier
                .weight(1f)
                .padding(start = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            content()
        }
    }
}
