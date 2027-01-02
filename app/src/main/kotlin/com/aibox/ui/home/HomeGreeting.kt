package com.aibox.ui.home

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.aibox.ui.theme.Colors
import com.aibox.ui.theme.DesignTokens
import com.aibox.ui.theme.GreetingPlan
import com.aibox.ui.theme.HomeTip
import com.aibox.ui.theme.Type
import com.aibox.ui.theme.squircleShape

/**
 * 主页问候区（2026-12-24：去掉独立卡片，直接落在主页背景图上）。
 *
 * 不再是一张"问候卡片"，而是背景图上的一段左对齐开场白：
 * 日期小标签（有节日时追加节日名）+ 成对问候（时段 / 节日 / 周末 / 久别）+ 一条可点击的轻建议。
 * 问候与建议由 [com.aibox.ui.theme.GreetingEngine] 生成，与聊天空态共用同一套人格语料。
 *
 * 无底色、无描边、无外框，让背景图在顶部完整可见；下方功能区仍是实体薄壳卡片，
 * 由此形成「背景图 → 通透排版 → 实体卡片」的材质层级。
 */
@Composable
internal fun GreetingHeader(
    plan: GreetingPlan,
    onTipClick: (HomeTip) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = plan.dateLabel,
            style = Type.labelSmall,
            color = Colors.primary,
            fontWeight = FontWeight.Medium
        )
        Spacer(Modifier.height(DesignTokens.spacing8))
        Crossfade(targetState = plan.headline, animationSpec = tween(if (com.aibox.ui.theme.LocalReduceMotion.current) 0 else 240, easing = com.aibox.ui.theme.DesignTokens.easingOut), label = "greeting_head") { text ->
            Text(
                text = text,
                style = Type.headingMedium,
                fontFamily = com.aibox.ui.theme.NotoSerifScFamily,
                color = Colors.onSurface,
                fontWeight = FontWeight.Bold
            )
        }
        Spacer(Modifier.height(2.dp))
        Crossfade(targetState = plan.followUp, animationSpec = tween(if (com.aibox.ui.theme.LocalReduceMotion.current) 0 else 240, easing = com.aibox.ui.theme.DesignTokens.easingOut), label = "greeting_sub") { text ->
            Text(
                text = text,
                style = Type.titleMedium,
                color = Colors.onSurfaceVariant
            )
        }
        Spacer(Modifier.height(DesignTokens.spacing20))
        // 轻建议：一道细竖线引出，可点击进入聊天 / 对应功能 / 继续上次会话；不包壳，不抢背景图
        Row(
            modifier = Modifier
                .clip(squircleShape(8.dp))
                .clickable { onTipClick(plan.homeTip) }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .height(14.dp)
                    .background(Colors.primary.copy(alpha = 0.55f))
            )
            Spacer(Modifier.width(DesignTokens.spacing8))
            Text(
                text = plan.homeTip.text,
                style = Type.bodySmall,
                color = Colors.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(DesignTokens.spacing8))
            Text(
                text = "›",
                style = Type.bodySmall,
                color = Colors.onSurfaceVariant.copy(alpha = 0.65f)
            )
        }
    }
}
