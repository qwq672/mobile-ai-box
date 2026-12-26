package com.aibox.data.repo

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.aibox.domain.cloud.CloudConfig
import com.aibox.util.security.CloudKeyCipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 用户保存的云端模型配置（可多个，独立出现在模型列表里）。
 *
 * 与 `settings` DataStore 里那份「当前生效的 CloudConfig」不同：
 * 这里是配置集合，选中后才会写入 settings 并启用云端。
 */
@Serializable
data class CloudModelProfile(
    val id: Long = 0,
    val name: String,
    val baseUrl: String,
    val apiKey: String = "",
    val model: String,
    /** 接口格式 id（openai_chat / openai_responses / anthropic_messages / ollama_native）。 */
    val protocol: String = "openai_chat",
    val supportsVision: Boolean = false,
    val supportsAudio: Boolean = false,
    val builtinWebSearch: Boolean = false,
    val builtinUrlReader: Boolean = false,
    /** 供应商联网参数方言（默认 auto，DataStore JSON 反序列化兼容旧数据）。 */
    val webSearchDialect: String = "auto",
    // ==== Provider 化新增字段（全部带默认值，向后兼容历史配置/备份）====
    /** 供应商 id（deepseek / openrouter / openai / custom …），用于分组与余额端点探测。 */
    val providerId: String = "custom",
    /** 用户自定义的供应商显示名（可改）；为空时回退到 name 或预设 label。 */
    val providerName: String = "",
    /** 是否在模型选择器/管理页显示（本地偏好，不删除配置、不影响历史会话引用）。 */
    val visible: Boolean = true,
    /** 模型类别：llm（文本） / image（生图，本期仅目录占位，不接管线）。 */
    val kind: String = "llm",
    /** 品牌图标手动覆盖 key（空 = 按协议/providerId/host/名称自动识别）。 */
    val iconKey: String = "",
    /** 自定义余额查询路径（相对 baseUrl 或完整 URL；空 = 按适配器自动推导）。 */
    val balancePath: String = "",
    /** 是否启用余额监控与低额提醒（仅对有余额适配器的供应商生效）。 */
    val balanceAlertEnabled: Boolean = false,
    /** 低额提醒阈值（按供应商币种数值比较，默认 10）。 */
    val balanceAlertThreshold: Double = 10.0,
    /** 模型上下文窗口 token 数（0 = 未指定，不开启估算提醒）。 */
    val contextWindowTokens: Int = 0,
    /** 上下文占用 ≥85% 时是否在聊天页轻提示。 */
    val contextAlertEnabled: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
) {
    /** 展示名：优先自定义供应商名，其次配置名。 */
    val displayProviderName: String get() = providerName.ifBlank { name }
    val isImage: Boolean get() = kind == "image"
}

private val Context.cloudModelsDataStore by preferencesDataStore("cloud_models")

/**
 * 云端模型配置集合的持久化。
 *
 * 用 JSON 存在单个 key 里：条目少（通常 1–5 个），无需 Room 迁移，
 * 也方便以后导出/导入整份配置。
 */
class CloudModelRepository(private val context: Context) {

    private val profilesKey = stringPreferencesKey("profiles_json")
    private val activeKey = stringPreferencesKey("active_id")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val keyCipher = CloudKeyCipher(context.applicationContext)

    val profiles: Flow<List<CloudModelProfile>> = context.cloudModelsDataStore.data.map { p ->
        withContext(Dispatchers.IO) {
            decode(p[profilesKey]).map { it.copy(apiKey = decryptKey(it.apiKey)) }
        }
    }

    /** 当前选中的云端模型 id（0 = 未选）。 */
    val activeId: Flow<Long> = context.cloudModelsDataStore.data.map { p ->
        p[activeKey]?.toLongOrNull() ?: 0L
    }

    suspend fun list(): List<CloudModelProfile> = profiles.first()

    suspend fun get(id: Long): CloudModelProfile? = profiles.first().firstOrNull { it.id == id }

    suspend fun upsert(profile: CloudModelProfile): Long {
        val id = if (profile.id > 0) profile.id else System.currentTimeMillis()
        val saved = profile.copy(
            id = id,
            apiKey = withContext(Dispatchers.IO) {
                if (profile.apiKey.isBlank()) "" else keyCipher.encrypt(profile.apiKey)
            }
        )
        context.cloudModelsDataStore.edit { p ->
            val current = decode(p[profilesKey]).filterNot { it.id == id } + saved
            p[profilesKey] = json.encodeToString(current.sortedBy { it.createdAt })
        }
        return id
    }

    suspend fun delete(id: Long) {
        context.cloudModelsDataStore.edit { p ->
            val next = decode(p[profilesKey]).filterNot { it.id == id }
            p[profilesKey] = json.encodeToString(next)
            if (p[activeKey]?.toLongOrNull() == id) p.remove(activeKey)
        }
    }

    /**
     * 删除整个供应商分组（providerId + baseUrl）。供应商卡上的"删除"走这里，
     * 一次删掉该供应商下展开出的所有模型 profile，避免只删一条留下半组孤儿。
     * 若当前激活项在被删组内，清掉 active。
     */
    suspend fun deleteGroup(providerId: String, baseUrl: String) {
        context.cloudModelsDataStore.edit { p ->
            val removed = decode(p[profilesKey]).filter {
                it.providerId == providerId && it.baseUrl.trim() == baseUrl.trim()
            }
            val removedIds = removed.map { it.id }.toSet()
            p[profilesKey] = json.encodeToString(decode(p[profilesKey]).filterNot { it.id in removedIds })
            if (p[activeKey]?.toLongOrNull() in removedIds) p.remove(activeKey)
        }
    }

    /**
     * 取同一供应商下的全部模型（按 providerId + baseUrl 归组）。
     * 编辑页用它回填"多模型列表"，实现"一个供应商配多个模型"。
     */
    suspend fun listByGroup(providerId: String, baseUrl: String): List<CloudModelProfile> =
        list().filter {
            it.providerId == providerId && it.baseUrl.trim() == baseUrl.trim()
        }

    /**
     * 差量保存"一个供应商 + 多个模型"。
     *
     * - 未变的 model 复用原来的 profile.id（历史会话里存的是 profile.id，全删重建会悬空）；
     * - 被移除的 model 删除；新增的 model 才分配新 id；
     * - 共享同一份 baseUrl / apiKey / protocol / 能力 / provider 信息；
     * - 若当前激活项被移除，回退到组内第一个模型。
     *
     * @return 保存后的这一组模型
     */
    suspend fun saveGroup(base: CloudModelProfile, modelIds: List<String>): List<CloudModelProfile> {
        val ids = modelIds.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        val encryptedKey = withContext(Dispatchers.IO) {
            if (base.apiKey.isBlank()) "" else keyCipher.encrypt(base.apiKey)
        }
        context.cloudModelsDataStore.edit { p ->
            val current = decode(p[profilesKey])
            val inGroup = current.filter {
                it.providerId == base.providerId && it.baseUrl.trim() == base.baseUrl.trim()
            }
            val outside = current.filterNot {
                it.providerId == base.providerId && it.baseUrl.trim() == base.baseUrl.trim()
            }
            val byModel = inGroup.associateBy { it.model.trim() }
            val now = System.currentTimeMillis()
            val newGroup = ids.mapIndexed { idx, model ->
                val existing = byModel[model]
                base.copy(
                    id = existing?.id ?: (now + idx),
                    model = model,
                    apiKey = encryptedKey,
                    createdAt = existing?.createdAt ?: (now + idx)
                )
            }
            p[profilesKey] = json.encodeToString((outside + newGroup).sortedBy { it.createdAt })
            // 激活项若被移除，回退到组内第一个
            val active = p[activeKey]?.toLongOrNull()
            if (active != null && newGroup.none { it.id == active }) {
                if (newGroup.isEmpty()) p.remove(activeKey)
                else p[activeKey] = newGroup.first().id.toString()
            }
        }
        // 重新读一次拿解密后的结果
        return listByGroup(base.providerId, base.baseUrl)
    }

    suspend fun setActive(id: Long) {
        context.cloudModelsDataStore.edit { it[activeKey] = id.toString() }
    }

    /** 切换云端模型的显示/隐藏（仅改 visible 字段，保留其余配置）。 */
    suspend fun setVisible(id: Long, visible: Boolean) {
        context.cloudModelsDataStore.edit { p ->
            val current = decode(p[profilesKey])
            val next = current.map { if (it.id == id) it.copy(visible = visible) else it }
            p[profilesKey] = json.encodeToString(next)
        }
    }

    /** 仅可见的模型（供选择器用；管理页用 list() 看全部）。 */
    suspend fun listVisible(): List<CloudModelProfile> = list().filter { it.visible }

    /** 转成引擎/设置层使用的 [CloudConfig]。 */
    fun toConfig(profile: CloudModelProfile, enabled: Boolean = true): CloudConfig = CloudConfig(
        enabled = enabled,
        baseUrl = profile.baseUrl.trim(),
        apiKey = profile.apiKey.trim(),
        model = profile.model.trim(),
        protocol = com.aibox.domain.cloud.CloudProtocol.fromId(profile.protocol),
        supportsVision = profile.supportsVision,
        supportsAudio = profile.supportsAudio,
        builtinWebSearch = profile.builtinWebSearch,
        builtinUrlReader = profile.builtinUrlReader,
        webSearchDialect = profile.webSearchDialect
    )

    private fun decryptKey(raw: String): String {
        if (raw.isBlank()) return ""
        // 旧版本存的是明文：解密失败时按明文处理，下次保存会自动迁移成密文
        return keyCipher.decrypt(raw).ifBlank { raw }
    }

    private fun decode(raw: String?): List<CloudModelProfile> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<CloudModelProfile>>(raw) }
            .getOrDefault(emptyList())
    }
}
