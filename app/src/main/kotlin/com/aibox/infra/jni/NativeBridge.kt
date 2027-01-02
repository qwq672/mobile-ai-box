package com.aibox.infra.jni

import java.nio.ByteBuffer

/**
 * JNI 桥。所有 native 调用都集中在这里，便于管理符号。
 *
 * 对应 C++ 侧 native_bridge.cpp。每个方法都映射到一个 extern "C" 函数。
 *
 * 命名约定：
 * - llama*     : llama.cpp 推理相关
 * - memoryPool* : 内存池相关
 * - vulkanAvailable / npuAvailable / openclAvailable : 后端探测
 */
class NativeBridge {

    init {
        System.loadLibrary("aibox")
    }

    // -------- 后端可用性 --------
    external fun vulkanAvailable(): Boolean
    /** 仅检查 FastRPC 设备节点，不触发 hexagon backend 加载（避免过早固化 HTP 会话 env）。 */
    external fun fastRpcAvailable(): Boolean
    external fun npuAvailable(): Boolean
    /** APK 的 nativeLibraryDir，供 ggml 按路径加载 libggml-*.so */
    external fun setBackendSearchPath(dir: String)
    /**
     * 探测 NPU 类型。
     * 返回值:
     *  - "qcom_htp":         高通 Hexagon HTP(libQnnHtp.so + libhexagon_nn_skel.so)
     *  - "mediatek_apu":     联发科 APU(libneuron_adapter.so)
     *  - "samsung_exynos":   三星 Exynos NPU(libeden_nn.so)
     *  - "unknown":          找到 .so 但不识别类型
     *  - "":                 无 NPU 或编译时未启用(POCKET_NPU 未定义)
     */
    external fun npuType(): String
    external fun openclAvailable(): Boolean
    external fun nativeVersion(): String

    /** 最近一次原生加载/解码失败的原因；空串表示无错误。用于设置页诊断。 */
    external fun nativeLastError(): String

    // -------- 模型加载 --------
    external fun llamaLoad(
        modelPath: String,
        backend: String,
        nGpuLayers: Int,
        threads: Int,
        physicalBatch: Int,
        batch: Int,
        contextLength: Int,
        kvQuant: String,
        forceFa: Boolean = false,
        /** MoE 策略："auto"（自动按容量/后端选）、"ram"（纯内存 repack）、"mmap"（纯 mmap 流式）、"hybrid"（加速器非专家+CPU专家） */
        moePolicy: String = "auto",
        /** MoE 热专家缓存（MB），仅在加速器+专家在 host 时生效；默认 0 关闭保稳 */
        moeCacheMb: Int = 0,
        /** MoE 缓存未命中中交给 CPU 计算的份额（0~1），0 表示全部上传加速器 */
        moeCacheCpuShare: Float = 0.0f
    ): Boolean

    external fun llamaUnload()

    // ---- 多模态投影器（mmproj / libmtmd）----
    /**
     * 加载视觉组件（mmproj）。必须在模型加载成功之后调用。
     * preferGpu=true 优先 Vulkan 视觉编码，失败自动回退 CPU。
     */
    external fun mmprojLoad(path: String, preferGpu: Boolean): Boolean
    external fun mmprojUnload()
    external fun mmprojReady(): Boolean
    external fun mmprojSupportsVision(): Boolean

    /**
     * 预编码图片到视觉 embedding 缓存（只跑视觉塔，不改动 LLM KV）。
     * 在用户选图后后台调用，正式问答时命中缓存免编码。返回本次新编码成功的图片数量。
     */
    external fun llamaPreencodeImages(paths: Array<String>): Int

    /** 本地工具协议模式：开启 <tool_call> 块内免重复惩罚采样，并在 </tool_call> 后立即停止本轮。 */
    external fun llamaSetToolMode(enabled: Boolean)
    external fun llamaToolStyle(): Int

    external fun llamaSetSampler(
        temperature: Float,
        topK: Int,
        topP: Float,
        repeatPenalty: Float,
        minP: Float,
        repeatLastN: Int
    )

    /**
     * 流式补全。token 通过 [tokenCallback] 回调到 JVM（已是字符串），
     * 完成时调用 [stopCallback] 传入 stop reason。
     *
     * 注意：使用专用 Java interface（不带 generic）而不是 Kotlin (String)->Unit，
     * 因为 C++ 端 FindClass/GetMethodID 在 Kotlin Function1.invoke 上经常失败。
     */
    external fun llamaCompletion(
        prompt: String,
        tokenCallback: StringCallback,
        stopCallback: StringCallback
    )

    /**
     * 流式补全（chat template 版）。
     * 把对话历史以消息数组形式传给 native，native 端用模型内置 chat template 格式化。
     * 这比 llamaCompletion 的 String prompt 更可靠 —— 避免简化模板与模型不匹配。
     *
     * @param messages 消息数组，每条: role + content。role: "system" / "user" / "assistant"
     * @param thinkingMode true 时在 system message 末尾加 "/think"（Qwen3 支持）
     * @param tokenCallback 每生成一个 token 调用一次
     * @param stopCallback 完成时调用，传入 stop reason
     */
    external fun llamaCompletionChat(
        messages: Array<ChatMsg>,
        thinkingMode: Boolean,
        tokenCallback: StringCallback,
        stopCallback: StringCallback
    )

    /** 增强版 chat 补全：支持把原生 tools JSON 交给模型自带 Jinja 模板渲染、原生 role=tool 回填与按会话隔离 KV。 */
    external fun llamaCompletionChatEx(
        messages: Array<ChatMsg>,
        thinkingMode: Boolean,
        toolsJson: String,
        reasoningEffort: String,
        chatSessionId: Long,
        tokenCallback: StringCallback,
        stopCallback: StringCallback
    )

    /** 查询当前已加载模型模板的 Jinja/tools 支持情况：{"native_jinja":bool,"supports_tools":bool,"supports_tool_calls":bool} */
    external fun llamaChatTemplateInfo(): String

    /**
     * 一条 chat 消息（给 llamaCompletionChat 用）。
     *
     * [images] 为图片本地路径 / URI 列表，仅云端多模态使用；本地 C++ 端只读 role/content。
     */
    data class ChatMsg(
        val role: String,
        val content: String,
        val images: List<String> = emptyList(),
        val toolCallsJson: String = "",
        val toolCallId: String = ""
    )

    external fun llamaInterrupt()

    /**
     * 设置高通 HTP skel 搜索目录（ADSP_LIBRARY_PATH）。
     * 必须在第一次 llamaLoad / backend init 之前调用；非 Hexagon 构建调用无副作用。
     */
    external fun setAdspLibraryPath(dir: String)

    /**
     * 设置 Hexagon 虚拟 NPU 会话数（多会话层切分，突破单 NPU 3.5GB 窗口）。
     * 必须在 backend 枚举 HTP 设备之前调用（setAdspLibraryPath 之后、llamaLoad 之前）。
     *
     * @param mode  "auto" / "manual" / "off"；off 或 count<=1 走默认单会话
     * @param count 虚拟会话数 1-8（由调用方按模型体积/手动设定算好）
     */
    external fun setHexagonNpuSessions(mode: String, count: Int)

    /**
     * 设置 Hexagon HTP 真实 DSP 电源档位（写入 GGML_HEXAGON_POWER_MODE）。
     * 必须在加载 hexagon 后端之前调用；非 Hexagon 设备调用无副作用。
     */
    external fun setHexagonPowerMode(mode: String)

    // -------- 状态查询 --------
    /** 实际生效的 KV 量化（请求 q8_0 但未开 FA 时 K 用 q8_0、V 保持 f16 或回退 f16）。 */
    external fun llamaEffectiveKv(): String
    external fun llamaEffectiveFlashAttn(): Boolean
    external fun llamaEffectiveThreads(): Int
    external fun llamaEffectiveMoeMode(): String
    external fun llamaTokensPerSecond(): Float
    external fun llamaPrefillTokensPerSecond(): Float
    /** 最近一次 completion 的精确统计 JSON（真实 token 数与分项耗时，基准测试用）。 */
    external fun llamaLastCompletionStatsJson(): String
    /** 清空 KV / recurrent 状态，基准测试每次 rep 前调用以保证全量 prefill。 */
    external fun llamaClearKv()
    external fun llamaSetMaxGenTokens(n: Int)
    external fun llamaContextUsed(): Int
    external fun llamaContextMax(): Int

    // -------- 内存池 --------
    external fun memoryPoolWarmup(kvBytes: Long, computeBytes: Long)
    external fun memoryPoolRelease()
    external fun memoryPoolShrinkIdle(idleMs: Long, keepTokens: Int)
    external fun memoryPoolPeakMb(): Long

    /**
     * 借一片 DirectByteBuffer（池化复用）。
     * 调用方使用完必须 [returnDirectBuffer] 归还。
     */
    external fun borrowDirectBuffer(byteSize: Int): ByteBuffer
    external fun returnDirectBuffer(buf: ByteBuffer)

    // -------- 热感知 --------
    external fun thermalPercent(): Int

    companion object {
        @Volatile private var logHandler: ((Int, String, String) -> Unit)? = null

        /** 由 native 侧通过 JNI 调用，把日志传到 Kotlin LogSystem（handler 在 AIBoxApp 中注册为 LogSystem.log）。 */
        @JvmStatic
        fun onNativeLog(level: Int, tag: String, msg: String) {
            logHandler?.invoke(level, tag, msg)
        }

        /** 由 AIBoxApp 注册实际写入文件的 handler。 */
        fun setLogHandler(h: ((Int, String, String) -> Unit)?) {
            logHandler = h
        }
    }
}

/**
 * 单字符串参数回调。Java interface，无 generic，C++ 端 GetMethodID 100% 可靠。
 * 用法：`object : StringCallback { override fun onValue(v: String) { ... } }`
 */
interface StringCallback {
    fun onValue(value: String)
}

