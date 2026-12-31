package com.aibox.domain.linux

import android.content.Context
import android.os.StatFs
import com.aibox.util.log.LogSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

data class LinuxComponentSpec(
    val id: String,
    val title: String,
    val subtitle: String,
    val verifyExpr: String,
    val debianPackages: List<String>,
    val alpinePackages: List<String>,
    val debianDownloadLabel: String,
    val alpineDownloadLabel: String,
    val debianRequiredBytes: Long,
    val alpineRequiredBytes: Long
) {
    fun packagesFor(distroId: String): List<String> =
        if (distroId == "alpine") alpinePackages else debianPackages

    fun downloadLabel(distroId: String): String =
        if (distroId == "alpine") alpineDownloadLabel else debianDownloadLabel

    fun requiredBytes(distroId: String): Long =
        if (distroId == "alpine") alpineRequiredBytes else debianRequiredBytes
}

data class LinuxComponentState(
    val installedIds: Set<String> = emptySet(),
    val distroId: String = "",
    val installing: Boolean = false,
    val currentComponentId: String? = null,
    val progress: Float = 0f,
    val stage: String = "",
    val logTail: String = "",
    val lastError: String? = null,
    val verifying: Boolean = false
)

/**
 * Linux 按需组件中心：工作区内置，系统、必备工具、Chromium 浏览器栈、轻桌面栈全部按需下载。
 *
 * - 只通过包管理器（apt / apk）在已安装的 Linux 底座内安装，APK 不含任何组件本体；
 * - 装前磁盘预检、过程进度与日志实时可见、可取消（杀掉容器内包管理进程）；
 * - 组件状态以 `command -v` 实际自检为准并持久化，重装/卸载底座后自动失效；
 * - 卸载组件只卸载对应软件包，绝不动 `/workspace` 用户文件。
 */
class LinuxComponentManager(
    private val appContext: Context,
    private val runtime: ProotLinuxRuntime,
    private val ws: LinuxWorkspaceManager
) {
    private val prefs by lazy {
        appContext.getSharedPreferences("linux_components_prefs", Context.MODE_PRIVATE)
    }
    private val mutex = Mutex()
    private val cancelFlag = AtomicBoolean(false)

    private val _state = MutableStateFlow(LinuxComponentState())
    val state: StateFlow<LinuxComponentState> = _state.asStateFlow()

    fun syncDistro(distroId: String?) {
        val id = distroId.orEmpty()
        val saved = savedSet(id)
        if (_state.value.distroId != id || _state.value.installedIds != saved) {
            _state.value = _state.value.copy(distroId = id, installedIds = saved)
        }
    }

    private fun savedSet(distroId: String): Set<String> {
        if (distroId.isBlank()) return emptySet()
        return prefs.getStringSet("installed_$distroId", emptySet()).orEmpty()
    }

    private fun saveSet(distroId: String, set: Set<String>) {
        prefs.edit().putStringSet("installed_$distroId", HashSet(set)).apply()
    }

    fun requestCancel() {
        if (_state.value.installing) {
            cancelFlag.set(true)
            _state.value = _state.value.copy(stage = _state.value.stage + "（正在取消并终止包管理进程…）")
        }
    }

    /** 用真实命令检测已安装组件是否仍可用（不轻信标记）。 */
    suspend fun verifyInstalled(distroId: String): Set<String> = withContext(Dispatchers.IO) {
        if (!runtime.isInstalled(distroId)) {
            saveSet(distroId, emptySet())
            syncDistro(distroId)
            return@withContext emptySet()
        }
        _state.value = _state.value.copy(verifying = true, distroId = distroId)
        val still = mutableSetOf<String>()
        for (spec in specs) {
            if (spec.id !in savedSet(distroId)) continue
            val r = runtime.exec(spec.verifyExpr, timeoutMs = 20_000L, distroId = distroId)
            if (r.exitCode == 0) still.add(spec.id)
            else LogSystem.warn(TAG, "component verify failed: ${spec.id} on $distroId -> ${r.stderr.take(120)}")
        }
        saveSet(distroId, still)
        _state.value = _state.value.copy(distroId = distroId, installedIds = still, verifying = false)
        still
    }

    /**
     * 安装指定组件列表（桌面组件会自动带上浏览器栈作为前置，保证用户拿到手就有可用桌面）。
     * 结果返回首个失败的明确原因或全部成功。
     */
    suspend fun installComponents(ids: List<String>, distroId: String): Result<Unit> = mutex.withLock {
        withContext(Dispatchers.IO) {
            val ordered = normalizeInstallOrder(ids)
            if (ordered.isEmpty()) return@withContext Result.success(Unit)
            if (!runtime.isInstalled(distroId)) {
                val msg = "尚未安装 Linux 系统底座（$distroId），请先在「概览与底座」安装后再按需安装组件"
                _state.value = _state.value.copy(lastError = msg)
                return@withContext Result.failure(IllegalStateException(msg))
            }
            runtime.prepareProotBinaries()
            runtime.ensurePackagePrereqs(distroId)

            // 磁盘空间预检：未装组件所需安装后空间总和 * 1.3 缓冲
            val already = savedSet(distroId)
            var needBytes = 0L
            for (id in ordered) {
                if (id !in already) needBytes += (specs.first { it.id == id }.requiredBytes(distroId))
            }
            needBytes = (needBytes * 1.3).toLong()
            val freeBytes = runCatching { StatFs(ws.workspaceRoot.absolutePath).availableBytes }.getOrDefault(Long.MAX_VALUE)
            if (needBytes > 0 && freeBytes < needBytes) {
                val msg = "存储空间不足：本次组件安装约需预留 %.1f GB，当前可用仅 %.1f GB。请清理手机存储或先卸载其他组件。".format(
                    needBytes / 1073741824.0, freeBytes / 1073741824.0
                )
                _state.value = _state.value.copy(lastError = msg)
                return@withContext Result.failure(IllegalStateException(msg))
            }

            cancelFlag.set(false)
            val doneNow = already.toMutableSet()
            _state.value = _state.value.copy(
                installing = true, distroId = distroId, installedIds = already,
                progress = 0f, lastError = null, logTail = "", stage = "准备安装 ${ordered.size} 个组件包组…"
            )

            try {
                for ((index, compId) in ordered.withIndex()) {
                    if (cancelFlag.get()) throw InterruptedException("用户已取消安装")
                    val spec = specs.first { it.id == compId }
                    val baseFrac = index.toFloat() / ordered.size
                    _state.value = _state.value.copy(
                        currentComponentId = compId,
                        progress = baseFrac,
                        stage = "正在更新软件源并安装：${spec.title}（${spec.downloadLabel(distroId)}）…"
                    )
                    val cmd = buildInstallCommand(distroId, spec.packagesFor(distroId))
                    val r = runtime.exec(
                        cmd,
                        cwd = "",
                        timeoutMs = 1_500_000L, // 25 分钟上限，覆盖大体积桌面栈慢网下载
                        shouldCancel = { cancelFlag.get() },
                        distroId = distroId
                    )
                    val combined = (r.stdout + "\n" + r.stderr).trim()
                    val tail = combined.takeLast(3500)
                    _state.value = _state.value.copy(logTail = tail)

                    if (cancelFlag.get() || r.cancelled) throw InterruptedException("用户已取消安装")
                    if (!r.success) {
                        val detail = (r.stderr.ifBlank { r.stdout }).trim().lines()
                            .filter { it.isNotBlank() }.takeLast(8).joinToString("\n")
                        throw IllegalStateException("${spec.title} 安装失败（退出码 ${r.exitCode}）：\n$detail")
                    }

                    // 安装后真自检（不只看包管理器退出码）
                    _state.value = _state.value.copy(
                        progress = ((index + 0.85f) / ordered.size).coerceAtMost(0.99f),
                        stage = "自检 ${spec.title} 可执行文件…"
                    )
                    val chk = runtime.exec(spec.verifyExpr, timeoutMs = 30_000L, distroId = distroId)
                    if (chk.exitCode != 0) {
                        throw IllegalStateException(
                            "${spec.title} 包管理器返回成功但自检未通过，输出：${(chk.stderr + chk.stdout).take(400)}"
                        )
                    }
                    doneNow.add(compId)
                    saveSet(distroId, doneNow)
                    _state.value = _state.value.copy(installedIds = doneNow.toSet())
                }
                _state.value = _state.value.copy(
                    installing = false, currentComponentId = null, progress = 1f,
                    stage = "全部所选组件已安装并通过自检", lastError = null
                )
                Result.success(Unit)
            } catch (t: Throwable) {
                LogSystem.error(TAG, "installComponents failed", t)
                val msg = t.message ?: t.javaClass.simpleName
                _state.value = _state.value.copy(
                    installing = false, currentComponentId = null, lastError = msg,
                    stage = if (t is InterruptedException) "已取消安装" else "安装未完成（可重试）"
                )
                Result.failure(t)
            }
        }
    }

    /** 卸载某个组件包组（保留工作区用户文件；桌面依赖浏览器包时提示由包管理器自行处理依赖）。 */
    suspend fun uninstallComponent(id: String, distroId: String): Result<Unit> = mutex.withLock {
        withContext(Dispatchers.IO) {
            val spec = specs.firstOrNull { it.id == id }
                ?: return@withContext Result.failure(IllegalArgumentException("未知组件 $id"))
            if (_state.value.installing) {
                return@withContext Result.failure(IllegalStateException("安装任务进行中，请稍后再卸载"))
            }
            _state.value = _state.value.copy(installing = true, distroId = distroId, currentComponentId = id,
                stage = "正在卸载 ${spec.title}（保留工作区文件）…", lastError = null)
            val pkgs = spec.packagesFor(distroId).joinToString(" ")
            val cmd = if (distroId == "alpine") {
                "apk del $pkgs; rc=\$?; exit \$rc"
            } else {
                "DEBIAN_FRONTEND=noninteractive apt-get remove -y $pkgs; rc=\$?; apt-get clean; exit \$rc"
            }
            val r = runtime.exec(cmd, timeoutMs = 300_000L, distroId = distroId)
            val next = savedSet(distroId) - id
            // 卸载浏览器栈时桌面栈的浏览器前置也没了，标记同步移除桌面栈（若桌面自检还成立则不删）
            val finalSet = if (id == "browser" && "desktop" in next) {
                val chk = runtime.exec(specs.first { it.id == "desktop" }.verifyExpr, timeoutMs = 20_000L, distroId = distroId)
                if (chk.exitCode == 0) next else next - "desktop"
            } else next
            saveSet(distroId, finalSet)
            _state.value = _state.value.copy(
                installing = false, currentComponentId = null, installedIds = finalSet,
                stage = if (r.success) "已卸载 ${spec.title}" else "卸载返回非零退出码（部分包可能已移除）",
                lastError = if (r.success) null else (r.stderr.ifBlank { r.stdout }).takeLast(500)
            )
            if (r.success) Result.success(Unit)
            else Result.failure(IllegalStateException(r.stderr.takeLast(300)))
        }
    }

    private fun normalizeInstallOrder(ids: List<String>): List<String> {
        val set = ids.toMutableSet()
        if ("desktop" in set) set.add("browser") // 轻桌面默认叠在浏览器栈之上，一次配齐 Xvfb+Chromium+窗口管理
        val order = listOf("tools", "browser", "desktop")
        return order.filter { it in set }
    }

    private fun buildInstallCommand(distroId: String, pkgs: List<String>): String {
        val list = pkgs.joinToString(" ")
        return if (distroId == "alpine") {
            "apk update && apk add --no-cache $list"
        } else {
            "apt-get update -y && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends " +
                "-o Dpkg::Options::=--force-confold $list; rc=\$?; apt-get clean; rm -rf /var/lib/apt/lists/*; exit \$rc"
        }
    }

    companion object {
        private const val TAG = "aibox.linux.components"

        val specs = listOf(
            LinuxComponentSpec(
                id = "tools",
                title = "必备工具包",
                subtitle = "python3、ripgrep、jq、curl、wget、tar、7z、tree、procps 等常用命令行工具",
                verifyExpr = "command -v python3 >/dev/null 2>&1 && command -v curl >/dev/null 2>&1",
                debianPackages = listOf(
                    "python3", "python3-pip", "ripgrep", "jq", "fd-find", "tree", "curl", "wget",
                    "unzip", "tar", "p7zip-full", "ca-certificates", "procps", "bash", "coreutils"
                ),
                alpinePackages = listOf(
                    "python3", "py3-pip", "ripgrep", "jq", "fd", "tree", "curl", "wget",
                    "unzip", "tar", "7zip", "ca-certificates", "procps", "bash", "coreutils"
                ),
                debianDownloadLabel = "约 30MB 下载 / 约 110MB 占用",
                alpineDownloadLabel = "约 12MB 下载 / 约 35MB 占用",
                debianRequiredBytes = 180_000_000L,
                alpineRequiredBytes = 80_000_000L
            ),
            LinuxComponentSpec(
                id = "browser",
                title = "Chromium 浏览器栈",
                subtitle = "Chromium + Xvfb 虚拟显示 + 中英文字体（供 AI 无头/虚拟屏浏览、截图、CDP 控制，不含窗口桌面）",
                verifyExpr = "{ command -v chromium || command -v chromium-browser; } >/dev/null 2>&1 && command -v Xvfb >/dev/null 2>&1",
                debianPackages = listOf(
                    "chromium", "xvfb", "x11-utils", "fonts-dejavu-core", "fonts-noto-cjk",
                    "ca-certificates", "procps"
                ),
                alpinePackages = listOf(
                    "chromium", "xvfb", "font-dejavu", "font-noto-cjk", "ca-certificates", "procps"
                ),
                debianDownloadLabel = "约 250MB 下载 / 约 880MB 占用",
                alpineDownloadLabel = "约 215MB 下载 / 约 450MB 占用",
                debianRequiredBytes = 1_200_000_000L,
                alpineRequiredBytes = 700_000_000L
            ),
            LinuxComponentSpec(
                id = "desktop",
                title = "轻桌面环境 + 远程画面（noVNC）",
                subtitle = "Openbox + tint2 + xdotool/scrot + x11vnc + noVNC/websockify（叠装于浏览器栈之上，可在 App 内看桌面、触控接管，并供 AI 观察屏幕与操控）",
                verifyExpr = "command -v openbox >/dev/null 2>&1 && command -v x11vnc >/dev/null 2>&1 && command -v websockify >/dev/null 2>&1 && command -v scrot >/dev/null 2>&1",
                debianPackages = listOf(
                    "openbox", "tint2", "xdotool", "scrot", "x11vnc", "novnc", "websockify"
                ),
                alpinePackages = listOf(
                    "openbox", "tint2", "xdotool", "scrot", "x11vnc", "novnc", "websockify"
                ),
                debianDownloadLabel = "增量约 30~60MB 下载（会自动补装浏览器栈）",
                alpineDownloadLabel = "增量约 40MB 下载（会自动补装浏览器栈）",
                debianRequiredBytes = 300_000_000L,
                alpineRequiredBytes = 250_000_000L
            )
        )
    }
}
