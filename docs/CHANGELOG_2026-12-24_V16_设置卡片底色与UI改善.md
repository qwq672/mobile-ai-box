# AIBox v261224-16：设置卡片底色根因修复与 UI 观感/动效改善

## 根因修复（跨版本长期存在）
- 现象：设置卡片顶部、底部各有一条异色细带（“横梁”），卡片内部与页面背景同色、只剩一圈边框。
- 根因：`Card(containerColor = surfaceContainerLow)`（#1A1A1A）内的 Material3 `ListItem` 默认
  `containerColor = surface`（#121212，与页面背景同色）且背景不透明，把卡片底色盖掉；外层
  `Column(padding(vertical = 8.dp))` 在上下各露出 8dp（实测约 24px）的卡片底色带。
- 修复：新增 `ui/components/unified/CardListItem.kt` 的 `cardListItemColors()`（透明背景），
  为全部卡片内 `ListItem` 统一指定（共 18 处）：
  - `SettingsScreen.kt` 12 处（含 `QuickEntryRow`、二级页、权限卡等）
  - `SliderWithLabel.kt`（滑块行 + `SwitchRow` 开关行）2 处
  - `ResetSettingsScreen.kt` 1 处
  - `UnifiedSwitch.kt` / `UnifiedSlider.kt` / `UnifiedDropdown.kt` 各 1 处（同时修复模块设置 schema 渲染行背景）

## 视觉与动效改善（设置页）
- 分割线统一：14 处通栏分割线改 `CardDivider()`（左右内缩 16dp），原本已在 16dp 内边距列内的 5 处保持不动，整页一致内缩。
- `QuickEntryRow`：图标改为主题 `primary` 色；副标题由单行截断放开为最多 2 行（减少 FlashAtt… 式省略）；尾部箭头 16dp → 18dp。
- 按压回弹：入口行按下 0.985 微缩放，松手弹簧回弹（保留涟漪反馈）。
- 页面进入/切换动画：首次进入与一/二级页切换轻淡入（240ms），切页自动滚动回列表顶部。
- 开发者选项折叠：新增旋转箭头指示（展开旋转 180°，220ms）。

## 验证
- 本地 JDK17 `:app:compileDebugKotlin` BUILD SUCCESSFUL（无新增告警）。
- 交付走 CI（Build AIBox APK）。
