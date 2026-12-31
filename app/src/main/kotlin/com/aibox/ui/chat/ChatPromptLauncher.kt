package com.aibox.ui.chat

import java.util.concurrent.atomic.AtomicReference

/**
 * 主页可点击建议 -> 聊天页的一次性 prompt 传递桥。
 * 与 RoleplayLauncher 同款 pending 模式，避免 SavedStateHandle 在跨页恢复时的残留。
 */
object ChatPromptLauncher {
    private val pending = AtomicReference<String?>(null)

    fun setPendingPrompt(prompt: String) {
        pending.set(prompt)
    }

    fun consume(): String? = pending.getAndSet(null)
}
