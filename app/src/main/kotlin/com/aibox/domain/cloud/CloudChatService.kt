package com.aibox.domain.cloud

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import com.aibox.data.model.MsgPart
import com.aibox.data.model.ToolHit
import com.aibox.data.repo.SettingsRepository
import com.aibox.domain.tool.ChoiceMode
import com.aibox.domain.tool.DeviceInfo
import com.aibox.domain.tool.FunctionCall
import com.aibox.domain.tool.ToolContext
import com.aibox.domain.tool.ToolExecutor
import com.aibox.domain.tool.ToolRegistry
import com.aibox.domain.tool.UiInteractionBridge
import com.aibox.domain.tool.builtin.SearchResultItem
import com.aibox.infra.jni.NativeBridge
import com.aibox.ui.chat.encodeToolPartMarker
import com.aibox.util.log.LogSystem
import com.aibox.util.outcome.Outcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject

/**
 * 云端对话服务。
 *
 * 把「一次云端推理」抽象成和本地 [com.aibox.domain.inference.InferenceBackend] 一样的
 * `onToken / onStop` 流式接口，并在这里跑完整的 tool-calling 循环：
 *
 * 1. 把 [ToolRegistry] 里启用的工具 schema 一并发过去
 * 2. 模型返回 `tool_calls` → [ToolExecutor] 执行 → 结果以 `role=tool` 回填
 * 3. 继续下一轮，直到模型不再要工具（或达到 [MAX_TOOL_ROUNDS]）
 *
 * 这套循环就是后面本地模型工具调用的基础：本地模型只要产出同样的
 * `tool_calls` 结构，就能复用整个流程。
 */
class CloudChatService(
    private val settings: SettingsRepository,
    private val client: OpenAiCompatibleClient,
    private val toolRegistry: ToolRegistry,
    private val toolExecutor: ToolExecutor,
    private val appContext: Context,
    private val promptBroker: com.aibox.domain.chat.UiPromptBroker? = null
) {
    @Volatile
    var enabled: Boolean = false
        private set

    fun setEnabled(on: Boolean) {
        enabled = on
        if (!on) client.cancel()
        LogSystem.info(TAG, "cloud mode ${if (on) "enabled" else "disabled"}")
    }

    fun cancel() = client.cancel()

    /** 云端模式是否真的可以发请求（开关打开 + baseUrl/model 齐全）。 */
    suspend fun isUsable(): Boolean = enabled && settings.cloudConfig.first().usable

    /**
     * 根据首条用户消息生成一句短标题（AI 自动命名会话）。
     *
     * 只发一次非流式请求，不进工具循环、不写任何会话/标题字段——是否采用、
     * 是否覆盖由调用方（ChatViewModel）决定，这样天然不会动到用户已命名的标题。
     * 失败返回 null，调用方降级为默认标题即可。
     */
    suspend fun generateTitle(firstUserText: String): String? {
        if (!isUsable()) return null
        val clean = firstUserText.trim().take(200)
        if (clean.isBlank()) return null
        val messages = listOf(
            CloudMsg(
                role = "system",
                content = TITLE_SYSTEM_PROMPT
            ),
            CloudMsg(role = "user", content = "给这段对话起标题：\n$clean")
        )
        // 给足 160 tokens：思考型模型即便外层没有 think 标签，也不会因 48 tokens 预算在正文前耗尽而截断
        val raw = client.chatOnce(settings.cloudConfig.first(), messages, maxTokens = 160)
            .getOrNull() ?: return null
        return sanitizeTitle(raw)
    }

    /** 把模型原始输出清洗成一句干净短标题；失败返回 null 让调用方降级。 */
    private fun sanitizeTitle(raw: String): String? {
        var s = raw.trim()
        // 推理型模型会先吐 <think>…</think> 思考过程，整段丢掉
        s = s.replace(Regex("<think>[\\s\\S]*?</think>", RegexOption.IGNORE_CASE), "")
        // 未闭合的 <think>（输出被 maxTokens 截断）：标签后的内容全是思考，同样丢掉
        s = s.replace(Regex("<think>[\\s\\S]*$", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("<[a-z_]+>[\\s\\S]*?</[a-z_]+>", RegexOption.IGNORE_CASE), "")
        // 取第一行有效文本（标题就该是一行）
        s = s.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotBlank() }
            ?: return null
        // 去掉常见前缀：「标题：」「标题:」「Title:」以及列表符号
        s = s.replace(Regex("^(标题|题目|Title)\\s*[:：]\\s*", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("^[-*•\\d.、]\\s*"), "")
        // 去掉包裹引号
        s = s.trim().trim('"', '\'', '「', '」', '《', '》', '“', '”', '『', '』')
        // 拒绝把指令复述当标题：这类输出说明模型没理解任务，宁可降级
        if (s.contains("用户说", ignoreCase = true) ||
            s.contains("回答用户", ignoreCase = true) ||
            s.contains("需要作为标题", ignoreCase = true) ||
            s.contains("起标题", ignoreCase = true) ||
            s.startsWith("好的", ignoreCase = true) ||
            s.startsWith("以下是", ignoreCase = true)
        ) return null
        // 拒绝把推理独白当标题：思考没有标签包裹时（或标签被清洗后仍残留），
        // 模型内心戏会以 "The user…" / "We need…" 这类元叙述开头，
        // 曾把会话名污染成 "The user wants a…"。命中宁可降级用默认标题。
        if (Regex(
                "^(the user|we need|we should|i need|i should|i will|i am|i'm|let me|let's|first,? |okay,? |ok,? |so,? |now |well,? |the |this |it |" +
                    "用户(想|要|问|说|让)|我先|我需要|我们来|需要(先|判断|确认))",
                RegexOption.IGNORE_CASE
            ).containsMatchIn(s)
        ) return null
        // 英文句子型独白（无汉字且 ≥5 个单词）基本不可能是标题，直接降级
        if (s.none { it in '\u4e00'..'\u9fa5' } && s.trim().split(Regex("\\s+")).size >= 5) return null
        s = s.take(24).trim()
        return s.takeIf { it.length >= 2 }
    }

    /**
     * 执行一轮对话（含工具循环）。
     *
     * @param onToken 增量文本回调
     * @param onStop  结束回调；reason 与本地后端保持一致（"eos" / "cloud_error: ..."）
     */
    suspend fun chat(
        messages: List<NativeBridge.ChatMsg>,
        onToken: (String) -> Unit,
        onStop: (String) -> Unit,
        onFailure: (com.aibox.data.model.FailureInfo) -> Unit = { err -> onStop("cloud_error: ${err.headline()}") },
        onUsage: (promptTokens: Int, sentChars: Int) -> Unit = { _, _ -> },
        chatSessionId: Long = 0L,
        toolAllowlist: Set<String>? = null,
        extraTools: List<com.aibox.domain.tool.ToolFunctionSchema> = emptyList(),
        terminalToolNames: Set<String> = emptySet(),
        thinkingLevelOverride: String? = null,
        disableNativeWeb: Boolean = false,
    ) {
        val baseConfig = settings.cloudConfig.first()
        if (!baseConfig.usable) {
            onFailure(
                com.aibox.data.model.FailureInfo(
                    kind = com.aibox.data.model.FailureInfo.Kind.NOT_CONFIGURED,
                    title = "云端模型未正确配置",
                    model = baseConfig.model,
                    host = runCatching { java.net.URI(baseConfig.baseUrl).host }.getOrNull().orEmpty(),
                    suggestion = "请前往「模型」页检查 Base URL、API Key 与模型 ID 是否填写完整并已启用。"
                )
            )
            return
        }
        val thinkingLevel = thinkingLevelOverride ?: runCatching { settings.thinkingLevel.first() }.getOrDefault("medium")
        // 用户在设置里指定的输出上限（max_tokens）覆盖配置默认值；0=自动，由客户端按思考档位兜底。
        // 注意：客户端内部仍会按思考档位抬高到官方下限（思考 64K / max 档 128K），此处只负责传入用户值。
        val customMaxTokens = runCatching { settings.cloudMaxTokens.first() }.getOrDefault(0)
        val config = if (customMaxTokens > 0) baseConfig.copy(maxTokens = customMaxTokens) else baseConfig

        // 原生联网（官方 API）按 NativeWebSearch.activeKind 判定（含 DeepSeek 仅阅读链接模式）。
        // Kimi/DashScope/Zhipu 剔除本地同名 web_search 防冲突；DeepSeek 官方原生工具禁止与自定义 function 工具混用，整批本地工具不随请求下发。
        val nativeKind: NativeWebKind? = (if (disableNativeWeb) null else NativeWebSearch.activeKind(config)).also { k ->
            if (k != null) LogSystem.info(TAG, "native web search active: ${k.name} model=${config.model}")
            else if (config.builtinWebSearch) LogSystem.info(TAG, "builtinWebSearch=true but model=${config.model} not native-capable; fallback to App web_search")
        }

        val rawToolsAll = runCatching { toolRegistry.getActiveToolsForLLM(forCloud = true) }
            .onFailure { LogSystem.warn(TAG, "读取工具列表失败: ${it.message}") }
            .getOrDefault(emptyList())
        val rawTools = if (toolAllowlist != null) rawToolsAll.filter { it.name in toolAllowlist } else rawToolsAll
        val mergedTools = (rawTools + extraTools).distinctBy { it.name }
        val tools = when (nativeKind) {
            NativeWebKind.DEEPSEEK -> emptyList()
            null -> mergedTools
            else -> mergedTools.filterNot { it.name == "web_search" }
        }
        // 交互式工具（user_choice）与需要确认的高级工具，必须能在前台弹面板。
        // domain 层拿不到 ViewModel，改从 UiInteractionBridge 取 UI 层注册的回调；
        // 未注册（后台执行）时保持默认失败，绝不挂起。
        val broker = promptBroker
        val confirmCb: suspend (String, Map<String, Any>) -> Boolean = { promptText, args ->
            if (broker != null) {
                broker.requestConfirm(chatSessionId, promptText, args)
            } else {
                UiInteractionBridge.confirmHandler?.invoke(promptText, args) ?: false
            }
        }
        val choiceCb: (suspend (com.aibox.domain.tool.UserChoiceRequest) -> com.aibox.domain.tool.UserChoiceAnswer?)? = { req ->
            if (broker != null) {
                broker.requestChoice(chatSessionId, req)
            } else {
                UiInteractionBridge.choiceHandler?.invoke(req)
            }
        }
        val context = ToolContext(
            sessionId = if (chatSessionId > 0L) "chat-$chatSessionId" else "cloud-${System.currentTimeMillis()}",
            deviceInfo = deviceInfo(),
            confirmCallback = confirmCb,
            choiceCallback = choiceCb,
            fromCloud = true
        )

        // 附件：图片转 data URL（多模态），文本附件已在 Kotlin 侧拼进 content
        val history = withContext(Dispatchers.IO) {
            messages.map { CloudMsg(it.role, it.content, images = it.images.mapNotNull(::toDataUrl)) }
        }.toMutableList()
        val richAnswer = runCatching { settings.richAnswer.first() }.getOrDefault(false)
        applyThinkingHint(history, thinkingLevel, richAnswer)
        // 看图引导独立于"直观表达 Beta"：默认开启，让模型知道需要真实配图时能主动搜图。
        // 之前挂在 richAnswer 下（默认关），等于功能写了但模型不知道能用。
        if (IMAGE_AWARE_ENABLED && rawTools.isNotEmpty()) appendSystemHint(history, IMAGE_AWARE_HINT_CLOUD)
        if (rawTools.isNotEmpty()) appendSystemHint(history, TOOL_CAPABILITY_HINT_CLOUD)
        if (nativeKind == NativeWebKind.DEEPSEEK) appendSystemHint(history, DS_NATIVE_ONLY_HINT_CLOUD)
        // 中途看图的会话级去重：同一张图（按本地路径）只注入一次，避免多轮累积污染上下文。
        val injectedImages = mutableSetOf<String>()
        // vision 能力由模型配置声明：不支持看图的多模态注入只会被忽略还白耗 token，
        // 此时降级为纯文字 note（下面注入块里按此开关分支）。
        val supportsVision = config.supportsVision
        var rounds = 0
        // 工具调用「次数」上限（不是轮次）：prefs 里同一个键沿用它表示次数。
        // 旧实现是「轮次 + 每撞一次弹窗 + 每次只放宽 2 轮」，于是从第 8 轮起几乎每用两个工具
        // 就要手动点一次「继续检索」，非常打断；现在改为静默累计，用够次数后直接强制总结。
        // 默认 200 次，最大 100000，0 = 不限制。
        val maxToolCalls = appContext.getSharedPreferences("mcp_prefs", android.content.Context.MODE_PRIVATE)
            .getInt("tool_round_limit", com.aibox.domain.mcp.McpManager.TOOL_CALL_LIMIT_DEFAULT)
            .coerceIn(0, com.aibox.domain.mcp.McpManager.TOOL_CALL_LIMIT_MAX)
        // 轮次硬护栏：上限小的时候至少留 MAX_ROUNDS_HARD 轮余量；上限调大 / 无限时要跟着放开，
        // 否则设成 200 也会被旧的 32 轮护栏提前截断。
        val hardRoundCap = if (maxToolCalls <= 0) Int.MAX_VALUE else maxOf(MAX_ROUNDS_HARD, maxToolCalls)
        var toolCallsUsed = 0

        suspend fun callTurn(toolList: List<com.aibox.domain.tool.ToolFunctionSchema>): CloudTurn? {
            val sentChars = history.sumOf { it.content.length + it.images.size * 1000 }
            // 本地工具被全部移除或强制总结传 emptyList 时，原生联网工具仍由 nativeWebKind 单独注入
            val res = client.chat(config, history, toolList, onToken, reasoningEffort = thinkingLevel, nativeWebKind = nativeKind)
            val err = res.exceptionOrNull()
            if (err != null) {
                if (err is kotlinx.coroutines.CancellationException) {
                    onStop("user_cancelled")
                } else {
                    onFailure(cloudFailureOf(err, config))
                }
                return null
            }
            val t = res.getOrThrow()
            if (t.promptTokens > 0) onUsage(t.promptTokens, sentChars)
            return t
        }

        while (rounds < hardRoundCap) {
            val turn = callTurn(tools) ?: return
            // DeepSeek 官方原生搜索/阅读过程与来源以工具卡片展示在时间线上（客户端未执行本地工具）
            turn.nativeToolCards.forEach { card ->
                val cardPart = MsgPart.tool(
                    toolId = "native_web_search",
                    toolName = card.title,
                    args = card.argsPreview.take(300),
                    running = false,
                    success = card.success,
                    output = card.output.take(1500),
                    hits = card.links.take(10).map { (t, u) -> ToolHit(t, u, "") }
                )
                onToken("\n\n" + encodeToolPartMarker(cardPart) + "\n\n")
            }

            if (turn.toolCalls.isEmpty()) {
                // 把服务端工具调用块（含阅读网页的 signature）写回本轮内存 history；跨轮即便上层不带该扩展字段，官方也允许正常执行
                if (!turn.serverToolCallsJson.isNullOrBlank() && turn.content.isNotBlank()) {
                    history.add(CloudMsg("assistant", turn.content, serverToolCallsJson = turn.serverToolCallsJson))
                }
                // finish_reason=length 表示输出（思考+正文）撞上上限被强制截断，
                // 常见表现是“只看到思考、正文没写完/没出来”。明确告知用户，
                // 而不是伪装成正常 eos——否则用户以为模型自己停了。
                if (turn.finishReason.equals("length", ignoreCase = true)) {
                    val capLabel = if (customMaxTokens > 0) "${customMaxTokens / 1000}K" else "自动档位"
                    onToken("\n\n> ⚠️ 输出达到上限被截断（当前上限 $capLabel）。可在「设置 → 生成 → 输出上限」调大，或调低思考档位后重试。")
                    onStop("length_truncated")
                } else {
                    onStop("eos")
                }
                return
            }

            if (terminalToolNames.isNotEmpty()) {
                val hitTerminal = turn.toolCalls.firstOrNull { it.name in terminalToolNames }
                if (hitTerminal != null) {
                    LogSystem.info(TAG, "terminal tool " + hitTerminal.name + " called; end turn without next generation")
                    onStop("terminal_tool:" + hitTerminal.name)
                    return
                }
            }

            // 把 assistant 的 tool_calls 原样回填，否则下一轮 provider 会拒绝
            history.add(CloudMsg("assistant", turn.content, toolCalls = turn.toolCalls))

            val deferredImageNotes = mutableListOf<CloudMsg>()
            for (call in turn.toolCalls) {
                toolCallsUsed++
                LogSystem.info(TAG, "tool call #$toolCallsUsed: ${call.name} argsLen=${call.argumentsJson.length}")
                val tool = toolRegistry.getTool(call.name)
                val args = parseArguments(call.argumentsJson)
                val isKimiFormulaCall = nativeKind == NativeWebKind.KIMI_FORMULA && call.name == "web_search"
                val isKimiLegacyCall = nativeKind == NativeWebKind.KIMI_LEGACY && call.name.startsWith("$")
                val displayToolName = when {
                    isKimiFormulaCall || isKimiLegacyCall -> "模型官方联网（服务端搜索）"
                    else -> tool?.displayName ?: call.name
                }
                val toolStartMs = System.currentTimeMillis()
                val running = MsgPart.tool(
                    toolId = if (isKimiFormulaCall || isKimiLegacyCall) "native_web_search" else call.name,
                    toolName = displayToolName,
                    args = call.argumentsJson.take(600),
                    running = true,
                    startedAtMs = toolStartMs
                )
                // 用结构化标记推给 UI：消息时间线里渲染成「图标 + 暗色文字」的工具行
                onToken("\n\n" + encodeToolPartMarker(running) + "\n\n")

                val output: String
                var success: Boolean
                var hits: List<ToolHit> = emptyList()
                var toolImages: List<String> = emptyList()
                var imageCredits: List<String> = emptyList()
                when {
                    isKimiFormulaCall -> {
                        val fOut = client.runKimiFormulaFiber(config, call)
                        when (fOut) {
                            is Outcome.Success -> { output = fOut.value; success = true }
                            is Outcome.Failure -> { output = "ERROR: ${fOut.reason}"; success = false }
                        }
                    }
                    isKimiLegacyCall -> {
                        // Moonshot 旧版 builtin_function：客户端原样回传 arguments，由服务端代搜
                        output = call.argumentsJson
                        success = true
                    }
                    else -> {
                        val outcome = toolExecutor.executeFunctionCall(FunctionCall(call.name, args), context)
                        when (outcome) {
                            is Outcome.Success -> {
                                success = outcome.value.success
                                output = outcome.value.output.ifBlank { outcome.value.error.orEmpty() }
                                hits = (outcome.value.structuredData as? List<*>)
                                    ?.filterIsInstance<SearchResultItem>()
                                    ?.map { ToolHit(it.title, it.url, it.snippet) }
                                    ?: emptyList()
                                toolImages = outcome.value.images
                                imageCredits = outcome.value.imageCredits
                            }
                            is Outcome.Failure -> {
                                success = false
                                output = "ERROR: ${outcome.reason}"
                            }
                        }
                    }
                }
                onToken(encodeToolPartMarker(running.copy(
                    running = false,
                    success = success,
                    // UI 只展示摘要；完整输出仍通过 history 回给模型
                    output = output.take(4000),
                    hits = hits,
                    images = toolImages,
                    durationMs = (System.currentTimeMillis() - toolStartMs).coerceAtLeast(0L)
                )) + "\n\n")
                history.add(CloudMsg("tool", output, toolCallId = call.id))
                // 注意：OpenAI / Kimi 要求 assistant(tool_calls) 后所有 role=tool 回复连续紧跟，
                // 图片上下文 user 消息必须先缓存，等本轮所有 tool 消息都追加完后再统一注入。
                if (toolImages.isNotEmpty()) {
                    val fresh = toolImages.filter { injectedImages.add(it) }
                    val picked = fresh.take(MAX_TOOL_IMAGES)
                    if (picked.isNotEmpty() && supportsVision) {
                        val dataUrls = picked.mapNotNull(::toDataUrl)
                        if (dataUrls.isNotEmpty()) {
                            val credits = imageCredits.take(picked.size)
                                .filter { it.isNotBlank() }.distinct().joinToString("；")
                            val creditLine = if (credits.isNotBlank()) "\n图片来源/许可：$credits" else ""
                            deferredImageNotes.add(CloudMsg(
                                "user",
                                "[工具图片上下文 · 非用户消息] 以下是「${call.name}」工具生成/检索到的图片（已在聊天卡片里直接展示给用户，不要在正文重复贴本地路径）。" +
                                    "请结合图片内容简要回应，说明图片特点或下一步建议。$creditLine",
                                images = dataUrls
                            ))
                        }
                    } else if (picked.isNotEmpty()) {
                        val credits = imageCredits.take(picked.size)
                            .filter { it.isNotBlank() }.distinct().joinToString("；")
                        val creditLine = if (credits.isNotBlank()) " 来源：$credits" else ""
                        deferredImageNotes.add(CloudMsg(
                            "user",
                            "[工具图片上下文 · 非用户消息] 工具「${call.name}」已生成/检索到 ${picked.size} 张图片，已在聊天里显示为图片卡片，" +
                                "但当前模型不支持看图。$creditLine"
                        ))
                    }
                }
            }
            history.addAll(deferredImageNotes)
            rounds++

            // 旧实现在这里弹「继续检索 / 就此总结」（且每次只放宽 2 轮，见上）。
            // 现在不再打断用户：静默累计工具调用次数，用够 maxToolCalls 后 break 走下面的强制总结。
            if (maxToolCalls > 0 && toolCallsUsed >= maxToolCalls) {
                LogSystem.info(TAG, "工具调用已达 $toolCallsUsed 次（上限 $maxToolCalls），转入强制总结")
                break
            }
        }

        LogSystem.warn(
            TAG,
            "工具循环结束（rounds=$rounds / 工具调用=$toolCallsUsed / 上限=" +
                (if (maxToolCalls <= 0) "无限制" else maxToolCalls.toString()) + "），转入强制总结"
        )
        // 到硬上限时同样尝试用现有信息收尾，避免把中途自言自语当最终答案（吞回答）。
        history.add(CloudMsg("user", "不要再调用工具，请基于已获取的信息直接给出最终答案。"))
        val finalTurn = callTurn(emptyList()) ?: return
        onStop(if (finalTurn.finishReason.equals("length", ignoreCase = true)) "length_truncated" else "eos")
    }

    private fun cloudFailureOf(e: Throwable, config: CloudConfig): com.aibox.data.model.FailureInfo {
        val raw = when (e) {
            is CloudRequestException -> e.failure
            else -> CloudErrorParser.fromThrowable(e, config.baseUrl, config.model, config.apiKey)
        }
        // 补全 host / path 与当前模型名（SSE 流内错误可能缺 model 展示）
        val host = raw.host.ifBlank { runCatching { java.net.URI(config.baseUrl).host.orEmpty() }.getOrDefault("") }
        return raw.copy(host = host, model = raw.model.ifBlank { config.model })
    }

    // ---------- 思考档位 & 多模态 ----------

    /**
     * 把思考强度写进 system message，作为跨 provider 通用的兜底
     * （reasoning_effort 只对部分模型下发）。
     */
    private fun applyThinkingHint(history: MutableList<CloudMsg>, level: String, richAnswer: Boolean = false) {
        val hint = when (level) {
            "off" -> "请直接给出答案，不要展示推理过程。"
            "low" -> "请先做简短思考（1~3 句）再给出结论，保持简洁。"
            // medium 是默认档，绝不能留空——此前为空导致默认档既无参数（多数模型）
            // 也无提示词，用户感知就是“思考档位没作用”。
            "medium" -> "请先进行适度的分步思考，再给出清晰结论，兼顾充分与简洁。"
            "high" -> "请先进行深入、完整的推理，再给出清晰结论。"
            else -> null
        }
        // 直观表达 Beta：开启时追加可视化引导（与本地链路的 RICH_ANSWER_HINT 保持一致）。
        val richHint = if (richAnswer) RICH_ANSWER_HINT_CLOUD else ""
        val finalHint = listOfNotNull(hint, richHint.takeIf { it.isNotBlank() })
            .joinToString("\n\n").takeIf { it.isNotBlank() } ?: return
        appendSystemHint(history, finalHint)
    }

    /** 把一段提示追加到 system message（无则新建），供多个独立 hint 复用。 */
    private fun appendSystemHint(history: MutableList<CloudMsg>, hint: String) {
        if (hint.isBlank()) return
        val idx = history.indexOfFirst { it.role == "system" }
        if (idx >= 0) {
            history[idx] = history[idx].copy(content = history[idx].content.trimEnd() + "\n\n" + hint)
        } else {
            history.add(0, CloudMsg(role = "system", content = hint))
        }
    }

    private val RICH_ANSWER_HINT_CLOUD =
        "（直观表达）可用轻量可视化让回答更清楚，但只在有助理解时用，别每轮都塞，也不要用图代替文字：" +
            "值得解释的词写成 {{?术语|一句话释义}}（App 渲染成可点虚线词）；" +
            "步骤/对比/利弊分别用 ```aibox:steps / aibox:compare / aibox:proscons 代码块；" +
            "数值比例写成 {{bar:70}}；层级关系优先用 ```mermaid 的 mindmap 语法，其它 mermaid 图本机不支持请改用结构卡或表格。"

    /** 看图引导（独立于 Beta，默认开）：需要真实配图时主动搜图；操作步骤类问题不必配图。 */
    private val TOOL_CAPABILITY_HINT_CLOUD =
        "（已接入工具说明）本次请求已随附 tools 数组里的 function 工具（可能包含联网搜索 web_search、网页阅读 url_reader、" +
            "AI 生图 generate_image、AI 改图 edit_image、高德天气 amap_weather、高德 POI amap_search_poi、地理编码 amap_geocode、" +
            "ZChat 消息/巨博/小程序 zchat_* 等，以实际下发的 tools 列表为准）。凡出现在 tools 列表里的工具都是 App 已实现的可用工具，" +
            "用户问到相关能力时请直接发起 function 调用，或如实说明你可以调用它，绝不要回答「该功能未实现/我没有这个工具」。" +
            "若用户指定的工具不在本次 tools 列表中，说明它未在当前模型作用域开启，请引导用户去「工具」页顶部切到当前模型作用域（云端/本地）打开开关（或关闭原生联网工具混用限制），不要说功能未开发。"

    private val DS_NATIVE_ONLY_HINT_CLOUD =
        "（DeepSeek 官方原生联网模式）本轮搜索与网页阅读由 DeepSeek 服务端工具直接完成（若用户未要求搜索，模型也会自行判断是否只阅读链接）。" +
        "注意：按 DeepSeek 官方接口限制，开启原生联网/原生阅读链接时本次请求不能混用本地自定义 function 工具，因此本轮未附带 Amap/生图/ZChat 等本地工具（它们本身在 App 中已实现）。" +
        "如果用户明确要求本轮同时执行本地工具（如发消息、生图、查高德），请如实说明当前处于原生联网通道，并指引用户在聊天输入栏「联网」面板切换到「联网搜索（App 搜索工具）」通道后即可同时使用这些本地工具。"

    private val IMAGE_AWARE_ENABLED = true
    private val IMAGE_AWARE_HINT_CLOUD =
        "（配图）当实体外观、场景示意等确实有助理解时，可调用「图片搜索」工具按关键词找公开图，" +
            "拿到结果后用 ![描述](图片URL) 放进正文，并在回答里注明来源；" +
            "操作步骤/纯逻辑类问题不必配图，用文字讲清即可，不要为凑图而配图。"

    /** 本地文件 / content URI → data URL；已是 data:/http(s) 直接返回。 */
    private fun toDataUrl(pathOrUri: String): String? {
        if (pathOrUri.isBlank()) return null
        if (pathOrUri.startsWith("data:") || pathOrUri.startsWith("http")) return pathOrUri
        val bytes = runCatching {
            val file = java.io.File(pathOrUri)
            if (file.exists()) {
                if (file.length() > MAX_IMAGE_BYTES) return null
                file.readBytes()
            } else {
                val uri = android.net.Uri.parse(pathOrUri)
                appContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }
        }.getOrNull() ?: return null
        if (bytes.isEmpty() || bytes.size > MAX_IMAGE_BYTES) return null
        val mime = when {
            pathOrUri.endsWith(".png", true) -> "image/png"
            pathOrUri.endsWith(".webp", true) -> "image/webp"
            pathOrUri.endsWith(".gif", true) -> "image/gif"
            else -> "image/jpeg"
        }
        val b64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
        return "data:$mime;base64,$b64"
    }

    // ---------- 参数 & 设备信息 ----------

    private fun parseArguments(json: String): Map<String, Any> {
        if (json.isBlank()) return emptyMap()
        val obj = runCatching { Json.parseToJsonElement(json).jsonObject }.getOrNull() ?: return emptyMap()
        return obj.mapValues { (_, v) -> toAny(v) }
    }

    private fun toAny(el: JsonElement): Any = when (el) {
        is JsonObject -> el.mapValues { (_, v) -> toAny(v) }
        is JsonArray -> el.map { toAny(it) }
        is JsonPrimitive -> when {
            el.isString -> el.content
            el.booleanOrNull != null -> el.booleanOrNull!!
            el.doubleOrNull != null -> el.doubleOrNull!!
            else -> el.content
        }
    }

    @Suppress("DEPRECATION")
    private fun deviceInfo(): DeviceInfo {
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val mi = ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        val bm = appContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val level = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        val charging = runCatching {
            val intent = appContext.registerReceiver(
                null,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            )
            val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
        }.getOrDefault(false)

        return DeviceInfo(
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            androidVersion = Build.VERSION.RELEASE ?: "",
            sdkVersion = Build.VERSION.SDK_INT,
            abis = Build.SUPPORTED_ABIS.toList(),
            totalRamMb = mi.totalMem / (1024 * 1024),
            availableRamMb = mi.availMem / (1024 * 1024),
            batteryLevel = level,
            isCharging = charging
        )
    }

    private companion object {
        const val TAG = "aibox.cloud"
        const val MAX_TOOL_ROUNDS = 4
        /** 累计轮次硬上限，防止用户一直点继续导致无限循环。 */
        const val MAX_ROUNDS_HARD = 32
        const val MAX_IMAGE_BYTES = 16 * 1024 * 1024
        /** 中途看图：单轮工具结果最多注入几张图，控制 token 成本。 */
        const val MAX_TOOL_IMAGES = 3

        /**
         * 会话标题生成专用 system prompt。
         *
         * 要点：推理型模型容易把「给对话起标题」当成待分析问题，吐出
         * 「我们需要回答用户……用户说『X』……需要作为标题」这类思考过程。
         * 因此这里用 few-shot 把输出严格锚定成「一个名词短语」，并明确禁止分析/复述。
         */
        const val TITLE_SYSTEM_PROMPT =
            "你是一个对话标题生成器。你的唯一任务是把用户给的对话内容概括成一个简短标题。\n" +
            "规则：\n" +
            "1. 只输出标题本身，是一个名词短语，不超过 12 个汉字。\n" +
            "2. 严禁分析、解释、复述用户的话，严禁输出『用户说』『我们需要回答』『作为标题』等字样。\n" +
            "3. 严禁加引号、标点、『标题：』前缀或任何多余文字。\n" +
            "4. 不要回答用户的问题，只要给这段内容起个名字。\n" +
            "示例：\n" +
            "用户内容：帮我写一个冒泡排序的 Python 函数\n" +
            "标题：Python冒泡排序\n" +
            "用户内容：明天上海天气怎么样\n" +
            "标题：上海明日天气\n" +
            "用户内容：解释一下量子纠缠的原理\n" +
            "标题：量子纠缠原理"
    }
}
