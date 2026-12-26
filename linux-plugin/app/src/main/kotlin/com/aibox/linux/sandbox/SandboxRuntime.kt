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
class SandboxRuntime(private val appContext: Context) {
    val layout: SandboxConfig.Layout = SandboxConfig.layout(appContext.filesDir)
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
                // 先移除旧完成标记，安装中途失败时旧半成品 rootfs 不会被误判为已就绪
                layout.installedMarker.delete()
                val nextRootfs = File(layout.root, "rootfs.next")
                if (nextRootfs.exists()) nextRootfs.deleteRecursively()
                for (asset in SandboxConfig.CORE_ASSETS) {
                    val dest = File(layout.downloads, asset.fileName)
                    // 内置优先：assets/sandbox/<fileName> 存在就先复制（proot 工具链两个 flavor 都内置；
                    // rootfs 仅 offline flavor 内置）。内置副本同样过 sha256 校验，损坏则删掉回落网络下载。
                    val bundled = copyBundled(asset, dest)
                    if (bundled && downloader.sha256(dest) == asset.sha256) {
                        onProgress(SandboxDownloader.Progress(asset.id, asset.size, asset.size, 100), "内置 ${asset.id}")
                    } else {
                        if (bundled) dest.delete()
                        downloader.download(asset, dest) { onProgress(it, "下载 ${asset.id}") }
                    }
                    when (asset.id) {
                        "rootfs" -> {
                            onProgress(SandboxDownloader.Progress("rootfs", 1, 1, 100), "解压 Debian rootfs（原子切换）")
                            // 解压到新目录，全部成功后再替换旧 rootfs，失败不破坏旧底座
                            ArchiveExtractor.extractRootfs(dest, nextRootfs)
                        }
                        else -> {
                            onProgress(SandboxDownloader.Progress(asset.id, 1, 1, 100), "解包 ${asset.id}")
                            ArchiveExtractor.extractDeb(dest, layout.bin)
                        }
                    }
                }

                // Termux proot 的 loader / .so 权限与路径对齐
                if (!layout.prootBinary.isFile) throw IllegalStateException("proot 二进制未正确解出: ${layout.prootBinary.absolutePath}")
                if (!layout.prootLoader.isFile) throw IllegalStateException("proot loader 未正确解出: ${layout.prootLoader.absolutePath}")
                layout.prootBinary.setExecutable(true, false)
                layout.prootLoader.setExecutable(true, false)
                layout.lib.listFiles()?.forEach { it.setReadable(true, false) }

                configureRootfs(nextRootfs)
                // 原子替换 rootfs 目录
                val oldBackup = File(layout.root, "rootfs.old")
                if (oldBackup.exists()) oldBackup.deleteRecursively()
                if (layout.rootfs.exists()) {
                    if (!layout.rootfs.renameTo(oldBackup)) {
                        layout.rootfs.deleteRecursively()
                    }
                }
                if (!nextRootfs.renameTo(layout.rootfs)) {
                    throw IllegalStateException("rootfs 目录切换失败")
                }
                if (oldBackup.exists()) oldBackup.deleteRecursively()
                layout.installedMarker.writeText(
                    "version=${SandboxConfig.VERSION}\ninstalledAt=${System.currentTimeMillis()}\n"
                )
                state = State.READY
            } catch (t: Throwable) {
                File(layout.root, "rootfs.next").deleteRecursively()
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

    /** 把 APK assets/sandbox/<fileName> 内置资源复制到 downloads；不存在返回 false。 */
    private fun copyBundled(asset: SandboxConfig.Asset, dest: File): Boolean {
        val path = "sandbox/${asset.fileName}"
        val exists = runCatching { appContext.assets.open(path).close(); true }.getOrDefault(false)
        if (!exists) return false
        return try {
            dest.parentFile?.mkdirs()
            appContext.assets.open(path).use { input ->
                java.io.FileOutputStream(dest).use { out -> input.copyTo(out) }
            }
            true
        } catch (t: Throwable) {
            dest.delete()
            false
        }
    }

    /** 清掉已下载的 95MB 安装包缓存（不动已安装的 rootfs）。 */
    suspend fun clearDownloads(): Long = withContext(Dispatchers.IO) {
        val size = layout.downloads.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        layout.downloads.listFiles()?.forEach { it.deleteRecursively() }
        size
    }

    private fun configureRootfs(rootDir: File = layout.rootfs) {
        // DNS：Android 无 /etc/resolv.conf 稳定挂载，写公共 DNS 到 rootfs。
        // 注意：Debian rootfs 里 etc/resolv.conf 是绝对符号链接（-> /run/systemd/resolve/stub-resolv.conf），
        // 直接 writeText 会跟随 symlink 到 Android 宿主根路径、ENOENT（真机 v0.4.1 踩坑）→ 先删链接再写实体文件。
        val resolv = File(rootDir, "etc/resolv.conf")
        resolv.parentFile?.mkdirs()
        deleteIfExistsOrSymlink(resolv)
        resolv.writeText("nameserver 223.5.5.5\nnameserver 119.29.29.29\nnameserver 1.1.1.1\n")

        // 清华 Debian 镜像源（默认 deb.debian.org 在国内可能慢/不通）
        val sources = File(rootDir, "etc/apt/sources.list")
        sources.parentFile?.mkdirs()
        deleteIfExistsOrSymlink(sources)
        sources.writeText(
            "deb https://mirrors.tuna.tsinghua.edu.cn/debian bookworm main contrib non-free-firmware\n" +
            "deb https://mirrors.tuna.tsinghua.edu.cn/debian bookworm-updates main contrib non-free-firmware\n" +
            "deb https://mirrors.tuna.tsinghua.edu.cn/debian-security bookworm-security main contrib non-free-firmware\n"
        )

        // proot bind 挂载点必须存在（/run 给一些工具存 pid/socket）
        File(rootDir, "workspace").mkdirs()
        File(rootDir, "root").mkdirs()
        File(rootDir, "run").mkdirs()
        File(rootDir, "tmp").mkdirs()

        // 自检：确保写入真实文件（不是残余 symlink）
        if (java.nio.file.Files.isSymbolicLink(resolv.toPath()) || !resolv.isFile) {
            throw IllegalStateException("rootfs 初始化失败: ${resolv.absolutePath} 不是常规文件")
        }

        // 工作区目录初始化（对齐 12-10 草案）
        layout.mkdirs()
        File(rootDir, "root/.bashrc").apply {
            parentFile?.mkdirs()
            if (!exists()) writeText("export PS1='[aibox:\\W]# '\nexport LANG=C.UTF-8\nexport PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin\n")
        }
    }

    /** 删除已存在的文件或悬空符号链接（File.exists() 对悬空 symlink 返回 false，需配合 isSymbolicLink）。 */
    private fun deleteIfExistsOrSymlink(file: File) {
        if (file.exists() || java.nio.file.Files.isSymbolicLink(file.toPath())) file.delete()
    }
}
