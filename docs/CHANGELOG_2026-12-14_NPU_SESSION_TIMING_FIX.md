# v261212-10 · NPU fastrpc_mmap 崩溃——确定性根因修复（会话 env 时序）

## 结论先行

v6/v7/v8/v9 连续四版失败的真因**不是** IOVA 对齐空洞、不是 tensor_split、不是
MBUF/HOSTBUF/DMA64 参数——而是**会话 env 设置时机晚于 hexagon registry 初始化**，
导致多会话从未生效，4626MiB 权重全压 HTP0:0 单会话，首次 prefill 的 988MiB
buffer 映射被 DSP 拒绝（EPERM 0x1）→ SIGABRT。

本版拿到用户完整日志后定位，属于确定性修复，不再是基于源码的推断。

## 决定性证据（logs/aibox-2026-12-14.log）

三次崩溃（12:20 / 12:22 / 18:34，覆盖 v8 与 v9）的 mmap 失败行完全一致：

```
E/AIBox-ggml: ggml-hex: HTP0 buffer mapping failed : domain_id 3 size 1036050432 fd <varies> error 0x00000001
E/AIBox-ggml: ggml-hex: HTP0 possibly out of IOVA space, try --no-host
```

- `size 1036050432` = **988.05 MiB，固定值**（非随机内存碎片）
- `error 0x00000001` = **EPERM**（不是 ENOMEM 0xC；源码那句 "possibly out of IOVA" 是误导性通用提示）
- `domain=cdsp:3` → HTP0:0

关键时序（18:33:41，v9）：

```
18:33:41.074 JNI_OnLoad
18:33:41.135 ggml-hex: Loading driver libcdsprpc.so
18:33:41.146 ggml-hex: allocating new registry : ndev 1      ← 只注册 1 个设备
18:33:41.148 npuAvailable: fastrpc=1 htp=1
18:33:50.360 apply_hexagon_session_env: mode=manual count=3  ← env 这时才设，太晚
18:33:50.360 setHexagonNpuSessions: ... applied to env; 若 hexagon 已加载则下次启动生效
18:34:07.534 sched_reserve: graph nodes=1293 splits=1        ← 实际只有 1 个 split
18:34:16.881 buffer mapping failed size 988MiB error 0x1
```

- `load_tensors: offloaded 25/25 layers to GPU`，`layer N assigned to device HTP0`
  → 全部层压在单个 HTP0，多会话层切分从未发生。
- `HTP0 model buffer size = 4626.06 MiB` → 单会话需要装下 4.5GiB 权重。

## 根因（代码级）

`ggml-hexagon` 在 registry 构造时读取 `GGML_HEXAGON_NDEV` / `GGML_HEXAGON_DEVICES`
并**立即固化设备列表**，之后 `setenv` 无效。

`npuAvailable()` 里的探测路径调用 `retry_hexagon_registration()`，它直接执行
`ggml_backend_hexagon_reg()` 构造 registry——**绕过了 `load_backend_lib("hexagon")`，
而只有后者内部才调用 `apply_hexagon_session_env()`**。所以首次注册时 env 未设，
`ndev` 恒为 1；Kotlin 在加载模型时（18:33:50）才 `setHexagonNpuSessions`，对已注册的
registry 无效。三会话从未生效 → 单会话 988MiB buffer mmap EPERM → 崩溃。

## 改动

`app/src/main/cpp/native_bridge.cpp`：

1. `retry_hexagon_registration()`：`ggml_backend_hexagon_reg()` **之前**调用
   `apply_hexagon_session_env()`，让首次注册即 `ndev=3`。
2. `JNI_OnLoad()` 末尾（log callback 就绪后、任何 npuAvailable/llamaLoad 之前）也调用
   一次 `apply_hexagon_session_env()`，兜底覆盖任何静态注册路径。

保留 v7/v8/v9 的 tensor_split 均分、MBUF=,256M、HOSTBUF=0、DMA64=0 及诊断日志
（首次注册 ndev=3 后，这些叠加参数与多会话一起生效，无害）。

## 验证

- Kotlin 回归编译通过；C++ 改动经 CI NDK 编译验证。
- 关键验证点：下次日志应出现 **两次** `apply_hexagon_session_env`（JNI_OnLoad + 探测），
  且 `ggml-hex: allocating new registry : ndev 3`（不再是 ndev 1），
  `sched_reserve: splits = 3`（不再是 1）。看到这两处即证明修复生效。

## 测试前置

- 先重启手机再装（一次 mmap 失败会让 fastrpc 驱动进坏状态，不重启会连崩）。
- 若仍崩，日志仍在 `/storage/emulated/0/Android/data/com.aibox/files/aibox/logs/`，
  关键看 ndev 与 splits 两个数字。
