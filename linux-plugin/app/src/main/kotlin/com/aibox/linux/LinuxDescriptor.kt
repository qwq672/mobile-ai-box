package com.aibox.linux

import com.aibox.plugin.BackendCapabilitiesParcel
import com.aibox.plugin.IPluginDescriptor
import com.aibox.plugin.PluginInfo
import com.aibox.plugin.SettingFieldEntry

/**
 * 插件元信息（IPluginDescriptor.Stub 实现）。
 *
 * 宿主通过 manifest meta-data `aibox.descriptor_class` 反射加载本类，
 * 在扫描阶段读 capabilities / 设置 schema —— 全程走宿主已有的通用协议，零专用代码。
 *
 * 本插件声明为一个 backend（走通用发现通道），但 supportedModelFormats 为空、
 * capabilities 全 0，明确表示「不是推理后端」，只是借用通用通道接入的终端插件。
 */
class LinuxDescriptor : IPluginDescriptor.Stub() {

    override fun getPluginInfo(): PluginInfo = PluginInfo().apply {
        packageName = "com.aibox.linux.terminal"
        descriptorClass = "com.aibox.linux.LinuxDescriptor"
        version = "0.4.1"
        displayName = "Linux 沙盒"
        sizeBytes = 0L
    }

    override fun getName(): String = "linux_sandbox"

    override fun getDisplayName(): String = "AIBox Linux 沙盒（完整底座）"

    override fun getVersion(): String = "0.4.1"

    /**
     * 能力全置空：不是推理后端，不声明任何模型/模态能力。
     * 这样宿主即使用通用通道发现了本插件，也不会把聊天请求路由过来。
     */
    override fun describeCapabilities(): BackendCapabilitiesParcel = BackendCapabilitiesParcel().apply {
        supportedTasksBitmask = 0
        supportedInputModalitiesBitmask = 0
        supportedOutputModalitiesBitmask = 0
        maxContextLength = 0
        maxImageResolution = 0
        supportedModelFormats = emptyList()
        supportedQuantizations = emptyList()
        featuresBitmask = 0
    }

    /**
     * 设置 schema 为空：本插件 UI 100% 自绘（SandboxActivity），
     * 不需要宿主的 SchemaRenderer 动态生成设置面板 —— 这正是「插件 UI 全在插件上做」。
     */
    override fun getSettingsSchema(): MutableList<SettingFieldEntry> = mutableListOf()

    override fun getDefaultSettings(): MutableMap<String, String> = mutableMapOf()
}
