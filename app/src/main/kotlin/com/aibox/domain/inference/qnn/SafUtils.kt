package com.aibox.domain.inference.qnn

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel

internal object SafUtils {

    data class SafFile(val uri: Uri, val relativePath: String, val name: String, val size: Long) {
        val isDirectory: Boolean get() = false
    }

    /** 递归列出 SAF 目录树中的文件（只列元数据，不读内容），返回相对路径列表。 */
    fun listFiles(context: Context, treeUri: Uri, maxDepth: Int = 7, maxFiles: Int = 40000): List<SafFile> {
        val out = ArrayList<SafFile>()
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        walk(context, treeUri, rootDocId, "", 0, maxDepth, maxFiles, out)
        return out
    }

    private fun walk(
        context: Context,
        treeUri: Uri,
        docId: String,
        relPrefix: String,
        depth: Int,
        maxDepth: Int,
        maxFiles: Int,
        out: MutableList<SafFile>
    ) {
        if (depth > maxDepth || out.size >= maxFiles) return
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        val proj = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE
        )
        val cursor = context.contentResolver.query(childrenUri, proj, null, null, null) ?: return
        cursor.use { c ->
            while (c.moveToNext() && out.size < maxFiles) {
                val childId = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                val mime = c.getString(2).orEmpty()
                val size = if (c.isNull(3)) 0L else c.getLong(3)
                val safeName = name.replace('/', '_')
                val rel = if (relPrefix.isEmpty()) safeName else "$relPrefix/$safeName"
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    walk(context, treeUri, childId, rel, depth + 1, maxDepth, maxFiles, out)
                } else {
                    val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                    out.add(SafFile(uri, rel, safeName, size))
                }
            }
        }
    }

    fun treeRootDocumentUri(treeUri: Uri): Uri {
        val docId = DocumentsContract.getTreeDocumentId(treeUri)
        return DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
    }

    /** 显示名（OpenDocument 选中的文件）。 */
    fun queryDisplayName(context: Context, uri: Uri, fallback: String = "model"): String {
        runCatching {
            context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) return c.getString(0)
            }
        }
        return uri.lastPathSegment?.substringAfterLast(':')?.substringAfterLast('/') ?: fallback
    }

    class RandomAccessHandle(
        val pfd: ParcelFileDescriptor,
        val channel: FileChannel,
        val size: Long,
        val byteSource: ChannelByteSource
    ) : AutoCloseable {
        override fun close() = byteSource.close()
    }

    /** 打开支持随机读写的文件描述符（用于本地 QAIRT zip 只抽指定条目）。 */
    fun openRandomAccess(context: Context, uri: Uri): RandomAccessHandle {
        val pfd = context.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IOException("无法打开文件描述符")
        try {
            val channel = java.io.FileInputStream(pfd.fileDescriptor).channel
            val size = pfd.statSize.takeIf { it > 0 } ?: channel.size()
            if (size <= 0L) throw IOException("无法获取文件大小（不支持随机访问的流，请先把文件保存到本机）")
            val src = ChannelByteSource(pfd, channel, size)
            return RandomAccessHandle(pfd, channel, size, src)
        } catch (t: Throwable) {
            runCatching { pfd.close() }
            throw t
        }
    }

    fun copyUriToFile(
        context: Context,
        uri: Uri,
        dest: File,
        expectedBytes: Long = -1L,
        onProgress: ((copiedBytes: Long) -> Unit)? = null
    ) {
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, dest.name + ".part")
        if (tmp.exists()) tmp.delete()
        val ins = context.contentResolver.openInputStream(uri)
            ?: throw IOException("无法读取文件流: $uri")
        var total = 0L
        ins.use { input ->
            tmp.outputStream().buffered(256 * 1024).use { out ->
                val buf = ByteArray(512 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    total += n
                    onProgress?.invoke(total)
                }
            }
        }
        if (expectedBytes > 0 && total != expectedBytes) {
            tmp.delete()
            throw IOException("复制大小不一致: 期望 $expectedBytes 实得 $total")
        }
        if (dest.exists()) dest.delete()
        if (!tmp.renameTo(dest)) {
            tmp.copyTo(dest, overwrite = true)
            tmp.delete()
        }
    }
}
