package com.aibox.domain.tool.builtin.zchat

import android.content.Context
import com.aibox.domain.tool.ParamSpec
import com.aibox.domain.tool.ParamType
import com.aibox.domain.tool.Tool
import com.aibox.domain.tool.ToolCategory
import com.aibox.domain.tool.ToolContext
import com.aibox.domain.tool.ToolOptionSpec
import com.aibox.domain.tool.ToolOptionType
import com.aibox.domain.tool.ToolParameterSchema
import com.aibox.domain.tool.ToolResult
import com.aibox.domain.tool.ToolSettingsRepository
import com.aibox.util.outcome.Outcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private val ZCHAT_IDS = listOf("zchat_query", "zchat_send_message", "zchat_jubo_publish", "zchat_miniapp")

private fun zchatCommonOptions(): List<ToolOptionSpec> = listOf(
    ToolOptionSpec(
        key = "username",
        title = "ZeroID 用户名或邮箱",
        description = "ZChat 用 ZeroID 账号密码登录（没有 API Key）。四个 ZChat 工具共用，在任意一个里填即可；强烈建议用测试小号。",
        type = ToolOptionType.TEXT,
        defaultValue = ""
    ),
    ToolOptionSpec(
        key = "password",
        title = "ZeroID 登录密码",
        description = "使用 Android Keystore 加密后保存在本机，不会写入日志或传给模型。新设备若需邮箱验证，请先在手机浏览器登录一次。",
        type = ToolOptionType.TEXT,
        defaultValue = ""
    ),
    ToolOptionSpec(
        key = "result_limit",
        title = "默认返回条数",
        description = "消息、时间线等列表默认条数（1~50），模型 limit 参数可临时覆盖",
        type = ToolOptionType.INTEGER,
        defaultValue = "20",
        min = 1,
        max = 50
    )
)

private suspend fun zchatOpt(repo: ToolSettingsRepository, key: String): String {
    for (id in ZCHAT_IDS) {
        val v = runCatching { repo.getOptions(id)[key] }.getOrNull()?.trim().orEmpty()
        if (v.isNotBlank()) return v
    }
    return ""
}

private fun intParam(params: Map<String, Any>, key: String, fallback: Int): Int = when (val v = params[key]) {
    is Number -> v.toInt()
    is String -> v.toIntOrNull() ?: fallback
    else -> fallback
}

private fun strParam(params: Map<String, Any>, key: String): String = (params[key] as? String)?.trim().orEmpty()

private fun boolParam(params: Map<String, Any>, key: String, fallback: Boolean = false): Boolean = when (val v = params[key]) {
    is Boolean -> v
    is String -> v.toBooleanStrictOrNull() ?: fallback
    else -> fallback
}

abstract class BaseZChatTool(
    protected val appContext: Context,
    protected val repo: ToolSettingsRepository
) : Tool {
    protected val client: ZChatClient get() = ZChatClient.get(appContext)
    override val options: List<ToolOptionSpec> get() = zchatCommonOptions()

    protected suspend fun credentials(): Pair<String, String>? {
        val u = zchatOpt(repo, "username")
        val p = zchatOpt(repo, "password")
        return if (u.isNotBlank() && p.isNotBlank()) u to p else null
    }

    override suspend fun execute(params: Map<String, Any>, context: ToolContext): Outcome<ToolResult> =
        withContext(Dispatchers.IO) {
            val started = System.currentTimeMillis()
            try {
                val cred = credentials()
                    ?: return@withContext Outcome.failure(
                        "尚未配置 ZChat 账号密码。请在「工具」→ 任意一个「ZChat」工具 → 详情 → 工具选项中填写 ZeroID 用户名和密码" +
                            "（四个工具共用，密码加密存储）。注意：多端同时登录可能互踢，且发消息/发布巨博可能消耗积分。"
                    )
                val out = runZChat(params, context, cred.first, cred.second)
                if (out.success) {
                    Outcome.success(out.copy(executionTimeMs = System.currentTimeMillis() - started))
                } else {
                    Outcome.failure(out.error ?: out.output.ifBlank { "ZChat 操作失败" })
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                Outcome.failure("ZChat 工具执行异常：${client.redact(t.message ?: t.javaClass.simpleName)}")
            }
        }

    protected abstract suspend fun runZChat(
        params: Map<String, Any>,
        context: ToolContext,
        username: String,
        password: String
    ): ToolResult

    protected fun ok(text: String, structured: Any? = null) =
        ToolResult(success = true, output = text, structuredData = structured)

    protected fun err(text: String) = ToolResult(success = false, output = text, error = text)
}

/**
 * 1. ZChat 只读查询（BASIC，代码内硬编码只读 action 白名单）。
 * 绝不接受模型直接传任意 action 字符串，防止误触 `logout`、`checkin`、加好友、删小程序等写操作。
 */
class ZChatQueryTool(appContext: Context, repo: ToolSettingsRepository) : BaseZChatTool(appContext, repo) {
    override val id = "zchat_query"
    override val displayName = "ZChat 只读查询"
    override val icon = "查"
    override val category = ToolCategory.BASIC
    override val description =
        "查询 ZChat（巨信）账户/积分/禁言状态、私聊或群历史消息（不改动已读状态）、群成员、搜索用户与群、发现群、" +
            "本账号小程序列表与详情（miniapp_detail 仅限自己发布的小程序）、积分价格、巨博时间线与详情（含评论）。只读接口，绝不执行写操作。"

    private val queryMap = linkedMapOf(
        "initial" to "get_initial_data",
        "private_msgs" to "get_private_msgs",
        "group_msgs" to "get_group_msgs",
        "group_members" to "get_group_members",
        "global_search" to "global_search",
        "discover_groups" to "get_discover_groups",
        "my_miniapps" to "miniapps_list",
        "miniapp_detail" to "miniapp_detail",
        "action_prices" to "get_action_prices",
        "jubo_list" to "jubo_list",
        "jubo_detail" to "jubo_detail",
        "list_devices" to "list_devices",
        "get_point_history" to "get_point_history",
        "get_notifications" to "get_notifications"
    )

    override fun getParameterSchema() = ToolParameterSchema(
        required = listOf(
            ParamSpec("query", ParamType.STRING, "查询类型", enum = queryMap.keys.toList())
        ),
        optional = listOf(
            ParamSpec("target_id", ParamType.STRING, "目标 ID：private_msgs 填好友 uid；group_msgs/group_members 填群号；miniapp_detail 填自己小程序的 rid；jubo_detail 填巨博 id"),
            ParamSpec("keyword", ParamType.STRING, "搜索关键词（query=global_search 时必填）"),
            ParamSpec("limit", ParamType.INTEGER, "本地返回条数上限（1~50，默认取工具选项；部分接口服务端固定返回一页后在本地截取）"),
            ParamSpec("offset", ParamType.INTEGER, "偏移量（discover_groups 分页用）"),
            ParamSpec("cursor", ParamType.STRING, "分页游标：jubo_list 填上一页返回的 nextBeforeId（最早动态 id）；private_msgs/group_msgs 填当前最早消息 id（last_id）")
        )
    )

    override suspend fun runZChat(params: Map<String, Any>, context: ToolContext, username: String, password: String): ToolResult {
        val q = strParam(params, "query")
        val serverAction = queryMap[q] ?: return err("不支持的白名单外查询类型：$q")
        val targetId = strParam(params, "target_id")
        val keyword = strParam(params, "keyword")
        val limit = intParam(params, "limit", repo.getOptions(id)["result_limit"]?.toIntOrNull() ?: 20).coerceIn(1, 50)
        val offset = intParam(params, "offset", 0).coerceAtLeast(0)
        val cursor = strParam(params, "cursor")

        val form = mutableMapOf<String, String>()
        when (q) {
            "private_msgs" -> {
                require(targetId.isNotBlank()) { "query=private_msgs 需要传 target_id（对方 uid；注意 ZChat 不允许给自己或非好友私聊）。" }
                form["friend_id"] = targetId
                if (cursor.isNotBlank()) {
                    form["last_id"] = cursor
                    form["direction"] = "before"
                }
                // 纯只读：不带 mark_read=1，避免 AI 查一次历史就把用户未读标记清掉
            }
            "group_msgs" -> {
                require(targetId.isNotBlank()) { "query=group_msgs 需要传 target_id（群号）。" }
                form["group_id"] = targetId
                if (cursor.isNotBlank()) {
                    form["last_id"] = cursor
                    form["direction"] = "before"
                }
            }
            "group_members" -> {
                require(targetId.isNotBlank()) { "query=group_members 需要传 target_id（群号）。" }
                form["group_id"] = targetId
            }
            "global_search" -> {
                require(keyword.isNotBlank()) { "query=global_search 需要传 keyword。" }
                form["keyword"] = keyword
            }
            "discover_groups" -> {
                form["offset"] = offset.toString()
                form["limit"] = limit.toString()
            }
            "miniapp_detail" -> {
                require(targetId.isNotBlank()) { "query=miniapp_detail 需要传 target_id（本账号已发布小程序的 rid）。" }
                form["rid"] = targetId
            }
            "jubo_list" -> {
                if (cursor.isNotBlank()) form["before_id"] = cursor
            }
            "jubo_detail" -> {
                require(targetId.isNotBlank()) { "query=jubo_detail 需要传 target_id（巨博数字 id）。" }
                form["id"] = targetId
            }
        }

        return when (val r = client.callAction(serverAction, form, isWrite = false, username = username, password = password)) {
            is Outcome.Failure -> err(r.reason)
            is Outcome.Success -> {
                val api = r.value
                if (!api.success) {
                    val extraHint = when {
                        q == "miniapp_detail" && api.msg.contains("只能编辑自己的") ->
                            "\n提示：miniapp_detail 仅用于读取/编辑你自己发布的小程序详情，服务端不允许查看他人小程序源码。若需查看他人小程序公开托管的静态文件，可用 url_reader 工具读取 https://zchat.appdoge.cn/mini/<rid>/<文件路径>。"
                        else -> ""
                    }
                    val needPoints = api.data?.opt("need_points")?.toString()
                    val pointsHint = if (!needPoints.isNullOrBlank() && needPoints != "0") "\n（该操作提示积分不足：need_points=$needPoints，balance=${api.data?.opt("balance")}）" else ""
                    return err("ZChat 返回失败（action=$serverAction）：${client.redact(api.msg).ifBlank { "success=false" }}$pointsHint$extraHint")
                }
                val trimmed = trimForQuery(q, api.data, api.dataArray, limit)
                var text = trimmed
                if (text.length > 16000) text = text.take(16000) + "\n…（内容过长已截断，请用分页/减少条数拉取）"
                ok("ZChat 查询成功（$q / $serverAction）：\n$text")
            }
        }
    }

    private fun briefPost(o: JSONObject): JSONObject {
        val b = JSONObject()
        listOf("id", "uid", "name", "content", "images", "created_at", "mine", "likes", "liked", "comments").forEach { k ->
            if (o.has(k)) b.put(k, o.opt(k))
        }
        return b
    }

    private fun trimForQuery(q: String, d: JSONObject?, arr: JSONArray?, limit: Int): String {
        return when (q) {
            "initial" -> {
                val src = d ?: return "{}"
                // 严禁把 wsToken 输出给模型
                val out = JSONObject()
                listOf("uid", "username", "dogeBalance", "officialUid", "officialName", "checkinStreak", "checkinToday", "muted", "muteUntil", "muteReason", "wsUrl")
                    .forEach { k -> if (src.has(k)) out.put(k, src.opt(k)) }
                out.put("note", "wsToken 属于会话凭据，已刻意隐藏。")
                val friends = src.optJSONArray("friends")
                if (friends != null) {
                    val brief = JSONArray()
                    for (i in 0 until minOf(friends.length(), 30)) {
                        val item = friends.optJSONObject(i) ?: continue
                        val b = JSONObject()
                        listOf("id", "username", "remark").forEach { kk -> if (item.has(kk)) b.put(kk, item.opt(kk)) }
                        brief.put(b)
                    }
                    out.put("friendsCount", friends.length())
                    out.put("friendsBrief", brief)
                }
                val groups = src.optJSONArray("myGroups") ?: src.optJSONArray("groups")
                if (groups != null) {
                    val brief = JSONArray()
                    for (i in 0 until minOf(groups.length(), 30)) {
                        val item = groups.optJSONObject(i) ?: continue
                        val b = JSONObject()
                        listOf("id", "group_name", "member_count", "role").forEach { kk -> if (item.has(kk)) b.put(kk, item.opt(kk)) }
                        brief.put(b)
                    }
                    out.put("myGroupsCount", groups.length())
                    out.put("myGroupsBrief", brief)
                }
                out.toString(2)
            }
            "private_msgs", "group_msgs" -> {
                // 实测 data 直接是消息数组；默认服务端返回最新约 30 条，这里截取末尾 limit 条并按时间正序便于阅读
                val src = arr ?: JSONArray()
                val sub = JSONArray()
                val startIdx = (src.length() - limit).coerceAtLeast(0)
                for (i in startIdx until src.length()) {
                    val m = src.optJSONObject(i) ?: continue
                    val b = JSONObject()
                    listOf("id", "sender_id", "receiver_id", "group_id", "sender_name", "msg_type", "created_at", "is_recalled").forEach { k ->
                        if (m.has(k)) b.put(k, m.opt(k))
                    }
                    val c = m.optString("content", "")
                    b.put("content", if (c.length > 1500) c.take(1500) + "…(截断)" else c)
                    sub.put(b)
                }
                JSONObject().put("returnedCount", sub.length()).put("messages", sub).toString(2)
            }
            "jubo_list" -> {
                val items = d?.optJSONArray("items") ?: JSONArray()
                val sub = JSONArray()
                for (i in 0 until minOf(items.length(), limit)) {
                    items.optJSONObject(i)?.let { sub.put(briefPost(it)) }
                }
                val nextBefore = if (sub.length() > 0) sub.optJSONObject(sub.length() - 1)?.opt("id") else null
                JSONObject()
                    .put("returnedCount", sub.length())
                    .put("hasMore", d?.opt("hasMore") ?: false)
                    .put("nextBeforeId", nextBefore ?: JSONObject.NULL)
                    .put("pageHint", "翻更早的动态时把 nextBeforeId 传给下一次调用的 cursor 参数。")
                    .put("items", sub)
                    .toString(2)
            }
            "jubo_detail" -> {
                val out = JSONObject()
                d?.optJSONObject("item")?.let { out.put("item", briefPost(it)) }
                val cs = d?.optJSONArray("comments") ?: JSONArray()
                val sub = JSONArray()
                for (i in 0 until minOf(cs.length(), limit)) {
                    val c = cs.optJSONObject(i) ?: continue
                    val b = JSONObject()
                    listOf("id", "uid", "name", "content", "image", "created_at").forEach { k -> if (c.has(k)) b.put(k, c.opt(k)) }
                    sub.put(b)
                }
                out.put("commentsCount", cs.length())
                out.put("comments", sub)
                out.toString(2)
            }
            "my_miniapps" -> {
                val src = d ?: JSONObject()
                val out = JSONObject()
                for (k in listOf("quota", "max_bytes")) if (src.has(k)) out.put(k, src.opt(k))
                val mine = src.optJSONArray("mine")
                if (mine != null) {
                    val list = JSONArray()
                    for (i in 0 until minOf(mine.length(), 30)) {
                        val m = mine.optJSONObject(i) ?: continue
                        val o = JSONObject()
                        listOf("id", "rid", "name", "intro", "kind", "icon", "logo", "bytes", "views", "status", "created_at").forEach { kk -> if (m.has(kk)) o.put(kk, m.opt(kk)) }
                        list.put(o)
                    }
                    out.put("mine", list)
                    out.put("mineCount", mine.length())
                }
                out.put("allCount", src.optJSONArray("all")?.length() ?: 0)
                out.put("note", "quota 为可发布小程序个数配额；max_bytes 为单文件 HTML 粘贴模式大小上限（多文件工程上限 20 文件 / 10MB）。")
                out.toString(2)
            }
            "miniapp_detail" -> {
                val src = d ?: JSONObject()
                val out = JSONObject()
                listOf("id", "rid", "name", "intro", "kind", "logo").forEach { k -> if (src.has(k)) out.put(k, src.opt(k)) }
                val html = src.optString("html", "")
                out.put("htmlLength", html.length)
                if (html.isNotBlank()) {
                    out.put("html", if (html.length > 20000) html.take(20000) + "\n…(html 截断)" else html)
                } else {
                    out.put("htmlNote", "多文件小程序的 html 字段为空属正常现象，文件清单见 files（[{path,size}]）。线上文件正文可通过公开静态地址 https://zchat.appdoge.cn/mini/${src.optString("rid")}/<path> 用 url_reader 读取。")
                }
                val files = src.optJSONArray("files")
                if (files != null) out.put("files", files.toString().let { if (it.length > 6000) it.take(6000) else it })
                out.toString(2)
            }
            "discover_groups" -> {
                val gs = d?.optJSONArray("groups") ?: JSONArray()
                val sub = JSONArray()
                for (i in 0 until minOf(gs.length(), limit)) {
                    val g = gs.optJSONObject(i) ?: continue
                    val o = JSONObject()
                    listOf("id", "group_name", "member_count", "announcement", "is_member").forEach { k -> if (g.has(k)) o.put(k, g.opt(k)) }
                    sub.put(o)
                }
                JSONObject().put("groups", sub).toString(2)
            }
            else -> {
                val baseStr = d?.toString() ?: arr?.toString() ?: "{}"
                baseStr
            }
        }
    }
}

/**
 * 2. ZChat 发消息（ADVANCED 默认确认）：私聊/群文字或图片。
 * 一次调用只发一种内容；WS 收到匹配 client_seq 的 ack 才算成功；超时绝不自动重发。
 */
class ZChatSendMessageTool(appContext: Context, repo: ToolSettingsRepository) : BaseZChatTool(appContext, repo) {
    override val id = "zchat_send_message"
    override val displayName = "ZChat 发送消息"
    override val icon = "信"
    override val category = ToolCategory.ADVANCED
    override val description =
        "以你的 ZChat 账号发送私聊或群聊消息（文字或一张本地图片），需手动确认。收到服务端 ack 才算成功；" +
            "12 秒无 ack 如实报「可能未送达」且绝不自动重发。注意：多端登录可能互踢，部分消息类型可能按服务端规则扣积分，请先用小号测试。"

    override fun getParameterSchema() = ToolParameterSchema(
        required = listOf(
            ParamSpec("target_type", ParamType.STRING, "private 私聊 / group 群聊", enum = listOf("private", "group")),
            ParamSpec("target_id", ParamType.STRING, "对方用户 uid（私聊）或群号（群聊）")
        ),
        optional = listOf(
            ParamSpec("text", ParamType.STRING, "要发送的文字（与 image_path 二选一，一次只发一条防重复扣积分）"),
            ParamSpec("image_path", ParamType.STRING, "本地图片文件路径或 content:// URI（与 text 二选一；会自动上传换 URL 后按 image 类型发送）")
        )
    )

    override suspend fun runZChat(params: Map<String, Any>, context: ToolContext, username: String, password: String): ToolResult {
        val isGroup = strParam(params, "target_type") == "group"
        val targetId = strParam(params, "target_id")
        require(targetId.isNotBlank()) { "target_id 不能为空。" }
        val text = strParam(params, "text")
        val imagePath = strParam(params, "image_path")
        require(text.isNotBlank() || imagePath.isNotBlank()) { "text 与 image_path 至少填写一项。" }
        require(text.isBlank() || imagePath.isBlank()) { "为避免一次确认连发多条，请一次只发 text 或 image_path 其中一种。" }

        val session = when (val s = client.ensureSession(username, password)) {
            is Outcome.Success -> s.value
            is Outcome.Failure -> return err(s.reason)
        }
        if (session.muted) {
            return err("账号当前处于禁言状态（muteUntil=${session.muteUntil}），服务端会拒绝一切写操作，本次未发送。")
        }

        val msgType: String
        val content: String
        if (imagePath.isNotBlank()) {
            context.progressCallback?.invoke(0.25f, "上传图片到 ZChat…")
            content = when (val up = client.uploadChatImage(isGroup, targetId, imagePath, username, password)) {
                is Outcome.Success -> up.value
                is Outcome.Failure -> return err(up.reason)
            }
            msgType = "image"
        } else {
            content = text.take(4000)
            msgType = "text"
        }

        context.progressCallback?.invoke(0.7f, "通过 WebSocket 发送并等待 ack…")
        return when (val ws = client.sendWsMessage(session, isGroup, targetId, msgType, content)) {
            is Outcome.Success -> ok(ws.value + "（msg_type=$msgType）")
            is Outcome.Failure -> err(ws.reason)
        }
    }
}

/**
 * 3. 巨博（类似微博）发布 / 评论 / 点赞（ADVANCED 默认确认，支持带图片）。
 *
 * Action 名已核实自官方公开接口文档（jubo_post / jubo_comment / jubo_like / jubo_upload_image），
 * 具体表单字段名已通过测试账号真机联调实测确认（jubo_post: content/images；jubo_comment: id/content/image；jubo_like: id）。
 */
class ZChatJuboPublishTool(appContext: Context, repo: ToolSettingsRepository) : BaseZChatTool(appContext, repo) {
    override val id = "zchat_jubo_publish"
    override val displayName = "ZChat 发巨博"
    override val icon = "博"
    override val category = ToolCategory.ADVANCED
    override val description =
        "发布巨博（支持正文 + 1~多张本地配图，或纯图）、给巨博发表评论（支持评论带一张图）、点赞/切换点赞。" +
            "属于公开社区写操作，每次弹确认；字段名已通过真实账号联调实测确认，返回服务端真实 msg、id 与点赞数。"

    override fun getParameterSchema() = ToolParameterSchema(
        required = listOf(
            ParamSpec("action", ParamType.STRING, "post 发新巨博 / comment 发表评论 / like 点赞或取消点赞", enum = listOf("post", "comment", "like"))
        ),
        optional = listOf(
            ParamSpec("content", ParamType.STRING, "巨博正文（post）或评论内容（comment）；带图时正文可留空（纯图巨博/纯图评论）"),
            ParamSpec("post_id", ParamType.STRING, "目标巨博数字 id（comment / like 必填）"),
            ParamSpec("image_path", ParamType.STRING, "配图本地路径或 content:// URI：post 可配首张图（更多图用 image_paths），comment 可带 1 张评论图"),
            ParamSpec("image_paths", ParamType.STRING, "仅 post 可选：多张配图本地路径，用英文逗号分隔（与 image_path 合并，最多 9 张）")
        )
    )

    override suspend fun runZChat(params: Map<String, Any>, context: ToolContext, username: String, password: String): ToolResult {
        val action = strParam(params, "action")
        val content = strParam(params, "content").take(3000)
        val postId = strParam(params, "post_id").trim()
        val imagePath = strParam(params, "image_path").trim()

        val session = when (val s = client.ensureSession(username, password)) {
            is Outcome.Success -> s.value
            is Outcome.Failure -> return err(s.reason)
        }
        if (session.muted) {
            return err("账号处于禁言中（muteUntil=${session.muteUntil.ifBlank { "未知" }}），服务端拒绝写操作，本次未提交。")
        }

        suspend fun uploadOne(path: String, label: String): String? {
            context.progressCallback?.invoke(0.3f, "上传$label 到 ZChat…")
            return when (val up = client.uploadJuboImage(path, username, password)) {
                is Outcome.Success -> up.value
                is Outcome.Failure -> null
            }
        }

        return when (action) {
            "like" -> {
                require(postId.isNotBlank()) { "action=like 需要传 post_id（巨博数字 id）。" }
                when (val r = client.callAction("jubo_like", mapOf("id" to postId), true, username, password)) {
                    is Outcome.Failure -> err(r.reason)
                    is Outcome.Success -> {
                        val api = r.value
                        if (!api.success) return err(juboFailText("jubo_like", api))
                        val liked = api.data?.optInt("liked", -1)
                        val likes = api.data?.optInt("likes", -1)
                        ok("点赞状态已更新（巨博 id=$postId）：当前 liked=${if (liked == 1) "已点赞" else "未点赞/已取消"}，总赞数 likes=$likes。服务端 msg=${client.redact(api.msg).ifBlank { "OK" }}")
                    }
                }
            }
            "comment" -> {
                require(postId.isNotBlank() && (content.isNotBlank() || imagePath.isNotBlank())) {
                    "action=comment 需要传 post_id，且 content（评论文字）或 image_path（评论配图）至少填一项。"
                }
                var imgUrl = ""
                if (imagePath.isNotBlank()) {
                    imgUrl = uploadOne(imagePath, "评论图片") ?: return err("评论图片上传未成功，本次评论已中止未提交（未自动重试）。")
                }
                val form = linkedMapOf("id" to postId, "content" to content)
                if (imgUrl.isNotBlank()) form["image"] = imgUrl
                when (val r = client.callAction("jubo_comment", form, true, username, password)) {
                    is Outcome.Failure -> err(r.reason)
                    is Outcome.Success -> {
                        val api = r.value
                        if (!api.success) return err(juboFailText("jubo_comment", api))
                        val cid = api.data?.optJSONObject("comment")?.opt("id")?.toString().orEmpty()
                        ok("巨博评论成功（post_id=$postId${if (cid.isNotBlank()) "，评论 id=$cid" else ""}${if (imgUrl.isNotBlank()) "，已带图" else ""}）。服务端 msg=${client.redact(api.msg).ifBlank { "OK" }}")
                    }
                }
            }
            "post" -> {
                val allPaths = mutableListOf<String>()
                if (imagePath.isNotBlank()) allPaths.add(imagePath)
                strParam(params, "image_paths").split(",").map { it.trim() }.filter { it.isNotBlank() }.forEach { allPaths.add(it) }
                val distinctPaths = allPaths.distinct().take(9)
                require(content.isNotBlank() || distinctPaths.isNotEmpty()) { "发巨博至少需要正文 content 或配图（image_path / image_paths）。" }
                val urls = mutableListOf<String>()
                for ((idx, p) in distinctPaths.withIndex()) {
                    context.progressCallback?.invoke(0.2f + 0.5f * (idx + 1) / distinctPaths.size, "上传巨博配图 ${idx + 1}/${distinctPaths.size}…")
                    when (val up = client.uploadJuboImage(p, username, password)) {
                        is Outcome.Success -> urls.add(up.value)
                        is Outcome.Failure -> return err("第 ${idx + 1} 张配图上传失败，本次巨博未发布（未自动重试）：${up.reason}")
                    }
                }
                context.progressCallback?.invoke(0.85f, "提交巨博发布…")
                val form = linkedMapOf("content" to content)
                if (urls.isNotEmpty()) form["images"] = JSONArray().apply { urls.forEach { put(it) } }.toString()
                when (val r = client.callAction("jubo_post", form, true, username, password)) {
                    is Outcome.Failure -> err(r.reason)
                    is Outcome.Success -> {
                        val api = r.value
                        if (!api.success) return err(juboFailText("jubo_post", api))
                        val newId = api.data?.opt("id")?.toString().orEmpty()
                        ok(
                            "巨博发布成功${if (urls.isNotEmpty()) "（含 ${urls.size} 张配图）" else ""}：id=${newId.ifBlank { "见服务端返回" }}。" +
                                "服务端 msg=${client.redact(api.msg).ifBlank { "OK" }}。" +
                                "\n可用 zchat_query(query=jubo_detail, target_id=${newId.ifBlank { "<id>" }}) 查看详情与评论。"
                        )
                    }
                }
            }
            else -> err("不支持的巨博操作：$action（仅支持 post / comment / like）")
        }
    }

    private fun juboFailText(actionName: String, api: ZChatClient.ApiResponse): String {
        val msg = client.redact(api.msg).ifBlank { "success=false" }
        val d = api.data
        val mutedNow = d?.opt("muted")?.let { it == true || it.toString() == "1" } == true
        val muteHint = if (mutedNow) {
            "\n（服务端判定禁言：muteUntil=${d.opt("muteUntil") ?: d.opt("mute_until") ?: ""}，原因=${d.opt("muteReason") ?: d.opt("mute_reason") ?: ""}）"
        } else ""
        return "巨博操作（$actionName）被服务端拒绝：$msg$muteHint"
    }
}

/**
 * 4. ZChat 多文件小程序工程（本地工作区 + 本地预览 + 确认后真实发布/更新）。
 *
 * 外层 [requiresConfirmation] = false（本地增量写代码不反复弹窗）；
 * 但 publish / update 在工具内部**无条件显式调用** [ToolContext.confirmCallback]，
 * 首参传工具 id（兼容云端 confirmHandler 查工具名），第二参只传精简确认摘要（绝不塞大段 files_json），
 * 且完全不读取自动确认白名单——用户点“始终允许”也跳不过这次发布/更新确认。
 */
class ZChatMiniAppTool(appContext: Context, repo: ToolSettingsRepository) : BaseZChatTool(appContext, repo) {
    private val workspace = ZChatMiniAppWorkspace(appContext)

    override val id = "zchat_miniapp"
    override val displayName = "ZChat 多文件小程序"
    override val icon = "程"
    override val category = ToolCategory.ADVANCED
    override val requiresConfirmation: Boolean = false
    override val description =
        "在本地多文件工程中编写/修改 ZChat 小程序代码（增量写 path+content 或批量 files_json，防单次 max_tokens 截断）、" +
            "读取文件与文件列表；publish 真实发布、update 真实更新线上小程序。发布/更新每次都会在工具内单独弹精简确认卡" +
            "（不受自动确认白名单影响），且仅改名称简介时可 metadata_only=true 不传文件。"

    override fun getParameterSchema() = ToolParameterSchema(
        required = listOf(
            ParamSpec(
                "action", ParamType.STRING,
                "write 增量写本地文件 / read 读本地文件 / list 列本地工程文件 / list_projects 列全部本地工程 / publish 发布新小程序到 ZChat / update 更新线上小程序",
                enum = listOf("write", "read", "list", "list_projects", "publish", "update")
            )
        ),
        optional = listOf(
            ParamSpec("project", ParamType.STRING, "本地工程名（1~40 位字母/数字/_/-，如 flappy-bird；除 list_projects 外必填）"),
            ParamSpec("path", ParamType.STRING, "相对文件路径，如 index.html、style.css、js/game.js（根目录必须有 index.html）"),
            ParamSpec("content", ParamType.STRING, "单文件完整内容（配合 path 写文件；大文件请拆多次调用）"),
            ParamSpec("files_json", ParamType.STRING, "批量写文件 JSON 字符串，格式 [{\"path\":\"index.html\",\"content\":\"...\"},{\"path\":\"app.js\",\"content\":\"...\"}]"),
            ParamSpec("name", ParamType.STRING, "小程序显示名称（publish/update 用；不填沿用工程名或上次名称）"),
            ParamSpec("intro", ParamType.STRING, "小程序简介（publish/update 用）"),
            ParamSpec("kind", ParamType.STRING, "分类：app 小程序 / game 小游戏", enum = listOf("app", "game")),
            ParamSpec("rid", ParamType.STRING, "线上小程序 rid（update 用；不填自动用该工程上次发布记录的 rid）"),
            ParamSpec("metadata_only", ParamType.BOOLEAN, "仅 update 有效：true 时只更新名称/简介/分类，不上传文件", default = false)
        )
    )

    override suspend fun runZChat(params: Map<String, Any>, context: ToolContext, username: String, password: String): ToolResult {
        val action = strParam(params, "action")
        if (action == "list_projects") {
            val projects = workspace.listProjects()
            if (projects.isEmpty()) return ok("当前还没有本地小程序工程。请先用 action=write、project=你的工程名、path=index.html 开始编写。")
            val text = projects.joinToString("\n") { m ->
                val count = workspace.listFiles(m.project).size
                "- ${m.project}（名称=${m.name}，类型=${m.kind}，${count} 个文件${if (m.rid.isNotBlank()) "，已发布 rid=${m.rid}" else "，未发布"}）"
            } + "\n\n提示：用户可在「工具 → ZChat 多文件小程序 → 本地 WebView 预览小程序工程」中预览这些工程。"
            return ok(text)
        }

        val project = strParam(params, "project")
        return when (action) {
            "write" -> {
                val items = mutableListOf<Pair<String, String>>()
                val singlePath = strParam(params, "path")
                if (singlePath.isNotBlank()) items.add(singlePath to ((params["content"] as? String) ?: ""))
                val filesJson = strParam(params, "files_json")
                if (filesJson.isNotBlank()) {
                    require(filesJson.length <= 12 * 1024 * 1024) { "files_json 过大（超过 12MB），请拆小批次写入。" }
                    val arr = runCatching {
                        if (filesJson.trim().startsWith("{")) JSONArray().put(JSONObject(filesJson.trim())) else JSONArray(filesJson)
                    }.getOrElse { return err("files_json 不是合法 JSON 数组：${it.message}") }
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: return err("files_json 第 ${i + 1} 项不是对象")
                        val p = o.optString("path", "")
                        val c = o.optString("content", "")
                        if (p.isBlank()) return err("files_json 第 ${i + 1} 项缺少 path")
                        items.add(p to c)
                    }
                }
                try {
                    val (written, meta) = workspace.writeFiles(
                        project, items,
                        name = strParam(params, "name").ifBlank { null },
                        intro = if (params.containsKey("intro")) strParam(params, "intro") else null,
                        kind = strParam(params, "kind").ifBlank { null }
                    )
                    val all = workspace.listFiles(project)
                    val totalKb = all.sumOf { it.size } / 1024
                    val hasIndex = all.any { it.relPath == "index.html" }
                    ok(
                        "已写入 ${written.size} 个文件到本地工程「${meta.project}」：${written.joinToString(", ")}\n" +
                            "工程当前共 ${all.size}/${ZChatMiniAppWorkspace.MAX_FILES} 个文件，约 $totalKb KB。\n" +
                            (if (!hasIndex) "⚠️ 根目录还没有 index.html，发布前请补齐入口文件。" else "入口 index.html 已就绪。") +
                            "\n本地预览：工具详情页点击「本地 WebView 预览小程序工程」。"
                    )
                } catch (e: IllegalArgumentException) {
                    err(e.message ?: "文件写入参数不合法")
                }
            }
            "read" -> {
                val path = strParam(params, "path")
                if (path.isBlank()) return err("read 需要传 path。")
                try {
                    ok("工程 $project 文件 $path 内容：\n" + workspace.readFile(project, path))
                } catch (e: IllegalArgumentException) {
                    err(e.message ?: "读取失败")
                }
            }
            "list" -> {
                try {
                    workspace.validateProject(project)
                    val files = workspace.listFiles(project)
                    val meta = workspace.loadMeta(project)
                    if (files.isEmpty()) return ok("工程「$project」还没有文件（或尚未创建）。")
                    val listing = files.joinToString("\n") { "  ${it.relPath}（${it.size} B）" }
                    ok("工程「$project」文件清单（共 ${files.size} 个，名称=${meta.name}，rid=${meta.rid.ifBlank { "未发布" }}）：\n$listing")
                } catch (e: IllegalArgumentException) {
                    err(e.message ?: "参数错误")
                }
            }
            "publish", "update" -> doPublishOrUpdate(action, params, context, username, password)
            else -> err("不支持的 action：$action")
        }
    }

    private suspend fun doPublishOrUpdate(
        action: String,
        params: Map<String, Any>,
        context: ToolContext,
        username: String,
        password: String
    ): ToolResult {
        val project = strParam(params, "project")
        val meta = try {
            workspace.validateProject(project)
            workspace.loadMeta(project)
        } catch (e: IllegalArgumentException) {
            return err(e.message ?: "工程名错误")
        }
        val isPublish = action == "publish"
        val metadataOnly = !isPublish && boolParam(params, "metadata_only", false)
        val effectiveRid = strParam(params, "rid").ifBlank { meta.rid }
        if (!isPublish && effectiveRid.isBlank()) {
            return err("update 需要线上小程序 rid：请传 rid 参数，或先用本工具 publish 发布一次（发布成功会自动记录 rid）。")
        }

        val bundle: ZChatMiniAppWorkspace.UploadBundle? = if (metadataOnly) null else {
            try {
                workspace.collectForUpload(project)
            } catch (e: IllegalArgumentException) {
                return err("发布前本地检查未通过：${e.message}")
            }
        }

        val name = strParam(params, "name").ifBlank { meta.name.ifBlank { project } }.take(60)
        val intro = (if (params.containsKey("intro")) strParam(params, "intro") else meta.intro).take(200)
        val kind = strParam(params, "kind").let { if (it == "game" || it == "app") it else meta.kind }
        val fileCount = bundle?.files?.size ?: 0
        val fileList = bundle?.files?.joinToString(", ") { it.first }.orEmpty().take(360)
        val totalKb = (bundle?.totalBytes ?: 0L) / 1024

        // 无条件强制内层确认：不传大段代码，只传精简摘要；首参用工具 id 兼容云端 confirmHandler
        val confirmMap = linkedMapOf<String, Any>(
            "操作" to if (isPublish) "发布新小程序到 ZChat（公开上架）" else if (metadataOnly) "仅更新线上小程序名称/简介（不上传代码）" else "上传并覆盖更新线上小程序代码",
            "名称" to name,
            "简介" to intro.ifBlank { "（无）" },
            "分类" to kind,
            "本地工程" to project,
            "文件数" to fileCount,
            "大小" to "${totalKb} KB"
        )
        if (effectiveRid.isNotBlank()) confirmMap["线上 rid"] = effectiveRid
        if (fileList.isNotBlank()) confirmMap["文件清单"] = fileList
        confirmMap["安全说明"] = "即将真实写入第三方账号。此确认每次强制弹出，不受自动确认白名单影响，无需点「始终允许」。"

        val confirmed = try {
            context.confirmCallback("zchat_miniapp", confirmMap)
        } catch (t: Throwable) {
            logWarn("miniapp confirm callback failed: ${client.redact(t.message)}")
            false
        }
        if (!confirmed) {
            return err("用户未确认（或当前环境无确认弹窗界面），本次「$name」的${if (isPublish) "发布" else "更新"}已取消，未向服务器上传任何文件。")
        }

        context.progressCallback?.invoke(0.4f, "正在上传小程序到 ZChat…")
        val serverAction = if (isPublish) "miniapp_publish" else "miniapp_update"
        return when (val r = client.callMiniAppMultipart(
            action = serverAction,
            name = name,
            intro = intro,
            kind = kind,
            rid = if (isPublish) "" else effectiveRid,
            files = bundle?.files,
            singleHtml = false,
            username = username,
            password = password
        )) {
            is Outcome.Failure -> err(r.reason)
            is Outcome.Success -> {
                val api = r.value
                val msg = client.redact(api.msg)
                val dataStr = client.redact(api.data?.toString())
                if (!api.success) {
                    err("ZChat 服务端拒绝了${if (isPublish) "发布" else "更新"}：msg=${msg.ifBlank { "success=false" }}${if (dataStr.isNotBlank()) "\ndata=$dataStr" else ""}")
                } else {
                    val d = api.data
                    // 实测 publish/update 均返回 data.rid（字符串）与 data.id（数字），二者绝不能混用
                    val newRid = d?.optString("rid")?.takeIf { it.isNotBlank() } ?: effectiveRid
                    workspace.saveMeta(
                        meta.copy(
                            rid = newRid.ifBlank { meta.rid },
                            name = name,
                            intro = intro,
                            kind = kind,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                    val links = if (newRid.isNotBlank()) {
                        "\n运行地址（ZChat 容器页）：https://zchat.appdoge.cn/miniapp.php?rid=$newRid\n静态入口（含 <base> 与官方桥）：https://zchat.appdoge.cn/mini/$newRid/"
                    } else ""
                    ok(
                        "${if (isPublish) "小程序发布成功" else "小程序更新成功"}：名称「$name」，rid=${newRid.ifBlank { "服务端未返回，请用 my_miniapps 查询" }}。\n" +
                            "服务端 msg：${msg.ifBlank { "OK" }}\n原始 data：${dataStr.ifBlank { "（无）" }}$links" +
                            "\n可用 zchat_query(query=my_miniapps) 回读确认。"
                    )
                }
            }
        }
    }

    private fun logWarn(msg: String) {
        com.aibox.util.log.LogSystem.warn("aibox.zchat.miniapp", msg)
    }
}
