package com.aibox.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aibox.AIBoxApp
import com.aibox.data.db.SessionEntity
import com.aibox.domain.usage.UsageSnapshot
import kotlinx.coroutines.delay
import java.time.LocalDateTime

/**
 * 主页与聊天空态共用的动态问候/建议：聚合最近会话、本地使用统计与开关，
 * 交给 [GreetingEngine] 做确定性计算；每 30 秒检查一次分钟变化（跨时段/跨天自动刷新）。
 */
@Composable
fun rememberGreetingPlan(hasModel: Boolean = true): GreetingPlan {
    val container = AIBoxApp.instance.container
    val sessionsFlow = remember { container.chatRepository.observeSessions() }
    val sessions by sessionsFlow.collectAsStateWithLifecycle(initialValue = emptyList<SessionEntity>())
    val usage by container.usageStatsRepository.snapshot.collectAsStateWithLifecycle(initialValue = UsageSnapshot())
    val personalizationEnabled by container.settingsRepository.greetingPersonalization
        .collectAsStateWithLifecycle(initialValue = true)

    val now by produceState(initialValue = LocalDateTime.now().withSecond(0).withNano(0)) {
        while (true) {
            delay(30_000L)
            val next = LocalDateTime.now().withSecond(0).withNano(0)
            if (next != value) value = next
        }
    }

    val recentSessions = remember(sessions) {
        sessions.asSequence()
            .filter { it.messageCount > 0 && it.mode != "ROLEPLAY" && it.title.isNotBlank() }
            .sortedByDescending { maxOf(it.lastUsedAt, it.createdAt) }
            .take(3)
            .map { RecentSessionInfo(it.id, it.title, it.lastUsedAt) }
            .toList()
    }

    return remember(now, recentSessions, usage, personalizationEnabled, hasModel) {
        GreetingEngine.plan(
            GreetingInput(
                now = now,
                recentSessions = recentSessions,
                usage = usage,
                hasModel = hasModel,
                personalizationEnabled = personalizationEnabled
            )
        )
    }
}
