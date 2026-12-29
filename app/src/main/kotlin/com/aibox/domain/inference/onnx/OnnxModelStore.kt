package com.aibox.domain.inference.onnx

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * ONNX 模型包仓库（面向 ASR / TTS / VAD）。
 *
 * 目录结构：filesDir/onnx_models/<id>/
 *   - 原始 .onnx 及随附文件（外部权重 .onnx_data、tokens.txt、词表、espeak-ng-data 等，整目录导入时完整保留相对层级）
 *   - aibox_onnx_model.json 元数据（任务类型、主模型相对路径、来源）
 */
class OnnxModelStore(private val context: Context) {

    data class ModelEntry(
        val id: String,
        val name: String,
        val task: String,
        val mainModel: String,
        val dir: File,
        val totalBytes: Long,
        val source: String
    ) {
        val modelFile: File get() = File(dir, mainModel)
        val isBuiltin: Boolean get() = id == BUILTIN_SILERO_ID
    }

    private val appContext = context.applicationContext
    private val rootDir: File get() = File(appContext.filesDir, "onnx_models").apply { mkdirs() }
    private val client = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    fun listModels(): List<ModelEntry> {
        val dirs = rootDir.listFiles { f -> f.isDirectory && File(f, MANIFEST).isFile } ?: return emptyList()
        return dirs.mapNotNull { parseEntry(it) }.sortedWith(
            compareByDescending<ModelEntry> { it.isBuiltin }.thenBy { it.task }.thenBy { it.name }
        )
    }

    fun findModel(id: String): ModelEntry? = listModels().firstOrNull { it.id == id }

    /** 释放内置 Silero VAD 模型（2.2MB，随 APK assets 提供，国内无需联网下载）。 */
    suspend fun ensureBuiltinSilero(): ModelEntry = withContext(Dispatchers.IO) {
        val dir = File(rootDir, BUILTIN_SILERO_ID)
        dir.mkdirs()
        val target = File(dir, BUILTIN_SILERO_FILE)
        val expectSize = runCatching {
            appContext.assets.openFd("onnx/$BUILTIN_SILERO_FILE").use { it.length }
        }.getOrDefault(-1L)
        if (!target.isFile || (expectSize > 0 && target.length() != expectSize)) {
            appContext.assets.open("onnx/$BUILTIN_SILERO_FILE").use { inp ->
                target.outputStream().use { out -> inp.copyTo(out, 65536) }
            }
        }
        val entry = ModelEntry(
            id = BUILTIN_SILERO_ID,
            name = "Silero VAD（内置语音端点模型）",
            task = "vad",
            mainModel = BUILTIN_SILERO_FILE,
            dir = dir,
            totalBytes = dirSize(dir),
            source = "APK 内置 assets（silero-vad, MIT License）"
        )
        writeManifest(entry)
        entry
    }

    suspend fun importOnnxFile(uri: Uri, name: String, task: String): ModelEntry = withContext(Dispatchers.IO) {
        val id = "m_" + System.currentTimeMillis()
        val dir = File(rootDir, id)
        dir.mkdirs()
        try {
            val display = queryDisplayName(uri) ?: "model.onnx"
            val cleanBase = display.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_")
            val fileName = if (cleanBase.endsWith(".onnx", ignoreCase = true)) cleanBase else "$cleanBase.onnx"
            val dst = File(dir, fileName)
            copyUriToFile(uri, dst)
            if (dst.length() <= 0L) throw IOException("导入的文件为空")
            val entry = ModelEntry(
                id = id,
                name = name.trim().ifBlank { display.substringBeforeLast('.') },
                task = task,
                mainModel = fileName,
                dir = dir,
                totalBytes = dst.length(),
                source = "本地单文件导入"
            )
            writeManifest(entry)
            entry
        } catch (t: Throwable) {
            dir.deleteRecursively()
            throw t
        }
    }

    /** 整目录导入（适合带 tokens.txt / 外部权重 / espeak 数据的 sherpa/VITS/ASR 模型目录）。 */
    suspend fun importFolder(treeUri: Uri, name: String, task: String): ModelEntry = withContext(Dispatchers.IO) {
        runCatching {
            appContext.contentResolver.takePersistableUriPermission(
                treeUri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val id = "f_" + System.currentTimeMillis()
        val dir = File(rootDir, id)
        dir.mkdirs()
        var fileCount = 0
        try {
            copyDocChildren(treeUri, rootDocId, dir, 0) { fileCount++ }
            val onnxFiles = dir.walkTopDown().filter {
                it.isFile && it.name.endsWith(".onnx", ignoreCase = true)
            }.toList()
            if (onnxFiles.isEmpty()) throw IOException("所选文件夹内没有找到 .onnx 模型文件（已复制 $fileCount 个文件）")
            val chosen = onnxFiles.firstOrNull { it.name.equals("model.onnx", ignoreCase = true) }
                ?: onnxFiles.maxByOrNull { it.length() }!!
            val rel = chosen.relativeTo(dir).invariantSeparatorsPath
            val entry = ModelEntry(
                id = id,
                name = name.trim().ifBlank { rootDocId.substringAfterLast('/').ifBlank { "导入模型包" } },
                task = task,
                mainModel = rel,
                dir = dir,
                totalBytes = dirSize(dir),
                source = "本地文件夹导入（$fileCount 个文件）"
            )
            writeManifest(entry)
            entry
        } catch (t: Throwable) {
            dir.deleteRecursively()
            throw t
        }
    }

    suspend fun downloadModel(
        url: String,
        name: String,
        task: String,
        onProgress: (Int, String) -> Unit
    ): ModelEntry = withContext(Dispatchers.IO) {
        val id = "u_" + System.currentTimeMillis()
        val dir = File(rootDir, id)
        dir.mkdirs()
        val tmp = File(dir, ".download.part")
        try {
            onProgress(2, "连接下载源…")
            client.newCall(Request.Builder().url(url.trim()).build()).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("下载失败 HTTP ${resp.code}")
                val body = resp.body ?: throw IOException("下载响应为空")
                val total = body.contentLength().coerceAtLeast(0L)
                body.byteStream().use { inp ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(65536)
                        var got = 0L
                        while (true) {
                            val n = inp.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            got += n
                            val pct = if (total > 0) (got * 90 / total).toInt().coerceIn(0, 90) else 0
                            onProgress(pct, "下载 ${got / (1024 * 1024)} MB")
                        }
                    }
                }
            }
            val rawName = name.trim().ifBlank { url.substringAfterLast('/').substringBefore('?').ifBlank { "model" } }
            val mainName = (if (rawName.endsWith(".onnx", true)) rawName else "$rawName.onnx")
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
            val dst = File(dir, mainName)
            if (!tmp.renameTo(dst)) throw IOException("重命名模型文件失败")
            onProgress(98, "写入模型清单…")
            val entry = ModelEntry(
                id = id, name = name.trim().ifBlank { mainName.removeSuffix(".onnx") },
                task = task, mainModel = mainName, dir = dir, totalBytes = dst.length(), source = url.trim()
            )
            writeManifest(entry)
            onProgress(100, "完成")
            entry
        } catch (t: Throwable) {
            dir.deleteRecursively()
            throw t
        }
    }

    suspend fun deleteModel(id: String): Unit = withContext(Dispatchers.IO) {
        File(rootDir, id).deleteRecursively()
    }

    private fun copyDocChildren(treeUri: Uri, parentDocId: String, dstDir: File, depth: Int, onFile: () -> Unit) {
        if (depth > 8) throw IOException("目录层级过深（>8）")
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
        )
        val cr = appContext.contentResolver
        cr.query(childrenUri, cols, null, null, null)?.use { c ->
            val iId = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val iName = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val iType = c.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
            while (c.moveToNext()) {
                val docId = c.getString(iId) ?: continue
                val rawName = c.getString(iName) ?: continue
                val mime = c.getString(iType).orEmpty()
                val safeName = rawName.replace(Regex("[^A-Za-z0-9._\\u4e00-\\u9fa5-]"), "_")
                val outFile = File(dstDir, safeName)
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    outFile.mkdirs()
                    copyDocChildren(treeUri, docId, outFile, depth + 1, onFile)
                } else {
                    val u = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    copyUriToFile(u, outFile)
                    onFile()
                    if (outFile.length() <= 0L && rawName.endsWith(".onnx", true)) {
                        throw IOException("文件 $rawName 读取为空")
                    }
                }
            }
        }
    }

    private fun copyUriToFile(uri: Uri, dst: File) {
        val inp = appContext.contentResolver.openInputStream(uri) ?: throw IOException("无法打开 URI: $uri")
        inp.use { input -> dst.outputStream().use { out -> input.copyTo(out, 65536) } }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    private fun parseEntry(dir: File): ModelEntry? {
        return runCatching {
            val o = JSONObject(File(dir, MANIFEST).readText())
            ModelEntry(
                id = dir.name,
                name = o.optString("name", dir.name),
                task = o.optString("task", "other"),
                mainModel = o.optString("mainModel", "model.onnx"),
                dir = dir,
                totalBytes = o.optLong("totalBytes", dirSize(dir)),
                source = o.optString("source", "")
            ).takeIf { it.modelFile.isFile }
        }.getOrNull()
    }

    private fun writeManifest(e: ModelEntry) {
        val o = JSONObject()
            .put("name", e.name)
            .put("task", e.task)
            .put("mainModel", e.mainModel)
            .put("totalBytes", e.totalBytes)
            .put("source", e.source)
            .put("installedAtMs", System.currentTimeMillis())
        File(e.dir, MANIFEST).writeText(o.toString(2))
    }

    private fun dirSize(f: File): Long {
        if (f.isFile) return f.length()
        return f.listFiles()?.sumOf { dirSize(it) } ?: 0L
    }

    companion object {
        const val MANIFEST = "aibox_onnx_model.json"
        const val BUILTIN_SILERO_ID = "builtin_silero_vad"
        const val BUILTIN_SILERO_FILE = "silero_vad.onnx"
    }
}
