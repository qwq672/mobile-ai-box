# v261212-12 — NPU：恢复多会话 + 显式 tensor_split（跑 4.5GiB 大模型的唯一路径）

日期：2026-12-14
基线：v261212-11 (`7a3478eb`)

## 结论先行

v11 三个修复目标全部达成，但仍崩——这**证明单会话路径根本装不下这个模型**。v12 撤销
v11 的"强制单会话"，恢复多会话 + 显式 tensor_split。这是权威资料（含内核 kprobe 实证）
给出的、跑 >3.5GiB 模型的唯一可行路径。

## v11 日志的决定性证据（20:39~20:41）

| 验证项 | v11 结果 |
|---|---|
| MBUF 提前生效 | ✅ `v11 forced single-session ... MBUF=,256M` |
| 单会话注册 | ✅ `allocating new registry : ndev 1` |
| NPU 没被跳过 | ✅ `loaded via npu` / `backend=npu` / `arch_backend=npu` |
| 失败 buffer | `size 207929344`（198MiB），`error 0x1`，`domain_id 3` |

关键对比与推论：
- v9 失败块 988MiB → v11 失败块 198MiB：**MBUF=,256M 确实生效了**（大块被切小）。
- 但 `error 0x1` 不变、仍在 prefill 首帧崩：`MBUF` 只减少对齐浪费，**不能突破单会话
  的地址空间总量上限**。
- v11 日志：`op batching vmem 3347161088`（约 3.1GiB），`HTP0 model buffer 4626 MiB`
  + `compute 306 MiB` + `KV 48 MiB` ≈ 4.8GiB，是单会话 3GiB 可用 IOVA 的 1.5 倍。

## 根因（权威资料，纠正前六版误判）

来源：`docs/backend/snapdragon/developer.md`、`armbrusl/x1e-npu/docs/memory-limit.md`
（带内核 kprobe 实测）、llama.cpp issue #33277。

1. **`error 0x1` 就是 IOVA 耗尽**。内核 `iommu_dma_map_sg` 返回 `-12`(ENOMEM)，
   fastrpc 层封装为 0x1。源码 `possibly out of IOVA space` 一直是对的；此前因为
   "0x1≠0xC" 否定它，是误判。
2. **每个 HTP session 是独立 SMMU context bank**，32-bit DMA mask，实际约 3GiB IOVA 可用。
   权重按 2 的幂对齐摆放，几个大 buffer 挤满后无连续空洞 → mmap 失败。
3. **3GiB 单会话装不下 4.5GiB 模型**——这是物理上限，调 env 无解。
4. **正解 = 多个虚拟会话 + 显式 tensor_split**：
   - `GGML_HEXAGON_DEVICES=HTP0:0,HTP0:1,HTP0:2`，每会话独立地址空间；
   - 必须显式 tensor_split，否则会话报"0 MiB free"，llama.cpp 把整个模型压到第一个会话；
   - `MBUF=,256M` 叠加优化（256MiB 对齐，3GiB 内 12 槽不浪费）。
5. **崩溃后必须重启 DSP/整机**：失败的 mmap 让 fastrpc 驱动进坏状态，不重启会连崩
   （v11 日志 20:40:21 与 20:41:04 隔 43 秒连崩即此）。

## 关于 v10 的误判纠正

v10 日志里 `backend=vulkan` + `arch 'lfm2moe' incompatible with vulkan backend, fallback to cpu`
曾被我判为"ndev=3 导致 NPU 注册失败"。重读确认：那是 **UI 手动选了 Vulkan**，触发 native
对 hybrid 模型的保护（Vulkan→CPU），与 ndev=3 无关。据此在 v11 撤销多会话是错误决定，本版纠正。

## 修复内容（app/src/main/cpp/native_bridge.cpp）

- `apply_hexagon_session_env()`：恢复多会话分支——按 `g_hex_session_mode/count`
  设置 `GGML_HEXAGON_DEVICES=HTP0:0,...` + `GGML_HEXAGON_NDEV` + `GGML_HEXAGON_OPPOLL`；
  无条件保留 `MBUF=,256M` / `HOSTBUF=0` / `DMA64=0`（early return 之前）。
- 四处 apply 调用点不变（JNI_OnLoad 最早、retry、load_backend_lib、JNI 配置入口），
  保证多会话 + MBUF 在 registry 首次注册前就位。
- `llamaLoad` 的 NPU 路径保留：收集所有 HTP 设备 + 按设备数均分 `tensor_split`
  （即资料要求的显式 split）。
- 更新 retry / JNI_OnLoad 注释，去掉过时的"强制单会话"描述。

## 验证要点（必须严格执行）

1. **每次测试前重启手机**（fastrpc 坏状态只能靠重启 DSP/整机清除；这台 Android 设备
   无法直接 `echo stop/start > remoteproc`，只能整机重启）。
2. 日志确认四件事：
   - `apply_hexagon_session_env: v12 mode=... count=3 ... HTP0:0,HTP0:1,HTP0:2`（多会话生效）
   - `allocating new registry : ndev 3`（registry 按 3 会话注册）
   - `llamaLoad: NPU 3 session(s), tensor_split=0.333 each` 且 `-> 3 device(s)`（显式 split 生效）
   - `sched_reserve: ... splits = 3`（模型真被分到 3 个会话）
3. 预期：不再出现 `error 0x00000001` / `fastrpc_mmap failed`。

## 若仍失败

若 `ndev 3` + `splits = 3` 都成立仍崩，说明这台 v75 SKU 的多会话注册或 IOVA 布局另有
限制，则调参到此为止——改用 ≤3GiB 的小模型（如 3B Q4_0，权威资料确认单会话可稳定跑），
不再继续盲目加 env。
