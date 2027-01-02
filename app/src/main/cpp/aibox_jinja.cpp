#include "aibox_jinja.h"

#include "jinja/parser.h"
#include "jinja/lexer.h"
#include "jinja/runtime.h"
#include "jinja/caps.h"
#include "jinja/string.h"
#include "json.h"

#include <mutex>

namespace aibox {
namespace {

struct CachedTemplate {
    std::string source;
    std::shared_ptr<jinja::program> prog;
    JinjaCapsInfo caps;
};

// 模板 AST 缓存与运行时互斥：jinja::runtime 每次调用独立 context，但 AST 缓存查找/重建需要互斥保护
std::mutex& jinjaMutex() {
    static std::mutex m;
    return m;
}

CachedTemplate& cacheSlotLocked(const std::string& src) {
    static CachedTemplate slot;
    if (slot.source == src && slot.prog) return slot;
    slot = CachedTemplate{};
    slot.source = src;
    try {
        jinja::lexer lex;
        auto parsed = jinja::parse_from_tokens(lex.tokenize(src));
        auto caps = jinja::caps_get(parsed);
        slot.caps.parsed = true;
        slot.caps.supportsTools = caps.supports_tools;
        slot.caps.supportsToolCalls = caps.supports_tool_calls;
        slot.caps.supportsStringContent = caps.supports_string_content;
        slot.caps.supportsTypedContent = caps.supports_typed_content;
        slot.prog = std::make_shared<jinja::program>(std::move(parsed));
    } catch (...) {
        slot.caps.parsed = false;
        slot.prog.reset();
        slot.source.clear();
    }
    return slot;
}

common_json buildMessageJson(const JinjaMessage& m, bool onlyTypedContent) {
    common_json obj = common_json::object();
    obj["role"] = m.role;
    if (onlyTypedContent) {
        common_json parts = common_json::array();
        if (!m.content.empty()) {
            common_json p = common_json::object();
            p["type"] = "text";
            p["text"] = m.content;
            parts.push_back(p);
        }
        obj["content"] = parts;
    } else {
        obj["content"] = m.content;
    }
    if (!m.toolCallId.empty()) obj["tool_call_id"] = m.toolCallId;
    if (!m.toolCallsJson.empty()) {
        common_json tcs = common_json::parse_no_throw(m.toolCallsJson);
        if (tcs.is_array()) {
            common_json outTcs = common_json::array();
            for (const auto& item : tcs) {
                common_json tc = item.is_object() ? item : common_json::object();
                if (!tc.contains("type")) tc["type"] = "function";
                if (tc.contains("function")) {
                    common_json fn = tc.at("function");
                    if (fn.is_object() && fn.contains("arguments")) {
                        common_json args = fn.at("arguments");
                        // arguments 若是字符串但内容为合法 JSON 对象/数组，转成结构化值供 Jinja 模板使用
                        if (args.is_string()) {
                            std::string asStr = args.get<std::string>();
                            common_json parsedArgs = common_json::parse_no_throw(asStr);
                            if (!parsedArgs.is_discarded() && (parsedArgs.is_object() || parsedArgs.is_array())) {
                                fn["arguments"] = parsedArgs;
                            }
                        }
                    }
                    tc["function"] = fn;
                }
                outTcs.push_back(tc);
            }
            obj["tool_calls"] = outTcs;
        }
    }
    return obj;
}

} // namespace

JinjaCapsInfo jinjaCaps(const std::string& templateSource) {
    if (templateSource.empty()) return {};
    std::lock_guard<std::mutex> lk(jinjaMutex());
    auto& c = cacheSlotLocked(templateSource);
    return c.prog ? c.caps : JinjaCapsInfo{};
}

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
) {
    out = RenderedPrompt{};
    err.clear();
    std::lock_guard<std::mutex> lk(jinjaMutex());
    auto& c = cacheSlotLocked(templateSource);
    if (!c.prog) {
        err = "jinja_parse_failed";
        return false;
    }
    try {
        jinja::context ctx(templateSource);
        common_json msgs = common_json::array();
        const bool onlyTyped = !c.caps.supportsStringContent && c.caps.supportsTypedContent;
        for (const auto& m : messages) msgs.push_back(buildMessageJson(m, onlyTyped));
        common_json inp = common_json::object();
        inp["messages"] = msgs;
        inp["bos_token"] = bosToken;
        inp["eos_token"] = eosToken;
        inp["enable_thinking"] = enableThinking;
        inp["add_generation_prompt"] = true;
        if (!reasoningEffort.empty()) inp["reasoning_effort"] = reasoningEffort;
        if (!toolsJson.empty() && toolsJson != "[]") {
            common_json t = common_json::parse_no_throw(toolsJson);
            if (t.is_array() && t.size() > 0) inp["tools"] = t;
        }
        if (!reasoningEffort.empty()) {
            try { jinja::caps_apply_reasoning_effort(ctx, reasoningEffort); } catch (...) {}
        }
        jinja::global_from_json(ctx, inp, jinja::MARK_INPUT);
        ctx.set_val("bos_token", jinja::mk_val<jinja::value_string>(bosToken));
        ctx.set_val("eos_token", jinja::mk_val<jinja::value_string>(eosToken));

        jinja::runtime rt(ctx);
        auto results = rt.execute(*c.prog);
        auto parts = jinja::runtime::gather_string_parts(results);
        for (auto& p : parts->val_str.parts) {
            if (p.val.empty()) continue;
            out.parts.emplace_back(p.val, p.mark);
            out.full.append(p.val);
        }
        if (out.full.empty()) {
            err = "jinja_empty_output";
            return false;
        }
        return true;
    } catch (const std::exception& e) {
        err = std::string("jinja_exec: ") + e.what();
        return false;
    } catch (...) {
        err = "jinja_exec_unknown";
        return false;
    }
}

} // namespace aibox
