# 2026-12-13 变更：所有 APK 必须带 ggml-hexagon

## 问题（用户指出）

此前 v1–v6 的所有 APK 都走 CI 的普通 `build` job（`.github/workflows/build-apk.yml`），
该 job 不带 `-Paibox.npu=true`，因此产出的包**不含 ggml-hexagon backend / HTP skel**。
在此类包上讨论 NPU 路径、虚拟会话、hybrid 架构识别、Q4_0 量化都是空谈——没有 backend 自然没有 NPU 推理。

## 本轮改动

1. **CI 普通 build job 关闭**（`if: false`）：禁止再产出不带 hexagon 的 APK。
2. **hosted NPU job 接管 main push**：`build-npu-hosted` 的触发条件加入 `refs/heads/main`，
   走 `ghcr.io/snapdragon-toolchain/arm64-android:v0.8` 容器（GitHub 托管，不依赖自托管 runner），
   带 `-Paibox.npu=true` 编译，并把 `htp-v73/v75/v79/v81/v85` skel 收进 `assets/hexagon/`，
   最终 APK 内含 `assets/hexagon/libggml-htp-v*.so`。
3. 触发一次 hosted NPU 构建验证链路（run 49110463757，基于 commit dcae7428）。

## 约束

- 本仓库的 Hexagon 构建依赖公开容器镜像 `ghcr.io/snapdragon-toolchain/arm64-android:v0.8`，
  无需自托管 runner；若该镜像不可用，则只能退回 `build_npu` 自托管 job（需 `HEXAGON_SDK_ROOT`）。
- 从本轮起所有交付 APK 必须能 `unzip -l | grep assets/hexagon/libggml-htp-v` 命中，否则视为无效包。
