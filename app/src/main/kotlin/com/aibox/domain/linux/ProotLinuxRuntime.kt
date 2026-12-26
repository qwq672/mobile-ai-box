package com.aibox.domain.linux

import android.content.Context
import com.aibox.util.log.LogSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

data class LinuxDistroSpec(
    val id: String,
    val label: String,
    val subtitle: String,
    val urls: List<String>,
    val expectedSize: Long,
    val sha256: String,
    val isXz: Boolean
)

data class LinuxRuntimeStatus(
    val activeDistro: String? = null,
    val installedIds: Set<String> = emptySet(),
    val installing: Boolean = false,
    val progress: Float = 0f,
    val stage: String = "",
    val lastError: String? = null,
    val prootReady: Boolean = false
)

data class LinuxExecResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val elapsedMs: Long,
    val modeLabel: String,
    val timedOut: Boolean = false,
    val cancelled: Boolean = false
) {
    val success: Boolean get() = exitCode == 0 && !timedOut
}

/**
 * 宿主内置 proot + Linux rootfs 运行时（零独立插件依赖）。
 *
 * - proot（Termux arm64 构建，DT_NEEDED 仅 libtalloc/libandroid-shmem/libc）随主包 assets 内置，
 *   首次使用时释放到 `filesDir/linux-runtime/` 并赋可执行权限，直接由系统 `/system/bin/linker64` 加载。
 * - 支持两种底座：
 *   - Alpine 3.21 minirootfs（3.8MB，秒装，musl + busybox + apk）
 *   - Debian 12 bookworm rootfs（95MB，glibc + apt 全套生态，纯 Java XZ 解压）
 * - 未安装底座时 `exec` 自动回退宿主 `/system/bin/sh` 真进程（在工作区内执行 toybox shell），
 *   保证终端与工作区开箱即可使用，而不是只写文件不下命令。
 */
class ProotLinuxRuntime(
    private val appContext: Context,
    private val workspaceManager: LinuxWorkspaceManager
) {
    private val runtimeRoot: File by lazy { File(appContext.filesDir, "linux-runtime") }
    private val prootDir: File get() = File(runtimeRoot, "proot")
    // Android 10+（targetSdk >= 29）SELinux 禁止 execve 应用私有 files 目录内的文件（app_data_file，报 error=13）。
    // proot / proot-loader 以 libproot.so / libproot-loader.so 名义放入 jniLibs，由安装器解压到 nativeLibraryDir 执行。
    private val prootBin: File get() = File(appContext.applicationInfo.nativeLibraryDir, "libproot.so")
    private val prootLoader: File get() = File(appContext.applicationInfo.nativeLibraryDir, "libproot-loader.so")
    private val prootLibDir: File get() = File(prootDir, "lib")
    private val skillsBindDir: File get() = File(appContext.filesDir, "skills")
    private val prootTmpDir: File get() = File(runtimeRoot, "tmp")
    private val archiveCacheDir: File get() = File(runtimeRoot, "archives")

    private val prefs by lazy { appContext.getSharedPreferences("linux_sandbox_prefs", Context.MODE_PRIVATE) }

    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val installMutex = Mutex()
    private val repairMutex = Mutex()


    private val _status = MutableStateFlow(computeInitialStatus())
    val status: StateFlow<LinuxRuntimeStatus> = _status.asStateFlow()

    private fun computeInitialStatus(): LinuxRuntimeStatus {
        val installed = specs.filter { isInstalled(it.id) }.map { it.id }.toSet()
        val preferred = prefs.getString("active_distro", null)
        val active = when {
            preferred != null && preferred in installed -> preferred
            "alpine" in installed -> "alpine"
            else -> installed.firstOrNull()
        }
        return LinuxRuntimeStatus(
            activeDistro = active,
            installedIds = installed,
            prootReady = isProotReady()
        )
    }

    private fun refreshStatus() {
        val prev = _status.value
        _status.value = prev.copy(
            activeDistro = resolveActiveDistro(),
            installedIds = specs.filter { isInstalled(it.id) }.map { it.id }.toSet(),
            prootReady = isProotReady()
        )
    }

    private fun updateStatus(transform: (LinuxRuntimeStatus) -> LinuxRuntimeStatus) {
        _status.value = transform(_status.value)
    }

    private fun resolveActiveDistro(): String? {
        val pref = prefs.getString("active_distro", null)
        if (pref != null && isInstalled(pref)) return pref
        val installed = specs.map { it.id }.filter { isInstalled(it) }
        return installed.firstOrNull()
    }

    fun setActiveDistro(id: String) {
        require(specs.any { it.id == id }) { "未知发行版 $id" }
        require(isInstalled(id)) { "底座尚未安装：$id" }
        prefs.edit().putString("active_distro", id).apply()
        refreshStatus()
    }

    fun isInstalled(distroId: String): Boolean {
        val rootfs = rootfsDir(distroId)
        return File(rootfs, MARKER).isFile && File(rootfs, "bin/sh").let { it.exists() || java.nio.file.Files.isSymbolicLink(it.toPath()) }
    }

    fun rootfsDir(distroId: String): File = File(runtimeRoot, "rootfs-$distroId")

    fun isProotReady(): Boolean = runCatching {
        prootBin.isFile && prootBin.canExecute() && prootLoader.isFile
    }.getOrDefault(false)

    suspend fun prepareProotBinaries(): Unit = withContext(Dispatchers.IO) {
        prootLibDir.mkdirs()
        prootTmpDir.mkdirs()
        skillsBindDir.mkdirs()
        copyAssetIfNeeded("linux/libtalloc.so.2", File(prootLibDir, "libtalloc.so.2"), 0x1a4) // 0644
        copyAssetIfNeeded("linux/libandroid-shmem.so", File(prootLibDir, "libandroid-shmem.so"), 0x1a4) // 0644
        runCatching { android.system.Os.chmod(prootTmpDir.absolutePath, 0x1ff) }
        prootTmpDir.setWritable(true, false)
        if (!prootBin.isFile || !prootLoader.isFile) {
            throw IllegalStateException("proot 可执行文件未在安装包 nativeLibraryDir 中找到（需 arm64-v8a 真机安装包）：${prootBin.absolutePath}")
        }
        refreshStatus()
    }

    private fun copyAssetIfNeeded(assetPath: String, dest: File, mode: Int) {
        val assetSize = runCatching {
            appContext.assets.openFd(assetPath).use { it.length }
        }.getOrDefault(-1L)
        val needCopy = !dest.exists() || (assetSize > 0L && dest.length() != assetSize)
        if (needCopy) {
            val tmp = File(dest.parentFile, dest.name + ".part")
            appContext.assets.open(assetPath).use { ins ->
                tmp.outputStream().use { out -> ins.copyTo(out) }
            }
            if (dest.exists() || java.nio.file.Files.isSymbolicLink(dest.toPath())) dest.delete()
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
        }
        runCatching { android.system.Os.chmod(dest.absolutePath, mode) }
            .onFailure { dest.setExecutable((mode and 0b001_001_001) != 0, false); dest.setReadable(true, false) }
    }

    suspend fun installBase(distroId: String): Result<Unit> = installMutex.withLock {
        withContext(Dispatchers.IO) {
            val spec = specs.firstOrNull { it.id == distroId }
                ?: return@withContext Result.failure(IllegalArgumentException("未知发行版：$distroId"))
            if (_status.value.installing) {
                return@withContext Result.failure(IllegalStateException("已有底座安装任务正在进行"))
            }
            updateStatus { it.copy(installing = true, progress = 0f, stage = "准备下载 ${spec.label}", lastError = null) }
            var tempExtractDir: File? = null
            try {
                workspaceManager.ensureLayout()
                prepareProotBinaries()
                archiveCacheDir.mkdirs()
                val archiveFile = File(archiveCacheDir, if (spec.isXz) "$distroId-rootfs.tar.xz" else "$distroId-rootfs.tar.gz")

                val prevSha = prefs.getString("rootfs_sha256_${spec.id}", null)
                val cachedOk = archiveFile.exists() && archiveFile.length() > 0 &&
                    sha256Of(archiveFile).let { d -> d.equals(spec.sha256, ignoreCase = true) || (prevSha != null && d.equals(prevSha, ignoreCase = true)) }
                if (!cachedOk) {
                    if (archiveFile.exists()) archiveFile.delete()
                    downloadWithMirrors(spec, archiveFile)
                } else {
                    LogSystem.info(TAG, "installBase: cached archive sha256 matched for $distroId")
                    updateStatus { it.copy(stage = "本地缓存压缩包校验通过，跳过下载", progress = 0.55f) }
                }

                val newDir = File(runtimeRoot, "rootfs-$distroId.new")
                if (newDir.exists()) newDir.deleteRecursively()
                newDir.mkdirs()
                tempExtractDir = newDir

                updateStatus { it.copy(stage = "正在解压 ${spec.label}（保持权限与符号链接）…", progress = 0.56f) }
                extractRootfs(archiveFile, newDir, spec.isXz) { extractedBytes ->
                    val approxTotal = if (spec.isXz) 300_000_000L else 9_500_000L
                    val frac = (0.56 + 0.34 * (extractedBytes.toDouble() / approxTotal).coerceAtMost(1.0)).toFloat()
                    updateStatus { it.copy(progress = frac) }
                }

                updateStatus { it.copy(stage = "配置 DNS、国内软件源与工作目录…", progress = 0.93f) }
                configureRootfs(newDir, spec)

                val finalDir = rootfsDir(distroId)
                val oldBackup = File(runtimeRoot, "rootfs-$distroId.old")
                if (oldBackup.exists()) oldBackup.deleteRecursively()
                if (finalDir.exists()) {
                    if (!finalDir.renameTo(oldBackup)) finalDir.deleteRecursively()
                }
                if (!newDir.renameTo(finalDir)) {
                    throw IllegalStateException("目录重命名失败：${newDir.absolutePath} -> ${finalDir.absolutePath}")
                }
                if (oldBackup.exists()) oldBackup.deleteRecursively()
                tempExtractDir = null

                prefs.edit().putString("active_distro", spec.id).remove("rootfs_modes_v2_" + spec.id).apply()
                // 安装包较大：装完即可，保留压缩包供重装免下载；超过双份则清理其他非当前归档
                updateStatus {
                    it.copy(
                        activeDistro = spec.id,
                        installing = false,
                        progress = 1f,
                        stage = "${spec.label} 安装完成",
                        lastError = null
                    )
                }
                refreshStatus()
                LogSystem.info(TAG, "installBase success: $distroId")
                Result.success(Unit)
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (t: Throwable) {
                LogSystem.error(TAG, "installBase failed: $distroId", t)
                runCatching { tempExtractDir?.deleteRecursively() }
                updateStatus {
                    it.copy(
                        installing = false,
                        stage = "安装未完成",
                        lastError = "${t.javaClass.simpleName}: ${t.message ?: "未知错误"}"
                    )
                }
                Result.failure(t)
            }
        }
    }

    /** 从本地 SAF URI 导入用户自备 rootfs 压缩包（支持 .tar.gz / .tgz / .tar.xz，按 magic bytes 识别 xz）。 */
    suspend fun importBaseArchive(distroId: String, uri: android.net.Uri): Result<Unit> = installMutex.withLock {
        withContext(Dispatchers.IO) {
            val spec = specs.firstOrNull { it.id == distroId }
                ?: return@withContext Result.failure(IllegalArgumentException("未知发行版：$distroId"))
            updateStatus { it.copy(installing = true, progress = 0.02f, stage = "正在读取本地压缩包…", lastError = null) }
            var tempExtractDir: File? = null
            try {
                prepareProotBinaries()
                archiveCacheDir.mkdirs()
                val tmpArchive = File(archiveCacheDir, "$distroId-import.part")
                if (tmpArchive.exists()) tmpArchive.delete()
                appContext.contentResolver.openInputStream(uri)?.use { ins ->
                    tmpArchive.outputStream().use { out -> ins.copyTo(out, 256 * 1024) }
                } ?: throw IllegalStateException("无法打开所选文件")
                val isXz = runCatching {
                    val head = ByteArray(6)
                    FileInputStream(tmpArchive).use { it.read(head) }
                    head[0] == 0xFD.toByte() && head[1] == 0x37.toByte() && head[2] == 0x7A.toByte() && head[3] == 0x58.toByte()
                }.getOrDefault(false)
                val archiveFile = File(archiveCacheDir, "$distroId-import.${if (isXz) "tar.xz" else "tar.gz"}")
                if (archiveFile.exists()) archiveFile.delete()
                tmpArchive.renameTo(archiveFile)

                val newDir = File(runtimeRoot, "rootfs-$distroId.new")
                if (newDir.exists()) newDir.deleteRecursively()
                newDir.mkdirs()
                tempExtractDir = newDir
                updateStatus { it.copy(stage = "正在解压本地底座包…", progress = 0.4f) }
                extractRootfs(archiveFile, newDir, isXz) { extractedBytes ->
                    val approxTotal = if (isXz) 300_000_000L else 100_000_000L
                    val frac = (0.4 + 0.5 * (extractedBytes.toDouble() / approxTotal).coerceAtMost(1.0)).toFloat()
                    updateStatus { it.copy(progress = frac) }
                }
                updateStatus { it.copy(stage = "配置 DNS、软件源与权限…", progress = 0.93f) }
                configureRootfs(newDir, spec)
                val finalDir = rootfsDir(distroId)
                if (finalDir.exists()) finalDir.deleteRecursively()
                if (!newDir.renameTo(finalDir)) throw IllegalStateException("目录重命名失败")
                tempExtractDir = null
                prefs.edit().putString("active_distro", spec.id).apply()
                updateStatus {
                    it.copy(activeDistro = spec.id, installing = false, progress = 1f,
                        stage = "${spec.label} 本地导入完成", lastError = null)
                }
                refreshStatus()
                Result.success(Unit)
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (t: Throwable) {
                runCatching { tempExtractDir?.deleteRecursively() }
                updateStatus { it.copy(installing = false, stage = "导入失败", lastError = "${t.javaClass.simpleName}: ${t.message ?: "未知错误"}") }
                Result.failure(t)
            }
        }
    }

    suspend fun uninstallBase(distroId: String): Unit = withContext(Dispatchers.IO) {
        installMutex.withLock {
            File(runtimeRoot, "rootfs-$distroId.new").deleteRecursively()
            rootfsDir(distroId).deleteRecursively()
            if (prefs.getString("active_distro", null) == distroId) {
                prefs.edit().remove("active_distro").apply()
            }
            // 工作区与上传文件保留不动
            refreshStatus()
            updateStatus { it.copy(stage = "已卸载底座（工作区与上传文件完整保留）") }
        }
    }

    /**
     * LXC 镜像站会定期滚动删除旧日期目录（写死日期目录约一周后 404）。
     * 对 Debian 动态抓取目录列表拼最新 dated URL 放前面，固定 URL 作后备。
     */
    private fun resolveCandidateUrls(spec: LinuxDistroSpec): List<Pair<String, Boolean>> {
        val result = ArrayList<Pair<String, Boolean>>()
        val seen = HashSet<String>()
        if (spec.id == "debian") {
            val baseDirs = listOf(
                "https://mirrors.tuna.tsinghua.edu.cn/lxc-images/images/debian/bookworm/arm64/default/",
                "https://images.linuxcontainers.org/images/debian/bookworm/arm64/default/"
            )
            for (base in baseDirs) {
                val latest = runCatching {
                    val req = Request.Builder().url(base).header("User-Agent", "AIBox-Linux-Sandbox/1.0").get().build()
                    http.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@use null
                        val html = resp.body?.string() ?: return@use null
                        Regex("""href=["']?(?:\./)?(\d{8}_[0-9:]+(?:%3A[0-9]+)?)/?["']""", RegexOption.IGNORE_CASE)
                            .findAll(html).map { it.groupValues[1] }.maxOrNull()
                    }
                }.getOrNull()
                if (latest != null) {
                    val clean = latest.replace(":", "%3A")
                    val url = base + clean + "/rootfs.tar.xz"
                    if (seen.add(url)) result.add(url to false)
                }
            }
        }
        for (u in spec.urls) {
            if (seen.add(u)) result.add(u to true)
        }
        return result
    }

    private fun downloadWithMirrors(spec: LinuxDistroSpec, outFile: File) {
        var lastError: Throwable? = null
        val candidates = resolveCandidateUrls(spec)
        for ((idx, entry) in candidates.withIndex()) {
            val (url, strictSha) = entry
            val tmp = File(outFile.parentFile, outFile.name + ".part")
            try {
                if (tmp.exists()) tmp.delete()
                updateStatus { it.copy(stage = "下载底座（镜像 ${idx + 1}/${candidates.size}）…", progress = 0.02f) }
                val req = Request.Builder().url(url).header("User-Agent", "AIBox-Linux-Sandbox/1.0").get().build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code} from $url")
                    val body = resp.body ?: throw IllegalStateException("空响应体：$url")
                    val total = body.contentLength().takeIf { it > 0 } ?: spec.expectedSize
                    body.byteStream().use { ins ->
                        tmp.outputStream().use { out ->
                            val buf = ByteArray(128 * 1024)
                            var copied = 0L
                            var lastEmitMs = 0L
                            while (true) {
                                val n = ins.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                                copied += n
                                val now = System.currentTimeMillis()
                                if (now - lastEmitMs > 120L) {
                                    lastEmitMs = now
                                    val frac = if (total > 0) (0.02 + 0.52 * (copied.toDouble() / total)).toFloat().coerceAtMost(0.54f) else 0.25f
                                    val mbDone = copied / 1048576.0
                                    val mbTotal = total / 1048576.0
                                    updateStatus {
                                        it.copy(
                                            progress = frac,
                                            stage = "下载底座：%.1f / %.1f MB（镜像 ${idx + 1}）".format(mbDone, mbTotal)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                updateStatus { it.copy(stage = "校验 SHA-256 完整性…", progress = 0.55f) }
                val digest = sha256Of(tmp)
                if (strictSha && !digest.equals(spec.sha256, ignoreCase = true)) {
                    throw IllegalStateException("SHA-256 校验失败：期望 ${spec.sha256.take(16)}… 实际 ${digest.take(16)}…（镜像可能被劫持或文件损坏）")
                }
                if (!strictSha && !digest.equals(spec.sha256, ignoreCase = true)) {
                    LogSystem.warn(TAG, "rolling mirror sha256 differs from pinned build (expected for newer LXC rebuild): ${digest.take(16)} from $url")
                }
                prefs.edit().putString("rootfs_sha256_${spec.id}", digest).apply()
                if (!tmp.renameTo(outFile)) {
                    tmp.copyTo(outFile, overwrite = true)
                    tmp.delete()
                }
                return
            } catch (t: Throwable) {
                lastError = t
                runCatching { tmp.delete() }
                LogSystem.warn(TAG, "mirror failed for ${spec.id}: $url -> ${t.message}")
            }
        }
        throw IllegalStateException("全部下载源均失败：${lastError?.message ?: "网络错误"}", lastError)
    }

    private fun sha256Of(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { ins ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun extractRootfs(archive: File, dest: File, isXz: Boolean, onProgress: (Long) -> Unit) {
        val rootCanonical = dest.canonicalFile
        val rawIn = BufferedInputStream(FileInputStream(archive))
        val decompressed: InputStream = if (isXz) XZCompressorInputStream(rawIn) else GZIPInputStream(rawIn)
        val dirModes = ArrayList<Pair<File, Int>>()
        val pendingLinks = ArrayList<Triple<File, File, Int>>()
        TarArchiveInputStream(decompressed).use { tar ->
            var entry = tar.nextTarEntry
            var bytesCopied = 0L
            while (entry != null) {
                val e = entry
                val rel = e.name.removePrefix("./").trimEnd('/')
                // 注意：必须先把当前条目处理完，最后在循环末尾再调用 nextTarEntry()！
                // 之前提前调用 nextTarEntry 导致每个文件写入的都是下一个条目的内容（ld-linux 变成了 libBrokenLocale.so.1，e_entry=0 -> SIGILL）。
                if (rel.isBlank() || rel == "." || rel.startsWith("/") || rel.split('/').any { it == ".." }) {
                    entry = tar.nextTarEntry
                    continue
                }
                val target = File(rootCanonical, rel)
                // 防符号链接穿透写入 rootfs 之外：父目录 canonical 必须在 root 内
                val parentCanonical = target.parentFile?.canonicalFile
                if (parentCanonical != null &&
                    parentCanonical.path != rootCanonical.path &&
                    !parentCanonical.path.startsWith(rootCanonical.path + File.separator)
                ) continue

                when {
                    e.isDirectory -> {
                        target.mkdirs()
                        dirModes.add(target to e.mode)
                    }
                    e.isSymbolicLink -> {
                        target.parentFile?.mkdirs()
                        deleteExisting(target)
                        runCatching {
                            java.nio.file.Files.createSymbolicLink(target.toPath(), java.nio.file.Paths.get(e.linkName))
                        }
                    }
                    e.isLink -> {
                        target.parentFile?.mkdirs()
                        val linkRel = e.linkName.removePrefix("./").trimEnd('/')
                        pendingLinks.add(Triple(target, File(rootCanonical, linkRel), e.mode))
                    }
                    e.isFile -> {
                        target.parentFile?.mkdirs()
                        // 若已有同名悬空 symlink，先删除再创建实体文件
                        deleteExisting(target)
                        val copied = FileOutputStream(target).use { out -> tar.copyTo(out) }
                        if (copied != e.size) {
                            throw IllegalStateException("解压条目字节数不匹配：$rel 期望 ${e.size} 实际 $copied")
                        }
                        bytesCopied += copied
                        applyEntryPermissions(target, e.mode)
                        onProgress(bytesCopied)
                    }
                    else -> Unit // 跳过字符/块设备等特殊节点（/dev 由宿主绑定）
                }
                entry = tar.nextTarEntry
            }
        }
        // 延后创建硬链接（兼容目标文件在归档后面才出现的顺序），再自底向上恢复目录权限（含 sticky bit）
        for ((target, linkTarget, mode) in pendingLinks) {
            runCatching {
                deleteExisting(target)
                if (linkTarget.exists() && linkTarget.canonicalFile.path.startsWith(rootCanonical.path)) {
                    java.nio.file.Files.createLink(target.toPath(), linkTarget.toPath())
                    applyEntryPermissions(target, mode)
                }
            }
        }
        dirModes.sortByDescending { it.first.path.length }
        for ((dir, mode) in dirModes) {
            applyEntryPermissions(dir, mode)
        }
        File(dest, EXTRACT_V2_MARKER).writeText("extract_version=2\n")
    }

    /**
     * 检测旧版错位解压产生的损坏底座（缺少 .aibox-extract-v2 标记），
     * 自动复用本地缓存压缩包（sha256 匹配时免下载）重新安装；缓存失效时自动走镜像下载。
     */
    suspend fun ensureBaseExtractHealthy(distroId: String): Boolean {
        if (!isInstalled(distroId)) return false
        if (File(rootfsDir(distroId), EXTRACT_V2_MARKER).isFile) return true
        return repairMutex.withLock {
            if (File(rootfsDir(distroId), EXTRACT_V2_MARKER).isFile) return@withLock true
            LogSystem.warn(TAG, "ensureBaseExtractHealthy: $distroId missing $EXTRACT_V2_MARKER (shifted extraction bug), re-installing")
            updateStatus { it.copy(stage = "检测到旧版底座文件错位，正在自动重解压修复…") }
            // 修复后恢复默认 seccomp 加速模式；若真遇到内核兼容问题，运行时自动回退逻辑仍会兜底
            setNoSeccompEnabled(false)
            val res = installBase(distroId)
            if (res.isFailure) {
                LogSystem.error(TAG, "auto repair installBase failed for $distroId", res.exceptionOrNull())
            } else {
                LogSystem.info(TAG, "auto repair installBase succeeded for $distroId")
            }
            isInstalled(distroId) && File(rootfsDir(distroId), EXTRACT_V2_MARKER).isFile
        }
    }

    suspend fun ensureAllInstalledBasesHealthy() {
        for (spec in specs) {
            if (isInstalled(spec.id) && !File(rootfsDir(spec.id), EXTRACT_V2_MARKER).isFile) {
                runCatching { ensureBaseExtractHealthy(spec.id) }
            }
        }
    }

    private fun applyEntryPermissions(file: File, mode: Int) {
        runCatching {
            val cleanMode = (mode and 0x3ff)
            android.system.Os.chmod(file.absolutePath, cleanMode)
        }.onFailure {
            file.setReadable((mode and 0x24) != 0, false)
            file.setWritable((mode and 0x80) != 0, true)
            file.setExecutable((mode and 0x49) != 0, false)
        }
    }

    private fun deleteExisting(file: File) {
        if (file.exists() || java.nio.file.Files.isSymbolicLink(file.toPath())) {
            runCatching { java.nio.file.Files.deleteIfExists(file.toPath()) }.onFailure { file.delete() }
        }
    }

    private fun configureRootfs(rootfs: File, spec: LinuxDistroSpec) {
        val resolv = File(rootfs, "etc/resolv.conf")
        resolv.parentFile?.mkdirs()
        deleteExisting(resolv)
        resolv.writeText("nameserver 223.5.5.5\nnameserver 119.29.29.29\nnameserver 1.1.1.1\n")
        check(!java.nio.file.Files.isSymbolicLink(resolv.toPath()) && resolv.isFile) {
            "resolv.conf 初始化失败（仍是符号链接）"
        }

        when (spec.id) {
            "debian" -> {
                val sources = File(rootfs, "etc/apt/sources.list")
                deleteExisting(sources)
                sources.writeText(
                    "deb http://mirrors.tuna.tsinghua.edu.cn/debian bookworm main contrib non-free-firmware\n" +
                        "deb http://mirrors.tuna.tsinghua.edu.cn/debian bookworm-updates main contrib non-free-firmware\n" +
                        "deb http://mirrors.tuna.tsinghua.edu.cn/debian-security bookworm-security main contrib non-free-firmware\n"
                )
            }
            "alpine" -> {
                val repos = File(rootfs, "etc/apk/repositories")
                deleteExisting(repos)
                repos.writeText(
                    "http://mirrors.tuna.tsinghua.edu.cn/alpine/v3.21/main\n" +
                        "http://mirrors.tuna.tsinghua.edu.cn/alpine/v3.21/community\n"
                )
            }
        }

        File(rootfs, "workspace").mkdirs()
        File(rootfs, "root").mkdirs()
        File(rootfs, "run").mkdirs()
        val tmp = File(rootfs, "tmp").apply { mkdirs() }
        runCatching { android.system.Os.chmod(tmp.absolutePath, 0x3ff) } // 01777 -> 0777

        File(rootfs, "etc/hostname").apply { writeText("aibox\n") }
        listOf("root/.profile", "root/.bashrc").forEach { rel ->
            val f = File(rootfs, rel)
            f.parentFile?.mkdirs()
            f.writeText(
                "export PS1='[aibox:\\W]# '\n" +
                    "export HOME=/root\n" +
                    "export LANG=C.UTF-8\n" +
                    "export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin\n"
            )
        }
        // 禁止 apt 安装软件包时自动启动后台守护进程（dbus/udev 等在 proot 里会因失败导致包配置 exit 非 0）
        val policyRc = File(rootfs, "usr/sbin/policy-rc.d")
        policyRc.parentFile?.mkdirs()
        policyRc.writeText("#!/bin/sh\nexit 101\n")
        policyRc.setExecutable(true, false)
        runCatching { android.system.Os.chmod(policyRc.absolutePath, 0x1ed) }

        File(rootfs, MARKER).writeText("distro=${spec.id}\ninstalledAt=${System.currentTimeMillis()}\n")
    }

    /** 供已安装旧底座在首次装包前补齐源与 policy-rc.d（修复早期 https 源在无 ca-certificates 时失败的问题）。 */
    fun ensurePackagePrereqs(distroId: String) {
        val rootfs = rootfsDir(distroId)
        val spec = specs.firstOrNull { it.id == distroId } ?: return
        val sources = File(rootfs, "etc/apt/sources.list")
        if (distroId == "debian") {
            val current = runCatching { if (sources.exists()) sources.readText() else "" }.getOrDefault("")
            if (current.contains("https://mirrors.tuna") || !current.contains("tuna")) {
                sources.writeText(
                    "deb http://mirrors.tuna.tsinghua.edu.cn/debian bookworm main contrib non-free-firmware\n" +
                        "deb http://mirrors.tuna.tsinghua.edu.cn/debian bookworm-updates main contrib non-free-firmware\n" +
                        "deb http://mirrors.tuna.tsinghua.edu.cn/debian-security bookworm-security main contrib non-free-firmware\n"
                )
            }
        } else if (distroId == "alpine") {
            val repos = File(rootfs, "etc/apk/repositories")
            val current = runCatching { if (repos.exists()) repos.readText() else "" }.getOrDefault("")
            if (current.contains("https://mirrors.tuna") || !current.contains("tuna")) {
                repos.writeText(
                    "http://mirrors.tuna.tsinghua.edu.cn/alpine/v3.21/main\n" +
                        "http://mirrors.tuna.tsinghua.edu.cn/alpine/v3.21/community\n"
                )
            }
        }
        val policyRc = File(rootfs, "usr/sbin/policy-rc.d")
        policyRc.parentFile?.mkdirs()
        if (!policyRc.exists()) policyRc.writeText("#!/bin/sh\nexit 101\n")
        policyRc.setExecutable(true, false)
        runCatching { android.system.Os.chmod(policyRc.absolutePath, 0x1ed) }
        @Suppress("UNUSED_VARIABLE")
        val unused = spec
        File(rootfs, "tmp").mkdirs()
        runCatching { android.system.Os.chmod(File(rootfs, "tmp").absolutePath, 0x3ff) }
        File(rootfs, "run").mkdirs()
    }

    fun isNoSeccompEnabled(): Boolean = prefs.getBoolean("proot_no_seccomp", false)

    fun setNoSeccompEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("proot_no_seccomp", enabled).apply()
    }

    private fun buildProotEnv(noSeccomp: Boolean): MutableMap<String, String> {
        val env = LinkedHashMap<String, String>()
        System.getenv().forEach { (k, v) -> if (k != "LD_PRELOAD" && k != "LD_LIBRARY_PATH") env[k] = v }
        env["PROOT_LOADER"] = prootLoader.absolutePath
        env["PROOT_TMP_DIR"] = prootTmpDir.absolutePath
        if (noSeccomp) env["PROOT_NO_SECCOMP"] = "1" else env.remove("PROOT_NO_SECCOMP")
        env["HOME"] = "/root"
        env["PATH"] = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
        env["TERM"] = "xterm-256color"
        env["LANG"] = "C.UTF-8"
        return env
    }

    /** 旧解压器曾把所有目录建为 0700（Android umask=077），导致非 root 的 _apt 无法读取包列表；此处对已装底座免重下一次修复。 */
    private fun ensureRootfsModesOnce(distroId: String) {
        val key = "rootfs_modes_v2_" + distroId
        if (prefs.getBoolean(key, false)) return
        val rootfs = rootfsDir(distroId)
        if (!rootfs.isDirectory) return
        runCatching {
            val rootPath = rootfs.toPath()
            java.nio.file.Files.walk(rootPath).use { stream ->
                stream.filter { java.nio.file.Files.isDirectory(it) && !java.nio.file.Files.isSymbolicLink(it) }
                    .forEach { path ->
                        runCatching {
                            val f = path.toFile()
                            val st = android.system.Os.stat(f.absolutePath)
                            val cur = st.st_mode and 0x1ff
                            val rel = rootPath.relativize(path).toString()
                            val newMode = when {
                                rel.isEmpty() -> null
                                rel == "tmp" || rel == "var/tmp" -> 0x3ff // 01777
                                rel == "root" || rel.startsWith("root/") -> null
                                cur and 0x5 != 0x5 -> 0x1ed // 0755：补齐目录对其他用户的读与进入权限
                                else -> null
                            }
                            if (newMode != null && (cur != newMode and 0x1ff || rel == "tmp" || rel == "var/tmp")) {
                                android.system.Os.chmod(f.absolutePath, newMode)
                            }
                        }
                    }
            }
        }
        prefs.edit().putBoolean(key, true).apply()
    }

    /** 判断当前命令将在什么环境执行：已装底座返回 proot，否则返回宿主 shell 兜底。 */
    fun currentModeLabel(): String {
        val active = resolveActiveDistro()
        return when (active) {
            "alpine" -> "Alpine 3.21 Linux（proot）"
            "debian" -> "Debian 12 Linux（proot）"
            else -> "宿主 Android Shell 兜底（未装底座）"
        }
    }

    private fun buildProotProcessBuilder(
        rootfsPath: String,
        insideCwd: String,
        command: String,
        noSeccomp: Boolean,
        verbose: Int
    ): ProcessBuilder {
        val args = ArrayList<String>()
        args.add(prootBin.absolutePath)
        if (verbose > 0) {
            args.add("-v")
            args.add(verbose.toString())
        }
        args.addAll(
            listOf(
                "--link2symlink",
                "--kill-on-exit",
                "-0",
                "-r", rootfsPath,
                "-b", "/dev",
                "-b", "/proc",
                "-b", "/sys",
                "-b", "${workspaceManager.workspaceRoot.absolutePath}:/workspace",
                "-b", "${skillsBindDir.absolutePath}:/skills",
                "-w", insideCwd,
                "/bin/sh", "-c", command
            )
        )
        val pb = ProcessBuilder(args)
        pb.environment().clear()
        pb.environment().putAll(buildProotEnv(noSeccomp))
        pb.directory(workspaceManager.workspaceRoot)
        pb.redirectErrorStream(false)
        return pb
    }

    private fun isProotSignalCrash(r: LinuxExecResult): Boolean {
        if (r.timedOut || r.cancelled || r.exitCode == -99) return false
        return r.stderr.contains("terminated with signal") ||
            r.exitCode == 131 || r.exitCode == 132 || r.exitCode == 134 || r.exitCode == 139
    }

    private fun runProcessBlocking(
        pb: ProcessBuilder,
        timeoutMs: Long,
        started: Long,
        modeLabel: String,
        shouldCancel: (() -> Boolean)?
    ): LinuxExecResult {
        var process: Process? = null
        return try {
            val p = pb.start()
            process = p
            val outBuf = BoundedBuffer(MAX_CAPTURE_BYTES)
            val errBuf = BoundedBuffer(MAX_CAPTURE_BYTES)
            val tOut = Thread { drainStream(p.inputStream, outBuf) }.apply { isDaemon = true; start() }
            val tErr = Thread { drainStream(p.errorStream, errBuf) }.apply { isDaemon = true; start() }

            val deadline = started + timeoutMs
            var finished = false
            var cancelled = false
            while (true) {
                if (shouldCancel?.invoke() == true) { cancelled = true; break }
                if (System.currentTimeMillis() >= deadline) break
                if (p.waitFor(200, TimeUnit.MILLISECONDS)) { finished = true; break }
            }
            if (!finished) {
                runCatching { p.destroyForcibly() }
                runCatching { p.waitFor(3, TimeUnit.SECONDS) }
            }
            tOut.join(2000L)
            tErr.join(2000L)
            val elapsed = System.currentTimeMillis() - started
            val code = if (finished) runCatching { p.exitValue() }.getOrDefault(-1) else -1
            LinuxExecResult(
                exitCode = code,
                stdout = outBuf.string(),
                stderr = errBuf.string(),
                elapsedMs = elapsed,
                modeLabel = modeLabel,
                timedOut = !finished && !cancelled,
                cancelled = cancelled
            )
        } catch (ce: InterruptedException) {
            Thread.currentThread().interrupt()
            runCatching { process?.destroyForcibly() }
            LinuxExecResult(-130, "", "执行被中断", System.currentTimeMillis() - started, modeLabel)
        } catch (t: Throwable) {
            runCatching { process?.destroyForcibly() }
            LinuxExecResult(-99, "", "进程启动或执行失败：${t.message ?: t.javaClass.simpleName}", System.currentTimeMillis() - started, modeLabel)
        }
    }

    private data class VerboseDiag(
        val result: LinuxExecResult,
        val summaryLines: List<String>,
        val relPath: String,
        val externalCopied: Boolean
    )

    /** 失败时跑 -v 5 详细 trace：完整日志写工作区 logs/ 并复制到外部可导出日志目录 aibox/logs/proot-traces/。 */
    private fun runProotVerboseDiagnostic(
        rootfsPath: String,
        insideCwd: String,
        command: String,
        noSeccomp: Boolean,
        timeoutMs: Long,
        modeLabel: String
    ): VerboseDiag {
        val started = System.currentTimeMillis()
        val logsDir = File(workspaceManager.workspaceRoot, "logs").apply { mkdirs() }
        val logFile = File(logsDir, "proot-trace-${System.currentTimeMillis()}-${if (noSeccomp) "nosec" else "sec"}.log")
        val pb = buildProotProcessBuilder(rootfsPath, insideCwd, command, noSeccomp, verbose = 5)
        pb.redirectErrorStream(true)
        var p: Process? = null
        var exitCode = -1
        var finished = false
        var copyThread: Thread? = null
        try {
            val proc = pb.start()
            p = proc
            val fos = java.io.FileOutputStream(logFile)
            copyThread = Thread {
                runCatching {
                    proc.inputStream.use { input -> fos.use { output -> input.copyTo(output, 16384) } }
                }
            }.apply { isDaemon = true; start() }

            val deadline = started + timeoutMs
            while (true) {
                if (System.currentTimeMillis() >= deadline) break
                if (proc.waitFor(200, TimeUnit.MILLISECONDS)) { finished = true; break }
            }
            if (!finished) {
                runCatching { proc.destroyForcibly() }
                runCatching { proc.waitFor(3, TimeUnit.SECONDS) }
            }
            copyThread.join(3000L)
            exitCode = if (finished) runCatching { proc.exitValue() }.getOrDefault(-1) else -1
        } catch (t: Throwable) {
            runCatching { p?.destroyForcibly() }
        }

        var summary = emptyList<String>()
        runCatching {
            // 只读末尾 8MB，避免超大 trace 撑爆内存
            val raf = java.io.RandomAccessFile(logFile, "r")
            val text = raf.use {
                val len = minOf(it.length(), 8L * 1024 * 1024)
                it.seek(it.length() - len)
                val bytes = ByteArray(len.toInt())
                it.readFully(bytes)
                String(bytes, Charsets.UTF_8)
            }
            val allLines = text.lines()
            val loaderLines = allLines.filter { it.contains("LOADER-DIAG") }.let { ls -> if (ls.size > 1) listOf(ls.first(), ls.last()) else ls }
            val faultLines = allLines.filter { it.contains("FAULT-DIAG") }
            val endLines = allLines.filter { it.contains("terminated with signal") || it.contains("exited with status") }.takeLast(2)
            summary = (loaderLines + faultLines + endLines).distinct().takeLast(8)
        }

        var externalCopied = false
        runCatching {
            val base = appContext.getExternalFilesDir(null) ?: appContext.filesDir
            val dstDir = File(base, "aibox/logs/proot-traces")
            dstDir.mkdirs()
            logFile.copyTo(File(dstDir, logFile.name), overwrite = true)
            externalCopied = true
        }
        runCatching {
            LogSystem.warn(
                TAG,
                "proot -v5 diag noSeccomp=$noSeccomp exit=$exitCode externalCopied=$externalCopied trace=${logFile.name}\n" +
                    if (summary.isEmpty()) "(未捕获到 FAULT-DIAG，完整 trace 已落盘)" else summary.joinToString("\n")
            )
        }

        val relPath = "logs/" + logFile.name
        val r = LinuxExecResult(exitCode, "", summary.joinToString("\n"), System.currentTimeMillis() - started, modeLabel)
        return VerboseDiag(r, summary, relPath, externalCopied)
    }

    suspend fun exec(
        command: String,
        cwd: String = "",
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        shouldCancel: (() -> Boolean)? = null,
        distroId: String? = null
    ): LinuxExecResult = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        val safeTimeout = timeoutMs.coerceIn(1_000L, 1_800_000L)
        workspaceManager.ensureLayout()
        val relCwd = workspaceManager.normalizeRelative(cwd)
        val hostCwd = workspaceManager.resolveSafe(relCwd)
            ?: return@withContext LinuxExecResult(-1, "", "cwd 路径越界或无效：$cwd", System.currentTimeMillis() - started, currentModeLabel())
        if (!hostCwd.exists()) hostCwd.mkdirs()
        if (!hostCwd.isDirectory) {
            return@withContext LinuxExecResult(-1, "", "cwd 不是目录：$cwd", System.currentTimeMillis() - started, currentModeLabel())
        }

        val requested = distroId?.takeIf { it.isNotBlank() && isInstalled(it) }
        val active = requested ?: resolveActiveDistro()
        val modeLabel = when (active) {
            "alpine" -> "Alpine 3.21 Linux（proot）"
            "debian" -> "Debian 12 Linux（proot）"
            else -> "宿主 Android Shell 兜底（未装底座）"
        }

        if (active == null || !isInstalled(active)) {
            val pb = ProcessBuilder("/system/bin/sh", "-c", command)
            val env = LinkedHashMap<String, String>()
            env["HOME"] = hostCwd.absolutePath
            env["PATH"] = "/system/bin:/system/xbin"
            env["TERM"] = "xterm-256color"
            env["LANG"] = "C.UTF-8"
            pb.environment().clear()
            pb.environment().putAll(env)
            pb.directory(hostCwd)
            pb.redirectErrorStream(false)
            return@withContext runProcessBlocking(pb, safeTimeout, started, modeLabel, shouldCancel)
        }

        prepareProotBinaries()
        ensureBaseExtractHealthy(active)
        skillsBindDir.mkdirs()
        ensureRootfsModesOnce(active)
        val rootfsPath = rootfsDir(active).absolutePath
        val insideCwd = if (relCwd.isBlank()) "/workspace" else "/workspace/$relCwd"

        val firstNoSeccomp = isNoSeccompEnabled()
        val r1 = runProcessBlocking(
            buildProotProcessBuilder(rootfsPath, insideCwd, command, firstNoSeccomp, verbose = 0),
            safeTimeout, started, modeLabel, shouldCancel
        )
        if (!isProotSignalCrash(r1)) return@withContext r1

        // 首次出现信号 4 等信号终止：自动尝试相反的 seccomp 模式
        val altNoSeccomp = !firstNoSeccomp
        val r2 = runProcessBlocking(
            buildProotProcessBuilder(rootfsPath, insideCwd, command, altNoSeccomp, verbose = 0),
            safeTimeout, started, modeLabel, shouldCancel
        )
        if (!isProotSignalCrash(r2)) {
            setNoSeccompEnabled(altNoSeccomp)
            return@withContext r2.copy(
                stderr = ("[proot] 原模式触发信号崩溃，已自动切换并记住兼容模式（PROOT_NO_SECCOMP=" + (if (altNoSeccomp) "1" else "0") + "）\n" + r2.stderr)
            )
        }

        if (r1.cancelled || r2.cancelled) return@withContext r1
        // 两种模式都以信号死亡：分别用两种模式跑 -v 5 抓 FAULT-DIAG 崩溃现场（PC、si_code、机器码）
        val diagDefault = runProotVerboseDiagnostic(
            rootfsPath, insideCwd, "uname -m; echo PROOT_DIAG_OK",
            firstNoSeccomp, minOf(safeTimeout, 25_000L), modeLabel
        )
        val diagAlt = runProotVerboseDiagnostic(
            rootfsPath, insideCwd, "uname -m; echo PROOT_DIAG_OK",
            altNoSeccomp, minOf(safeTimeout, 25_000L), modeLabel
        )
        val mode1Faults = diagDefault.summaryLines.filter { it.contains("FAULT-DIAG") }
        val mode2Faults = diagAlt.summaryLines.filter { it.contains("FAULT-DIAG") }
        val tailSummaryLines = ArrayList<String>()
        tailSummaryLines.add("=== proot 崩溃现场摘要（截图此段或导出日志反馈即可）===")
        tailSummaryLines.add("完整 trace：日志目录 proot-traces/${diagDefault.relPath.removePrefix("logs/")}（已复制到外部日志目录=${diagDefault.externalCopied}）")
        tailSummaryLines.add("默认模式 trace 末行状态：" + diagDefault.summaryLines.lastOrNull().orEmpty().take(120))
        if (mode1Faults.isNotEmpty()) {
            tailSummaryLines.add("[模式A noSeccomp=" + if (firstNoSeccomp) "1" else "0" + "] " + mode1Faults.first())
            if (mode1Faults.size > 1) tailSummaryLines.add("[模式A end] " + mode1Faults.last())
        }
        if (mode2Faults.isNotEmpty()) {
            tailSummaryLines.add("[模式B noSeccomp=" + if (altNoSeccomp) "1" else "0" + "] " + mode2Faults.first())
            if (mode2Faults.size > 1) tailSummaryLines.add("[模式B end] " + mode2Faults.last())
        }
        if (mode1Faults.isEmpty() && mode2Faults.isEmpty()) {
            diagAlt.summaryLines.takeLast(4).forEach { tailSummaryLines.add(it) }
        }
        val combinedErr = buildString {
            append("[模式A noSeccomp=").append(if (firstNoSeccomp) "1" else "0").append(" stderr]\n").append(r1.stderr.takeLast(1200)).append('\n')
            append("[模式B noSeccomp=").append(if (altNoSeccomp) "1" else "0").append(" stderr]\n").append(r2.stderr.takeLast(1200)).append('\n')
            tailSummaryLines.takeLast(8).forEach { append(it.take(480)).append('\n') }
        }
        return@withContext r1.copy(stderr = combinedErr)
    }

    /** 启动容器内长驻守护进程（如桌面栈），由调用方持有 Process 并负责销毁与排空输出流。 */
    suspend fun startBackgroundProcess(distroId: String?, shellCommand: String): Process = withContext(Dispatchers.IO) {
        prepareProotBinaries()
        val active = distroId?.takeIf { it.isNotBlank() && isInstalled(it) } ?: resolveActiveDistro()
            ?: throw IllegalStateException("未安装 Linux 底座，无法启动桌面会话")
        workspaceManager.ensureLayout()
        ensureBaseExtractHealthy(active)
        skillsBindDir.mkdirs()
        ensureRootfsModesOnce(active)
        val rootfs = rootfsDir(active).absolutePath
        val pb = ProcessBuilder(
            listOf(
                prootBin.absolutePath,
                "--link2symlink", "--kill-on-exit", "-0",
                "-r", rootfs,
                "-b", "/dev", "-b", "/proc", "-b", "/sys",
                "-b", "${workspaceManager.workspaceRoot.absolutePath}:/workspace",
                "-b", "${skillsBindDir.absolutePath}:/skills",
                "-w", "/workspace",
                "/bin/sh", "-c", shellCommand
            )
        )
        pb.environment().clear()
        pb.environment().putAll(buildProotEnv(isNoSeccompEnabled()))
        pb.directory(workspaceManager.workspaceRoot)
        pb.redirectErrorStream(true)
        pb.start()
    }

    private class BoundedBuffer(private val cap: Int) {
        private val baos = ByteArrayOutputStream(minOf(cap, 65536))
        private val lock = Any()
        fun append(b: ByteArray, n: Int) {
            synchronized(lock) {
                if (baos.size() < cap) {
                    baos.write(b, 0, minOf(n, cap - baos.size()))
                }
            }
        }
        fun string(): String = synchronized(lock) { baos.toString(Charsets.UTF_8.name()) }
    }

    private fun drainStream(input: InputStream, buf: BoundedBuffer) {
        runCatching {
            input.use { ins ->
                val b = ByteArray(8192)
                while (true) {
                    val n = ins.read(b)
                    if (n < 0) break
                    if (n > 0) buf.append(b, n)
                }
            }
        }
    }

    companion object {
        private const val EXTRACT_V2_MARKER = ".aibox-extract-v2"
        private const val TAG = "aibox.linux.runtime"
        private const val MARKER = ".aibox_rootfs_ok"
        private const val DEFAULT_TIMEOUT_MS = 60_000L
        private const val MAX_CAPTURE_BYTES = 1024 * 1024

        val specs = listOf(
            LinuxDistroSpec(
                id = "alpine",
                label = "Alpine 3.21（轻量秒装）",
                subtitle = "3.8MB 下载 · musl + busybox + apk · 适合 shell、文件处理与快速包安装",
                urls = listOf(
                    "https://dl-cdn.alpinelinux.org/alpine/v3.21/releases/aarch64/alpine-minirootfs-3.21.10-aarch64.tar.gz",
                    "https://mirrors.tuna.tsinghua.edu.cn/alpine/v3.21/releases/aarch64/alpine-minirootfs-3.21.10-aarch64.tar.gz"
                ),
                expectedSize = 3_831_092L,
                sha256 = "fc957a820e80660eec7c1dde2b619385f153f1c04d0eb537449eb6b6c24ba107",
                isXz = false
            ),
            LinuxDistroSpec(
                id = "debian",
                label = "Debian 12 Bookworm（完整 glibc）",
                subtitle = "95MB 下载 · glibc + apt 国内清华源 · 适合 Python / GCC / Git 等完整生态",
                urls = listOf(
                    "https://mirrors.tuna.tsinghua.edu.cn/lxc-images/images/debian/bookworm/arm64/default/20261218_05:24/rootfs.tar.xz",
                    "https://images.linuxcontainers.org/images/debian/bookworm/arm64/default/20261218_05:24/rootfs.tar.xz"
                ),
                expectedSize = 94_956_700L,
                sha256 = "d5fe965b685b9abcb8948395d081260169066c435951cdadd07160cd310ac8b4",
                isXz = true
            )
        )
    }
}
