package com.aibox.domain.download

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query

/** HuggingFace 原始源 */
open class HuggingFaceSource : ModelSource {
    override val id = "hf"
    override val displayNameZh = "HuggingFace（海外）"
    override val displayNameEn = "HuggingFace (Global)"
    override val baseUrl = "https://huggingface.co"

    // 必须用 `by lazy`：若直接用 `=` 初始化，子类 HfMirrorSource 在父类 init 阶段
    // 调用 retrofitBuild(baseUrl) 时，虚分派会读到子类尚未初始化的 baseUrl（null），
    // Kotlin 的非空校验会抛 NPE，导致 Application.onCreate 失败 → 启动闪退。
    private val api: HfApi by lazy { retrofitBuild(baseUrl).create(HfApi::class.java) }

    override suspend fun listGgufFiles(repo: String): List<RemoteGgufFile> {
        val tree = api.listTree(repo)
        return tree.filter { it.path.endsWith(".gguf") }.map {
            RemoteGgufFile(it.path, it.size ?: 0, it.lastCommit?.date ?: "")
        }
    }

    override fun fileUrl(repo: String, path: String): String =
        "$baseUrl/$repo/resolve/main/$path"

    override suspend fun searchModels(query: String): List<RemoteModelSummary> {
        if (query.isBlank()) return emptyList()
        return api.searchModels(query = query.trim()).map {
            RemoteModelSummary(
                repo = it.id,
                downloads = it.downloads ?: 0,
                likes = it.likes ?: 0,
                note = it.pipelineTag ?: ""
            )
        }
    }
}

@JsonClass(generateAdapter = true)
data class HfTreeItem(
    @Json(name = "path") val path: String,
    @Json(name = "size") val size: Long? = null,
    @Json(name = "oid") val oid: String? = null,
    @Json(name = "lastCommit") val lastCommit: HfCommit? = null,
    @Json(name = "type") val type: String? = null
)

@JsonClass(generateAdapter = true)
data class HfCommit(
    @Json(name = "date") val date: String? = null,
    @Json(name = "oid") val oid: String? = null
)

interface HfApi {
    // repo 形如 "unsloth/Qwen3.8-27B-GGUF"，中间的 '/' 必须保留为路径分隔符。
    // Retrofit 的 @Path 默认会把 '/' 编码成 %2F，hf-mirror/HF 会返回 HTTP 400
    // "repo name includes an url-encoded slash"。encoded=true 关闭这次转义。
    @GET("api/models/{repo}/tree/main?recursive=true")
    suspend fun listTree(@Path("repo", encoded = true) repo: String): List<HfTreeItem>

    @GET("api/models?filter=gguf&sort=downloads&direction=-1&limit=30")
    suspend fun searchModels(@Query("search") query: String): List<HfModelSummary>
}

@JsonClass(generateAdapter = true)
data class HfModelSummary(
    @Json(name = "id") val id: String,
    @Json(name = "downloads") val downloads: Long? = null,
    @Json(name = "likes") val likes: Long? = null,
    @Json(name = "pipeline_tag") val pipelineTag: String? = null
)

internal fun retrofitBuild(baseUrl: String): retrofit2.Retrofit {
    // 反射版 KotlinJsonAdapterFactory 已移除：release 混淆会裁掉 kotlin builtins，
    // 反射读 metadata 时崩 "Built-in class kotlin.Any is not found"。
    // 所有 @JsonClass(generateAdapter = true) 的 data class 由 KSP 在编译期生成
    // xxxJsonAdapter，Moshi 自动发现（StandardJsonAdapters），零反射、不怕 R8。
    return retrofit2.Retrofit.Builder()
        .baseUrl(if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/")
        .client(
            okhttp3.OkHttpClient.Builder()
                .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                .build()
        )
        .addConverterFactory(retrofit2.converter.moshi.MoshiConverterFactory.create(
            com.squareup.moshi.Moshi.Builder().build()
        ))
        .build()
}
