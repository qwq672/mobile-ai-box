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
}
