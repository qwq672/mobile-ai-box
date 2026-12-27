package com.aibox.domain.inference.qnn

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.aibox.data.model.ModelInfo
import com.aibox.data.repo.ModelRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * QNN 模型包（context binary .bin 分片 + tokenizer/配置/README）。
 * - 目录导入采用「SAF 免复制挂载」：只把小 JSON/README/tokenizer 拷入私有目录，
 *   数 GB 的 .bin 直接记录 SAF Uri，加载/inspect 时通过 ParcelFileDescriptor 传给 native（零额外磁盘占用、秒导入）。
 * - ZIP / 单 .bin 导入仍复制到私有目录。
 */
class QnnModelBundle(private val appContext: Context) {

    data class ResolvedModel(
        val dir: File,
        val bins: List<File>,
        val relNames: List<String>,
        val safUris: List<Uri?>,
        val safSizes: List<Long>,
        val tokenizerFile: File?,
        val genieConfigFile: File?,
        val graphConfigFile: File?,
        val embeddingFile: File?,
        val isPipelineLayout: Boolean
    ) {
        val mainPath: String get() = bins.first().absolutePath
        val isSafLinked: Boolean get() = safUris.any { it != null }
    }

    class BinPathHandle(
        val paths: List<String>,
        private val pfds: List<ParcelFileDescriptor>
    ) : AutoCloseable {
        override fun close() {
            for (p in pfds) runCatching { p.close() }
        }
    }

    companion object {
        const val MARKER = ".aibox-qnn-bundle"
        const val META_JSON = "aibox_bundle.json"
        const val SAF_MANIFEST = "aibox_saf_manifest.json"
        const val QUANT_TAG = "qnn-w8a16"
        const val ARCH_TAG = "qwen3.5-qnn"

        private val CORE_CONFIG_NAMES = setOf(
            "tokenizer.json", "tokenizer_config.json", "config.json", "generation_config.json",
            "special_tokens_map.json", "genie_config.json", "qnn_model.json",
            "htp_backend_ext_config.json", "model-info.json", "metadata.json"
        )

        fun bundleRoot(context: Context): File = File(context.filesDir, "qnn_models")

        fun isQnnBundleModel(path: String?): Boolean {
            if (path.isNullOrBlank()) return false
            if (path.contains("/qnn_models/") && path.endsWith(".bin")) return true
            var dir: File? = File(path).parentFile
            var hops = 0
            while (dir != null && hops < 4) {
                if (File(dir, MARKER).exists()) return true
                dir = dir.parentFile
                hops++
            }
            return false
        }

        /** 自然排序比较器（保证 _2_of_3 排在 _10_of_... 前、分片号正确递增）。 */
        private fun naturalCompare(a: String, b: String): Int {
            var i = 0
            var j = 0
            while (i < a.length && j < b.length) {
                val ca = a[i]
                val cb = b[j]
                if (ca.isDigit() && cb.isDigit()) {
                    var ei = i
                    while (ei < a.length && a[ei].isDigit()) ei++
                    var ej = j
                    while (ej < b.length && b[ej].isDigit()) ej++
                    val na = a.substring(i, ei).trimStart('0').ifEmpty { "0" }
                    val nb = b.substring(j, ej).trimStart('0').ifEmpty { "0" }
                    if (na.length != nb.length) return na.length - nb.length
                    val cmp = na.compareTo(nb)
                    if (cmp != 0) return cmp
                    i = ei
                    j = ej
                } else {
                    val cmp = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                    if (cmp != 0) return cmp
                    i++
                    j++
                }
            }
            return (a.length - i) - (b.length - j)
        }

        fun isContextBinName(name: String): Boolean {
            val lower = name.lowercase()
            if (!lower.endsWith(".bin")) return false
            return "embed" !in lower
        }

        fun isEmbeddingFileName(name: String): Boolean {
            val lower = name.lowercase()
            return "embed" in lower && (lower.endsWith(".bin") || lower.endsWith(".f16") || lower.endsWith(".raw") || lower.endsWith(".fp16"))
        }

        /** 判断是否为 seg0_w8 / lm_head / embed_gather 这类按部件拆分的多 context 流水线导出。 */
        fun looksLikeSegmentedPipeline(names: List<String>): Boolean {
            return names.any { n ->
                val l = n.lowercase()
                l.contains("lm_head") || l.contains("lmhead") || l.contains("embed_gather") ||
                    Regex("(^|_)seg\\d+").containsMatchIn(l)
            }
        }

        /** 模型包内 bin 的执行顺序：embed -> seg0, seg1... -> 其他段 -> lm_head；Genie 分片则自然排序。 */
        fun orderBinsForPipeline(rels: List<String>): List<String> {
            val unique = rels.distinct()
            if (!looksLikeSegmentedPipeline(unique.map { File(it).name })) return naturalSortNames(unique)
            val embed = unique.filter { it.lowercase().contains("embed") }
                .sortedWith { a, b -> naturalCompare(a, b) }
            val head = unique.filter { val l = it.lowercase(); !l.contains("embed") && (l.contains("lm_head") || l.contains("lmhead")) }
                .sortedWith { a, b -> naturalCompare(a, b) }
            val embedSet = embed.toSet()
            val headSet = head.toSet()
            val mid = unique.filter { r -> r !in embedSet && r !in headSet }
                .sortedWith { a, b -> naturalCompare(File(a).name, File(b).name) }
            return embed + mid + head
        }

        fun readBinNamesFromGenieConfig(genieFile: File): List<String> {
            return runCatching {
                val root = JSONObject(genieFile.readText())
                val binary = root.getJSONObject("dialog")
                    .getJSONObject("engine")
                    .getJSONObject("model")
                    .getJSONObject("binary")
                val arr = when {
                    binary.has("ctx-bins") -> binary.getJSONArray("ctx-bins")
                    binary.has("fcb") -> binary.getJSONArray("fcb")
                    else -> return emptyList()
                }
                (0 until arr.length()).map { File(arr.getString(it).trim()).name }
            }.getOrDefault(emptyList())
        }

        fun naturalSortNames(names: Collection<String>): List<String> =
            names.toMutableList().apply { sortWith { x, y -> naturalCompare(x, y) } }

        private fun isSmallBundleFile(name: String, size: Long): Boolean {
            if (name.endsWith(".bin", ignoreCase = true)) return false
            if (size < 0 || size > 32L * 1024 * 1024) return false
            val lower = name.lowercase()
            if (lower in CORE_CONFIG_NAMES) return true
            if (lower.endsWith(".json")) return true
            if (lower == "readme.md" || (lower.startsWith("readme") && size < 2L * 1024 * 1024)) return true
            return false
        }
    }

    private fun newBundleDir(displayName: String): File {
        val clean = displayName.replace(Regex("[/\\\\:*?\"<>|\n\r]"), "_").trim().ifEmpty { "qnn_model" }
        val root = bundleRoot(appContext).apply { mkdirs() }
        var dir = File(root, clean)
        var n = 1
        while (dir.exists()) {
            dir = File(root, "${clean}_$n")
            n++
            if (n > 100) {
                dir = File(root, "${clean}_${System.currentTimeMillis() % 100000}")
                break
            }
        }
        dir.mkdirs()
        return dir
    }

    private fun writeBundleMeta(dir: File, displayName: String, orderedRels: List<String>, layout: String) {
        File(dir, MARKER).writeText("aibox-qnn-bundle v1\n")
        val meta = JSONObject()
            .put("version", 2)
            .put("name", displayName)
            .put("layout", layout)
            .put("binFiles", JSONArray(orderedRels))
            .put("createdAt", System.currentTimeMillis())
        File(dir, META_JSON).writeText(meta.toString(2))
    }

    private suspend fun registerBundle(
        dir: File,
        firstBinRel: String,
        displayName: String,
        totalBytes: Long,
        repo: ModelRepository
    ): ModelInfo {
        val main = File(dir, File(firstBinRel).name)
        val totalMb = (totalBytes + 512L * 1024) / (1024 * 1024)
        return repo.registerDownloaded(
            filePath = main.absolutePath,
            name = displayName,
            quant = QUANT_TAG,
            arch = ARCH_TAG,
            sizeMbOverride = totalMb.coerceAtLeast(1L)
        )
    }

    suspend fun importFromTree(
        treeUri: Uri,
        repo: ModelRepository,
        onProgress: (percent: Int, stage: String) -> Unit
    ): ModelInfo = withContext(Dispatchers.IO) {
        onProgress(2, "正在扫描模型目录…")
        runCatching {
            appContext.contentResolver.takePersistableUriPermission(
                treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        val files = SafUtils.listFiles(appContext, treeUri, maxDepth = 8)
        val rawRootName = treeUri.lastPathSegment?.substringAfterLast(':')?.substringAfterLast('/')?.ifBlank { "qnn_model" } ?: "qnn_model"
        val dir = newBundleDir("qnn_$rawRootName")

        try {
            val binFiles = files.filter { it.name.endsWith(".bin", ignoreCase = true) }
                .distinctBy { it.relativePath }
            if (binFiles.isEmpty()) {
                throw IllegalArgumentException("所选目录中未找到任何 .bin 文件（支持 context binary 或 seg/embed/lm_head 分段产物）")
            }

            onProgress(5, "正在复制 tokenizer 与配置小文件…")
            val smallByName = LinkedHashMap<String, SafUtils.SafFile>()
            for (sf in files.sortedBy { it.relativePath.length }) {
                if (isSmallBundleFile(sf.name, sf.size) && sf.name !in smallByName) smallByName[sf.name] = sf
            }
            var doneSmall = 0
            for ((_, sf) in smallByName) {
                SafUtils.copyUriToFile(appContext, sf.uri, File(dir, sf.name), sf.size)
                doneSmall++
                onProgress(5 + (doneSmall * 10 / maxOf(1, smallByName.size)).coerceAtMost(10), "复制配置 ${sf.name}…")
            }

            val genieFile = File(dir, "genie_config.json")
            val layout = if (genieFile.exists()) "genie" else if (looksLikeSegmentedPipeline(binFiles.map { it.name })) "pipeline" else "context"

            val prefNames = if (genieFile.exists()) readBinNamesFromGenieConfig(genieFile) else emptyList()
            val rels = binFiles.map { it.relativePath }
            val orderedRels = mutableListOf<String>()
            for (pn in prefNames) {
                val match = rels.firstOrNull { File(it).name == pn }
                if (match != null && match !in orderedRels) orderedRels.add(match)
            }
            for (r in orderBinsForPipeline(rels)) if (r !in orderedRels) orderedRels.add(r)

            onProgress(18, "正在写入免复制挂载清单…")
            val manifest = JSONObject()
                .put("version", 1)
                .put("treeUri", treeUri.toString())
                .put("createdAt", System.currentTimeMillis())
            val arr = JSONArray()
            val relOrder: Map<String, Int> = orderedRels.withIndex().associate { (i, r) -> r to i }
            for (sf in binFiles.sortedWith { a, b ->
                (relOrder[a.relativePath] ?: Int.MAX_VALUE).compareTo(relOrder[b.relativePath] ?: Int.MAX_VALUE)
            }) {
                arr.put(
                    JSONObject()
                        .put("rel", sf.relativePath)
                        .put("uri", sf.uri.toString())
                        .put("size", sf.size)
                )
            }
            manifest.put("bins", arr)
            File(dir, SAF_MANIFEST).writeText(manifest.toString(2))

            writeBundleMeta(dir, rawRootName, orderedRels, layout)
            val totalBytes = binFiles.sumOf { it.size.coerceAtLeast(0L) }
            onProgress(95, "正在登记到本地模型库…")
            val model = registerBundle(dir, orderedRels.first(), rawRootName, totalBytes, repo)
            onProgress(100, "模型目录已挂载（免复制，共 ${binFiles.size} 个 .bin，总计约 ${totalBytes / 1024 / 1024}MB）")
            model
        } catch (t: Throwable) {
            dir.deleteRecursively()
            throw t
        }
    }

    suspend fun importFromZip(
        uri: Uri,
        repo: ModelRepository,
        onProgress: (percent: Int, stage: String) -> Unit
    ): ModelInfo = withContext(Dispatchers.IO) {
        val handle = SafUtils.openRandomAccess(appContext, uri)
        val zr = ZipRandomReader(handle.byteSource)
        try {
            onProgress(3, "正在解析模型 ZIP 中央目录…")
            val nameGuess = SafUtils.queryDisplayName(appContext, uri, "qnn_model").removeSuffix(".zip")
            val dir = newBundleDir("qnn_$nameGuess")

            try {
                val entries = zr.entries.filter { !it.name.endsWith('/') }
                val binEntries = entries.filter { it.simpleName.endsWith(".bin", ignoreCase = true) }
                if (binEntries.isEmpty()) throw IllegalArgumentException("ZIP 内未找到 .bin 文件")

                val binsByName = binEntries.groupBy { it.simpleName }.values.map { list -> list.minBy { it.name.length } }
                val smallEntries = entries.filter { isSmallBundleFile(it.simpleName, it.uncompressedSize) }
                    .groupBy { it.simpleName }.values.map { list -> list.minBy { it.name.length } }

                val all = binsByName.map { it to true } + smallEntries.map { it to false }
                val totalBytes = all.sumOf { it.first.uncompressedSize.coerceAtLeast(1L) }.coerceAtLeast(1L)
                var copiedBytes = 0L
                val copiedBins = LinkedHashMap<String, File>()

                for ((entry, isBin) in all) {
                    val safeBase = File(entry.simpleName).name
                    val dest = File(dir, safeBase)
                    val base = copiedBytes
                    zr.extractToFile(entry, dest) { delta ->
                        val now = base + delta
                        val pct = (4 + 91.0 * now / totalBytes).toInt().coerceIn(4, 97)
                        onProgress(pct, "解压 $safeBase（${pct}%）…")
                    }
                    copiedBytes += entry.uncompressedSize.coerceAtLeast(1L)
                    if (isBin) copiedBins[safeBase] = dest
                }

                val genieFile = File(dir, "genie_config.json")
                val pref = if (genieFile.exists()) readBinNamesFromGenieConfig(genieFile) else emptyList()
                val orderedNames = mutableListOf<String>()
                for (p in pref) if (p in copiedBins && p !in orderedNames) orderedNames.add(p)
                for (n in orderBinsForPipeline(copiedBins.keys.toList())) if (n !in orderedNames) orderedNames.add(n)
                val layout = if (genieFile.exists()) "genie" else if (looksLikeSegmentedPipeline(orderedNames)) "pipeline" else "context"
                writeBundleMeta(dir, nameGuess, orderedNames, layout)
                val sumBinBytes = copiedBins.values.sumOf { it.length() }
                onProgress(98, "正在登记到本地模型库…")
                val model = registerBundle(dir, orderedNames.first(), nameGuess, sumBinBytes, repo)
                onProgress(100, "QNN 模型 ZIP 导入完成（${copiedBins.size} 个 .bin）")
                model
            } catch (t: Throwable) {
                dir.deleteRecursively()
                throw t
            }
        } finally {
            zr.close()
        }
    }

    suspend fun importSingleBin(
        uri: Uri,
        repo: ModelRepository,
        onProgress: (percent: Int, stage: String) -> Unit
    ): ModelInfo = withContext(Dispatchers.IO) {
        val display = SafUtils.queryDisplayName(appContext, uri, "context.bin")
        val cleanName = if (display.endsWith(".bin")) display else "$display.bin"
        val baseName = cleanName.removeSuffix(".bin")
        val dir = newBundleDir("qnn_$baseName")
        try {
            val dest = File(dir, cleanName)
            SafUtils.copyUriToFile(appContext, uri, dest) { copied ->
                val mb = copied / 1024 / 1024
                onProgress(50, "正在复制 $cleanName（已复制 ${mb}MB）…")
            }
            writeBundleMeta(dir, baseName, listOf(cleanName), "context")
            onProgress(95, "正在登记到本地模型库…")
            val model = registerBundle(dir, cleanName, baseName, dest.length(), repo)
            onProgress(100, "已导入单个 .bin（默认使用内置 Qwen3.5 分词器；若有专用 tokenizer.json 可点「补充分词器」）")
            model
        } catch (t: Throwable) {
            dir.deleteRecursively()
            throw t
        }
    }

    /** 给已导入的模型包补充 / 替换 tokenizer.json。 */
    suspend fun attachTokenizer(modelPath: String, uri: Uri): File = withContext(Dispatchers.IO) {
        val dir = findBundleDir(modelPath) ?: (File(modelPath).parentFile ?: throw IllegalArgumentException("模型目录无效"))
        val dest = File(dir, "tokenizer.json")
        SafUtils.copyUriToFile(appContext, uri, dest)
        dest
    }

    private fun findBundleDir(modelPath: String): File? {
        var d: File? = File(modelPath).parentFile
        var hops = 0
        while (d != null && hops < 5) {
            if (File(d, META_JSON).exists() || File(d, SAF_MANIFEST).exists() || File(d, MARKER).exists()) return d
            d = d.parentFile
            hops++
        }
        return File(modelPath).parentFile
    }

    fun resolve(modelPath: String): ResolvedModel {
        val f = File(modelPath)
        val dir = findBundleDir(modelPath) ?: appContext.filesDir
        val metaFile = File(dir, META_JSON)
        val metaOrdered = mutableListOf<String>()
        var layout = ""
        if (metaFile.exists()) {
            runCatching {
                val root = JSONObject(metaFile.readText())
                layout = root.optString("layout", "")
                val arr = root.optJSONArray("binFiles")
                if (arr != null) for (i in 0 until arr.length()) metaOrdered.add(arr.getString(i))
            }
        }

        val bins = ArrayList<File>()
        val relNames = ArrayList<String>()
        val safUris = ArrayList<Uri?>()
        val safSizes = ArrayList<Long>()
        val genieCfg = File(dir, "genie_config.json")

        val safManifest = File(dir, SAF_MANIFEST)
        if (safManifest.exists()) {
            val safItems = LinkedHashMap<String, Triple<Uri, Long, String>>()
            val byBase = HashMap<String, MutableList<String>>()
            runCatching {
                val arr = JSONObject(safManifest.readText()).optJSONArray("bins")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val rel = o.optString("rel").ifBlank { o.optString("uri") }
                        val uri = Uri.parse(o.optString("uri"))
                        val sz = o.optLong("size", 0L)
                        safItems[rel] = Triple(uri, sz, rel)
                        byBase.getOrPut(File(rel).name) { ArrayList() }.add(rel)
                    }
                }
            }
            val used = HashSet<String>()
            fun addRel(rel: String) {
                if (rel in used) return
                val t = safItems[rel] ?: return
                used.add(rel)
                val localCandidate = File(dir, rel)
                val localFlat = File(dir, File(rel).name)
                val realLocal = when {
                    localCandidate.isFile -> localCandidate
                    localFlat.isFile -> localFlat
                    else -> null
                }
                if (realLocal != null) {
                    bins.add(realLocal)
                    safUris.add(null)
                    safSizes.add(realLocal.length())
                } else {
                    bins.add(File(dir, File(rel).name))
                    safUris.add(t.first)
                    safSizes.add(t.second)
                }
                relNames.add(rel)
            }
            for (m in metaOrdered) {
                if (m in safItems) addRel(m)
                else byBase[File(m).name]?.forEach { addRel(it) }
            }
            val restRels = safItems.keys.filter { it !in used }.toList()
            val orderedRest = if (layout == "genie" || layout == "context") naturalSortNames(restRels) else orderBinsForPipeline(restRels)
            for (r in orderedRest) addRel(r)
        } else {
            val localBins = LinkedHashMap<String, File>()
            fun walkDir(d: File, depth: Int) {
                if (depth > 3) return
                for (child in d.listFiles().orEmpty()) {
                    if (child.isDirectory) walkDir(child, depth + 1)
                    else if (child.name.endsWith(".bin", ignoreCase = true) && child.name !in localBins) {
                        localBins[child.name] = child
                    }
                }
            }
            walkDir(dir, 0)

            val orderedNames = ArrayList<String>()
            for (m in metaOrdered) {
                val n = File(m).name
                if (n in localBins && n !in orderedNames) orderedNames.add(n)
            }
            if (genieCfg.exists()) {
                for (n in readBinNamesFromGenieConfig(genieCfg)) if (n in localBins && n !in orderedNames) orderedNames.add(n)
            }
            for (n in orderBinsForPipeline(localBins.keys.toList())) if (n !in orderedNames) orderedNames.add(n)
            // .zip 压缩包绝不能当裸 context binary 交给 QNN（会报 30010）
            if (orderedNames.isEmpty() && f.exists() && !f.name.endsWith(".zip", ignoreCase = true)) orderedNames.add(f.name)
            for (n in orderedNames) {
                val bf = localBins[n] ?: File(dir, n)
                bins.add(bf)
                relNames.add(n)
                safUris.add(null)
                safSizes.add(bf.length())
            }
        }

        val localTok = File(dir, "tokenizer.json").takeIf { it.exists() && it.length() > 1000 }
        val rawEmbedFile = (dir.listFiles { file -> file.isFile && isEmbeddingFileName(file.name) && !file.name.endsWith(".bin") } ?: emptyArray()).firstOrNull()
        val namesNow = bins.map { it.name }
        val isPipeLayout = if (layout.isNotBlank()) layout == "pipeline" else (!genieCfg.exists() && looksLikeSegmentedPipeline(namesNow))

        return ResolvedModel(
            dir = dir,
            bins = bins,
            relNames = relNames,
            safUris = safUris,
            safSizes = safSizes,
            tokenizerFile = localTok,
            genieConfigFile = genieCfg.takeIf { it.exists() },
            graphConfigFile = File(dir, "qnn_model.json").takeIf { it.exists() },
            embeddingFile = rawEmbedFile,
            isPipelineLayout = isPipeLayout
        )
    }

    /** 打开模型包内所有 .bin 的只读 fd，返回 /proc/self/fd/<n> 路径；调用方用完必须 close()。 */
    fun openBinPaths(model: ResolvedModel): BinPathHandle {
        val paths = ArrayList<String>(model.bins.size)
        val pfds = ArrayList<ParcelFileDescriptor>()
        try {
            for (i in model.bins.indices) {
                val uri = model.safUris.getOrNull(i)
                if (uri != null) {
                    val pfd = appContext.contentResolver.openFileDescriptor(uri, "r")
                        ?: throw IOException("无法打开 SAF 文件句柄: ${model.relNames.getOrNull(i) ?: uri}")
                    // 免复制挂载在 mmap 之后若文件被截断/替换，访问尾页会直接 SIGBUS（native 崩溃，无法提示用户）。
                    // 这里在进 native 之前用 fd 的真实长度对一遍导入时记录的 size，异常时降级为可读报错。
                    val expected = model.safSizes.getOrElse(i) { -1L }
                    if (expected > 0) {
                        val actual = runCatching { pfd.statSize }.getOrDefault(-1L)
                        if (actual > 0 && actual != expected) {
                            runCatching { pfd.close() }
                            throw IOException(
                                "模型分片大小不一致：${model.relNames.getOrNull(i) ?: uri} " +
                                    "应为 $expected 字节，实际 $actual 字节。" +
                                    "可能是原文件被修改、截断或替换，请重新「导入模型目录」。"
                            )
                        }
                    }
                    pfds.add(pfd)
                    paths.add("/proc/self/fd/${pfd.fd}")
                } else {
                    paths.add(model.bins[i].absolutePath)
                }
            }
        } catch (t: Throwable) {
            for (p in pfds) runCatching { p.close() }
            throw IOException(
                "打开模型分片失败：${t.message}。若原文件夹被移动或删除，免复制挂载会失效，请重新「导入模型目录」。",
                t
            )
        }
        return BinPathHandle(paths, pfds)
    }

    fun bundleDirSizeMb(dir: File): Long {
        val files = dir.listFiles() ?: return 0L
        return files.filter { it.isFile }.sumOf { it.length() } / (1024 * 1024)
    }
}
