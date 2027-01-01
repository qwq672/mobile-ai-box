package com.aibox.domain.inference

import kotlinx.serialization.Serializable

/**
 * 推理参数全集。对应 UI 设置页的所有选项。
 *
 * @property backend 后端选择
 * @property nGpuLayers GPU/NPU 层数（仅 vulkan/npu/opencl 生效）
 * @property cpuThreads CPU 线程数，0 表示自动（按大核数）
 * @property antiRollback 防回退开关：true 时禁止 GPU/NPU 频率因热降档回到 CPU（保证速度但可能更烫）
 *                         false 时允许热感知降级到 CPU（默认，发烫治理）
 * @property physicalBatch 物理批处理大小（prompt 阶段）
 * @property batch         逻辑批处理大小（generation 阶段）
 * @property kvQuant       KV cache 量化级别："f16" / "q8_0" / "q4_0"
 * @property contextLength 上下文长度
 * @property temperature 采样温度
 * @property topK Top-K 采样
 * @property topP Top-P 采样
 * @property minP Min-P 采样：保留概率不低于 max_prob * minP 的候选，比 top_p 更保质量
 * @property repeatPenalty 重复惩罚
 * @property repeatLastN 重复惩罚的统计窗口（token 数）
 */
@Serializable
data class InferenceConfig(
    val backend: BackendType = BackendType.CPU,
    val nGpuLayers: Int = 0,
    val cpuThreads: Int = 0,            // 0 = 自动
    val antiRollback: Boolean = false,  // 默认 false（开启热降级）
    // 上游 ggml-hexagon 的 HMX / head-parallel FA 在 n_ubatch=1024 下 prefill 吞吐明显更高；
    // 大模型（>2.4GB，多 HTP 会话）在加载链会按体积收回到 <=512，避免单会话 IOVA 窗口吃紧。
    val physicalBatch: Int = 1024,
    val batch: Int = 4096,
    val kvQuant: String = "q8_0",
    val contextLength: Int = 4096,
    val temperature: Float = 0.8f,
    val topK: Int = 40,
    val topP: Float = 0.95f,
    /** Min-P 采样阈值；0 = 关闭。比单纯调 top_p 更不容易伤到事实性。 */
    val minP: Float = 0.05f,
    val repeatPenalty: Float = 1.1f,
    /** 重复惩罚窗口：管住段落级复读，但不要大到影响长文。 */
    val repeatLastN: Int = 256,
    /**
     * 是否强制开启 FlashAttention。
     *
     * 对 Transformer 与 HTP 上的 GDN/Qwen3.5 生效；Mamba/RWKV/SSM 等非 Transformer
     * 仍会被 native 强制关闭。开启后量化 KV（q8_0/q4_0）才可能真正生效，
     * 否则会被降级为 f16；若上下文初始化失败，native 会自动回退到 FA=false + F16 KV。
     */
    val forceFlashAttention: Boolean = false,
    /**
     * FlashAttention 总开关（加载时生效）。
     *
     * 与 [forceFlashAttention] 的区别：这里是“正常开启”，
     * 强制开关保留给需要覆盖后端默认判断的场景。native 侧二者取或。
     */
    val flashAttention: Boolean = true,
    /** GPU 后端是否使用 Vulkan（关闭则走 OpenCL）。 */
    val gpuUseVulkan: Boolean = true,
    /**
     * Hexagon 虚拟 NPU 会话模式："auto" / "manual" / "off"。
     * - auto：由加载链按模型体积自动决定会话数（见 HtpSessionMode.resolveSessionCount）
     * - manual：用 [npuSessionCount] 手动指定
     * - off：只用默认单会话
     */
    val npuSessionMode: String = "auto",
    /** 手动模式下的虚拟会话数（1-8）；auto 模式下由加载链覆盖。0 = 未指定。 */
    val npuSessionCount: Int = 0,
    // 注：autoLoadModel 字段已删除（G-settings-fix）
    // "模型预加载" 开关归 OptimizationSettings.preloadModel 统一管理
    // （开关式优化 → OptimizationSettings；本字段原属 V1 dead code 无消费方）
    val systemPrompt: String = "",
    /**
     * MoE 专家放置策略（仅 MoE 模型生效）：
     * - "auto"：自动判断——加速器卸载非专家 + 专家 CPU mmap；纯 CPU 能安全常驻内存则走 repack 内存模式，否则 mmap 流式
     * - "ram"：强制尝试纯内存 repack（装得下才用，不安全时自动退回 mmap 流式保护内存）
     * - "mmap"：强制零拷贝 mmap 流式（不额外复制专家进 malloc，内存占用最低）
     * - "hybrid"：优先多后端混合（加速器跑非专家，CPU 跑专家）
     */
    val moePolicy: String = "auto",
    /** MoE 热专家设备端缓存（MB），默认 0 关闭；非 0 时启用上游实验性 moe_cache（失败自动回退关闭） */
    val moeCacheMb: Int = 0,
    /** MoE 热缓存未命中交给 CPU 计算的比例（0~1），仅在 moeCacheMb>0 时生效 */
    val moeCacheCpuShare: Float = 0.0f,
    /** HTP DSP 真实性能档位：performance / balanced / powersave / auto（对应 GGML_HEXAGON_POWER_MODE） */
    val htpPowerMode: String = "performance"
) {
    /**
     * 计算实际使用的线程数。
     * - 用户显式设 > 0 时按用户值
     * - 用户设 0 (UI 显示「自动」) 时按大核数，但限制在 [2, 4]
     *   （大核通常 2-4 个，再多就是中核或小核，反而拖慢推理 + 发烫）
     */
    fun effectiveThreads(bigCores: Int): Int = if (cpuThreads <= 0) bigCores.coerceIn(2, 6) else cpuThreads.coerceIn(1, 16)
}
