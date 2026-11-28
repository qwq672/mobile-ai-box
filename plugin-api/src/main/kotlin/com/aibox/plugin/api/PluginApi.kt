package com.aibox.plugin.api

/**
 * 插件 API 版本。
 *
 * 1 = 只有 IPluginInterface / IPluginDescriptor 基础方法
 * 2 = 增加可选 RuntimeInfo / ModelImporter binder
 *
 * 新方法都是追加的；旧插件不实现时宿主必须 try-catch 回退。
 */
object PluginApi {
    const val VERSION = 2
}
