package com.aibox.linux.sandbox

import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * 两个能力域隔离 + 显式授权 + 审计（决策文档 §6.1）。
 *
 *  - BROWSER 域：不可信网页内容所在域，**绝不继承 exec 能力**；只能通过 CDP 做导航/DOM/截图。
 *  - TERMINAL 域：可执行任意命令；每次 exec 需 capability token 授权并落审计日志。
 *  - HUMAN 域：人在桌面终端窗口的操作，审计里与 AI 明确区分（不等于 AI 拿到 exec）。
 *
 * 记住 §7.2：系统里不设「特权身份」，token 是按需签发的一次性能力凭证，
 * 无差别资源池里不存在「因为自称后端所以常驻」这回事。
 */
class CapabilityManager(private val sessionsDir: File) {

    enum class Domain { BROWSER, TERMINAL, HUMAN }
    enum class Actor { AI, HUMAN }

    data class Token(
        val value: String,
        val domain: Domain,
        val actor: Actor,
        val command: String,
        val issuedAtMs: Long
    )

    private val active = java.util.Collections.synchronizedMap(mutableMapOf<String, Token>())

    /** 签发一次性 exec 凭证（BROWSER 域永远拒绝）。 */
    fun issueExecToken(domain: Domain, actor: Actor, command: String): Token? {
        if (domain == Domain.BROWSER) return null
        val token = Token(
            value = UUID.randomUUID().toString(),
            domain = domain,
            actor = actor,
            command = command,
            issuedAtMs = System.currentTimeMillis()
        )
        active[token.value] = token
        return token
    }

    fun consume(token: String): Token? = active.remove(token)

    /** 审计日志落 workspace/sessions/，可回滚、可区分 AI 与人的动作。 */
    fun audit(
        actor: Actor,
        domain: Domain,
        action: String,
        detail: String,
        exitCode: Int? = null
    ) {
        val record = JSONObject().apply {
            put("ts", System.currentTimeMillis())
            put("actor", actor.name)
            put("domain", domain.name)
            put("action", action)
            put("detail", detail)
            if (exitCode != null) put("exitCode", exitCode)
        }.toString()
        synchronized(lock) {
            sessionsDir.mkdirs()
            val day = java.time.LocalDate.now().toString()
            File(sessionsDir, "audit-$day.jsonl").appendText(record + "\n")
        }
    }

    companion object {
        private val lock = Any()
    }
}
