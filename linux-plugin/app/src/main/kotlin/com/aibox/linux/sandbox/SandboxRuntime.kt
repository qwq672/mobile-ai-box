package com.aibox.linux.sandbox

import android.content.Context
import android.os.Build
import com.aibox.linux.shell.ExecResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 完整沙盒底座运行时：安装（下载/校验/解包）→ 就绪 → 能力域使用。
 *
 * 一切落在插件私有 filesDir/sandbox/，宿主零改动、不进主 APK 默认路径。
 * 遵循 §7.2：无「身份特权」，底座只是一个按需加载的通用能力容器。
 */
class SandboxRuntime(context: Context) {
    val layout: SandboxConfig.Layout = SandboxConfig.layout(context.filesDir)
    val downloader = SandboxDownloader()
    val capabilities = CapabilityManager(layout.sessions)
    private val installLock = Mutex()

    enum class State { NOT_INSTALLED, INSTALLING, READY, BOOTSTRAPPING, ERROR }

    @Volatile
    var state: State = if (layout.installedMarker.exists()) State.READY else State.NOT_INSTALLED
        private set

    @Volatile
    var lastError: String? = null
        private set

    val executor: ProotExecutor get() = ProotExecutor(layout, capabilities)

    /** 设备 ABI 校验：当前底座只有 arm64 rootfs + aarch64 proot。 */
    fun isDeviceSupported(): Boolean =
        Build.SUPPORTED_ABIS.any { it == "arm64-v8a" }

    /** 安装底座：4 个资源 + 解包 + DNS/源配置，约 95MB（可断点续传）。 */
    suspend fun install(onProgress: (SandboxDownloader.Progress, String) -> Unit) = withContext(Dispatchers.IO) {
        installLock.withLock {
            if (state == State.READY) return@withLock
            if (!isDeviceSupported()) {
                lastError = "仅支持 arm64 设备（当前 ABI: ${Build.SUPPORTED_ABIS.joinToString()}）"
                state = State.ERROR
                throw IllegalStateException(lastError)
            }
            state = State.INSTALLING
            lastError = null
            try {
                layout.mkdirs()
                for (asset in SandboxConfig.CORE_ASSETS) {
                    val dest = File(layout.downloads, asset.fileName)
                    downloader.download(asset, dest) { onProgress(it, "下载 ${asset.id}") }
                    when (asset.id) {
                        "rootfs" -> {
                            onProgress(SandboxDownloader.Progress("rootfs", 1, 1, 100), "解压 Debian rootfs")
                            // 重装时先清残留，避免半解压文件混入新 rootfs
                            if (layout.rootfs.exists()) layout.rootfs.deleteRecursively()
                            ArchiveExtractor.extractRootfs(dest, layout.rootfs)
                        }
                        else -> {
                            onProgress(SandboxDownloader.Progress(asset.id, 1, 1, 100), "解包 ${asset.id}")
                            ArchiveExtractor.extractDeb(dest, layout.bin)
                        }
                    }
                }

                // Termux proot 的 loader / .so 权限与路径对齐
                layout.prootBinary.setExecutable(true, false)
                layout.prootLoader.setExecutable(true, false)
                layout.lib.listFiles()?.forEach { it.setReadable(true, false) }

                configureRootfs()
                layout.installedMarker.writeText(
                    "version=${SandboxConfig.VERSION}\ninstalledAt=${System.currentTimeMillis()}\n"
                )
                state = State.READY
            } catch (t: Throwable) {
                lastError = t.message ?: t::class.java.simpleName
                state = State.ERROR
                throw t
            }
        }
    }

    /** 首次 boot：apt 安装 P0+P1 与桌面栈（用户显式触发，不进 base 默认下载）。 */
    suspend fun bootstrap(
        includeDesktop: Boolean,
        onLog: (String) -> Unit
    ): ExecResult = withContext(Dispatchers.IO) {
        installLock.withLock {
            if (state != State.READY) {
                return@withLock ExecResult(-10, "", "沙盒未就绪", 0)
            }
            state = State.BOOTSTRAPPING
            val packages = SandboxConfig.P0_PACKAGES + SandboxConfig.P1_PACKAGES +
                if (includeDesktop) SandboxConfig.DESKTOP_PACKAGES else emptyList()
            onLog("安装 ${packages.size} 个包：${packages.joinToString(" ")}")
            val result = aptInstall(packages, timeoutMs = 20 * 60 * 1000L)
            onLog("[exit=${result.exitCode}] ${result.stdout.takeLast(2000)}\n${result.stderr.takeLast(1000)}")
            state = if (result.ok) State.READY else State.ERROR
            if (!result.ok) lastError = "bootstrap 失败: ${result.stderr.takeLast(300)}"
            result
        }
    }

    /** 单独安装桌面栈（Chromium+Xvfb+Openbox+VNC，~200-400MB，用户显式触发）。 */
    suspend fun installDesktopStack(onLog: (String) -> Unit): ExecResult = withContext(Dispatchers.IO) {
        installLock.withLock {
            if (state != State.READY) return@withLock ExecResult(-10, "", "沙盒未就绪", 0)
            state = State.BOOTSTRAPPING
            onLog("安装桌面栈：${SandboxConfig.DESKTOP_PACKAGES.joinToString(" ")}")
            val result = aptInstall(SandboxConfig.DESKTOP_PACKAGES, timeoutMs = 30 * 60 * 1000L)
            onLog("[exit=${result.exitCode}] ${result.stdout.takeLast(2000)}\n${result.stderr.takeLast(1000)}")
            state = if (result.ok) State.READY else State.ERROR
            if (!result.ok) lastError = "桌面栈安装失败: ${result.stderr.takeLast(300)}"
            result
        }
    }

    /** P2 按需模块安装（yt-dlp/aria2/httpie/bat/rsync）。 */
    suspend fun installOptional(onLog: (String) -> Unit): ExecResult = withContext(Dispatchers.IO) {
        installLock.withLock {
            if (state != State.READY) return@withLock ExecResult(-10, "", "沙盒未就绪", 0)
            state = State.BOOTSTRAPPING
            onLog("安装 P2 按需工具：${SandboxConfig.P2_PACKAGES.joinToString(" ")}")
            val result = aptInstall(SandboxConfig.P2_PACKAGES, timeoutMs = 15 * 60 * 1000L)
            onLog("[exit=${result.exitCode}] ${result.stdout.takeLast(1000)}")
            state = if (result.ok) State.READY else State.ERROR
            if (!result.ok) lastError = "P2 安装失败: ${result.stderr.takeLast(300)}"
            result
        }
    }

    private fun aptInstall(packages: List<String>, timeoutMs: Long): ExecResult {
        val cmd = "apt-get update -qq && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends " +
            packages.joinToString(" ") + " && rm -rf /var/lib/apt/lists/*"
        return executor.execAs(cmd, CapabilityManager.Actor.HUMAN, timeoutMs = timeoutMs)
    }

    /** 卸载底座（保留 workspace 数据，删 rootfs/bin/标记）。 */
    suspend fun uninstallWorkspaceOnly() = withContext(Dispatchers.IO) {
        installLock.withLock {
            listOf(layout.rootfs, layout.bin, layout.installedMarker).forEach { it.deleteRecursively() }
            state = State.NOT_INSTALLED
        }
    }

    /** 清掉已下载的 95MB 安装包缓存（不动已安装的 rootfs）。 */
    suspend fun clearDownloads(): Long = withContext(Dispatchers.IO) {
        val size = layout.downloads.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        layout.downloads.listFiles()?.forEach { it.deleteRecursively() }
        size
    }

    private fun configureRootfs() {
        // DNS：Android 无 /etc/resolv.conf 稳定挂载，写公共 DNS 到 rootfs
        val resolv = File(layout.rootfs, "etc/resolv.conf")
        resolv.parentFile?.mkdirs()
        resolv.writeText("nameserver 223.5.5.5\nnameserver 119.29.29.29\nnameserver 1.1.1.1\n")

        // 清华 Debian 镜像源（默认 deb.debian.org 在国内可能慢/不通）
        val sources = File(layout.rootfs, "etc/apt/sources.list")
        sources.parentFile?.mkdirs()
        sources.writeText(
            "deb https://mirrors.tuna.tsinghua.edu.cn/debian bookworm main contrib non-free-firmware\n" +
            "deb https://mirrors.tuna.tsinghua.edu.cn/debian bookworm-updates main contrib non-free-firmware\n" +
            "deb https://mirrors.tuna.tsinghua.edu.cn/debian-security bookworm-security main contrib non-free-firmware\n"
        )

        // proot bind 挂载点必须存在
        File(layout.rootfs, "workspace").mkdirs()
        File(layout.rootfs, "root").mkdirs()

        // 工作区目录初始化（对齐 12-10 草案）
        layout.mkdirs()
        File(layout.rootfs, "root/.bashrc").apply {
            parentFile?.mkdirs()
            if (!exists()) writeText("export PS1='[aibox:\\W]# '\nexport LANG=C.UTF-8\nexport PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin\n")
        }
    }
}
