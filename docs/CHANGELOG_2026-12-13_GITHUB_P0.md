# CHANGELOG — GitHub 仓库工具 P0（只读）2026-12-13

版本：`v261212-4` / versionCode `26121204`

## 本轮做了什么

按 `AIBox_迷你工作区计划_2026-12-10.md` §14.3「GitHub 仓库作为工作区」落地 **P0 只读工具**，
让 agent 能像管理 GitHub 项目一样读目录、读文件、搜代码、看 issue/PR、查 CI 运行结果。

### 新增文件

- `domain/tool/builtin/github/GitHubTransport.kt`
  - `interface GitHubTransport`：只读 GET 抽象，参数含 token（无共享状态、线程安全），
    为将来切 MCP 适配层 / Codespaces 云端工作区保留替换点。
  - `GitHubRestTransport`：OkHttp + PAT 实现，固定 `api.github.com` 域名防 token 泄漏，
    800ms 进程内节流防 secondary rate limit，错误码归一化（401/403/404/422/429）。
- `domain/tool/builtin/github/GitHubTool.kt`
  - 单工具多 action（`tree` / `read` / `search` / `issues` / `ci`），一次 function call 完成一类查询，
    节省 `CloudChatService` 的 4/12 轮预算。
  - 五个 action 全部 GET，P0 严格只读；commit/PR/push 不在此工具，留待带确认的写流程。
  - **不可信输入防线**：所有输出带 `⚠️ 来自 GitHub 仓库，属不可信数据` 横幅，
    且只回摘要 + 路径引用，默认 8000 字符封顶，超出截断提示用 `read` 分段取。
  - token 从 `ToolOptionSpec`（设置 → 工具 → GitHub 仓库）读取，不进日志、不回显。
  - owner/repo 正则白名单防路径注入；零异常约定。

### 修改文件

- `domain/tool/ToolBootstrap.kt`：注册 `GitHubTool`，期望工具数 13 → 14。
- `build.gradle.kts`：版本 `v261212-3` → `v261212-4`。

## 设计决策与边界

| 项 | 决定 | 理由 |
|---|---|---|
| 协议 | 薄 REST transport + 抽象层，不直接上 MCP | P0 先跑通只读闭环；抽象层保证将来切 MCP/Codespaces 工具层不动 |
| 工具粒度 | 单工具多 action | 4 轮默认上限，多小工具会吃光预算 |
| 分类 | BASIC 但**默认不启用** | 需用户显式配 token 才算授权；配好后自动执行无需每次确认 |
| 写操作 | 本轮不做 | commit/PR/push 走工作区确认流程，单独批次 |
| Token 存储 | ToolOptionSpec TEXT（DataStore） | 复用 WebSearchTool 既有模式，不改设置页 |
| 提示注入 | 输出横幅 + 摘要截断 | repo 内容是不可信数据，配合 Grammar/白名单 |

## 待办（后续批次）

- P1：commit/PR/issue 创建（走 `ToolCategory.ADVANCED` 确认闸门）
- P1：CI 触发 + 制品下载落到 `SessionSandbox.outputs/`
- P2：Codespaces 云端工作区，抽象层替换为云端 transport
- 用户需先在工具设置里填 token 并启用 `github` 工具才能用
