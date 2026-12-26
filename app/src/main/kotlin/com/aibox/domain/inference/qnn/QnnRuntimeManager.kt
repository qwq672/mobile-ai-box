package com.aibox.domain.inference.qnn

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * QNN 运行时（QAIRT Community 2.51）管理器。
 *
 * 运行时 `.so` 绝不打包进 APK 或提交进 git。用户可以在手机上：
 * 1. 一键通过官方免登录 URL + HTTP Range 按需抽取 7 个 .so（约 31MB 网络传输，SHA-256 白名单校验）；
 * 2. 从本地 QAIRT 官方 zip 抽取这 7 个 .so（无需解压整个 3GB 压缩包）；
 * 3. 从已解压的 SDK 目录导入这 7 个 .so。
 */
class QnnRuntimeManager private constructor(private val appContext: Context) {

    data class Spec(
        val zipSuffix: String,
        val destName: String,
        val inSkel: Boolean,
        val size: Long,
        val sha256: String
    )

    companion object {
        const val VERSION = "2.51.0.260929"
        const val DEFAULT_ARCH = 75
        val SUPPORTED_ARCHS = listOf(75, 79, 73, 81, 69)
        const val OFFICIAL_ZIP_URL =
            "https://softwarecenter.qualcomm.com/api/download/software/sdks/Qualcomm_AI_Runtime_Community/All/2.51.0.260929/v2.51.0.260929.zip"

        // 4 个 arch 无关的 host 库（2.51.0.260929 aarch64-android）
        private val HOST_FIXED = mapOf(
            "lib/aarch64-android/libQnnHtp.so" to Triple(4158224L, "libQnnHtp.so", "06bd420b3e8f19a6ab0e8181d1aac37d7fccd55b5958a102458b4125bbd7373f"),
            "lib/aarch64-android/libQnnSystem.so" to Triple(4125232L, "libQnnSystem.so", "199371bf2d3e61188bdfd19fbc6c34273d53ba11794444d85ef60e482807ce54"),
            "lib/aarch64-android/libQnnHtpNetRunExtensions.so" to Triple(1102816L, "libQnnHtpNetRunExtensions.so", "bb08211c70be8433cb3d7825a4511ba4ca016015a56176d6effc3984d0802b83"),
            "lib/aarch64-android/libGenie.so" to Triple(11226360L, "libGenie.so", "b795f2eb224ce83edc24498ea90b3b96770bdb533f665038e58a868bd437a279")
        )

        private val V75_FIXED = mapOf(
            "libQnnHtpV75Stub.so" to (802632L to "b001da8f6aae9fa65066eda6ec4433616d59a2079428c6678e07315b4e4b4a33"),
            "libQnnHtpV75.so" to (13432060L to "2bc4353d10e0e856525dffb31e3dffb451fc81fe26b2d15523620276709b90ab"),
            "libQnnHtpV75Skel.so" to (12997844L to "58ff15eafba5963adb8ace60f79c17be8ff8a75011b3c613419d1d9e07fcc188")
        )

        @Volatile
        private var instance: QnnRuntimeManager? = null

        fun get(context: Context): QnnRuntimeManager =
            instance ?: synchronized(this) {
                instance ?: QnnRuntimeManager(context.applicationContext).also { instance = it }
            }

        fun specsFor(arch: Int): List<Spec> {
            val a = if (arch > 0) arch else DEFAULT_ARCH
            val list = ArrayList<Spec>()
            for ((suffix, triple) in HOST_FIXED) {
                list.add(Spec(suffix, triple.second, false, triple.first, triple.third))
            }
            val stubName = "libQnnHtpV${a}Stub.so"
            val hexName = "libQnnHtpV$a.so"
            val skelName = "libQnnHtpV${a}Skel.so"
            list.add(Spec("lib/aarch64-android/$stubName", stubName, false, V75_FIXED[stubName]?.first ?: 0L, V75_FIXED[stubName]?.second.orEmpty()))
            list.add(Spec("lib/hexagon-v$a/unsigned/$hexName", hexName, true, V75_FIXED[hexName]?.first ?: 0L, V75_FIXED[hexName]?.second.orEmpty()))
            list.add(Spec("lib/hexagon-v$a/unsigned/$skelName", skelName, true, V75_FIXED[skelName]?.first ?: 0L, V75_FIXED[skelName]?.second.orEmpty()))
            return list
        }

        fun probeTotalSize(client: OkHttpClient, url: String): Long {
            val req = Request.Builder().url(url).header("Range", "bytes=0-0").header("Accept-Encoding", "identity").get().build()
            client.newCall(req).execute().use { resp ->
                if (resp.code != 206) {
                    throw IOException("服务器未返回 206 Partial Content（HTTP ${resp.code}），请改用「本地 ZIP 导入」")
                }
                val cr = resp.header("Content-Range").orEmpty()
                val m = Regex("/(\\d+)\\s*$").find(cr)
                val total = m?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                if (total <= 0L) throw IOException("无法解析 Content-Range 总大小: $cr")
                return total
            }
        }

        fun sha256Of(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered(256 * 1024).use { ins ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        fun isElf(file: File): Boolean {
            if (!file.exists() || file.length() < 64) return false
            return file.inputStream().use { ins ->
                val h = ByteArray(4)
                ins.read(h) == 4 && h[0] == 0x7F.toByte() && h[1] == 'E'.code.toByte() && h[2] == 'L'.code.toByte() && h[3] == 'F'.code.toByte()
            }
        }
    }

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .callTimeout(180, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun rootDir(arch: Int = DEFAULT_ARCH): File = File(appContext.filesDir, "qnn_runtime/$VERSION/v$arch")
    fun runtimeDir(arch: Int = DEFAULT_ARCH): File = File(rootDir(arch), "runtime")
    fun skelDir(arch: Int = DEFAULT_ARCH): File = File(rootDir(arch), "skel")
    private fun markerFile(arch: Int): File = File(rootDir(arch), ".ready")

    fun targetFile(spec: Spec, arch: Int): File =
        if (spec.inSkel) File(skelDir(arch), spec.destName) else File(runtimeDir(arch), spec.destName)

    fun isReady(arch: Int = DEFAULT_ARCH): Boolean {
        val specs = specsFor(arch)
        val filesOk = specs.all { targetFile(it, arch).let { f -> f.exists() && f.length() > 1024 } }
        return filesOk && markerFile(arch).exists()
    }

    /** 仅看图签名只需要 libQnnSystem.so。 */
    fun isInspectRuntimeReady(arch: Int = DEFAULT_ARCH): Boolean =
        File(runtimeDir(arch), "libQnnSystem.so").let { it.exists() && it.length() > 1024 }

    fun installedVersionText(arch: Int): String =
        if (isReady(arch)) "已就绪（QAIRT $VERSION · HTP v$arch）" else "未安装（HTP v$arch）"

    /** 内置 Qwen3.5-2B tokenizer.json 兜底抽取（模型包未带 tokenizer.json 时使用）。 */
    fun ensureBundledTokenizer(): File {
        val out = File(appContext.filesDir, "qnn_runtime/qwen35_tokenizer.json")
        if (out.exists() && out.length() == 12807982L) return out
        out.parentFile?.mkdirs()
        val tmp = File(out.parentFile, out.name + ".part")
        appContext.assets.open("qnn/qwen35_tokenizer.json").use { ins ->
            tmp.outputStream().use { outs -> ins.copyTo(outs, 256 * 1024) }
        }
        if (out.exists()) out.delete()
        if (!tmp.renameTo(out)) {
            tmp.copyTo(out, overwrite = true)
            tmp.delete()
        }
        return out
    }

    suspend fun downloadFromOfficialZip(
        arch: Int = DEFAULT_ARCH,
        onProgress: (percent: Int, stage: String) -> Unit
    ) = withContext(Dispatchers.IO) {
        val specs = specsFor(arch)
        onProgress(1, "正在探测官方压缩包（HTTP Range）…")
        val total = probeTotalSize(httpClient, OFFICIAL_ZIP_URL)
        val source = HttpRangeByteSource(httpClient, OFFICIAL_ZIP_URL, total)
        val zr = ZipRandomReader(source)
        try {
            onProgress(4, "已连接官方包（${total / 1024 / 1024}MB），读取中央目录…")
            val entries = specs.map { spec ->
                zr.findEntry(spec.zipSuffix) ?: throw IOException("官方压缩包内未找到 ${spec.zipSuffix}，请检查 arch=$arch 是否存在")
            }
            val totalUncomp = entries.sumOf { it.uncompressedSize }.coerceAtLeast(1L)
            var doneBytes = 0L
            val allOk = entries.zip(specs).all { (entry, spec) ->
                val dest = targetFile(spec, arch)
                val currentOk = dest.exists() &&
                    (spec.size == 0L || dest.length() == spec.size) &&
                    (spec.sha256.isEmpty() || runCatching { sha256Of(dest) == spec.sha256 }.getOrDefault(false)) &&
                    isElf(dest)
                if (currentOk) {
                    doneBytes += entry.uncompressedSize
                } else {
                    dest.parentFile?.mkdirs()
                    val baseDone = doneBytes
                    zr.extractToFile(entry, dest, spec.sha256.takeIf { it.isNotEmpty() }) { delta ->
                        val nowDone = baseDone + delta.coerceAtMost(entry.uncompressedSize)
                        val pct = (5 + 93.0 * nowDone / totalUncomp).toInt().coerceIn(5, 98)
                        onProgress(pct, "抽取 ${spec.destName}（已下载约 ${(nowDone * 0.64 / 1024 / 1024).toInt()}MB）…")
                    }
                }
                doneBytes = minOf(totalUncomp, doneBytes + entry.uncompressedSize)
                val finalFile = targetFile(spec, arch)
                if (spec.size > 0 && finalFile.length() != spec.size) {
                    finalFile.delete()
                    throw IOException("${spec.destName} 大小不符: ${finalFile.length()} != ${spec.size}")
                }
                if (!isElf(finalFile)) {
                    finalFile.delete()
                    throw IOException("${spec.destName} 不是有效的 ELF 动态库")
                }
                true
            }
            if (!allOk) throw IOException("运行时文件抽取未完成")
            markerFile(arch).writeText("version=$VERSION\narch=$arch\ntime=${System.currentTimeMillis()}\n")
            onProgress(100, "运行时安装完成（${specs.size} 个库已通过校验）")
        } finally {
            zr.close()
        }
    }

    suspend fun importFromZipUri(
        uri: Uri,
        arch: Int = DEFAULT_ARCH,
        onProgress: (percent: Int, stage: String) -> Unit
    ) = withContext(Dispatchers.IO) {
        val handle = SafUtils.openRandomAccess(appContext, uri)
        val zr = ZipRandomReader(handle.byteSource)
        val specs = specsFor(arch)
        try {
            onProgress(3, "正在解析本地 ZIP 中央目录…")
            val entries = specs.map { spec ->
                zr.findEntry(spec.zipSuffix) ?: throw IOException("本地 ZIP 内未找到 ${spec.zipSuffix}。请确认选择的是 QAIRT $VERSION 完整 zip，且包含 HTP v$arch 库。")
            }
            val totalUncomp = entries.sumOf { it.uncompressedSize }.coerceAtLeast(1L)
            var doneBytes = 0L
            for ((entry, spec) in entries.zip(specs)) {
                val dest = targetFile(spec, arch)
                dest.parentFile?.mkdirs()
                val base = doneBytes
                zr.extractToFile(entry, dest, spec.sha256.takeIf { it.isNotEmpty() }) { delta ->
                    val now = base + delta.coerceAtMost(entry.uncompressedSize)
                    onProgress((5 + 93.0 * now / totalUncomp).toInt().coerceIn(5, 98), "本地抽取 ${spec.destName}…")
                }
                doneBytes += entry.uncompressedSize
                if (!isElf(dest) || (spec.size > 0 && dest.length() != spec.size)) {
                    dest.delete()
                    throw IOException("${spec.destName} 校验失败")
                }
            }
            markerFile(arch).writeText("version=$VERSION\narch=$arch\nsource=local_zip\ntime=${System.currentTimeMillis()}\n")
            onProgress(100, "从本地 ZIP 导入运行时完成")
        } finally {
            zr.close()
        }
    }

    suspend fun importFromTreeUri(
        treeUri: Uri,
        arch: Int = DEFAULT_ARCH,
        onProgress: (percent: Int, stage: String) -> Unit
    ) = withContext(Dispatchers.IO) {
        onProgress(2, "正在扫描 SDK 目录结构…")
        val files = SafUtils.listFiles(appContext, treeUri, maxDepth = 8)
        val specs = specsFor(arch)
        val totalUncomp = specs.sumOf { it.size.takeIf { s -> s > 0 } ?: 8_000_000L }.coerceAtLeast(1L)
        var doneBytes = 0L
        specs.forEachIndexed { idx, spec ->
            val matches = files.filter { it.relativePath == spec.zipSuffix || it.relativePath.endsWith("/" + spec.zipSuffix) }
                .sortedBy { it.relativePath.length }
            val match = matches.firstOrNull() ?: throw IOException(
                "目录中未找到 ${spec.zipSuffix}。\n请直接选择 QAIRT 解压后的顶层目录（或包含 qairt 子目录的那一层）。"
            )
            val dest = targetFile(spec, arch)
            val base = doneBytes
            onProgress((5 + 90.0 * base / totalUncomp).toInt(), "复制 ${spec.destName}…")
            SafUtils.copyUriToFile(appContext, match.uri, dest, match.size) { copied ->
                val p = (5 + 90.0 * (base + copied.coerceAtMost(spec.size.takeIf { it > 0 } ?: match.size)) / totalUncomp).toInt()
                onProgress(p.coerceIn(5, 97), "复制 ${spec.destName}…")
            }
            doneBytes += spec.size.takeIf { it > 0 } ?: match.size
            if (!isElf(dest)) {
                dest.delete()
                throw IOException("${spec.destName} 不是 ELF 文件")
            }
            if (spec.sha256.isNotEmpty() && sha256Of(dest) != spec.sha256) {
                dest.delete()
                throw IOException("${spec.destName} SHA-256 不匹配（与官方 QAIRT $VERSION 不一致）")
            }
        }
        markerFile(arch).writeText("version=$VERSION\narch=$arch\nsource=tree\ntime=${System.currentTimeMillis()}\n")
        onProgress(100, "从目录导入运行时完成（${specs.size} 个库）")
    }
}
