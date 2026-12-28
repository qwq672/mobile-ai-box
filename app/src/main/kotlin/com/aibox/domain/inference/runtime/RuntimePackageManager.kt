package com.aibox.domain.inference.runtime

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/**
 * 按需推理运行库（.so）安装与校验管理器。
 *
 * 对应已定架构方向：框架适配层留在 App 内，运行库 .so 按需下载 / 本地导入，不做独立插件 APK。
 * 所有操作都写真实文件、算真实 SHA-256、做 ELF 头校验；失败时保留旧版本目录不破坏已装库。
 * 下载结果对框架是否已接入推理管线不做虚假承诺（由界面如实标注适配进度）。
 */
class RuntimePackageManager(private val context: Context) {

    data class InstalledPackage(
        val frameworkId: String,
        val versionLabel: String,
        val files: List<String>,
        val totalBytes: Long,
        val mainSoSha256: String,
        val source: String,
        val installedAtMs: Long,
        val dir: File
    )

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build()

    fun rootDir(frameworkId: String): File = File(context.filesDir, "runtimes/$frameworkId")

    fun installedDir(frameworkId: String): File? {
        val root = rootDir(frameworkId)
        val subs = root.listFiles { f -> f.isDirectory && File(f, "manifest.json").isFile }
            ?.toList().orEmpty()
        return subs.maxByOrNull { it.lastModified() }
    }

    fun installedInfo(frameworkId: String): InstalledPackage? {
        val dir = installedDir(frameworkId) ?: return null
        val mf = File(dir, "manifest.json")
        return runCatching {
            val o = JSONObject(mf.readText())
            val arr = o.optJSONArray("files") ?: JSONArray()
            val files = (0 until arr.length()).map { arr.getString(it) }
            InstalledPackage(
                frameworkId = frameworkId,
                versionLabel = o.optString("versionLabel", "未知版本"),
                files = files,
                totalBytes = o.optLong("totalBytes", 0L),
                mainSoSha256 = o.optString("mainSoSha256", ""),
                source = o.optString("source", ""),
                installedAtMs = o.optLong("installedAtMs", dir.lastModified()),
                dir = dir
            )
        }.getOrNull()
    }

    fun dirSizeBytes(f: File): Long {
        if (!f.exists()) return 0L
        if (f.isFile) return f.length()
        var sum = 0L
        f.listFiles()?.forEach { sum += dirSizeBytes(it) }
        return sum
    }

    suspend fun installFromUrl(
        frameworkId: String,
        url: String,
        versionLabel: String,
        expectedSha256: String? = null,
        onProgress: (percent: Int, stage: String) -> Unit
    ): InstalledPackage = withContext(Dispatchers.IO) {
        require(url.isNotBlank()) { "下载 URL 不能为空" }
        onProgress(1, "正在连接下载源…")
        val tmpFile = File(context.cacheDir, "rt_pkg_${System.currentTimeMillis()}.part")
        try {
            val md = MessageDigest.getInstance("SHA-256")
            client.newCall(Request.Builder().url(url.trim()).build()).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("下载失败 HTTP ${resp.code}")
                val body = resp.body ?: throw IOException("下载响应体为空")
                val total = body.contentLength().coerceAtLeast(0L)
                body.byteStream().use { input ->
                    tmpFile.outputStream().use { output ->
                        val buf = ByteArray(64 * 1024)
                        var readTotal = 0L
                        var lastPct = -1
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            md.update(buf, 0, n)
                            readTotal += n
                            val pct = if (total > 0) (readTotal * 90L / total).toInt().coerceIn(0, 90) else 0
                            if (pct != lastPct) {
                                lastPct = pct
                                val mb = readTotal / (1024.0 * 1024.0)
                                onProgress(pct, String.format("下载中 %.1f MB", mb))
                            }
                        }
                    }
                }
            }
            val archiveSha = md.digest().joinToString("") { "%02x".format(it) }
            val exp = expectedSha256?.trim().orEmpty()
            if (exp.isNotEmpty() && !exp.equals(archiveSha, ignoreCase = true)) {
                throw IOException("SHA-256 校验不匹配：期望 $exp，实际 $archiveSha")
            }
            installFromLocalFile(frameworkId, tmpFile, versionLabel, sourceLabel = url.trim(), onProgress)
        } finally {
            tmpFile.delete()
        }
    }

    suspend fun installFromUri(
        frameworkId: String,
        uri: Uri,
        versionLabel: String,
        onProgress: (percent: Int, stage: String) -> Unit
    ): InstalledPackage = withContext(Dispatchers.IO) {
        val tmpFile = File(context.cacheDir, "rt_pkg_uri_${System.currentTimeMillis()}.part")
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IOException("无法读取所选文件")
            input.use { inp ->
                tmpFile.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = inp.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        total += n
                        onProgress(20, "读取本地文件 ${total / (1024 * 1024)} MB…")
                    }
                }
            }
            installFromLocalFile(frameworkId, tmpFile, versionLabel, sourceLabel = "本地导入 ($uri)", onProgress)
        } finally {
            tmpFile.delete()
        }
    }

    private fun installFromLocalFile(
        frameworkId: String,
        src: File,
        versionLabel: String,
        sourceLabel: String,
        onProgress: (percent: Int, stage: String) -> Unit
    ): InstalledPackage {
        onProgress(94, "识别包格式并抽取 arm64 运行库…")
        val magic = ByteArray(4)
        val n = src.inputStream().use { it.read(magic) }
        if (n < 2) throw IOException("所选文件为空或无法读取")

        val fwRoot = rootDir(frameworkId)
        fwRoot.mkdirs()
        val staging = File(fwRoot, ".staging_${System.currentTimeMillis()}")
        staging.deleteRecursively()
        staging.mkdirs()
        val extracted = mutableListOf<File>()
        try {
            when {
                magic[0] == 0x7f.toByte() && magic[1] == 'E'.code.toByte() &&
                    magic[2] == 'L'.code.toByte() && magic[3] == 'F'.code.toByte() -> {
                    val singleName = if (frameworkId == "onnx") "libonnxruntime.so" else "lib${frameworkId.lowercase()}.so"
                    val dst = File(staging, singleName)
                    src.copyTo(dst, overwrite = true)
                    dst.setReadable(true, false)
                    extracted.add(dst)
                }
                magic[0] == 'P'.code.toByte() && magic[1] == 'K'.code.toByte() -> {
                    ZipFile(src).use { zf ->
                        val seen = HashSet<String>()
                        val en = zf.entries()
                        while (en.hasMoreElements()) {
                            val e = en.nextElement()
                            if (e.isDirectory) continue
                            val name = e.name.replace('\\', '/')
                            val base = name.substringAfterLast('/')
                            val isSo = base.endsWith(".so")
                            val isArm64So = isSo && (
                                name.contains("arm64-v8a/") ||
                                    (!name.contains("armeabi-v7a/") && !name.contains("x86/") &&
                                        !name.contains("x86_64/") && (name.contains("arm64/") || !name.contains("jni/")))
                            )
                            if (isArm64So && seen.add(base)) {
                                val dst = File(staging, base)
                                zf.getInputStream(e).use { inp -> dst.outputStream().use { out -> inp.copyTo(out, 65536) } }
                                if (!isElfFile(dst)) {
                                    dst.delete()
                                } else {
                                    dst.setReadable(true, false)
                                    extracted.add(dst)
                                }
                            } else if (frameworkId == "onnx" && name == "classes.jar") {
                                val jarOut = File(staging, "onnxruntime-classes.jar")
                                zf.getInputStream(e).use { inp -> jarOut.outputStream().use { out -> inp.copyTo(out, 65536) } }
                            }
                        }
                    }
                    if (extracted.isEmpty()) {
                        throw IOException("压缩包中未找到 arm64-v8a 的 .so 库（ZIP 内共检查了各 ABI 目录）")
                    }
                }
                else -> throw IOException("文件既不是 ELF .so，也不是 zip/aar 压缩包")
            }

            val totalBytes = extracted.sumOf { it.length() } + File(staging, "onnxruntime-classes.jar").let { if (it.exists()) it.length() else 0L }
            val mainSo = extracted.firstOrNull { it.name == "libonnxruntime.so" } ?: extracted.first()
            val mainSha = sha256OfFile(mainSo)
            val now = System.currentTimeMillis()
            val labelClean = versionLabel.trim().ifBlank { "local" }
            val dirName = "v_" + labelClean.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val finalDir = File(fwRoot, dirName)
            val manifest = JSONObject()
                .put("frameworkId", frameworkId)
                .put("versionLabel", labelClean)
                .put("files", JSONArray(extracted.map { it.name }))
                .put("totalBytes", totalBytes)
                .put("mainSoSha256", mainSha)
                .put("source", sourceLabel)
                .put("installedAtMs", now)
            File(staging, "manifest.json").writeText(manifest.toString(2))

            onProgress(97, "写入运行库目录…")
            if (finalDir.exists()) finalDir.deleteRecursively()
            if (!staging.renameTo(finalDir)) {
                throw IOException("移动安装目录失败")
            }
            finalDir.setLastModified(now)
            // 同一框架只保留当前一份运行库，避免多版本堆积占满存储
            fwRoot.listFiles()?.forEach { f ->
                if (f.isDirectory && f.absolutePath != finalDir.absolutePath) f.deleteRecursively()
            }
            onProgress(100, "运行库安装完成")
            return InstalledPackage(
                frameworkId = frameworkId,
                versionLabel = labelClean,
                files = extracted.map { it.name },
                totalBytes = totalBytes,
                mainSoSha256 = mainSha,
                source = sourceLabel,
                installedAtMs = now,
                dir = finalDir
            )
        } catch (t: Throwable) {
            staging.deleteRecursively()
            throw t
        }
    }

    suspend fun uninstall(frameworkId: String): Unit = withContext(Dispatchers.IO) {
        rootDir(frameworkId).deleteRecursively()
    }

    suspend fun verifyLoadLibrary(frameworkId: String): String = withContext(Dispatchers.IO) {
        val dir = installedDir(frameworkId) ?: return@withContext "尚未安装该运行库"
        val soFiles = dir.listFiles { f -> f.isFile && f.name.endsWith(".so") }?.sortedBy { it.name }.orEmpty()
        val target = soFiles.firstOrNull { it.name == "libonnxruntime.so" } ?: soFiles.firstOrNull()
            ?: return@withContext "目录下没有可加载的 .so"
        try {
            System.load(target.absolutePath)
            "真实 dlopen/System.load 成功：${target.name}（${target.length() / 1024} KB）"
        } catch (e: UnsatisfiedLinkError) {
            "System.load 失败（动态链接依赖或符号缺失）：${e.message ?: e.javaClass.simpleName}"
        } catch (e: Throwable) {
            "加载异常：${e.javaClass.simpleName}: ${e.message}"
        }
    }

    companion object {
        const val DEFAULT_ONNX_VERSION = "1.32.0"
        const val DEFAULT_ONNX_AAR_URL =
            "https://repo1.maven.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/1.32.0/onnxruntime-android-1.32.0.aar"

        private fun isElfFile(f: File): Boolean {
            if (!f.exists() || f.length() < 4) return false
            val h = ByteArray(4)
            return f.inputStream().use { it.read(h) == 4 && h[0] == 0x7f.toByte() && h[1] == 'E'.code.toByte() && h[2] == 'L'.code.toByte() && h[3] == 'F'.code.toByte() }
        }

        fun sha256OfFile(f: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { inp ->
                val buf = ByteArray(128 * 1024)
                while (true) {
                    val n = inp.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
