# v261212-6 变更记录 — MoE hybrid 架构识别补丁（LFM2.5 / Qwen4 铺路）

## 背景

评估在骁龙 8 Gen 3（SM8650）上端侧运行 MoE 模型时发现：llama.cpp v1.0.0 已原生支持
`lfm2moe`（LFM2.5-8B-A1B）、`bailingmoe2`（Ling-mini-2.0）、`qwen4exp`（Qwen4-35B-A3B）
等架构，但 App 的 native 层（`app/src/main/cpp/native_bridge.cpp`）有一套手工维护的
hybrid/non-transformer 架构白名单，**漏掉了这几个新架构字符串**，会导致：

1. `general.architecture = lfm2moe` 读出来后不匹配 `is_hybrid_arch` → FA 未被强制关闭
   → LFM2.5 这类混合（卷积+注意力）架构开 FA 有输出问号/崩溃风险（既有注释已明确记录）。
2. 文件名启发式把含 `lfm` 的模型一律判为 `mamba`，丢失架构语义。

## 改动（仅 native_bridge.cpp 3 处）

1. `name_hybrid` 文件名预检测：补 `lfm2moe`、`qwen4`（`lfm2` 子串本可覆盖，显式列出便于审阅）。
2. 文件名→架构启发式：`lfm` 不再一刀切判 `mamba`，改为 `lfm2moe` / `lfm2` 分别归类；
   补 `qwen4` → `qwen4exp`。
3. `is_hybrid_arch` 加载后判定：补 `lfm2moe`、`qwen4exp`，使其走与 `qwen35` 相同的
   稳定路径——FA 强制关、Vulkan/OpenCL 回退 CPU，而 **NPU（Hexagon）路径保留**
   （hybrid + NPU 是官方推荐，代码里已有 `!(is_hybrid_arch && npu_backend)` 例外）。

## 未做（明确边界）

- **未新增专家卸载调度**：llama.cpp 原生 mmap 换页 + router 在 CPU，已能跑"装得下"的小 MoE
  （如 LFM2.5 Q4_K_M ~4.5GB）；35B 级（Qwen4 Q4_K_M 21.9GB 常驻）仍需 expert-level offload，
  属下一阶段 native 工程。
- **未改 `bailingmoe2`**：Ling-mini-2.0 是标准 GLM-4-MoE，不属于 hybrid，
  加进白名单反而会被错误强制 CPU、关 FA，故刻意不列。
- device 分层策略（dense 层→NPU/GPU、router/expert 调度→CPU）是后续通用化方向，本版未动。

## 验证

- Kotlin 源码未改；本地 `:app:compileReleaseKotlin` 回归编译。
- native 改动由 CI 的 NDK 构建验证（本地无 llama.cpp 源码，无法独立编译 C++）。
- 实测待用户装包：装 LFM2.5-8B-A1B Q4_K_M，确认能加载、首 token 正常、无问号输出。
