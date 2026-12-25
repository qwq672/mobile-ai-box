package com.aibox.domain.cloud.image

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.aibox.data.repo.CloudModelProfile
import com.aibox.data.repo.CloudModelRepository
import com.aibox.util.security.CloudKeyCipher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.cloudImageSettingsStore by preferencesDataStore("cloud_image_settings")

data class CloudImagePrefs(
    /** 借用了哪个已添加供应商 profile 的 baseUrl + apiKey（0 = 手动填写）。 */
    val profileId: Long = 0L,
    val manualBaseUrl: String = "",
    val manualApiKey: String = "",
    val model: String = "",
    val ratio: String = "1:1",
    val sizeTier: String = "1K"
)

data class ResolvedImageConfig(
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val ratio: String = "1:1",
    val sizeTier: String = "1K",
    val sourceLabel: String = ""
)

/**
 * 默认生图配置：生图页与 generate_image / edit_image 工具共用同一份，
 * 绝不读取当前聊天 LLM 的 model 字段；Key 优先复用已添加供应商 profile 的 Key。
 */
class CloudImageSettings(
    private val context: Context,
    private val modelRepo: CloudModelRepository
) {
    private val pProfileId = longPreferencesKey("profile_id")
    private val pManualUrl = stringPreferencesKey("manual_base_url")
    private val pManualKeyEnc = stringPreferencesKey("manual_api_key_enc")
    private val pModel = stringPreferencesKey("model")
    private val pRatio = stringPreferencesKey("ratio")
    private val pSizeTier = stringPreferencesKey("size_tier")
    private val cipher by lazy { CloudKeyCipher(context.applicationContext) }

    val prefs: Flow<CloudImagePrefs> = context.cloudImageSettingsStore.data.map { p ->
        val enc = p[pManualKeyEnc].orEmpty()
        val manualKey = if (enc.isBlank()) "" else cipher.decrypt(enc).ifBlank { enc }
        CloudImagePrefs(
            profileId = p[pProfileId] ?: 0L,
            manualBaseUrl = p[pManualUrl].orEmpty(),
            manualApiKey = manualKey,
            model = p[pModel].orEmpty(),
            ratio = p[pRatio] ?: "1:1",
            sizeTier = p[pSizeTier] ?: "1K"
        )
    }

    suspend fun currentPrefs(): CloudImagePrefs = prefs.first()

    suspend fun save(p: CloudImagePrefs) {
        val encKey = if (p.manualApiKey.isBlank()) "" else cipher.encrypt(p.manualApiKey.trim())
        context.cloudImageSettingsStore.edit { d ->
            d[pProfileId] = p.profileId
            d[pManualUrl] = p.manualBaseUrl.trim()
            d[pManualKeyEnc] = encKey
            d[pModel] = p.model.trim()
            d[pRatio] = p.ratio
            d[pSizeTier] = p.sizeTier
        }
    }

    /** 解析当前生效的生图连接配置（合并来源供应商 profile 的 Key / baseUrl）。 */
    suspend fun resolve(): ResolvedImageConfig {
        val p = prefs.first()
        val profiles = runCatching { modelRepo.list() }.getOrDefault(emptyList())
        val profile = profiles.firstOrNull { it.id == p.profileId && p.profileId != 0L }
            ?: autoPickProfile(profiles)
        val baseUrl = if (profile != null) profile.baseUrl else p.manualBaseUrl
        val apiKey = profile?.apiKey.orEmpty().ifBlank { p.manualApiKey }
        val defaultModel = when {
            p.model.isNotBlank() -> p.model
            profile != null && CloudImageSupport.isAgnes(profile.baseUrl, profile.model) -> "agnes-image-2.5-flash"
            profile != null && profile.baseUrl.contains("api.openai.com") -> "gpt-image-1"
            profile != null && profile.baseUrl.contains("siliconflow") -> "black-forest-labs/FLUX.1-schnell"
            else -> "agnes-image-2.5-flash"
        }
        val model = if (profile == null && p.model.isBlank()) {
            if (p.manualBaseUrl.contains("agnes")) "agnes-image-2.5-flash" else p.model.ifBlank { defaultModel }
        } else defaultModel
        return ResolvedImageConfig(
            baseUrl = baseUrl.trim(),
            apiKey = apiKey.trim(),
            model = model.trim(),
            ratio = p.ratio.ifBlank { "1:1" },
            sizeTier = p.sizeTier.ifBlank { "1K" },
            sourceLabel = profile?.let { "${it.displayProviderName} · $it.model" } ?: "自定义接口"
        )
    }

    /** 未显式选择来源时，优先自动借用已添加的 Agnes 或 OpenAI 供应商 Key。 */
    private fun autoPickProfile(profiles: List<CloudModelProfile>): CloudModelProfile? {
        val withKey = profiles.filter { it.apiKey.isNotBlank() && it.baseUrl.isNotBlank() }
        return withKey.firstOrNull { CloudImageSupport.isAgnes(it.baseUrl, it.model) || it.providerId == "agnes" }
            ?: withKey.firstOrNull { it.baseUrl.contains("api.openai.com") || it.providerId == "openai" }
    }

    /** 可用于生图配置页下拉选择的供应商来源（按 providerId+baseUrl 去重，取组内首项拿 Key）。 */
    suspend fun candidateSourceProfiles(): List<CloudModelProfile> {
        val list = modelRepo.list()
        return list.filter { it.baseUrl.isNotBlank() }.distinctBy { "${it.providerId}|${it.baseUrl.trim()}" }
    }
}

object CloudImageSupport {
    fun isAgnes(baseUrl: String, model: String): Boolean {
        val b = baseUrl.lowercase()
        val m = model.lowercase()
        return m.startsWith("agnes-image") || b.contains("agnes-ai")
    }

    /** 支持参考图 / 图生图的模型白名单（不在白名单绝不开放参考图入口或走 edits）。 */
    fun supportsImg2Img(baseUrl: String, model: String): Boolean {
        if (isAgnes(baseUrl, model)) return model.lowercase().contains("agnes-image") || model.isBlank()
        val m = model.lowercase().trim()
        return m.startsWith("gpt-image-1") || m.startsWith("dall-e-2")
    }

    /** 常用图像模型推荐（按供应商给建议，仍允许用户手填）。 */
    fun suggestedModels(baseUrl: String): List<String> = when {
        isAgnes(baseUrl, "") -> listOf("agnes-image-2.5-flash", "agnes-image-2.1-flash")
        baseUrl.contains("api.openai.com") -> listOf("gpt-image-1", "gpt-image-1-mini", "dall-e-3", "dall-e-2")
        baseUrl.contains("siliconflow") -> listOf("black-forest-labs/FLUX.1-schnell", "Kwai-Kolors/Kolors")
        else -> listOf("agnes-image-2.5-flash", "gpt-image-1")
    }

    val RATIOS = listOf("1:1", "4:3", "3:4", "16:9", "9:16", "3:2", "2:3")
}
