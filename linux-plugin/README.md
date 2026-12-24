# AIBox 完整 Linux 沙盒插件（宿主零预留，v0.4.0）

## v0.4.2：修 resolv.conf 符号链接 + 暴露 agent 工具（2026-12-24）

- 真机 v0.4.1 报 `rootfs/etc/resolv.conf: open failed: ENOENT`：内置 rootfs 里 `etc/resolv.conf` 是指向 `/run/systemd/resolve/stub-resolv.conf` 的**绝对符号链接**，writeText 跟随到 Android 宿主根路径失败。修：写前删掉 symlink/旧文件再写实体（sources.list 同理），顺带建 `/run`，加自检。
- 新增 `LinuxToolProvider`（`IModuleToolProvider.Stub`，plugin-api 3.0.0）：通过 `IPluginInterface.getToolProviderBinder()` 向宿主 Agent 暴露：
  - `linux_exec`（advanced，需确认）：在 Debian 沙盒执行 shell（Actor.AI + 审计）
  - `web_dom_snapshot`（basic）：取当前页 DOM（需桌面运行）
- `getPluginApiVersion()` → 3，依赖 `com.aibox:plugin-api:3.0.0`；版本 0.4.2-alpha / versionCode 6。

## v0.4.1：修 XZ 解压缺依赖（2026-12-23）

- 真机「安装底座」报 `Failed resolution of: Lorg/tukaani/xz/SingleXZInputStream;`：
  `commons-compress` 的 XZ 解压需要可选依赖 `org.tukaani:xz`，已补 `implementation("org.tukaani:xz:1.9")`。
- 版本 0.4.1-alpha / versionCode 5。

## v0.4.0：内置 proot 工具链 + lite/offline 双 flavor（2026-12-23）

- **proot 工具链内置**（`app/src/main/assets/sandbox/{proot,libtalloc,libandroid-shmem}.deb`，~157KB）：两种 flavor 都带，安装时优先用内置资源（同样过 sha256 校验，失败回落网络下载）——proot 不再依赖网络。
- **flavor 拆分**（`flavorDimensions "sandbox"`）：
  | flavor | 内容 | 产物体积 | 安装体验 |
  |---|---|---|---|
  | `lite`（默认） | proot 内置 + rootfs 首次按需下载（90MB） | ~5–6MB | 需一次联网下载 rootfs |
  | `offline` | proot + **Debian rootfs 内置** | ~95MB | 打开即装、免网络 |
  构建：`./gradlew :app:assembleLiteRelease` / `:app:assembleOfflineRelease`。
- offline 的 rootfs 不入库（`.gitignore`），用 `./gradlew :app:downloadOfflineRootfs` 拉到 `app/src/offline/assets/sandbox/rootfs.tar.xz`（与 SandboxConfig 同 URL/sha256）。
- `androidResources.noCompress` 加 `xz`/`deb`，避免 aapt 二次压缩。
- 桌面栈（Chromium/Xvfb/Openbox/x11vnc）始终按需 apt 安装，不进任何 flavor。

## 定位

外置可选模块，**宿主零专用代码**：UI 100% 在插件侧，只靠通用 AIDL 契约 + 通用发现通道 + 通用 UI 入口协议接入。真正实现决策文档 `AIBox_迷你Linux沙盒与人机协作技术决策_2026-12-18.md` 的完整底座。

## v0.3.0 变更（2026-12-23）

**修 bug**
- UI 跨线程更新：`install/bootstrap/onLog` 回调来自 IO 线程，原先直接改 TextView 会崩 → 统一 `append()` 走 `runOnUiThread`
- CDP 长连接超时：WebSocket 共用 20s readTimeout 的 HTTP client 会 20s 被动断开 → 独立 `readTimeout=0` client；连接后 `Page.enable/Runtime.enable`
- 状态不一致：UI/Service/Binder 各自 new 一份 runtime/desktop → 新增 `SandboxHolder` 进程级单例
- proot 缺 `--kill-on-exit`，停桌面会留孤儿 Xvfb/Chromium → 补上 + stop 时 pkill 兜底；`SandboxForegroundService.onDestroy` 同步停桌面
- 下载器服务器不支持 Range 回 200 时会写错位 → 判断 `code==206` 决定是否续传；重装前清旧 rootfs
- 归档解包补 hardlink 处理；`CPU_ABI` 弃用改 `SUPPORTED_ABIS`

**新增功能**
- 清华 Debian apt 源（bookworm/main+updates+security，国内可达）
- 设备 ABI 校验（仅 arm64）、下载/重装互斥锁
- UI：卸载底座、清缓存、装 P2（yt-dlp/aria2/httpie/bat/rsync）、DOM 快照按钮、复制 VNC 地址、命令历史上下键、输出 60K 截断保护、POST_NOTIFICATIONS 权限申请、桌面启停前置检查（chromium/Xvfb 未装时明确提示）
- 审计写盘串行化（synchronized），`onResume` 刷新状态

## 已实现（v0.2.0）

| 层 | 文件 | 说明 |
|---|---|---|
| **底座安装** | `sandbox/SandboxConfig.kt`、`SandboxDownloader.kt`、`ArchiveExtractor.kt`、`SandboxRuntime.kt` | 下载 Termux proot + libtalloc + libandroid-shmem + Debian bookworm arm64 rootfs（约 95MB），Range 断点续传 + sha256 校验 + ar/tar.xz 解包；全部落插件私有 `filesDir/sandbox/` |
| **终端域** | `sandbox/ProotExecutor.kt`、`CapabilityManager.kt` | 替换实验版 `/system/bin/sh`，在 proot Debian 内执行命令；BROWSER 域拒绝 exec，TERMINAL 域每次 exec 走 capability token + JSONL 审计（区分 AI/人）；路径白名单防逃逸 |
| **桌面域** | `sandbox/DesktopSession.kt` | Xvfb + Openbox/tint2/pcmanfm + headed Chromium(CDP) + x11vnc，**vnc 仅回环 127.0.0.1**；同一实例 AI 走 CDP、人走 VNC |
| **CDP / 截图** | `sandbox/CdpClient.kt` | 导航、DOM 快照（主决策依据）、截图（留原图到 `workspace/artifacts/`）、JS 执行 |
| **会话仲裁** | `sandbox/SessionArbiter.kt` | AI_OWNED / HUMAN_OWNED 切换；截图/DOM 命中验证码/登录/支付等风险词 → 触发「我来接手」 |
| **保活** | `sandbox/SandboxForegroundService.kt` | dataSync 前台服务，通知可回到插件 UI |
| **插件 UI** | `ui/SandboxActivity.kt` | 安装底座、装 P0/P1、装桌面栈、终端、桌面启停、截图预览、接管/交还 |
| **通用接口** | `LinuxPluginService.kt`、`LinuxBinder.kt`、`LinuxDescriptor.kt` | `BACKEND_PLUGIN` 发现 + `getRuntimeInfoBinder()` 通用扩展槽暴露沙盒状态 JSON；契约来自 `com.aibox:plugin-api:2.0.0` AAR |

工具分层（决策文档 §6.2）：P0 `ripgrep/jq/fd/tree/curl/wget/unzip/tar/p7zip/python3`，P1 `tmux/fzf/nano/htop/watch`，桌面栈单独安装（Chromium 是大头），P2 按需。

## 下载源（2026-12-22 实测可达，带 sha256）

- proot 及依赖：USTC Termux 镜像 `proot_5.1.107.105_aarch64.deb`、`libtalloc_2.6.0_aarch64.deb`、`libandroid-shmem_0.7_aarch64.deb`（Termux 官方维护，兼容新版 Android；非静态，故需一并解包并设 `PROOT_LOADER` + `LD_LIBRARY_PATH`）
- rootfs：清华 LXC 镜像 `debian/bookworm/arm64/default/20261218_05:24/rootfs.tar.xz`（90MB，glibc）

## 未做 / 真机待验证

- VNC 客户端视图嵌入插件 UI（当前截图预览 + 人接手仲裁已通，VNC 画面需外部 VNC 客户端或后续内嵌 RFB）
- 桌面栈在 proot 下的 Chromium 启动参数与软件渲染需真机调
- 宿主侧 `<queries>` 白名单 / `KNOWN_BACKEND_PACKAGES` / tool 注册三个卡点仍未打通（详见决策文档 §7）
- CI 纳入 `modules.yml` + plugin-api 跨 job 发布（本地用 `publishToMavenLocal` 验证）

## 编译

```bash
# 宿主工程根：发布共享 AAR
JAVA_HOME=/opt/jdk17 ANDROID_HOME=/opt/android-sdk ./gradlew :plugin-api:publishToMavenLocal

# 本插件
cd linux-plugin
JAVA_HOME=/opt/jdk17 ANDROID_HOME=/opt/android-sdk ./gradlew :app:assembleDebug
```

产物：`app/build/outputs/apk/debug/app-debug.apk`
