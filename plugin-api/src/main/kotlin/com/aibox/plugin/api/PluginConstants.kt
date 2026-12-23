package com.aibox.plugin.api

/**
 * 插件共享常量（编译期共享的核心）。
 *
 * 目的：解决「插件间共享只能靠 AIDL 接口、公共枚举序数/action 各工程复制」的痛点。
 * 通过 plugin-api AAR 分发，宿主与各插件坐标依赖同一份常量，改一处全生效。
 *
 * 历史背景：这些 ordinal 原先散落在宿主 TaskType/BackendCapabilities/SettingField
 * 与各插件 BitPositions.kt 中手工同步，新增/重排枚举就会错位（见 litert BitPositions 注释）。
 * 现在收敛到 AAR，插件不需要再本地复制。
 *
 * 注意：ordinal 值必须与宿主 domain 层枚举声明顺序严格对齐；修改时更新本处即可。
 */
object PluginConstants {

    // === 发现 action（插件 Service intent-filter 与宿主 ModuleDiscoveryService 共用）===
    const val ACTION_BACKEND_PLUGIN = "com.aibox.action.BACKEND_PLUGIN"
    const val ACTION_CHAT_MODULE = "com.aibox.action.CHAT_MODULE"
    const val ACTION_TRANSLATE_MODULE = "com.aibox.action.TRANSLATE_MODULE"
    const val ACTION_IMAGE_GEN_MODULE = "com.aibox.action.IMAGE_GEN_MODULE"

    // === meta-data key（宿主扫描插件元信息用）===
    const val META_NAME = "aibox.module.name"
    const val META_DISPLAY_NAME = "aibox.module.displayName"
    const val META_VERSION = "aibox.module.version"
    const val META_ALT_VERSION = "aibox.version"
    /** 通用 UI 入口：插件声明 Activity 全类名，宿主模块页点击通用拉起。 */
    const val META_UI_ACTIVITY = "aibox.module.uiActivity"

    // === TaskType ordinal（宿主 domain/inference/TaskType.kt）===
    const val TASK_TEXT_GENERATION = 0
    const val TASK_TEXT_CLASSIFICATION = 1
    const val TASK_EMBEDDING = 2
    const val TASK_IMAGE_GENERATION = 3
    const val TASK_IMAGE_EDITING = 4
    const val TASK_IMAGE_UNDERSTANDING = 5
    const val TASK_AUDIO_TRANSCRIPTION = 6
    const val TASK_AUDIO_GENERATION = 7
    const val TASK_MULTIMODAL_UNDERSTANDING = 8
    const val TASK_MULTIMODAL_GENERATION = 9

    // === Modality ordinal ===
    const val MODALITY_TEXT = 0
    const val MODALITY_IMAGE = 1
    const val MODALITY_AUDIO = 2
    const val MODALITY_VIDEO = 3

    // === BackendFeature ordinal（宿主 BackendCapabilities.kt）===
    const val FEATURE_FLASH_ATTENTION = 0
    const val FEATURE_VULKAN_GPU = 1
    const val FEATURE_OPENCL_GPU = 2
    const val FEATURE_HEXAGON_NPU = 3
    const val FEATURE_TENSOR_GTP = 4
    const val FEATURE_MTK_APU = 5
    const val FEATURE_STREAMING = 6
    const val FEATURE_BATCHED_INFERENCE = 7
    const val FEATURE_KV_CACHE_QUANTIZATION = 8
    const val FEATURE_MULTIMODAL = 9
    const val FEATURE_FUNCTION_CALLING = 10
    const val FEATURE_GUIDED_GENERATION = 11
    const val FEATURE_SPECULATIVE_DECODING = 12

    // === SettingField.FieldType ordinal ===
    const val SETTING_TYPE_SWITCH = 0
    const val SETTING_TYPE_DROPDOWN = 1
    const val SETTING_TYPE_SLIDER = 2
    const val SETTING_TYPE_INPUT = 3
    const val SETTING_TYPE_GROUP = 4

    // === bitmask 组合辅助 ===
    fun bit(vararg ordinals: Int): Int = ordinals.fold(0) { acc, o -> acc or (1 shl o) }
}
