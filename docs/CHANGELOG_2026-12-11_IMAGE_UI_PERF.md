# 变更记录 2026-12-11 · 搜图/看图链路完善 + UI 设计 + 可验证优化

## 背景
按用户"结合中途看图、完善搜图、优化、UI 设计一起做"的指令，分三批落地：
- 批次 A：完善搜图 + 中途看图链路（纯软件、可 CI）
- 批次 B：UI 设计（设置页重构 + 交互形态统一为底部面板）
- 批次 C：无需真机的优化（Vulkan pipeline cache / nGpuLayers 自适应）

## 基线
远端 main = v261208-4（2dd57292）。本地 working tree 与之对应，已备份至沙箱 artifact 目录。

## 批次 A · 搜图 + 看图
- `ImageSearchTool`：query 归一化（问句→关键词）、相关性过滤（词命中 title/snippet）、
  权威图源适配器注册表（GitHub docs/官方仓库直取）、LoremFlickr 随机图禁入正文。
- `ImageStore`：下载后 magic bytes + 完整解码校验，防 HTTP 200 截断裂图。
- `CloudChatService`：工具图注入改用独立标记（不伪装 user role）、imageCredits 带给模型、
  按 URL hash 去重、vision 能力探测降级。
- `ToolPartRow`：有图时工具行默认展开；看图引导提示词独立默认开。

## 批次 B · UI
- `SettingsScreen`：砍常驻搜索框+chip，二级目录（外观/对话/设备与性能/开发者/关于），
  说明文字一行化，修 max_tokens 竖排数字、卡套卡、关于页留白与过时版本号。
- 交互统一：虚线词释义、choices 自定义输入走同款 ModalBottomSheet + SheetActionRow。

## 批次 C · 优化（可 CI 部分）
- Vulkan pipeline cache 落盘、nGpuLayers 自适应、batch/ubatch 自适应。
- 不做（需真机/拍板）：llama.cpp v1.1.1 升级、Hexagon skel 重编、NPU 统一出包。

## 边界
不碰蓝强调色；不动并行开发者的 infra/plugin 边界；需真机验证的 NPU/NPU 统一包仅列入计划。

---

## 追加：hosted NPU 构建链路实测与修复（2026-12-11 晚）

**背景**：用户要求默认出带 Hexagon 的 APK。核实发现普通包 `AIBOX_NPU=OFF` → `assets/hexagon/` 为空 → `isBackendAvailable(NPU)=false`，选了 NPU 也会被跳过。fallback 链里 NPU 已排第一，只要把 skel 打进包即可零设置走 NPU。但 hosted NPU 路径在本仓库历史 60+ 次 run 中从未跑通过。

**实测过程**（workflow_dispatch `build_npu_hosted=true`）：
- run 48802434169：Build native (host) 失败——hosted job 装 JDK 21，项目全部模块 `sourceCompatibility=VERSION_17`，Gradle toolchain 找不到 JDK 17。
- 修复 #1（commit 216ed62）：JDK 21→17 + 硬编码路径。run 48803719990 仍失败——容器 apt 源（Ubuntu 26.04）无 `openjdk-17-jdk-headless` 包（`E: Unable to locate package`）。
- 修复 #2（commit 7190176）：改用 `actions/setup-java@v4` 装 Temurin 17（与普通构建 job 一致），apt 只装其它构建工具。run 48804481087 全部 16 步 success（含 Build HTP skels / Collect skels / Verify APK）——本仓库历史首次跑通 hosted NPU 构建。产物 aibox-hexagon-hosted-206.apk，内含 5 套 libggml-htp-v{73,75,79,81,85}.so + libggml-hexagon.so，版本 v261209-1。

**关键结论（不盲改默认）**：
- NPU 只对高通骁龙 + FastRPC 设备生效，非高通设备带 skel 纯增大 APK（v73/v75/v79/v81/v85 五套）。
- "NPU 更快"在本仓库无真机实测数据；计划笔记注明"需真机对比 PP/TG"。TG 阶段未必优于 Vulkan。
- 保持普通包为默认；带 Hexagon 的包单独产出供真机对比，确认更快更省后再决定是否切默认。
