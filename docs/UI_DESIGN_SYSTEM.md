# AIBox UI 设计规范 v2

> 适用范围：`app` 模块 `com.aibox.ui.*`、`core/ui-design`（`:ui-design`）与所有插件 UI。
> 方向不变：**纸感仪器（Paper Instrument）**——低饱和暖纸底、赤陶只做信号色、发丝线代替阴影、
> 衬线只用于刊头/阅读正文、控件恒无衬线。本规范解决的是"落地一致性"，不是推翻方向。

---

## 1. 单一真源

| 维度 | 真源 | 说明 |
|---|---|---|
| 间距 / 圆角 / 动效 | `com.aibox.ui.theme.DesignTokens` + `MotionSpec` | 页面不许再写 `12.dp` 圆角、`tween(120)` 之类的字面量 |
| 字号 | `com.aibox.ui.theme.TypeScale`（见 §3） | 禁止 `fontSize = 13.5.sp` 这类即兴取值 |
| 颜色 | `DesignTokens.Colors.*` / `MaterialTheme.colorScheme.*` 的语义角色 | 禁止 `Color(0xFF...)`、`Color.White/Black` 直写（theme 包除外） |
| 交互控件 | `com.aibox.ui.components.AIBox*`（`AIBoxControls.kt`） | 新代码禁止裸 `Button / TextButton / Switch / FilterChip / OutlinedTextField` |
| 表单页骨架 | `com.aibox.ds.DsFormPage / DsFormSection / DsSwitchRow / DsDropdownRow` | 二级设置页统一用它，不再各写 Scaffold |
| 状态色 | `Colors.stateSuccess / stateWarning / stateDanger` | 状态必须配文字/图标，不单靠颜色 |

`UnifiedCard / UnifiedSection / Unified*` 为 legacy，仅维护不新增。

## 2. 圆角阶梯（5 档 + 胶囊）

| Token | 值 | 用途 |
|---|---|---|
| `radiusSmall` | 4dp | 徽标、极小的内嵌块 |
| `radiusChip` | 10dp | Chip、标签、小按钮 |
| `radiusButton` / `radiusInput` | 14dp | 按钮、输入框、行内卡片 |
| `radiusCard` / `radiusGroup` | 18dp | 分组卡、内容卡、面板 |
| `radiusXLarge` | 24dp | 底部弹片、对话框 |
| `shapeControl` | 999dp | 只要 50% 半圆（Switch 轨道、分段器滑块） |

> 禁止再出现 6 / 9 / 11 / 13 / 16 / 19 / 22 / 26 等"中间值"。

## 3. 字阶（9 档）

| Name | Size | 典型用途 |
|---|---|---|
| `TypeScale.meta` | 11sp | 仪表读数注脚、角标 |
| `TypeScale.caption` | 12sp | 辅助说明、分区小标题 |
| `TypeScale.label` | 13sp | 行副标题、标签 |
| `TypeScale.body` | 14sp | 正文、列表行标题（常规） |
| `TypeScale.bodyLarge` | 15sp | 仅强调行标题、主按钮文案（最多 15sp，不要 15.5/16.5） |
| `TypeScale.title` | 16sp | 卡片标题 |
| `TypeScale.titleLarge` | 18sp | 页面/弹层标题 |
| `TypeScale.headline` | 20sp | 一级页大标题 |
| `TypeScale.hero` | 24–32sp | 仅刊头、空态主视觉 |

- 行高：11sp→16、12sp→17、13sp→19、14sp→21、15sp→22、16sp→24、18sp→26。
- 字体：控件恒 `FontFamily.SansSerif`；衬线只通过 `LocalReadingFontFamily` 作用于刊头与阅读正文。
- 禁止 `fontSize` 字面量；等宽/终端读数允许 `FontFamily.Monospace` 但字号仍走 `TypeScale`。

## 4. 间距与布局

- 4dp 基准；常用 `DesignTokens.spacing4/8/12/16/20/24/32`。
- 一级页水平边距统一 20dp（`spacing20`），二级表单页 16dp（`DsFormPage` 内置）。
- 所有可点目标 ≥ 48dp×48dp（`DsFormPage` 返回钮、行内小图标按钮都要有 48dp 命中区）。
- 卡片禁止再叠大阴影；发丝线用 `outlineVariant.copy(alpha = 0.45f)`。

## 5. 动效

| 场景 | 时长 | 曲线 | 备注 |
|---|---|---|---|
| 按压反馈 | `MotionSpec.pressMs` = 160ms | `enterEasing` | 缩放 0.97；不要 0.90 或弹簧 |
| 页面转场 | 进场 320 / 出场 280 | `enterEasing` | NavHost 已统一；单页不要再自加整页淡入 |
| 卡片/区块入场 | `MotionSpec.revealMs` = 340ms | `enterEasing` | 用 `EnterReveal(index)`，错峰步进 44ms，最多 6 步 |
| 状态切换（chip/switch 颜色） | 220–280ms | `enterEasing` | 颜色用 `animateColorAsState`，位移用 `animateDpAsState` |
| 数字/进度变化 | 200–280ms | `enterEasing` | 禁止默认 `tween(N)` 裸写 |

- 一律读取 `LocalReduceMotion.current`：开启时去掉位移/缩放/错峰，仅保留 0ms 状态切换。
- 无限循环动画（呼吸点、加载）在 reduce motion 下变静态。
- 同一页面同时运行的入场动画不要超过 6 组；列表中只对首屏可见项做错峰。

## 6. 组件选型

- 按钮：`AIBoxButton(style = PRIMARY / SECONDARY / TONAL / GHOST / DANGER)`。
- 开关：`AIBoxSwitch`（大行用 `DsSwitchRow`）。
- 输入：`AIBoxTextField`；筛选：`AIBoxChip` 或 `DsChoiceChip`。
- 进度：`AIBoxCircularProgress` / `AIBoxLinearProgress`（禁止默认 M3 进度条裸用）。
- 图标：系统图标用 `AIBoxIcons.*`（1.75dp 圆头线性）或 `Icons.Outlined.*`；禁止 `Icons.Filled/Default`；品牌图标用 `BrandIcon`。
- 图标必须有 `contentDescription`；纯装饰传 `null`。
- 禁止 emoji 充当 UI 图标（快捷方式自选 emoji 这类用户内容除外）。

## 7. 配色

- 默认 `paper`：暖纸底 `#FAF8F3`（暗 `#0A0908`）、赤陶信号 `#B84A32`、`surfaceTint = Transparent`。
- 对比度基线（实测）：主按钮 6.4:1 / 5.5:1，正文 15.7:1，次要文字 5.4:1 —— 改动主题色后必须复核 ≥ 4.5:1。
- `mono` 模式的强调层全灰阶，语义色由 `LocalNeutralAccents` 单独提供。

## 8. 守门

```bash
python3 tools/ui_lint.py                    # 报告
python3 tools/ui_lint.py --check            # 超出基线即失败（CI 用）
python3 tools/ui_lint.py --update-baseline  # 收敛后刷新基线
```

规则：`fontsize_literal`、`radius_literal`、`hardcoded_color`、`emoji_ui`、`filled_icon`、`motion_literal_tween`（硬错误），
`raw_m3_widget`（信息项，随迁移递减）。

**豁免**：`ui/theme/**`、`ui/theme/Color.kt`、代码注释、用户的 emoji 输入内容（当前 `ShortcutEditorScreen` 的 emoji 选择器）。
