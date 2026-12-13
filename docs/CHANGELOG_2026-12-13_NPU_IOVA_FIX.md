# 2026-12-13 变更：修复 NPU fastrpc_mmap 崩溃（IOVA 耗尽）

## 现象（用户真机实测）

首个带 ggml-hexagon 的包（v261212-6 HEXAGON）在 HONOR BVL-AN00（SM8650）加载 LFM2.5 时崩溃：

```
terminating due to uncaught exception of type std::runtime_error:
ggml-hex: fastrpc_mmap failed (see log for details)
SIGABRT / CRASH_NATIVE
W/aibox.inference.gpu: 上一次推理未正常结束（进程在推理中消失），backend=NPU
```

模型加载成功、崩在首次 prefill 的 buffer 分配（`llama_model_load_from_file` 已有 try/catch，
异常发生在 graph reserve 阶段）。

## 根因

不是 skel 缺失、不是 unsigned PD，而是 **IOMMU IOVA 耗尽**：

- 每个 HTP 虚拟 session 对应一个 SMMU context bank，32 位 DMA mask，实际可用约 3GB IOVA；
- llama.cpp 的 hexagon 后端把权重放进最大 1GB 的 buffer，按 2 的幂对齐摆放；
- 多个大 buffer + KV cache + compute buffer 挤满地址空间，最后一个大 buffer 找不到对齐空洞 →
  `iommu_dma_map_sg` 返回 -ENOMEM → FastRPC mmap 失败 → native abort[^1]。
- v1.0.0 的 ggml-hexagon **不读 `GGML_HEXAGON_MBUF` / `GGML_HEXAGON_VMEM` 环境变量**
  （`opt_mbuf_static=1GiB` 写死），所以上游那套 MBUF 解法在本版本用不了。

## 本轮改动（native_bridge.cpp）

1. **显式均分 `mp.tensor_split`**：NPU 多会话时按会话数均分比例。llama.cpp 的
   `all_zero` 分支原本按设备 free memory 分配，而 HTP 虚拟会话常报 0 free →
   splits 异常、层压到第一个会话。显式比例让 `all_zero=false`，直接使用均分值，
   每会话权重减到 1/N，给 prefill buffer 留出 IOVA 空间。
2. **增强设备枚举日志**：逐个打印每个 HTP 设备名 + free/total 内存，
   便于确认"设了多会话实际只有 1 个设备"的问题是否复现。
3. 版本升至 v261212-7。

## 边界与后续

- 若均分后仍崩，说明是**物理内存超限**而非映射空洞（参考此前 Ling-3.0-tiny 首次
  prefill 穿窗），需要 expert-level offload，不是调参能解决。
- 崩溃会让 fastrpc 驱动进入坏状态，**用户测试前需重启手机**；连续重试可能软重启。
- 真机验证点：日志里应出现 `NPU 3 session(s), tensor_split=0.333 each` 和多个
  `HTP device[i]=...`。

[^1]: [x1e-npu: The memory limit of an NPU session](https://github.com/armbrusl/x1e-npu/blob/master/docs/memory-limit.md)
