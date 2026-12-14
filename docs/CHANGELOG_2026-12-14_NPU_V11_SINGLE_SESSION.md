# v261212-11 — NPU：修复 v10 的 NPU 丢失回归，回到单会话 + 提前生效的 MBUF 切块

日期：2026-12-14
基线：v261212-10 (`03590d5`)

## 结论先行

v10 把"能走 NPU 但崩"改成了"根本走不了 NPU"——这是回归，本版撤销。
v11 做两件事：

1. **撤销 v10 的多会话提前注册**：`apply_hexagon_session_env()` 强制单会话（不设
   `GGML_HEXAGON_DEVICES/NDEV/OPPOLL`），让 hexagon registry 首次注册用默认 `ndev=1`，
   NPU 恢复可用。
2. **保留并修正 env 生效时序**：仍在 `JNI_OnLoad` 末尾、`retry_hexagon_registration()`、
   `load_backend_lib("hexagon")`、`setHexagonNpuSessions()` 四处 `apply`，保证
   `GGML_HEXAGON_MBUF=",256M"` 在 registry 固化**之前**写入，真正把 988MiB 权重块切小。

## 证据链（来自 user 提供的 12-14 完整日志 + v1.0.0 源码）

### 1. 崩溃的本质（12:20 / 12:22 / 18:34 三次完全相同）

```
ggml-hex: HTP0 buffer mapping failed : domain_id 3 size 1036050432 fd <变> error 0x00000001
```

- `size 1036050432` = 988.05 MiB，固定值，每次 fd 不同。
- `error 0x1` = EPERM，**不是 ENOMEM(0xC)**——不是"IOVA 空间耗尽"那么简单；
  源码那句 `possibly out of IOVA space` 是通用提示，误导了 v6~v9。
- 首次 prefill（`prompt eval chunk i=0/1972`）触发，即 compute/static buffer 映射阶段。

### 2. 988MiB 是什么 buffer（源码核实）

| 源码位置 | 事实 |
|---|---|
| `ggml-hexagon.cpp:132` | `opt_mbuf_static = 1GiB`，static(权重/KV) buffer 单块上限 |
| `:1008` | `max_size = opt_mbuf_static`，`alloc_buffer_n_plan()` 据此把权重切块 |
| `:3555` | `GGML_HEXAGON_MBUF` 第 2 段（static）解析进 `opt_mbuf_static` |

LFM2.5-8B-A1B-Q4_0 权重 4626 MiB ÷ 1GiB ≈ 5 块，其中一块正好 988MiB（1GiB 减去
对齐/共享内存开销）。这就是单块 mmap 被 DSP 拒绝的对象。`MBUF=,256M`（前导逗号= dyn
保持默认，static 改 256M）会把它切成 ≤256MiB，绕开该拒绝。

### 3. 为什么 v8/v9 的 MBUF 没生效（时序）

```
18:33:41  ggml: allocating new registry : ndev 1     ← hexagon 已固化 env
18:33:50  apply_hexagon_session_env: ... MBUF=,256M  ← 太晚，registry 早已读走 env
```

apply 发生在 registry 首次注册**之后**，MBUF/HOSTBUF/DMA64 全部没被读到。

### 4. v10 为什么没走 NPU（回归）

v10 把 apply 提前，并把默认会话数 `ndev=3` + `DEVICES=HTP0:0,1,2` 也在首次注册前设好。
源码 `ggml-hexagon.cpp:3114` registry 构造会按 ndev 一次创建 3 个 HTP 会话；在这台
荣耀 BVL-AN00（v75 skel，实际只给 1 个 cdsp domain）上多会话注册失败 →
`npuAvailable()` 探测不到 HTP → 回退链跳过 NPU → 落到 Vulkan → `lfm2moe` 是 hybrid
架构被 native 强制 Vulkan→CPU（`:831-837`，有意保护）。用户确认 UI 选的是 NPU，
日志却显示 `backend=vulkan` 并 `fallback to cpu`，与此完全吻合。

## 修复内容（app/src/main/cpp/native_bridge.cpp）

- `apply_hexagon_session_env()`：删除多会话 `DEVICES/NDEV/OPPOLL` 设置分支，改为
  `unsetenv` 三者（默认单会话）；保留 `MBUF=,256M` / `HOSTBUF=0` / `DMA64=0` 无条件设置。
- 日志改为 `v11 forced single-session ...`，可直接从日志确认。
- 更新 `retry_hexagon_registration()` / `JNI_OnLoad()` 注释，去掉过时的 ndev=3 描述。
- 四处 apply 调用点不变（JNI_OnLoad 最早、retry、load_backend_lib、JNI 配置入口）。

## 验证要点

1. 装前**重启手机**（fastrpc 驱动崩过会进坏状态，不重启会连崩）。
2. 日志确认三件事：
   - `apply_hexagon_session_env: v11 forced single-session ... MBUF=,256M`（env 生效）
   - `ggml: allocating new registry : ndev 1`（单会话注册成功）
   - `loaded via npu` / `backend=npu`（NPU 没被跳过）
3. 预期：不再出现 `size 1036050432 ... error 0x00000001`。

## 若仍失败

若单会话 + MBUF=256M 仍崩，且 `error 0x1` 不变，则 EPERM 与 buffer 大小无关，
指向 DSP 侧权限/会话状态（非 native 可调参数范畴），需换更小模型或等上游修复，
不再继续盲目加 env。
