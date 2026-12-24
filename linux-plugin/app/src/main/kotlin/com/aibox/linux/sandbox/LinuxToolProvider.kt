package com.aibox.linux.sandbox

import android.content.Context
import com.aibox.plugin.IModuleToolProvider
import org.json.JSONArray
import org.json.JSONObject

/**
 * 模块向宿主 Agent 暴露的可调用工具（v3 通用协议 IModuleToolProvider）。
 *
 * 宿主在插件启用时调用 getToolsJson() 拿到工具定义并注册进 ToolRegistry，
 * 模型 function calling → 宿主 ToolRegistry → 跨进程 invokeTool → 这里执行。
 *
 * 安全：exec 走 TERMINAL 域 capability token + 审计（Actor.AI），审计日志可区分 AI / 人；
 * 浏览器 DOM 只读，不暴露任意 JS 执行和截图（后续按需再加）。
 */
class LinuxToolProvider(private val context: Context) : IModuleToolProvider.Stub() {

    private val runtime get() = SandboxHolder.runtime(context)
    private val desktop get() = SandboxHolder.desktop(context)

    override fun getToolsJson(): String = JSONArray().apply {
        put(JSONObject().apply {
            put("id", "linux_exec")
            put("name", "Linux 沙盒命令")
            put("description", "在沙盒的 Debian Linux 里执行 shell 命令（可用 rg/jq/python3/curl 等；工作目录 /workspace；超时 60s）")
            put("category", "advanced")
            put("icon", "🐧")
            put("params", JSONArray().put(JSONObject().apply {
                put("name", "command")
                put("type", "string")
                put("description", "要执行的 shell 命令")
                put("required", true)
            }))
        })
        put(JSONObject().apply {
            put("id", "web_dom_snapshot")
            put("name", "网页 DOM 快照")
            put("description", "获取沙盒内 Chromium 当前页面的 DOM HTML（需先在插件 UI 启动桌面会话）")
            put("category", "basic")
            put("icon", "🌐")
            put("params", JSONArray())
        })
    }.toString()

    override fun invokeTool(toolId: String?, paramsJson: String?): String = try {
        when (toolId) {
            "linux_exec" -> linuxExec(paramsJson)
            "web_dom_snapshot" -> webDom()
            else -> fail("未知工具: $toolId")
        }
    } catch (t: Throwable) {
        fail(t.message ?: t::class.java.simpleName)
    }

    private fun linuxExec(paramsJson: String?): String {
        val command = JSONObject(paramsJson ?: "{}").optString("command").trim()
        if (command.isEmpty()) return fail("缺少参数 command")
        if (runtime.state != SandboxRuntime.State.READY) {
            return fail("沙盒底座未就绪（state=${runtime.state}），请先在插件 UI 安装底座")
        }
        val r = runtime.executor.execAs(
            command, CapabilityManager.Actor.AI, timeoutMs = 60_000L
        )
        return JSONObject().apply {
            put("success", r.ok)
            put("output", buildString {
                if (r.stdout.isNotBlank()) append(r.stdout)
                if (r.stderr.isNotBlank()) {
                    if (isNotEmpty()) append('\n')
                    append("[stderr] ").append(r.stderr)
                }
                append("\n[exit=${r.exitCode}, ${r.elapsedMs}ms]")
            })
            if (!r.ok) put("error", "命令退出码 ${r.exitCode}")
        }.toString()
    }

    private fun webDom(): String {
        if (!desktop.running) return fail("桌面会话未启动：请先在插件 UI 启动桌面")
        val dom = desktop.domSnapshot(20_000)
            ?: return fail("获取 DOM 失败（CDP 未连接或页面未就绪）")
        return JSONObject().apply {
            put("success", true)
            put("output", dom)
        }.toString()
    }

    private fun fail(error: String): String = JSONObject().apply {
        put("success", false)
        put("output", "")
        put("error", error)
    }.toString()
}
