#pragma once

#include <cstdint>
#include <string>
#include <utility>
#include <vector>

namespace aibox {

struct JinjaMessage {
    std::string role;
    std::string content;
    std::string toolCallsJson; // OpenAI 格式 JSON 数组（可选）
    std::string toolCallId;    // role == "tool" 时的工具调用 id
};

struct JinjaCapsInfo {
    bool parsed = false;
    bool supportsTools = false;
    bool supportsToolCalls = false;
    bool supportsStringContent = true;
    bool supportsTypedContent = false;
};

/** 解析模型自带 Jinja 模板并返回能力探测结果（内部缓存最近一份编译后的 AST）。 */
JinjaCapsInfo jinjaCaps(const std::string& templateSource);

struct RenderedPrompt {
    std::string full; // 完整拼接文本
    // (文本片段, mark)：mark 的 bit0（jinja::MARK_INPUT）为 1 表示来自用户输入而非模板字面量
    std::vector<std::pair<std::string, uint32_t>> parts;
};

/** 用模型自带 Jinja 模板渲染对话（支持 tools、tool_calls、role=tool、enable_thinking、reasoning_effort）。 */
bool renderJinjaTemplate(
    const std::string& templateSource,
    const std::vector<JinjaMessage>& messages,
    const std::string& toolsJson,
    bool enableThinking,
    const std::string& reasoningEffort,
    const std::string& bosToken,
    const std::string& eosToken,
    RenderedPrompt& out,
    std::string& err
);

} // namespace aibox
