package com.aibox.ui.home

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aibox.ui.theme.Colors
import com.aibox.ui.theme.DesignTokens
import com.aibox.ui.theme.Type
import com.aibox.ui.theme.dateLabel
import com.aibox.ui.theme.dayPeriodOf
import com.aibox.ui.theme.greetingFor
import java.time.LocalDateTime

/**
 * 主页问候区（2026-12-24：去掉独立卡片，直接落在主页背景图上）。
 *
 * 不再是一张"问候卡片"，而是背景图上的一段左对齐开场白：
 * 日期小标签 + 成对时段问候（与聊天空态共用 [greetingFor] 人格语料）+ 一条轻声建议。
 * 无底色、无描边、无外框，让背景图在顶部完整可见；下方功能区仍是实体薄壳卡片，
 * 由此形成「背景图 → 通透排版 → 实体卡片」的材质层级。
 *
 * 轮换策略：进入页面时按 period 抽一对问候与一条建议，无定时器、不整组翻页。
 */
@Composable
internal fun GreetingHeader(modifier: Modifier = Modifier) {
    val now = LocalDateTime.now()
    val period = dayPeriodOf(now.hour)
    val greeting = remember(period) { greetingFor(period) }
    val tip = remember(period) { TIPS.random() }

    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = dateLabel(now.toLocalDate()),
            style = Type.labelSmall,
            color = Colors.primary,
            fontWeight = FontWeight.Medium
        )
        Spacer(Modifier.height(DesignTokens.spacing8))
        Crossfade(targetState = greeting.headline, animationSpec = tween(400), label = "greeting_head") { text ->
            Text(
                text = text,
                style = Type.headingMedium,
                color = Colors.onSurface,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(Modifier.height(2.dp))
        Crossfade(targetState = greeting.followUp, animationSpec = tween(400), label = "greeting_sub") { text ->
            Text(
                text = text,
                style = Type.titleMedium,
                color = Colors.onSurfaceVariant
            )
        }
        Spacer(Modifier.height(DesignTokens.spacing20))
        // 轻建议：一道细竖线引出，不包壳，不抢背景图
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .height(14.dp)
                    .background(Colors.primary.copy(alpha = 0.55f))
            )
            Spacer(Modifier.width(DesignTokens.spacing8))
            Text(
                text = tip,
                style = Type.bodySmall,
                color = Colors.onSurfaceVariant
            )
        }
    }
}

/** 轻量建议 20 条（轮换展示，不必一次全列）。 */
private val TIPS = listOf(
    "可以把问题丢给我，我帮你拆解",
    "试试让我写一段文案或说明",
    "让我帮你总结一篇长文",
    "丢一段代码给我，一起看看",
    "要不要理一下今天的待办",
    "让我用通俗的话解释一个概念",
    "可以让我帮你列个对比表",
    "需要起标题、起名字，交给我",
    "想练口语，我可以陪你对话",
    "让我帮你写一封邮件",
    "有看不懂的报错，发给我",
    "需要翻译，中英日韩都行",
    "让我帮你规划一次出行",
    "要不要做个读书笔记",
    "把零散想法说给我，我帮你理清",
    "需要一段正则或脚本，可以试试",
    "让我帮你优化一段文字",
    "想不出吃什么，我来出主意",
    "要我扮演个角色也可以",
    "从「聊天」进去，随时开聊"
)
