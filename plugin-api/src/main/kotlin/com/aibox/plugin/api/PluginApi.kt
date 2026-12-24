package com.aibox.plugin.api

/**
 * 插件 API 版本。
 *
 * 1 = 只有 IPluginInterface / IPluginDescriptor 基础方法
 * 2 = 增加可选 RuntimeInfo / ModelImporter binder
 * 3 = 增加可选 ToolProvider binder（模块向 agent 暴露可调用工具，通用 JSON 契约）
 *
 * 新方法都是追加的；旧插件不实现时宿主必须 try-catch 回退。
 */
object PluginApi {
    const val VERSION = 3
}
