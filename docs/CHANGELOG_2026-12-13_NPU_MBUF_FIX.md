# 2026-12-13 变更：v8 — 用 GGML_HEXAGON_MBUF 修复 fastrpc_mmap（v7 修复失败后的正解）

## 背景

- v6（首个带 hexagon 的包）：加载 LFM2.5 崩溃 `ggml-hex: fastrpc_mmap failed` / SIGABRT。
- v7（加 tensor_split 均分 + 设备枚举日志）：用户 21:35 真机实测**仍崩**，同样错误。
  → 证明 tensor_split 不是根因，只是间接手段。

## 关键纠错

上一轮 WebFetch 摘要称 v1.0.0 "不读 GGML_HEXAGON_MBUF"，**这是错的**——它只看了文件开头。
直接拉取 `ggml-hexagon.cpp` 源码核实：

- 第 3480 行：`getenv("GGML_HEXAGON_MBUF")` ✅ 存在
- 第 3544-3556 行：解析 `dyn,static,total` 三段，第三段前两段分别覆盖
  `opt_mbuf_dyn`(默认512M) / `opt_mbuf_static`(默认**1GiB**)
- 第 941 行：`parse_size` 支持 `M` 后缀，`256M` = 256MiB
- 第 3479 行：`GGML_HEXAGON_VMEM` 同样读取（本次不动）

## 根因（与实测一致）

每个 HTP session 的 IOMMU IOVA 约 3GiB；`opt_mbuf_static=1GiB` 使权重 buffer 按 1GiB
对齐摆放，几个大 buffer + KV + compute 挤满地址空间 → `iommu_dma_map_sg` 返回 -ENOMEM
→ FastRPC mmap 失败 → native abort。崩溃发生在 graph reserve（首次 prefill），
所以加载阶段的 try/catch 拦不住。

## 本轮改动（v8）

1. **`apply_hexagon_session_env()` 无条件设置 `GGML_HEXAGON_MBUF=",256M"`**：
   权重/KV static buffer 上限从 1GiB 压到 256MiB，让 256MiB 对齐有 12 个槽、
   不留 1GiB 对齐空洞——这是上游实测验证有效的核心解法[^1]。
   - 放在 early-return **之前**，单会话/off 模式也生效（MBUF 对单会话同样重要）。
   - 时序：`load_backend_lib("hexagon")` 入口与 JNI 会话设置都会调用，
     早于 backend 固化 env。
2. 保留 v7 的 tensor_split 均分与设备枚举日志（叠加收益 + 诊断能力）。
3. 版本升至 v261212-8。

## 测试前置（必须）

- **先重启手机**：一次 mmap 失败会让 fastrpc 驱动进入坏状态，连续重试会连崩甚至内核 oops[^1]。
- 真机日志应出现：`apply_hexagon_session_env: ... MBUF=,256M`。
- 若仍崩：说明是物理超限而非映射空洞（参考此前 Ling-3.0-tiny 首次 prefill 穿窗），
  需要 expert-level offload，不是调参能解决。

[^1]: [x1e-npu: The memory limit of an NPU session（MBUF=,256M 解法与实测）](https://github.com/armbrusl/x1e-npu/blob/master/docs/memory-limit.md)
