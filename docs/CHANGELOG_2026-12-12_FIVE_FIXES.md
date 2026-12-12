# 五处反馈修复（v261212-2，2026-12-12）

> 针对 v261212-1 真机反馈的五个问题逐条修复。均可编译通过（compileReleaseKotlin BUILD SUCCESSFUL）。

## 1. 模型管理卡片"太方"
- `ModelCardUnified.kt`：卡片圆角从固定 `DesignTokens.shapeMedium`(8dp) 改为 `MaterialTheme.shapes.large`(24dp × 全局 cornerScale)，图标盒从 `shapeSmall`(4dp) 改为 `MaterialTheme.shapes.medium`(16dp × scale)。
- 效果：卡片明显更圆润，且跟随设置页「圆角大小」滑块实时变化（原来固定值不随设置）。

## 2. 模型管理与预期不符：云端应"供应商一张卡 + 底部面板选模型"
- 根因：v261212-1 把同一供应商展开的每个模型平铺成一张卡（DeepSeek flash / pro 各一行），与共识稿 §2/§3 定稿的"供应商聚合卡 + 点开选模型"不符。
- `ModelsScreen.kt`：云端 LLM 区改为按 `displayProviderName` 分组，**每个供应商一张 `CloudProviderCard`**（走统一骨架，副信息=模型数+当前模型，状态 chip=使用中），点卡片打开 `ModalBottomSheet` 列出该组全部模型供点选激活，隐藏/显示/使用中状态在面板内表达。
- 新增 `CloudProviderCard` composable；保留旧 `CloudModelCard` 供单模型场景复用。
- 仓储层 `CloudModelRepository.deleteGroup(providerId, baseUrl)` + `ModelsViewModel.deleteCloudGroup(...)`：供应商卡删除一次删掉整组 profile，避免留下半组孤儿；激活项在组内时同步关闭云端。
- "云端 LLM"分组计数改为供应商数（`displayProviderName` distinct）。

## 3. 网络下载崩溃 `Built-in class kotlin.Any is not found`
- 根因确认：release 开启 R8 混淆 + `packaging.resources.excludes` 排除 `kotlin/**.kotlin_builtins`；反射版 `KotlinJsonAdapterFactory`（moshi-kotlin + kotlin-reflect 2.0.20）在搜索反序列化 `HfModelSummary` 时读 metadata 崩溃。debug 包不混淆所以不复现。
- 修法（零反射）：`app/build.gradle.kts` 移除 `moshi-kotlin` 与 `kotlin-reflect` 依赖，改用 `ksp("com.squareup.moshi:moshi-kotlin-codegen:1.15.1")`；所有 `@JsonClass(generateAdapter=true)` 的 data class（HuggingFaceSource / ModelScopeSource）由 KSP 编译期生成 `xxxJsonAdapter`，Moshi 自动发现。
- `HuggingFaceSource.retrofitBuild` 去掉 `KotlinJsonAdapterFactory()` 注册，`proguard-rules.pro` 已有 `-keep class **JsonAdapter { *; }` 保障生成类不被裁。
- 搜索下载链路在 release 下不再依赖反射，崩溃消除。

## 4. 基准测试一直停在"测试中"
- 根因：`BasicBenchmark.runOnce` 的 `flow.collect` 若 native 后端不发 done chunk 会永久挂起，协程走不到 `finally`，`running` 永远为 true。
- `BenchmarkViewModel.kt`：
  - 新增 `runJob: Job` 句柄 + `startWatchdog(job, timeoutMs)`：基础档按后端数与 PP/TG 规模给上限（≥3 分钟），高级档 ≥4 分钟；超时 `job.cancel()` 强制收尾。
  - 基础/高级两路 catch 增加 `CancellationException` 分支（停止时不覆盖成错误），`finally` 统一 `runJob=null` + `running=false` + `system.setRunning(false)`；高级档 unload 放到 `NonCancellable` 上下文避免取消时泄漏模型句柄。
  - 新增 `stop()` 供 UI 手动停止。
- `BenchmarkScreen.kt`：运行态增加「停止测试」按钮（TextButton + Clear 图标）。

## 5. 设置页"没改"：概念稿分组减法未落地
- 根因：v261212-1 只做了去红边/换图标的小修，没按 `AIBox_设置页概念稿_2026-12-12.html` 做"13 组 → 5 组 + 开发者二级页"的减法，真机体感几乎无变化。
- `SettingsScreen.kt`：
  - 顶层只留 5 个高频组：常用 / 外观 / 对话 / 数据与安全 / 关于。
  - 原「常用」里的「数据导入与导出」「重置设置」移入新建的「数据与安全」组（与权限卡合并）。
  - 「设备状态」「热管理」连同原开发者折叠区（实验/HTML预览/诊断/推理框架/调试/日志）统一收进一个「开发者选项」折叠入口（默认收起），入口副标题更新为"设备状态 · 热管理 · 实验 · 诊断 · 调试 · 日志"。
  - 防回退仍为普通开关（无红边），符合此前用户要求。

## 版本
- versionCode 26121201 → 26121202；versionName v261212-1 → v261212-2。

## 待真机复验
- 网络下载搜索（release 包）能否正常出结果、无崩溃；
- 基准测试异常/正常两条路径都能结束（含手动停止与看门狗超时）；
- 云端供应商卡点开面板选模型、整组删除；
- 卡片圆角是否随设置页滑块变化；
- 设置页 5 组折叠结构体感。
