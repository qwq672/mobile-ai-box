# CHANGELOG 2026-12-12：模型页/下载/基准/设置 统一改造（v261212-1）

> 依据三份共识文档实施：`AIBox_模型页重构共识_2026-12-12.md`、`AIBox_下载基准设置三页共识_2026-12-12.md`、设置页概念稿 HTML。

## 1. 统一卡片骨架（三类模型共用）
- 新增 `ui/components/ModelCardUnified.kt`：`UnifiedModelCard` 固定 88dp 高，五槽（功能图标 / 标题单行 / 副信息单行 / 状态 chip / 操作槽），不再由文本自由撑高。
- 云端卡 `CloudModelCard`、本地卡 `ModelCard`、预下载卡 `PrefabRow` 全部改用统一骨架；高度一致。
- 功能图标契约化：`ModelFunctionIcons` 只由已接入能力驱动（`supportsVision`→视觉图标，否则聊天），不从模型名猜能力。
- 家族识别 `detectModelFamily`：纯规则从名字/arch 猜 qwen/deepseek/lfm/gemma 等，命中多个或不识别则不显示（辅助 chip，不硬猜）。
- 假能力徽章修复：移除"多模态/音频/自带联网/自带URL阅读"能力串展示（后三者运行时无消费）；已隐藏降级为状态 chip。

## 2. 生图占位分组隐藏
- 云端生图 / 本地生图两个"本期不接管线"的占位分组从主列表移除，不再暴露内部排期说明（数据层 kind=image 保留）。

## 3. 编辑页：单模型 → 多模型列表
- `CloudModelEditScreen`：单个模型 ID 输入框改为"输入框 + 添加 + 可删除条目列表"；接口拉回的候选模型点 + 追加（不自动全加，避免 OpenRouter 上百个灌满）；测试连接用第一个；查余额不用模型。
- `CloudModelRepository` 新增 `listByGroup` / `saveGroup`：按 `providerId + baseUrl` 归组，差量保存（未变的 model 复用原 `profile.id`，避免历史会话引用悬空），激活项被删时回退到第一个。
- 能力开关文案明确：图片输入"已接入"，音频/自带联网/自带URL阅读标"暂未接入，仅记录"。

## 4. 余额查询适配器重构
- `CloudBalance.query` 新增可选参数 `providerName` / `balancePath`；按 `显式 path → providerId → providerName → baseUrl host → 不支持` 识别适配器。
- 逐家实现：DeepSeek(`/user/balance`)、OpenRouter(`/api/v1/key` 优先 `limit_remaining`)、Kimi(`/v1/users/me/balance`)、SiliconFlow(`/v1/user/info`)；OpenAI/Anthropic/智谱/百炼/Ollama 明确"需在控制台查看"。
- 失败原因细分 `Reason`（401/402/404/超时/网络/解析/不支持），UI 用 `hint` 给可操作提示，不再一律糊成"暂不支持"。

## 5. 网络下载页完善
- 下载源从横向 chips 改为底部选择器（配置对象用选择器，共识已定）；当前源一眼可见，可切换。
- `DownloadManager` 加完整性校验：GGUF 头必须是 ASCII "GGUF"，已知 total 时长度必须吻合，防 HTTP 200 截断/HTML 错误页落盘。
- `DownloadViewModel.download` 加下载前存储预检：保留 200MB 余量，不足则阻断并给"清理空间/换小量化"提示。

## 6. 基准测试页
- 6 条性能曲线收进默认折叠的"展开性能曲线（6 项）"区，汇总报告常驻；读不到硬件的曲线用明确"不支持+原因"文案，不用空白占位。

## 7. 设置页
- 防回退（Anti-Rollback）去红框/警告三角：`errorContainer` 卡片改 `surfaceContainerLow`，图标换 Bolt，说明改单行且标注"关=推荐"。
- 图标语义修正：设备状态 Thermostat→Memory、诊断 Info→MonitorHeart、调试 Info→BugReport、热管理 Warning→Bolt。

## 8. 版本
- `versionCode 26121201` / `versionName v261212-1`。
