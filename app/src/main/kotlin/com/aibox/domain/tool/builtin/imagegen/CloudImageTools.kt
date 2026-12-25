package com.aibox.domain.tool.builtin.imagegen

import android.content.Context
import com.aibox.domain.cloud.image.CloudImageClient
import com.aibox.domain.cloud.image.CloudImageSettings
import com.aibox.domain.cloud.image.CloudImageSupport
import com.aibox.domain.tool.ParamSpec
import com.aibox.domain.tool.ParamType
import com.aibox.domain.tool.Tool
import com.aibox.domain.tool.ToolCategory
import com.aibox.domain.tool.ToolContext
import com.aibox.domain.tool.ToolOptionChoice
import com.aibox.domain.tool.ToolOptionSpec
import com.aibox.domain.tool.ToolOptionType
import com.aibox.domain.tool.ToolParameterSchema
import com.aibox.domain.tool.ToolResult
import com.aibox.domain.tool.ToolSettingsRepository
import com.aibox.domain.tool.builtin.ImageStore
import com.aibox.util.outcome.Outcome
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 对话工具：generate_image / edit_image。
 *
 * - 读取「默认生图配置」（[CloudImageSettings]，与生图页共用），绝不使用当前聊天 LLM 的 model；
 * - ADVANCED 默认需确认（提示可能消耗生图额度/付费）；
 * - 生成的图片落盘到 filesDir/images/，经 [ToolResult.images] 复用现有聊天图片卡与视觉上下文链路；
 * - 工具选项提供快捷模型覆盖，并在工具详情页提供「打开生图工作台 / 配置默认生图模型」入口。
 */
class GenerateImageTool(
    private val appContext: Context,
    private val imageSettings: CloudImageSettings,
    private val toolSettings: ToolSettingsRepository,
    private val client: CloudImageClient
) : Tool {
    override val id = "generate_image"
    override val displayName = "AI 生图（云端）"
    override val description =
        "调用已配置的云端生图模型根据文字提示词生成真实图片（会消耗生图额度或平台限时免费额度）。" +
            "生成结果直接以图片卡片展示给用户；不要自己编造图片 URL。模型ID无需你指定，工具会自动读取用户配置的默认生图模型。"
    override val category = ToolCategory.ADVANCED
    override val icon = "图"

    override val options: List<ToolOptionSpec> = listOf(
        ToolOptionSpec(
            key = "default_ratio",
            title = "工具默认比例",
            description = "模型未指定 ratio 时使用；模型参数 ratio 优先",
            type = ToolOptionType.CHOICE,
            defaultValue = "1:1",
            choices = listOf("1:1", "4:3", "3:4", "16:9", "9:16", "3:2", "2:3").map { ToolOptionChoice(it, it) }
        )
    )

    override fun getParameterSchema() = ToolParameterSchema(
        required = listOf(ParamSpec("prompt", ParamType.STRING, "详细的中文或英文生图提示词（画面主体、风格、构图、光线、色彩等）")),
        optional = listOf(
            ParamSpec("ratio", ParamType.STRING, "画面比例，默认取工具配置（通常 1:1）", enum = listOf("1:1", "4:3", "3:4", "16:9", "9:16", "3:2", "2:3"))
        )
    )

    override suspend fun execute(params: Map<String, Any>, context: ToolContext): Outcome<ToolResult> = withContext(Dispatchers.IO) {
        val prompt = (params["prompt"] as? String)?.trim().orEmpty()
        if (prompt.isBlank()) return@withContext Outcome.Failure("缺少生图提示词 prompt。")
        val cfg = imageSettings.resolve()
        val ratio = (params["ratio"] as? String)?.trim().takeUnless { it.isNullOrBlank() }
            ?: toolSettings.getOptions(id)["default_ratio"].orEmpty().ifBlank { cfg.ratio }
        context.progressCallback?.invoke(0.1f, "正在向 ${cfg.model} 提交生图请求…")
        return@withContext when (val r = client.generate(cfg, prompt, ratio = ratio, sizeTier = cfg.sizeTier)) {
            is Outcome.Failure -> Outcome.Failure(r.reason, r.cause)
            is Outcome.Success -> { val out = r.value
                context.progressCallback?.invoke(1f, "图片已生成并落盘")
                Outcome.success(
                    ToolResult(
                        success = true,
                        output = buildString {
                            append("已用云端模型 ${out.actualModel} 生成 ${out.paths.size} 张图片，已展示在聊天图片卡片中（用户可直接查看、保存、分享）。")
                            if (out.note.isNotBlank()) append("\n说明：${out.note}")
                        },
                        images = out.paths,
                        imageCredits = out.paths.map { "AI 生成 · ${out.actualModel}" }
                    )
                )
            }
        }
    }
}

/** 对话工具：edit_image（参考图编辑 / img2img，白名单模型开放）。 */
class EditImageTool(
    private val appContext: Context,
    private val imageSettings: CloudImageSettings,
    private val toolSettings: ToolSettingsRepository,
    private val client: CloudImageClient
) : Tool {
    override val id = "edit_image"
    override val displayName = "AI 改图 / 图生图"
    override val description =
        "基于参考图与编辑提示词调用云端模型改图/重绘。仅在默认生图模型支持图生图（如 Agnes Image 2.5 Flash、gpt-image-1、dall-e-2）时可用。" +
            "参考图不传 image_path 时默认取本机最近生成或下载到图片目录的一张图（例如刚才 generate_image 生成的图片）。"
    override val category = ToolCategory.ADVANCED
    override val icon = "绘"

    override val options: List<ToolOptionSpec> = listOf(
        ToolOptionSpec(
            key = "default_ratio",
            title = "工具默认比例",
            description = "未指定 ratio 时使用",
            type = ToolOptionType.CHOICE,
            defaultValue = "1:1",
            choices = listOf("1:1", "4:3", "3:4", "16:9", "9:16").map { ToolOptionChoice(it, it) }
        )
    )

    override fun getParameterSchema() = ToolParameterSchema(
        required = listOf(ParamSpec("prompt", ParamType.STRING, "编辑要求提示词（说明保留什么、修改什么、目标风格等）")),
        optional = listOf(
            ParamSpec("image_path", ParamType.STRING, "可选：参考图本地文件路径；留空自动取最近一张生成/保存的图片"),
            ParamSpec("ratio", ParamType.STRING, "可选目标比例", enum = listOf("1:1", "4:3", "3:4", "16:9", "9:16"), default = "1:1")
        )
    )

    override suspend fun execute(params: Map<String, Any>, context: ToolContext): Outcome<ToolResult> = withContext(Dispatchers.IO) {
        val prompt = (params["prompt"] as? String)?.trim().orEmpty()
        if (prompt.isBlank()) return@withContext Outcome.Failure("缺少改图要求 prompt。")
        val cfg = imageSettings.resolve()
        if (!CloudImageSupport.supportsImg2Img(cfg.baseUrl, cfg.model)) {
            return@withContext Outcome.Failure(
                "当前默认生图模型「${cfg.model}」不支持参考图编辑（图生图白名单：Agnes Image 2.5/2.1 Flash、gpt-image-1 系列、dall-e-2）。" +
                    "请前往生图页切换为支持图生图的模型，或改用 generate_image 文生图工具。"
            )
        }
        val explicit = (params["image_path"] as? String)?.trim().orEmpty()
        val refPath: String? = if (explicit.isNotBlank()) {
            val f = File(explicit)
            if (!f.exists() || f.length() == 0L) return@withContext Outcome.Failure("指定的参考图文件不存在或为空：$explicit")
            f.absolutePath
        } else {
            ImageStore(appContext).dir.listFiles()
                ?.filter { it.isFile && it.length() > 64 && it.extension.lowercase() in setOf("png", "jpg", "jpeg", "webp") }
                ?.maxByOrNull { it.lastModified() }?.absolutePath
        }
        if (refPath == null) {
            return@withContext Outcome.Failure("未找到可用的参考图（图片目录为空）。请先用 generate_image 生成一张图，或让用户提供图片路径后再调用。")
        }
        val ratio = (params["ratio"] as? String)?.trim().takeUnless { it.isNullOrBlank() || it == "1:1" }
            ?: toolSettings.getOptions(id)["default_ratio"].orEmpty().ifBlank { "1:1" }
        context.progressCallback?.invoke(0.1f, "正在上传参考图并请求 ${cfg.model} 改图…")
        return@withContext when (val r = client.generate(cfg, prompt, ratio = ratio, sizeTier = cfg.sizeTier, referenceImages = listOf(refPath))) {
            is Outcome.Failure -> Outcome.Failure(r.reason, r.cause)
            is Outcome.Success -> { val out = r.value
                context.progressCallback?.invoke(1f, "改图完成")
                Outcome.success(
                    ToolResult(
                        success = true,
                        output = "已基于参考图用 ${out.actualModel} 完成改图，结果已显示在聊天图片卡片中。" + if (out.note.isNotBlank()) "\n说明：${out.note}" else "",
                        images = out.paths,
                        imageCredits = out.paths.map { "AI 改图 · ${out.actualModel}" }
                    )
                )
            }
        }
    }
}
