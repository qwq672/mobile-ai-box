package com.aibox.ui.chat

import com.aibox.domain.tool.ToolFunctionSchema
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 本地模型文本工具协议回归测试。
 *
 * 覆盖用户反馈的两类问题：
 * - 无思考模式很少/无法调用工具：模型直出裸 JSON、Markdown 围栏、未闭合标签、扁平参数等变体
 * - 工具调用后异常停止/异常回填：思考块内草稿不误触发、工具块剥除不残留 JSON、提示词前缀稳定
 */
class LocalToolProtocolTest {

    @Test
    fun standardQwenToolCallParsed() {
        val raw = "<tool_call>\n{\"name\":\"calculator\",\"arguments\":{\"expression\":\"2+3\"}}\n</tool_call>"
        val c = extractToolCall(raw)
        assertNotNull(c)
        assertEquals("calculator", c!!.name)
        assertEquals("2+3", c.arguments["expression"])
    }

    @Test
    fun nonThinkingBareJsonParsed() {
        val raw = "{\"name\":\"calculator\",\"arguments\":{\"expression\":\"128*4\"}}"
        val c = extractToolCall(raw)
        assertNotNull(c)
        assertEquals("calculator", c!!.name)
        assertEquals("128*4", c.arguments["expression"])
    }

    @Test
    fun markdownFenceInsideTagParsed() {
        val raw = "<tool_call>\n```json\n{\"name\":\"calculator\",\"arguments\":{\"expression\":\"9*9\"}}\n```\n</tool_call>"
        val c = extractToolCall(raw)
        assertNotNull(c)
        assertEquals("9*9", c!!.arguments["expression"])
    }

    @Test
    fun unclosedToolCallTagStillParsed() {
        val raw = "<tool_call>{\"name\":\"calculator\",\"arguments\":{\"expression\":\"1+2\"}}"
        val c = extractToolCall(raw)
        assertNotNull(c)
        assertEquals("calculator", c!!.name)
    }

    @Test
    fun trailingCommaAndFullWidthQuoteTolerated() {
        val raw = "<tool_call>{\"name\":\"calculator\",\"arguments\":{\"expression\":\"5+5\",},}</tool_call>"
        val c = extractToolCall(raw)
        assertNotNull(c)
        assertEquals("5+5", c!!.arguments["expression"])
    }

    @Test
    fun flatParametersWithoutArgumentsWrapper() {
        val raw = "{\"name\":\"calculator\",\"expression\":\"7*8\"}"
        val c = extractToolCall(raw)
        assertNotNull(c)
        assertEquals("7*8", c!!.arguments["expression"])
    }

    @Test
    fun stringifiedArgumentsParsed() {
        val raw = "<tool_call>{\"name\":\"calculator\",\"arguments\":\"{\\\"expression\\\":\\\"3*3\\\"}\"}</tool_call>"
        val c = extractToolCall(raw)
        assertNotNull(c)
        assertEquals("3*3", c!!.arguments["expression"])
    }

    @Test
    fun nestedFunctionEnvelopeParsed() {
        val raw = "<tool_call>{\"function\":{\"name\":\"calculator\",\"arguments\":{\"expression\":\"4+4\"}}}</tool_call>"
        val c = extractToolCall(raw)
        assertNotNull(c)
        assertEquals("calculator", c!!.name)
        assertEquals("4+4", c.arguments["expression"])
    }

    @Test
    fun singleQuoteOrUnquotedNameFallback() {
        val raw = "<tool_call>{'name': 'calculator', 'arguments': {'expression': '6+6'}}</tool_call>"
        val c = extractToolCall(raw)
        assertNotNull(c)
        assertEquals("calculator", c!!.name)
    }

    @Test
    fun toolDraftInsideThinkIsIgnored() {
        val insideOnly = "<think>可以先调 <tool_call>{\"name\":\"calculator\",\"arguments\":{\"expression\":\"1+1\"}}</tool_call> 试试</think>"
        assertNull(extractToolCall(insideOnly))

        val unclosedThink = "<think>我打算 <tool_call>{\"name\":\"calculator\",\"arguments\":{}}"
        assertNull(extractToolCall(unclosedThink))

        val afterThink = "$insideOnly\n</think>\n<tool_call>{\"name\":\"calculator\",\"arguments\":{\"expression\":\"2+2\"}}</tool_call>"
        val c = extractToolCall(afterThink)
        assertNotNull(c)
        assertEquals("2+2", c!!.arguments["expression"])
    }

    @Test
    fun firstValidCallWinsAndTextBeforeToolIgnoredForCall() {
        val raw = "好的，我来查一下：\n<tool_call>{\"name\":\"a\",\"arguments\":{\"x\":1}}</tool_call>\n<tool_call>{\"name\":\"b\",\"arguments\":{}}</tool_call>"
        val c = extractToolCall(raw)
        assertNotNull(c)
        assertEquals("a", c!!.name)
    }

    @Test
    fun stripToolCallBlocksRemovesClosedAndUnclosed() {
        val s1 = stripToolCallBlocks("前文\n<tool_call>{\"name\":\"a\"}</tool_call>\n后文")
        assertFalse(s1.contains("tool_call"))
        assertTrue(s1.contains("前文") && s1.contains("后文"))

        val s2 = stripToolCallBlocks("<tool_call>{\"name\":\"a\"")
        assertTrue(s2.isBlank())

        val s3 = stripToolCallBlocks("```aibox:tool\n{\"name\":\"a\"}\n```")
        assertFalse(s3.contains("aibox:tool"))
    }

    @Test
    fun buildToolPromptUsesNativeToolsFormatAndStableOrdering() {
        val t1 = ToolFunctionSchema("weather", "查询天气", "{\"type\":\"object\",\"properties\":{\"city\":{\"type\":\"string\",\"description\":\"城市\"}},\"required\":[\"city\"]}")
        val t2 = ToolFunctionSchema("calculator", "计算算式", "{\"type\":\"object\",\"properties\":{\"expression\":{\"type\":\"string\"}}}")
        val p1 = buildToolPrompt(listOf(t1, t2))
        val p2 = buildToolPrompt(listOf(t2, t1))
        assertEquals("工具列表顺序不同也应生成完全一致的前缀", p1, p2)
        assertTrue(p1.contains("<tools>"))
        assertTrue(p1.contains("\"type\":\"function\""))
        assertTrue(p1.contains("\"city\""))
        assertTrue(p1.contains("<tool_call>"))
        assertTrue(p1.contains("<tool_response>"))
        assertTrue(p1.indexOf("\"name\":\"calculator\"") < p1.indexOf("\"name\":\"weather\""))
        assertEquals("", buildToolPrompt(emptyList()))
    }

    @Test
    fun localToolExposureGating() {
        assertTrue(shouldExposeToolsForLocalTurn("查一下明天北京天气"))
        assertTrue(shouldExposeToolsForLocalTurn("现在几点了"))
        assertTrue(shouldExposeToolsForLocalTurn("帮我算一下 123*456"))
        assertFalse(shouldExposeToolsForLocalTurn("你好"))
        assertFalse(shouldExposeToolsForLocalTurn("谢谢"))
    }

    private val sampleTools = listOf(
        ToolFunctionSchema("calculator", "计算数学表达式", """{"type":"object","properties":{"expression":{"type":"string","description":"算式"}},"required":["expression"]}"""),
        ToolFunctionSchema("get_time", "获取当前时间", """{"type":"object","properties":{}}""")
    )

    @Test
    fun pythonTagSpecialTokenOutputParsed() {
        val c = extractToolCall("<|python_tag|>{\"name\": \"calculator\", \"parameters\": {\"expression\": \"7*8\"}}")
        assertNotNull(c)
        assertEquals("calculator", c!!.name)
        assertEquals("7*8", c.arguments["expression"])
    }

    @Test
    fun mistralToolCallsNameJsonParsed() {
        val c = extractToolCall("[TOOL_CALLS]calculator{\"expression\":\"6*7\"}")
        assertNotNull(c)
        assertEquals("calculator", c!!.name)
        assertEquals("6*7", c.arguments["expression"])
    }

    @Test
    fun leadingJsonFenceParsed() {
        val c = extractToolCall("```json\n{\"name\":\"calculator\",\"arguments\":{\"expression\":\"5*5\"}}\n```")
        assertNotNull(c)
        assertEquals("5*5", c!!.arguments["expression"])
    }

    @Test
    fun tutorialJsonExampleInLongTextNotExecuted() {
        val article = "下面介绍工具调用格式，你可以看到它包含 name 和 arguments 两个字段。" +
            "{\"name\":\"calculator\",\"arguments\":{\"expression\":\"1+1\"}}" +
            "。在真实对话里模型会自动输出这段 JSON，然后系统会解析并执行它，再把结果返回给模型继续生成。以上就是完整流程说明，希望对你有帮助！"
        assertNull(extractToolCall(article))
    }

    @Test
    fun shortPrefixJsonParsed() {
        val c = extractToolCall("好的，我来算：{\"name\":\"calculator\",\"arguments\":{\"expression\":\"3+4\"}}")
        assertNotNull(c)
        assertEquals("3+4", c!!.arguments["expression"])
    }

    @Test
    fun buildToolPromptByStyleContainsExpectedFormat() {
        val qwen = buildToolPrompt(sampleTools, ToolProtocolStyle.QWEN)
        assertTrue(qwen.contains("<tools>") && qwen.contains("<tool_call>"))
        val llama = buildToolPrompt(sampleTools, ToolProtocolStyle.LLAMA)
        assertTrue(llama.contains("<tool_call>") && llama.contains("calculator"))
        val mistral = buildToolPrompt(sampleTools, ToolProtocolStyle.MISTRAL)
        assertTrue(mistral.contains("[AVAILABLE_TOOLS]"))
        val generic = buildToolPrompt(sampleTools, ToolProtocolStyle.GENERIC)
        assertTrue(generic.contains("工具名"))
    }

    @Test
    fun buildToolPromptPrefixStableAcrossRuns() {
        val p1 = buildToolPrompt(sampleTools, ToolProtocolStyle.QWEN)
        val p2 = buildToolPrompt(sampleTools.reversed(), ToolProtocolStyle.QWEN)
        assertEquals(p1, p2)
    }

    @Test
    fun buildToolResultContentDoesNotLeakSpecialTokensForNonQwen() {
        val qwen = buildToolResultContent("calculator", "42", ToolProtocolStyle.QWEN)
        assertTrue(qwen.contains("<tool_response>"))
        for (st in listOf(ToolProtocolStyle.LLAMA, ToolProtocolStyle.MISTRAL, ToolProtocolStyle.GENERIC)) {
            val s = buildToolResultContent("calculator", "42", st)
            assertFalse(s.contains("<|"))
            assertTrue(s.contains("42"))
        }
    }

    @Test
    fun stripExecutedToolBlocksRemovesTagAndBareJsonButKeepsBody() {
        val s1 = stripExecutedToolBlocks("算好了：<tool_call>{\"name\":\"calculator\",\"arguments\":{}}</tool_call>")
        assertEquals("算好了：", s1)
        val s2 = stripExecutedToolBlocks("{\"name\":\"calculator\",\"arguments\":{\"expression\":\"1+1\"}}")
        assertTrue(s2.isEmpty())
        val s3 = stripExecutedToolBlocks("<|python_tag|>{\"name\":\"calculator\",\"arguments\":{}} 结果稍后展示")
        assertFalse(s3.contains("python_tag"))
        assertTrue(s3.contains("结果稍后展示"))
    }

    @Test
    fun fewShotOnlyForQwenWithCalculator() {
        assertEquals(4, toolFewShotMessages(ToolProtocolStyle.QWEN, hasCalculator = true).size)
        assertTrue(toolFewShotMessages(ToolProtocolStyle.LLAMA, hasCalculator = true).isEmpty())
        assertTrue(toolFewShotMessages(ToolProtocolStyle.QWEN, hasCalculator = false).isEmpty())
    }

    @Test
    fun whyQuestionExposesToolsNow() {
        assertTrue(shouldExposeToolsForLocalTurn("为什么"))
        assertTrue(shouldExposeToolsForLocalTurn("现在几点"))
        assertFalse(shouldExposeToolsForLocalTurn("你好"))
        assertFalse(shouldExposeToolsForLocalTurn("晚安"))
    }


    @Test
    fun missingToolNudgeTriggersOnDateAndMathOnly() {
        val ids = setOf("datetime", "calculator")
        assertEquals(ToolNudgeKind.TIME, missingToolNudge("今天多少号", ids))
        assertEquals(ToolNudgeKind.TIME, missingToolNudge("现在几点了？", ids))
        assertEquals(ToolNudgeKind.TIME, missingToolNudge("今天星期几", ids))
        assertEquals(ToolNudgeKind.CALC, missingToolNudge("128*46=", ids))
        assertEquals(ToolNudgeKind.CALC, missingToolNudge("12+34", ids))
        // 不误伤闲聊
        assertNull(missingToolNudge("你好", ids))
        assertNull(missingToolNudge("帮我写一首关于秋天的诗", ids))
        assertNull(missingToolNudge("为什么天空是蓝色的", ids))
        // 用户明确不要工具时不触发
        assertNull(missingToolNudge("不要调用工具，直接告诉我今天几号", ids))
        // 未提供工具时不触发
        assertNull(missingToolNudge("今天多少号", setOf("calculator")))
        assertNull(missingToolNudge("12+34", setOf("datetime")))
    }

    @Test
    fun datetimeFewShotGeneratedAndStylesRespected() {
        val fs = toolFewShotMessages(ToolProtocolStyle.QWEN, hasCalculator = true, hasDateTime = true)
        assertEquals(8, fs.size)
        assertTrue(fs[1].second.contains("\"name\":\"datetime\""))
        assertTrue(fs[5].second.contains("\"name\":\"calculator\""))
        val nudgeMsg = toolNudgeMessage(ToolNudgeKind.TIME, ToolProtocolStyle.QWEN)
        assertTrue(nudgeMsg.contains("<tool_call>") && nudgeMsg.contains("datetime"))
    }

}
