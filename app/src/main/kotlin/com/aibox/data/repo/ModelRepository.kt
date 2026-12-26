package com.aibox.data.repo

import android.content.Context
import android.net.Uri
import com.aibox.data.db.AppDatabase
import com.aibox.data.db.ModelEntity
import com.aibox.data.model.ModelInfo
import com.aibox.util.FileUtils
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

class ModelRepository(private val context: Context) {

    private val dao = AppDatabase.get(context).modelDao()

    fun observeAll(): Flow<List<ModelInfo>> =
        dao.observeAll().map { list -> list.map { it.toInfo() } }

    /**
     * 一次性快照：返回当前所有已下载 / 导入的模型。
     *
     * 与 [observeAll] 的区别：本方法是 suspend + 单次取值，便于在 [com.aibox.AIBoxApp]
     * 的崩溃报告 `loadedModelsProvider` 等场景一次性读取，不需要长期订阅 Flow。
     */
    suspend fun listLoaded(): List<ModelInfo> = observeAll().first()

    suspend fun importFromUri(uri: Uri): ModelInfo {
        val file = FileUtils.copyUriToModels(context, uri)
        val info = ModelInfo(
            name = file.nameWithoutExtension,
            filePath = file.absolutePath,
            sizeMb = FileUtils.fileSizeMb(file)
        )
        val id = dao.upsert(info.toEntity(id = 0))
        return info.copy(id = id)
    }

    /** 注册一个已下载好的本地文件 */
    suspend fun registerDownloaded(
        filePath: String,
        name: String,
        quant: String? = null,
        arch: String? = null,
        sizeMbOverride: Long? = null
    ): ModelInfo {
        val file = java.io.File(filePath)
        val info = ModelInfo(
            name = name,
            filePath = file.absolutePath,
            sizeMb = sizeMbOverride ?: FileUtils.fileSizeMb(file),
            quant = quant,
            arch = arch
        )
        val id = dao.upsert(info.toEntity(id = 0))
        return info.copy(id = id)
    }

    suspend fun delete(info: ModelInfo) {
        val file = java.io.File(info.filePath)
        val parent = file.parentFile
        if (com.aibox.domain.inference.qnn.QnnModelBundle.isQnnBundleModel(info.filePath) &&
            parent != null && parent.canonicalPath.startsWith(File(context.filesDir, "qnn_models").canonicalPath)
        ) {
            // QNN 模型包是多分片 + 配置目录，整体清理（仅限 filesDir/qnn_models 内）
            parent.deleteRecursively()
        } else if (file.exists()) {
            file.delete()
        }
        dao.delete(info.toEntity())
    }

    suspend fun getById(id: Long): ModelInfo? = dao.getById(id)?.toInfo()
    suspend fun lastUsed(): ModelInfo? = dao.lastUsed()?.toInfo()
    suspend fun touchUsed(id: Long) {
        dao.getById(id)?.let { dao.update(it.copy(lastUsedAt = System.currentTimeMillis())) }
    }

    /** note 10：重命名本地模型（只改显示名，不动文件路径/元数据）。 */
    suspend fun rename(id: Long, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        dao.getById(id)?.let { dao.update(it.copy(name = trimmed)) }
    }
}

// ---- mapping ----
private fun ModelEntity.toInfo() = ModelInfo(
    id, name, filePath, sizeMb, quant, params, arch, addedAt, lastUsedAt, isFavorite
)
private fun ModelInfo.toEntity(id: Long = this.id) = ModelEntity(
    id, name, filePath, sizeMb, quant, params, arch, addedAt, lastUsedAt, isFavorite
)
