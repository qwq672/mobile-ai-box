package com.aibox.linux.sandbox

import java.util.concurrent.atomic.AtomicReference

/**
 * AI 与人的输入仲裁（决策文档 §4 + §5 截图触发接管）。
 *
 * 状态机：
 *   AI_OWNED  --人点「我来接手」/ VNC 连入-->  HUMAN_OWNED（暂停 AI 的 CDP 输入）
 *   HUMAN_OWNED --人点「交还 AI」/ VNC 断开--> AI_OWNED（AI 重取 DOM 快照再继续）
 *
 * 截图触发：关键节点截图若命中风险词（验证码/登录/支付/确认），给出 takeover 建议，
 * 由 UI 弹图 + 「我来接手」按钮，把「中途看图」和「仲裁」串起来（§5）。
 */
class SessionArbiter(private val capabilities: CapabilityManager? = null) {

    enum class Owner { AI_OWNED, HUMAN_OWNED }

    private val owner = AtomicReference(Owner.AI_OWNED)
    private val reason = AtomicReference<String>("")

    val currentOwner: Owner get() = owner.get()
    val currentReason: String get() = reason.get()

    fun isInputAllowed(actor: CapabilityManager.Actor): Boolean =
        when (actor) {
            CapabilityManager.Actor.AI -> owner.get() == Owner.AI_OWNED
            CapabilityManager.Actor.HUMAN -> true
        }

    fun takeOver(by: String = "用户手动接手") {
        owner.set(Owner.HUMAN_OWNED)
        reason.set(by)
        capabilities?.audit(CapabilityManager.Actor.HUMAN, CapabilityManager.Domain.BROWSER, "takeover", by)
    }

    fun handBackToAi() {
        owner.set(Owner.AI_OWNED)
        reason.set("")
        capabilities?.audit(CapabilityManager.Actor.AI, CapabilityManager.Domain.BROWSER, "handback", "恢复 AI 独占")
    }

    /** 检测截图/DOM 是否命中需要人辅助的风险信号（§5 三类触发节点之一：异常）。 */
    fun shouldRequestTakeover(domOrText: String?): Boolean {
        if (domOrText.isNullOrBlank()) return false
        val lower = domOrText.lowercase()
        val keywords = listOf(
            "captcha", "验证码", "人机验证", "请登录", "sign in", "log in",
            "支付", "付款", "确认订单", "checkout", "payment", "授权", "二步验证", "2fa"
        )
        return keywords.any { lower.contains(it) }
    }
}
