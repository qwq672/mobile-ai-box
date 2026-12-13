# 变更记录 2026-12-13 · 待办清单全量落地（v261212-3）

按 `/workspace/AIBox_待办任务清单_2026-12-12.md` 逐条实现，覆盖 P0/P1/P2/P2.5/P3 共 8 项。

## P0 · 明确的 bug

### 1. 网络下载 HTTP 400 错误分流
- 根因：`listFiles` 失败时 `error` 弹 snackbar（显示 HTTP 400），但 `files` 同时清空，UI 的 `files_empty` 分支没排除错误态 → 同时显示误导性的"没找到 .gguf"。
- 修法：
  - `UiState` 新增独立 `listError` 字段；列文件失败只写 `listError`、不再写 `error`（不弹 snackbar）。
  - 新增 `describeListError()` 把异常翻译成可操作提示：400/401/403/404/429/5xx、超时、网络失败分别提示。
  - UI 失败时显示 errorContainer 卡片 + 「重试」/「返回搜索」，"没找到"分支加 `listError == null` 条件。
  - `closeRepo` / `selectSource` 清空 `listError`。
- 验收：错误仓库/断网时给明确错误与重试，不再误报"没找到"。

### 2. 基准测试卡死
- 根因：`BasicBenchmark.runOnce` / `StreamingBenchmark.run` 的 `flow.collect` 无内部超时，native 不发 done 时永久挂住；外圈看门狗 3~4 分钟起步，短测等不到。
- 修法：
  - `BasicBenchmark.runOnce` 加 60s `withTimeout`；超时记失败 rep 继续，CancellationException 上抛。
  - `StreamingBenchmark.run` 加 90s `withTimeout`；超时保留已采样本、产出失败报告；CancellationException 上抛。
  - VM 外圈看门狗降到 90s（基础，按后端数放宽）/120s（高级），去掉 3/4 分钟硬下限。
- 验收：正常测试出结果；native 挂住时基础 60s / 高级 90s 内落终态；停止按钮立即结束。

## P1 · 功能缺口

### 3. 中途看图
- 云端链路本已完整；本地链路看图引导仍挂在默认关的"直观表达 Beta"下。
- 修法：
  - `UrlReaderTool` 新增**图片直链分支**：识别 `.png/.jpg/.jpeg/.webp/.gif/.bmp/.heic/.avif/.svg` 直链 → 用 `ImageStore` 落盘 → 作为 `ToolResult.images` 返回，触发上层 vision 注入；不再用 Jsoup `ignoreContentType(false)` 拒绝图片导致 `Unhandled content type`。落盘失败给明确文字。
  - 更新 URL 阅读器 `description` 与 `url` 参数说明，让模型知道可用它查看图片直链。
  - `ChatViewModel` 把配图引导从 `RICH_ANSWER_HINT`（Beta，默认关）拆出为独立 `IMAGE_AWARE_HINT_LOCAL`，默认注入 system prompt；明确本地模型只"显示图卡片给用户"、不诱导模型声称看懂图。
- 验收：多模态云端模型能真看图；非多模态给降级提示；本地模型输出图卡片。

### 4. 消息内拍照
- 清单声明了 CAMERA 权限但附件菜单只有"从相册选择"。
- 修法：附件加号菜单新增「拍照」入口（Icons.Outlined.PhotoCamera），用 `ActivityResultContracts.TakePicture` + FileProvider 临时 URI（cacheDir/camera/），拍完进 `addImageAttachment`；无相机时 Toast 兜底。
- `file_provider_paths.xml` 新增 `<cache-path name="camera" path="camera/" />`。
- 验收：点拍照调起相机，拍完直接进待发送附件。

### 5. 消息内图片查看 / 下载
- `MarkdownText.MdImage` 原本只显示、无交互。
- 修法：
  - 新增 `ImageViewerDialog`：全屏查看（`usePlatformDefaultWidth=false`），`detectTransformGestures` 双指缩放/拖动，点击（未放大时）关闭。
  - 新增 `saveBitmapToGallery()`：MediaStore 写入 Pictures/AIBox（Android 10+ IS_PENDING），无需存储权限；查看器底部「保存到相册」按钮。
  - `MdImage` 点击打开查看器。
- 验收：点图全屏看、可缩放、能保存到相册。

## P2 · 设置页（MD3 方向 A）

### 6. 导航范式统一
- 症状："又分组又不分组"——常用是二级页入口，外观/对话把一大堆控件全摊主页，主页被撑到极长。
- 修法：
  - `SettingsScreen` 新增 `subPage` 状态（0 主页 / 1 外观 / 2 对话）。
  - 主页把外观、对话改成**入口卡片**（QuickEntryRow，点击进二级页），其余组（常用/数据与安全/开发者/关于）只在主页显示。
  - 外观/对话的详细内联控件移到各自二级页；TopAppBar 随 subPage 显示返回箭头 + 对应标题。
  - 主页变成清爽目录，长度大幅下降，所有组形态统一。
- 验收：主页是入口目录、每组点进二级页、组标签与二级页标题一致。

### 7. 视觉细节
- `QuickEntryRow` 新增可选 `leadingContent` 图标，常用组 4 项 + 数据与安全 2 项补齐语义图标（Tune/Bolt/Build/Layers/SettingsBackupRestore/RestartAlt）。
- 版本号项核实：关于页/底部版本信息已用 `BuildConfig.VERSION_NAME/CODE` 动态生成，无硬编码残留（`v261018-1` 仅存于插件兼容性注释示例）。
- divider vs gap：经 MD3 原文核实，卡片内（contained list）用 divider 分隔项是对的，不改。

## P2.5 · 聊天输入区 A-F（多轮截图实测）

- **A 展开态文字铺开**：textInset 从 ≈20dp（0.85r）降到 14dp，顶部 padding 20→14dp，文字不再被框在中间一小块。
- **B 胶囊态净距**：textInset 50→58dp，文字到「+」净距 6→12dp。
- **C 按钮边距统一**：展开 12→10dp、胶囊 8→10dp（两态汇到 10dp）。
- **D 输入区位置**：外层 padding 左右 20→16dp、底部 12→16dp（左右=底=16dp 等宽，框放宽并抬离键盘）。
- **E 胶囊高度**：52→55dp，圆按钮上下留白 8→9.5dp。
- **F + 号按钮**：描边圆改为实心 tonal 灰圆（surfaceContainerHighest 底 + onSurfaceVariant 图标），比右侧近白发送按钮弱一档；加号图标语义不变。

## P3 · 新能力

### 8. 免 key 地图工具
- 新增 `MapSearchTool`（id=`map_search`，基础工具、默认启用）：OSM Nominatim，`search` 按关键词查地点、`reverse` 按经纬度反查地址，返回名称/地址/坐标/OSM 链接。
- 合规：进程内 1 req/s 节流（`MIN_INTERVAL_MS=1100`）、可识别 User-Agent、ODbL 署名输出。
- 注册到 `ToolBootstrap`；加入 `ToolSettingsRepository.defaultEnabledTools`。
- 说明：老用户（DataStore 已存列表）需在工具设置页手动开启新工具。

## 验证
- JDK17 + 干净 Gradle Home 全量 `:app:compileReleaseKotlin` 通过（仅既有 deprecation 警告）。
- 版本：versionCode 26121203 / versionName v261212-3。
