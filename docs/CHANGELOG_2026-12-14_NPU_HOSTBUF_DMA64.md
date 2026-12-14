# v261212-9 · NPU mmap 崩溃第三轮修复（HOSTBUF=0 + DMA64=0）

## 背景

v6（无 env 调整）、v7（tensor_split 均分）、v8（MBUF=,256M）均在同一处崩溃：

```
SIGABRT / std::runtime_error: ggml-hex: fastrpc_mmap failed (see log for details)
backend=NPU，崩溃点在首次推理/prefill 的 buffer 映射
```

三次都只拿到 tombstone（Java tag `aibox.*`），**未拿到 native tag `AIBox-Native` 的
两行决定性错误详情**，因此前三轮均为基于源码的推断性修复。

## 本轮依据（llama.cpp v1.0.0 ggml-hexagon.cpp 源码事实）

1. `ggml-hexagon.cpp:480-487` — `ggml_hexagon_shared_buffer::mmap()` 中
   `fastrpc_mmap()` 失败时打印：
   ```
   ggml-hex: <session> buffer mapping failed : domain_id %d size %zu fd %d error 0x%08x
   ggml-hex: <session> possibly out of IOVA space, try --no-host
   ```
   源码原文明确提示解法是 `--no-host`。

2. `ggml-hexagon.cpp:93` `opt_hostbuf = true`（默认）；`:3563` `opt_hostbuf =
   str_hostbuf ? atoi(str_hostbuf) != 0 : opt_hostbuf`；`:3041`
   `get_host_buffer_type` 在 `!opt_hostbuf` 时返回 NULL。
   → 设 `GGML_HEXAGON_HOSTBUF=0` 即源码提示的 `--no-host`。

3. `ggml-hexagon.cpp:3512` `opt_dma64 = opt_arch > 79 && (!str_dma64 || atoi(str_dma64) != 0)`。
   荣耀 BVL-AN00 使用 v81/v85 skel，`opt_arch>79` 为真 → DMA64 默认开启。
   `:543` 非 pinned buffer 按 2MiB 对齐；`:1954` 权重 buffer 走
   `extended = opt_dma64 && is_weight`（`FASTRPC_MAP_FD_DELAYED_EXTENDED`）。
   → 2MiB 对齐正是 IOVA 空间碎片化/找不到连续空洞的直接来源。
   → 设 `GGML_HEXAGON_DMA64=0` 关闭之。

## 改动

`app/src/main/cpp/native_bridge.cpp` `apply_hexagon_session_env()`：在 early-return
之前无条件设置（单会话也生效）：

```
GGML_HEXAGON_MBUF    = ",256M"   （v8 保留：static 权重 buffer 上限压到 256MiB）
GGML_HEXAGON_HOSTBUF = "0"       （新增：源码提示的 --no-host）
GGML_HEXAGON_DMA64   = "0"       （新增：关闭 2MiB 对齐的 extended mmap）
```

诊断日志同步打印三个开关的值，便于下次日志直接确认是否生效。

v7 的 `tensor_split` 均分、设备枚举日志保留（叠加收益 + 诊断）。

## 验证

- Kotlin 回归编译通过；C++ 改动经 CI NDK 编译验证。
- CI Run #（见提交记录），hexagon hosted job success。

## 重要：测试前置条件与取证

1. **必须重启手机再测**：一次 mmap 失败会让 fastrpc 驱动进坏状态，不重启直接重试会连崩。
2. 若 v9 仍崩：必须取 native 日志，否则无法继续。取法：
   - App 内日志位于 `/storage/emulated/0/Android/data/com.aibox/files/aibox/logs/`，
     当期 `aibox-2026-12-14.log` 含 `AIBox-Native` tag 的 ggml-hexagon 输出，
     以及 `crashes/` 下的崩溃文件。
   - 或 `adb logcat -s AIBox-Native:V` 在复现崩溃时抓取。
   - 关键两行：`buffer mapping failed : domain_id ... size ... fd ... error 0x...`
     与 `possibly out of IOVA space, try --no-host`。
   拿到 `error 0x%08x` 和失败 buffer 的 `size` 后，才能区分 IOVA 耗尽 / 物理内存
   不足 / DMA 扩展映射失败，做确定性修复，不再猜。
