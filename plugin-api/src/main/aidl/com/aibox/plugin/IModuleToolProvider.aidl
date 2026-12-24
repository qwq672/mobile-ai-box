package com.aibox.plugin;

/**
 * 通用模块工具提供者（v3 可选扩展）。
 *
 * 任何插件（不限于推理后端）在 IPluginInterface.getToolProviderBinder() 返回本接口，
 * 即可向宿主声明「可由 AI agent 调用的工具」。宿主把工具注册进 ToolRegistry，
 * 模型 function calling 时通过 [invokeTool] 跨进程执行。
 *
 * 协议用 JSON 字符串，避免为每个工具参数新增 parcelable（与 IPluginRuntimeInfo 同范式）。
 * 旧插件不实现 getToolProviderBinder() 时宿主 runCatching 回退为 null，不影响其他能力。
 */
interface IModuleToolProvider {

    /**
     * 工具定义 JSON 数组，元素形如：
     * {
     *   "id": "linux_exec",             // 模块内唯一（宿主会加模块前缀避免冲突）
     *   "name": "Linux 沙盒命令",
     *   "description": "给 LLM 看的功能描述",
     *   "category": "basic"|"advanced", // advanced 执行前需用户在宿主确认
     *   "icon": "🐧",
     *   "params": [
     *     {"name":"command","type":"string","description":"要执行的命令","required":true}
     *   ]
     * }
     * params.type: string | number | integer | boolean | array | object
     */
    String getToolsJson();

    /**
     * 调用工具。
     *
     * @param toolId getToolsJson() 中声明的模块内 id
     * @param paramsJson JSON 对象字符串（键为参数名）
     * @return JSON 字符串：{"success": true, "output": "给LLM的文本", "error": "失败原因"}
     *         实现方必须捕获所有异常并返回 success=false 的 JSON（零异常约定）。
     */
    String invokeTool(String toolId, String paramsJson);
}
