package com.aibox.domain.audio

/**
 * ASR / TTS provider 统一注册中心（D 系列）。
 *
 * 设计原则：
 * - **懒注册、按需取**：宿主启动时注册系统 `system` 与云端 `cloud_http_tts` / `cloud_http_asr` provider；
 *   后续可注册插件 provider（如离线神经网络 ASR / 在线 TTS）。
 * - **默认跟随用户首选引擎**：`preferredTtsId` / `preferredAsrId` 由 [CloudVoiceSettings] 持久化同步；
 *   为空或未找到时回退 `"system"`。ChatScreen 朗读直接调 [getDefaultTtsProvider] 即可拿到用户首选云端音色。
 * - **线程安全**：注册集中在容器初始化阶段；首选 id 使用 `@Volatile` 供聊天后台协程读取。
 */
class AudioProviderRegistry {
    private val asrProviders = mutableMapOf<String, AsrProvider>()
    private val ttsProviders = mutableMapOf<String, TtsProvider>()

    @Volatile
    var preferredTtsId: String? = null

    @Volatile
    var preferredAsrId: String? = null

    /** 注册 / 覆盖一个 ASR provider（按 [AsrProvider.id] 去重）。 */
    @Synchronized
    fun registerAsr(provider: AsrProvider) {
        asrProviders[provider.id] = provider
    }

    /** 注册 / 覆盖一个 TTS provider（按 [TtsProvider.id] 去重）。 */
    @Synchronized
    fun registerTts(provider: TtsProvider) {
        ttsProviders[provider.id] = provider
    }

    /** 列出所有已注册的 ASR provider（UI 用于显示 provider 选择列表）。 */
    @Synchronized
    fun listAsrProviders(): List<AsrProvider> = asrProviders.values.toList()

    /** 列出所有已注册的 TTS provider。 */
    @Synchronized
    fun listTtsProviders(): List<TtsProvider> = ttsProviders.values.toList()

    /** 取用户首选 ASR provider（未指定或不存在时回退 system）。 */
    fun getDefaultAsrProvider(): AsrProvider? =
        preferredAsrId?.let { asrProviders[it] } ?: asrProviders["system"]

    /** 取用户首选 TTS provider（未指定或不存在时回退 system）。 */
    fun getDefaultTtsProvider(): TtsProvider? =
        preferredTtsId?.let { ttsProviders[it] } ?: ttsProviders["system"]

    /** 按 id 取 ASR provider；不存在返回 null。 */
    fun getAsrProvider(id: String): AsrProvider? = asrProviders[id]

    /** 按 id 取 TTS provider；不存在返回 null。 */
    fun getTtsProvider(id: String): TtsProvider? = ttsProviders[id]
}
