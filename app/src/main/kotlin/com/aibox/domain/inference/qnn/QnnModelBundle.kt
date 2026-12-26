package com.aibox.domain.inference.qnn

import android.content.Context
import android.net.Uri
import com.aibox.data.model.ModelInfo
import com.aibox.data.repo.ModelRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * QNN AOT 模型包管理。
 *
 * 把 context binary 分片（可能多个 `*_of_*_htp.bin`）+ 配置文件收拢到私有目录
 * `filesDir/qnn_models/<name>/` 下，打上 `.aibox-qnn-bundle` 标记，并注册进本地模型表，
 * 使用户在「本地 LLM」列表里直接点击「加载」即可走 QNN Backend。
 */
class QnnModelBundle(private val appContext: Context) {

    data class ResolvedModel(
        val dir: File,
        val bins: List<File>,
        val tokenizerFile: File?,
        val genieConfigFile: File?,
        val graphConfigFile: File?,
        val embeddingFile: File?
    ) {
        val mainPath: String get() = bins.first().absolutePath
    }

    companion object {
        const val MARKER = ".aibox-qnn-bundle"
        const val META_JSON = "aibox_bundle.json"
        const val QUANT_TAG = "qnn-w8a16"
        const val ARCH_TAG = "qwen3.5-qnn"

        private val CONFIG_NAMES = setOf(
            "tokenizer.json",
            "tokenizer_config.json",
            "config.json",
            "generation_config.json",
            "special_tokens_map.json",
            "genie_config.json",
            "qnn_model.json",
            "htp_backend_ext_config.json"
        )

        fun bundleRoot(context: Context): File = File(context.filesDir, "qnn_models")

        fun isQnnBundleModel(path: String?): Boolean {
            if (path.isNullOrBlank()) return false
            if (path.contains("/qnn_models/") && path.endsWith(".bin")) return true
            val f = File(path)
            val parent = f.parentFile ?: return false
            return File(parent, MARKER).exists()
        }

        /** 自然排序比较器（保证 _2_of_3 排在 _10_of_... 前、分片号正确递增）。 */
        private fun naturalCompare(a: String, b: String): Int {
            var i = 0; var j = 0
            while (i < a.length && j < b.length) {
                val ca = a[i]; val cb = b[j]
                if (ca.isDigit() && cb.isDigit()) {
                    var ei = i; while (ei < a.length && a[ei].isDigit()) ei++
                    var ej = j; while (ej < b.length && b[ej].isDigit()) ej++
                    val na = a.substring(i, ei).trimStart('0').ifEmpty { "0" }
                    val nb = b.substring(j, ej).trimStart('0').ifEmpty { "0" }
                    if (na.length != nb.length) return na.length - nb.length
                    val c = na.compareTo(nb)
                    if (c != 0) return c
                    i = ei; j = ej
                } else {
                    if (ca != cb) return ca.code - cb.code
                    i++; j++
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

        fun readBinNamesFromGenieConfig(genieFile: File): List<String> {
            return runCatching {
                val root = JSONObject(genieFile.readText())
                val binary = root.getJSONObject("dialog")
                    .getJSONObject("engine")
                    .getJSONObject("model")
                    .getJSONObject("binary")
                val arr = if (binary.has("ctx-bins")) binary.getJSONArray("ctx-bins")
                    else if (binary.has("fcb")) binary.getJSONArray("fcb")
                    else return emptyList()
                (0 until arr.length()).map { File(arr.getString(it).trim()).name }
            }.getOrDefault(emptyList())
        }

        fun naturalSortNames(names: Collection<String>): List<String> =
            names.toMutableList().apply { sortWith { x, y -> naturalCompare(x, y) } }
    }

    private fun newBundleDir(displayName: String): File {
        val clean = displayName.replace(Regex("[/\\\\:*?\"<>|\\n\\r]"), "_").trim().ifEmpty { "qnn_model" }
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

    private suspend fun finalizeBundle(
        dir: File,
        copiedBinsByName: Map<String, File>,
        orderedPreferredNames: List<String>,
        displayName: String,
        repo: ModelRepository
    ): ModelInfo {
        if (copiedBinsByName.isEmpty()) {
            dir.deleteRecursively()
            throw IllegalArgumentException("目录/ZIP 中没有找到 context binary (.bin) 文件")
        }
        val contextBins = copiedBinsByName.values
        val names = if (orderedPreferredNames.isNotEmpty()) {
            val ordered = orderedPreferredNames.filter { copiedBinsByName.containsKey(it) }.distinct().toMutableList()
            val rest = naturalSortNames(contextBins.map { it.name }.filter { it !in ordered.toSet() })
            ordered + rest
        } else {
            naturalSortNames(contextBins.map { it.name })
        }

        File(dir, MARKER).writeText("aibox-qnn-bundle v1\n")
        val meta = JSONObject()
            .put("version", 1)
            .put("name", displayName)
            .put("binFiles", JSONArray(names))
            .put("createdAt", System.currentTimeMillis())
        File(dir, META_JSON).writeText(meta.toString(2))

        val main = File(dir, names.first())
        val totalBytes = contextBins.sumOf { it.length() }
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
        val files = SafUtils.listFiles(appContext, treeUri, maxDepth = 8)
        val rawRootName = treeUri.lastPathSegment?.substringAfterLast(':')?.substringAfterLast('/')?.ifBlank { "qnn_model" } ?: "qnn_model"
        val dir = newBundleDir("qnn_$rawRootName")

        try {
            val contextCandidates = files.filter { isContextBinName(it.name) }
            val otherBins = if (contextCandidates.isEmpty()) files.filter { it.name.lowercase().endsWith(".bin") && "embed" !in it.name.lowercase() } else emptyList()
            val binSources = (contextCandidates + otherBins).distinctBy { it.name }
            if (binSources.isEmpty()) throw IllegalArgumentException("所选目录中未找到 context .bin 文件。请选择编译输出目录（含 *_htp.bin 或分片 .bin）。")

            // 计算总大小（含配置/词表），用于进度估算
            val configPicks = LinkedHashMap<String, SafUtils.SafFile>()
            for (f in files.sortedBy { it.relativePath.length }) {
                if (f.name in CONFIG_NAMES && f.name !in configPicks) configPicks[f.name] = f
            }
            val embedPicks = files.filter { isEmbeddingFileName(it.name) }.distinctBy { it.name }

            val allToCopy = binSources.map { it to true } + (configPicks.values + embedPicks).map { it to false }
            val totalBytes = allToCopy.sumOf { it.first.size.coerceAtLeast(1L) }.coerceAtLeast(1L)
            var copiedBytes = 0L
            val copiedBins = LinkedHashMap<String, File>()

            for ((sf, isBin) in allToCopy) {
                val dest = File(dir, sf.name)
                val base = copiedBytes
                SafUtils.copyUriToFile(appContext, sf.uri, dest, sf.size) { copied ->
                    val now = (base + copied).coerceAtMost(base + sf.size.coerceAtLeast(1L))
                    val pct = (3 + 92.0 * now / totalBytes).toInt().coerceIn(3, 97)
                    onProgress(pct, "导入 ${sf.name}（${pct}%）…")
                }
                copiedBytes += sf.size.coerceAtLeast(1L)
                if (isBin) copiedBins[sf.name] = dest
            }

            val genieFile = File(dir, "genie_config.json")
            val preferred = if (genieFile.exists()) readBinNamesFromGenieConfig(genieFile) else emptyList()
            onProgress(98, "正在登记到本地模型库…")
            val model = finalizeBundle(dir, copiedBins, preferred, rawRootName, repo)
            onProgress(100, "QNN 模型包导入完成（${copiedBins.size} 个 .bin 分片）")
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
                val contextBins = entries.filter { isContextBinName(it.simpleName) }
                val binEntries = if (contextBins.isNotEmpty()) contextBins else entries.filter { it.simpleName.lowercase().endsWith(".bin") && "embed" !in it.simpleName.lowercase() }
                if (binEntries.isEmpty()) throw IllegalArgumentException("ZIP 内未找到 context .bin 文件")

                // 同名条目取路径最短者
                val binsByName = binEntries.groupBy { it.simpleName }.values.map { list -> list.minBy { it.name.length } }
                val configEntries = entries.filter { it.simpleName in CONFIG_NAMES }
                    .groupBy { it.simpleName }.values.map { list -> list.minBy { it.name.length } }
                val embedEntries = entries.filter { isEmbeddingFileName(it.simpleName) }
                    .groupBy { it.simpleName }.values.map { list -> list.minBy { it.name.length } }

                val all = binsByName.map { it to true } + (configEntries + embedEntries).map { it to false }
                val totalBytes = all.sumOf { it.first.uncompressedSize.coerceAtLeast(1L) }.coerceAtLeast(1L)
                var copiedBytes = 0L
                val copiedBins = LinkedHashMap<String, File>()

                for ((entry, isBin) in all) {
                    val safeBase = File(entry.simpleName).name // 防路径穿越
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
                val preferred = if (genieFile.exists()) readBinNamesFromGenieConfig(genieFile) else emptyList()
                onProgress(98, "正在登记到本地模型库…")
                val model = finalizeBundle(dir, copiedBins, preferred, nameGuess, repo)
                onProgress(100, "QNN 模型包 ZIP 导入完成（${copiedBins.size} 个 .bin）")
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
            val copiedMap = mapOf(cleanName to dest)
            onProgress(95, "正在登记到本地模型库…")
            val model = finalizeBundle(dir, copiedMap, listOf(cleanName), baseName, repo)
            onProgress(100, "已导入单个 .bin（当前使用内置 Qwen3.5 tokenizer；若有专用 tokenizer.json 可点「补充分词器」）")
            model
        } catch (t: Throwable) {
            dir.deleteRecursively()
            throw t
        }
    }

    /** 给已导入的模型包补充 / 替换 tokenizer.json。 */
    suspend fun attachTokenizer(modelPath: String, uri: Uri): File = withContext(Dispatchers.IO) {
        val dir = File(modelPath).parentFile ?: throw IllegalArgumentException("模型目录无效")
        val dest = File(dir, "tokenizer.json")
        SafUtils.copyUriToFile(appContext, uri, dest)
        dest
    }

    fun resolve(modelPath: String): ResolvedModel {
        val f = File(modelPath)
        val dir = f.parentFile ?: appContext.filesDir
        val allBins = (dir.listFiles { file -> file.isFile && isContextBinName(file.name) } ?: emptyArray())
            .associateBy { it.name }

        val metaFile = File(dir, META_JSON)
        val fromMeta = mutableListOf<File>()
        if (metaFile.exists()) {
            runCatching {
                val arr = JSONObject(metaFile.readText()).optJSONArray("binFiles")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val n = File(arr.getString(i)).name
                        allBins[n]?.let { if (it !in fromMeta) fromMeta.add(it) }
                    }
                }
            }
        }

        val ordered = mutableListOf<File>()
        ordered.addAll(fromMeta)
        val genieCfg = File(dir, "genie_config.json")
        if (genieCfg.exists()) {
            val pref = readBinNamesFromGenieConfig(genieCfg)
            for (name in pref) {
                allBins[File(name).name]?.let { bf -> if (bf !in ordered) ordered.add(bf) }
            }
        }
        // 若模型文件本身不在列表（如指向某个特定分片），放最前
        if (f.exists() && f.extension == "bin" && f !in ordered) ordered.add(0, f)
        for (bf in allBins.values.sortedWith { a, b -> naturalCompare(a.name, b.name) }) {
            if (bf !in ordered) ordered.add(bf)
        }
        if (ordered.isEmpty() && f.exists()) ordered.add(f)

        val localTok = File(dir, "tokenizer.json").takeIf { it.exists() && it.length() > 1000 }
        val embed = (dir.listFiles { file -> file.isFile && isEmbeddingFileName(file.name) } ?: emptyArray()).firstOrNull()

        return ResolvedModel(
            dir = dir,
            bins = ordered,
            tokenizerFile = localTok,
            genieConfigFile = genieCfg.takeIf { it.exists() },
            graphConfigFile = File(dir, "qnn_model.json").takeIf { it.exists() },
            embeddingFile = embed
        )
    }

    fun bundleDirSizeMb(dir: File): Long {
        val files = dir.listFiles() ?: return 0L
        return files.filter { it.isFile }.sumOf { it.length() } / (1024 * 1024)
    }
}
