# CHANGELOG — GitHub 工作区 P1 + 迷你 shell 2026-12-13

版本：`v261212-5` / versionCode `26121205`

> 用户反馈：P0 只有只读不够，"允许看整个文件、修改文件、提交、查看 CI、下载文件，接近真实 git"，
> 并要求"给迷你工作区起个头 + 稍微搞个迷你 shell"。本轮落实。

## 本轮做了什么

### 新增文件（均在 `domain/tool/builtin/github/`）

- `WorkspaceManager.kt` — 迷你工作区底座
  - `checkout(sessionId, owner, repo, ref, transport, token, ...)`：拉 git tree + 逐 blob 落盘到
    `sandboxes/{sessionId}/workspace/{owner}__{repo}/`，`.aibox-index.json` 记录 blob sha；
    上限 200 文件 / 单文件 512KB，防超大仓库撑爆。
  - `status()`：本地文件算 git blob sha（sha1 `"blob <len>\0"+bytes`）与索引比对，列 modified/deleted/added。
  - `readFile()` 支持 offset/length 分段（"看整个文件"不截断）；`writeFile`/`listFiles`/`updateIndexSha`。
  - 全程 `safeResolve` 防 `..` 穿越。**不是真 git**：无 .git、无历史，只是带索引的目录副本。

- `ShellTool.kt` — 迷你 shell（ADVANCED，需确认）
  - 白名单命令：`pwd / ls / tree / cat / grep / find / status / git status / write / append / mkdir / rm / help`；
    **不调用 Runtime.exec / ProcessBuilder，不启任何进程**，纯 Kotlin 解释。
  - 路径限制在 workspace root 内，防穿越；简单分词支持引号内含空格。

- `GitHubWriteTool.kt` — 写工具（ADVANCED，需确认）
  - `checkout`：拉仓库到本地工作区。
  - `commit`：status 里的 modified/added 逐文件走 contents API 提交（PUT + sha），成功后更新索引 sha；
    上限 20 文件/次。deleted 提交留 P2。
  - `edit`：直接改远端单文件（自动取 sha）。
  - `download`：把 GitHub 官方域名文件下到 `sandboxes/{sessionId}/outputs/`，返回路径引用不进上下文。

### 修改文件

- `GitHubTransport.kt`：加 `putJson`（contents API 写）、`downloadToFile`（限 50MB、域名白名单）；
  token 仍每次参数传入、线程安全；错误归一加 409 冲突。
- `GitHubTool.kt`：`read` action 加 `offset`/`length` 分段参数，支持看完整大文件。
- `ToolBootstrap.kt`：注册 `GitHubWriteTool` + `ShellTool`，期望工具数 14 → 17。
- `build.gradle.kts`：版本 `v261212-4` → `v261212-5`。

## 关键设计决策

| 项 | 决定 | 理由 |
|---|---|---|
| 读写工具拆分 | 只读 `github`=BASIC / 写 `github_write`=ADVANCED | 现有确认闸门是工具级，混一起做不到"读自动/写确认" |
| 提交实现 | contents API 逐文件 PUT（带 sha） | 真 git 语义够用且简单；批量/树提交留 P2 |
| 工作区形态 | 带索引的目录副本，非真 .git | 移动端无 git CLI；够 checkout/edit/commit 闭环 |
| shell 形态 | 纯 Kotlin 白名单解释器，无进程 | 对齐"迷你沙盒"受限/确定性/可丢弃；比 proot 轻且安全 |
| 下载 | 落沙盒 outputs，返回路径 | 二进制不进上下文，配合机械压缩 |

## 使用路径（给用户/模型）

1. 设置 → 工具 → GitHub 仓库 / GitHub 写入，填同一个 PAT（写操作需 Contents 读写权限）并启用。
2. 说"checkout qwq672/mobile-ai-box" → 本地工作区就绪。
3. 用 shell 的 `ls`/`cat`/`grep`/`status` 查看，`write`/`append` 改文件。
4. 说"提交这些改动" → `commit` 走确认 → 推到远端。
5. `edit` 直改单文件；`download` 下制品到沙盒。

## 待办（P2）

- 删除文件提交（contents DELETE）、批量 tree 提交（Git Data API 一次多文件）
- PR 创建/评论、CI 工作流触发
- 工作区来源三选一（本地/Codespaces/桌面桥接）统一接口
- 工作区生命周期（删会话是否清文件）需用户拍板
