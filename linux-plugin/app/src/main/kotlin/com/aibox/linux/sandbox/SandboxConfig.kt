package com.aibox.linux.sandbox

import java.io.File

/**
 * 完整迷你 Linux 沙盒的静态配置。
 *
 * 下载源均于 2026-12-22 实测可达并带 sha256：
 *  - proot / libtalloc / libandroid-shmem：USTC Termux 镜像（Termux 官方维护，兼容新版 Android）
 *  - Debian bookworm arm64 rootfs：清华 LXC 镜像（glibc，~90MB，含 sha256）
 *
 * 为什么不用静态 proot：proot-me v5.3.0 arm64-static 已 404；Termux 维护版是动态链接
 * libtalloc/libandroid-shmem，需一并解包并设 LD_LIBRARY_PATH + PROOT_LOADER。
 */
object SandboxConfig {
    const val VERSION = "0.4.1"

    private const val TERMUX_MIRROR = "https://mirrors.ustc.edu.cn/termux/apt/termux-main"
    private const val LXC_MIRROR = "https://mirrors.tuna.tsinghua.edu.cn/lxc-images"

    data class Asset(
        val id: String,
        val url: String,
        val size: Long,
        val sha256: String,
        val fileName: String
    )

    /** 底座四个必需资源（合计约 95MB） */
    val CORE_ASSETS: List<Asset> = listOf(
        Asset(
            id = "proot",
            url = "$TERMUX_MIRROR/pool/main/p/proot/proot_5.1.107.105_aarch64.deb",
            size = 116476,
            sha256 = "da329490a50b9708d3be17357013cb3cd1c20b84c1849b51d437cb19ea2b1439",
            fileName = "proot.deb"
        ),
        Asset(
            id = "libtalloc",
            url = "$TERMUX_MIRROR/pool/main/libt/libtalloc/libtalloc_2.6.0_aarch64.deb",
            size = 34444,
            sha256 = "9e1a28ccd53d96cf3f45ee51275f006f642cada4ee551dc38a1a96d4978d753d",
            fileName = "libtalloc.deb"
        ),
        Asset(
            id = "libandroid-shmem",
            url = "$TERMUX_MIRROR/pool/main/liba/libandroid-shmem/libandroid-shmem_0.7_aarch64.deb",
            size = 7216,
            sha256 = "0da3a24d558b93c92bcf8d611e0826a99ff96e396b148e6cdf33b47c47c57ff6",
            fileName = "libandroid-shmem.deb"
        ),
        Asset(
            id = "rootfs",
            url = "$LXC_MIRROR/images/debian/bookworm/arm64/default/20261218_05:24/rootfs.tar.xz",
            size = 94956700,
            sha256 = "d5fe965b685b9abcb8948395d081260169066c435951cdadd07160cd310ac8b4",
            fileName = "rootfs.tar.xz"
        )
    )

    /** P0 必装工具（决策文档 §6.2）：高频、低体积、输出好解析 */
    val P0_PACKAGES = listOf(
        "ripgrep", "jq", "fd-find", "tree",
        "curl", "wget", "unzip", "tar", "p7zip-full",
        "python3", "ca-certificates"
    )

    /** P1 人接手关键 + 观测 */
    val P1_PACKAGES = listOf("tmux", "fzf", "nano", "htop", "watch")

    /** 桌面栈（轻量拼装，不装 GNOME/KDE/LXQt） */
    val DESKTOP_PACKAGES = listOf(
        "xvfb", "openbox", "tint2", "pcmanfm", "openbox-menu",
        "x11vnc", "xdotool", "chromium", "fonts-dejavu-core"
    )

    /** P2 按需模块：不进 base，用户显式安装 */
    val P2_PACKAGES = listOf("yt-dlp", "aria2", "httpie", "bat", "rsync")

    // 会话仲裁相关端口：仅回环，不暴露局域网（决策文档 §6）
    const val DISPLAY = ":99"
    const val CDP_PORT = 9222
    const val VNC_PORT = 5900
    const val DEFAULT_COMMAND_TIMEOUT_MS = 15_000L

    fun layout(baseDir: File): Layout {
        val root = File(baseDir, "sandbox")
        return Layout(
            root = root,
            downloads = File(root, "downloads"),
            bin = File(root, "bin"),
            lib = File(root, "bin/lib"),
            rootfs = File(root, "rootfs"),
            workspace = File(root, "workspace"),
            sessions = File(root, "workspace/sessions"),
            scripts = File(root, "workspace/scripts"),
            browserProfile = File(root, "workspace/browser"),
            inbox = File(root, "workspace/inbox"),
            outbox = File(root, "workspace/outbox"),
            artifacts = File(root, "workspace/artifacts"),
            tmp = File(root, "tmp")
        )
    }

    data class Layout(
        val root: File,
        val downloads: File,
        val bin: File,
        val lib: File,
        val rootfs: File,
        val workspace: File,
        val sessions: File,
        val scripts: File,
        val browserProfile: File,
        val inbox: File,
        val outbox: File,
        val artifacts: File,
        val tmp: File
    ) {
        fun mkdirs() {
            listOf(
                root, downloads, bin, lib, rootfs, workspace,
                sessions, scripts, browserProfile, inbox, outbox, artifacts, tmp
            ).forEach { it.mkdirs() }
        }

        /** 路径白名单校验：canonicalize 后必须仍在 workspace 内（沿用第 16 节防逃逸） */
        fun resolveAllowed(relative: String): File? {
            val ws = workspace.canonicalFile
            val target = File(ws, relative).canonicalFile
            return target.takeIf { it == ws || it.path.startsWith(ws.path + File.separator) }
        }

        val prootBinary: File get() = File(bin, "proot")
        /** Termux deb 解包映射：usr/libexec/proot/loader -> bin/libexec/proot/loader */
        val prootLoader: File get() = File(bin, "libexec/proot/loader")
        val installedMarker: File get() = File(root, ".installed")
    }
}
