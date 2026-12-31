package com.aibox.ui.theme

import com.aibox.domain.usage.UsageSnapshot
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.random.Random

/**
 * 主页 / 聊天空态的「问候与建议」决策引擎（纯本地、确定性）。
 *
 * 输入：当前时间 + 最近会话标题 + 本地聚合使用统计 + 设置开关。
 * 输出：[GreetingPlan]。
 *
 * 优先级（均受「节日与个性化问候」开关控制，关闭后退回基础时段问候 + 通用建议）：
 * 1. 节日：农历 + 公历主要节日，当天替换问候并补一条时令建议/主页可点建议
 * 2. 久别：≥7 天未使用 → 「好久不见」
 * 3. 周末 / 周五晚 / 周日晚：小幅调整问候语
 * 4. 使用情况：最近会话（接着上次继续聊）、常用功能（链接到对应功能）、连续使用天数
 * 5. 兜底：时段成对语料 + 通用建议池
 */
enum class FeatureTarget { ROLEPLAY, IMAGE_GEN, ASR, TTS, TRANSLATE, BENCHMARK, MODULES, MODELS }

sealed interface TipAction {
    /** 点击后进入聊天并发送该 prompt。 */
    data class ChatPrompt(val prompt: String) : TipAction
    /** 点击后进入对应功能页。 */
    data class Feature(val target: FeatureTarget) : TipAction
    /** 点击后打开指定历史会话。 */
    data class RecentSession(val sessionId: Long, val title: String) : TipAction
}

data class HomeTip(val text: String, val action: TipAction)

data class RecentSessionInfo(val id: Long, val title: String, val lastUsedAt: Long)

data class GreetingInput(
    val now: LocalDateTime,
    val recentSessions: List<RecentSessionInfo> = emptyList(),
    val usage: UsageSnapshot = UsageSnapshot(),
    val hasModel: Boolean = true,
    val personalizationEnabled: Boolean = true
)

data class GreetingPlan(
    val dateLabel: String,
    val headline: String,
    val followUp: String,
    val festivalName: String? = null,
    val homeTip: HomeTip,
    val chatSuggestions: List<String>
)

object GreetingEngine {

    fun plan(input: GreetingInput): GreetingPlan {
        val now = input.now
        val date = now.toLocalDate()
        val period = dayPeriodOf(now.hour)
        val epochDay = date.toEpochDay()
        val seed = epochDay * 1009L + period.ordinal * 37L

        val festival = if (input.personalizationEnabled) FestivalCalendar.festivalFor(date) else null

        // ---- 问候语 ----
        val basePair = greetingFor(period, seed)
        val festivalPair = festival?.let { f ->
            f.lines[Random(seed * 31 + f.id.hashCode()).nextInt(f.lines.size)]
        }
        val returningPair = if (input.personalizationEnabled && input.usage.launchCount > 1 && input.usage.returnGapDays >= 7) {
            RETURNING_PAIRS[Random(seed + 53).nextInt(RETURNING_PAIRS.size)]
        } else null
        val fridayNightPair = if (input.personalizationEnabled && date.dayOfWeek == DayOfWeek.FRIDAY &&
            (period == DayPeriod.EVENING || period == DayPeriod.NIGHT)
        ) {
            FRIDAY_NIGHT_PAIRS[Random(seed + 71).nextInt(FRIDAY_NIGHT_PAIRS.size)]
        } else null
        val sundayNightPair = if (input.personalizationEnabled && date.dayOfWeek == DayOfWeek.SUNDAY &&
            (period == DayPeriod.EVENING || period == DayPeriod.NIGHT)
        ) {
            SUNDAY_NIGHT_PAIRS[Random(seed + 83).nextInt(SUNDAY_NIGHT_PAIRS.size)]
        } else null
        val weekendPair = if (input.personalizationEnabled &&
            (date.dayOfWeek == DayOfWeek.SATURDAY || date.dayOfWeek == DayOfWeek.SUNDAY) &&
            Random(seed + 17).nextInt(100) < 55
        ) {
            WEEKEND_GREETINGS[period]?.let { list -> list[Random(seed + 23).nextInt(list.size)] }
        } else null
        val pair = festivalPair ?: returningPair ?: fridayNightPair ?: sundayNightPair ?: weekendPair ?: basePair

        val label = buildString {
            append(dateLabel(date))
            if (festival != null) append(" · ").append(festival.name)
        }

        return GreetingPlan(
            dateLabel = label,
            headline = pair.headline,
            followUp = pair.followUp,
            festivalName = festival?.name,
            homeTip = pickHomeTip(input, date, now.hour, festival),
            chatSuggestions = pickChatSuggestions(input, date, period, festival, seed)
        )
    }

    // ===================================================
    // 主页轻建议（可点击：聊天 prompt / 其他功能 / 继续上次会话）
    // ===================================================

    private fun pickHomeTip(
        input: GreetingInput,
        date: LocalDate,
        hour: Int,
        festival: Festival?
    ): HomeTip {
        if (!input.hasModel) {
            return HomeTip("先去模型页挑一个可用模型", TipAction.Feature(FeatureTarget.MODELS))
        }
        val seed = date.toEpochDay() * 131L + (hour / 4) * 7L
        val rng = Random(seed)

        if (festival != null) {
            val prompts = festival.homePrompts
            val p = prompts[rng.nextInt(prompts.size)]
            return HomeTip(p, TipAction.ChatPrompt(p))
        }

        if (input.personalizationEnabled) {
            val recent = input.recentSessions.firstOrNull()
            val topFeature = topFeature(input.usage)
            val preferred = buildList {
                if (recent != null) {
                    add(
                        HomeTip(
                            text = "接着上次的「${shortTitle(recent.title)}」继续聊",
                            action = TipAction.RecentSession(recent.id, recent.title)
                        )
                    )
                }
                if (topFeature != null && topFeature.second >= 2) {
                    add(featureHomeTip(topFeature.first))
                }
                if (input.usage.streakDays >= 3) {
                    add(
                        HomeTip(
                            text = "连续第 ${input.usage.streakDays} 天，今天想聊点什么？",
                            action = TipAction.ChatPrompt("今天有什么值得聊的？")
                        )
                    )
                }
            }
            if (preferred.isNotEmpty() && rng.nextInt(100) < 60) {
                return preferred[rng.nextInt(preferred.size)]
            }
        }

        return DEFAULT_HOME_TIPS[rng.nextInt(DEFAULT_HOME_TIPS.size)]
    }

    // ===================================================
    // 聊天空态建议（3 条：节日 / 上下文·使用情况 / 通用池混排）
    // ===================================================

    private fun pickChatSuggestions(
        input: GreetingInput,
        date: LocalDate,
        period: DayPeriod,
        festival: Festival?,
        seed: Long
    ): List<String> {
        val rng = Random(seed * 31 + 911)
        val picked = mutableListOf<String>()
        fun addUnique(s: String) {
            if (s.isNotBlank() && picked.none { it == s }) picked += s
        }

        if (festival != null) {
            val list = festival.chatSuggestions
            addUnique(list[rng.nextInt(list.size)])
        }

        if (input.personalizationEnabled) {
            val context = buildList {
                topFeature(input.usage)?.let { (target, count) ->
                    if (count >= 2) {
                        val prompt = featureChatPrompt(target)
                        if (prompt != null) add(prompt)
                    }
                }
                if (input.usage.launchCount > 1 && input.usage.returnGapDays >= 7) {
                    add("好久不见，最近有什么新鲜事？")
                }
                val dow = date.dayOfWeek
                if (dow == DayOfWeek.SATURDAY || dow == DayOfWeek.SUNDAY) {
                    addAll(WEEKEND_CHAT_PROMPTS)
                }
                if (dow == DayOfWeek.FRIDAY && (period == DayPeriod.EVENING || period == DayPeriod.NIGHT)) {
                    add("周末想出去走走，有什么建议？")
                }
                if (dow == DayOfWeek.SUNDAY && (period == DayPeriod.EVENING || period == DayPeriod.NIGHT)) {
                    add("帮我把下周的计划理一理")
                }
                addAll(TIME_CHAT_PROMPTS.getValue(period))
                val season = seasonPrompt(date.monthValue)
                if (season != null) add(season)
            }.filter { it.isNotBlank() }
            if (context.isNotEmpty()) addUnique(context[rng.nextInt(context.size)])
        }

        val generalPool = buildList {
            addAll(CHAT_GENERAL_SUGGESTIONS)
            if (input.personalizationEnabled) {
                val season = seasonPrompt(date.monthValue)
                if (season != null) add(season)
            }
        }.shuffled(rng)
        for (s in generalPool) {
            if (picked.size >= 3) break
            addUnique(s)
        }
        if (picked.size < 3) {
            for (s in CHAT_GENERAL_SUGGESTIONS) {
                if (picked.size >= 3) break
                addUnique(s)
            }
        }
        return picked.take(3)
    }

    // ===================================================
    // 使用情况映射
    // ===================================================

    private fun topFeature(usage: UsageSnapshot): Pair<FeatureTarget, Int>? {
        val mapped = buildList {
            usage.featureCounts["translate"]?.let { add(FeatureTarget.TRANSLATE to it) }
            usage.featureCounts["imagegen"]?.let { add(FeatureTarget.IMAGE_GEN to it) }
            usage.featureCounts["roleplay"]?.let { add(FeatureTarget.ROLEPLAY to it) }
            usage.featureCounts["asr"]?.let { add(FeatureTarget.ASR to it) }
            usage.featureCounts["tts"]?.let { add(FeatureTarget.TTS to it) }
            usage.featureCounts["benchmark"]?.let { add(FeatureTarget.BENCHMARK to it) }
            usage.featureCounts["modules"]?.let { add(FeatureTarget.MODULES to it) }
        }
        return mapped.maxByOrNull { it.second }
    }

    private fun featureHomeTip(target: FeatureTarget): HomeTip = when (target) {
        FeatureTarget.TRANSLATE -> HomeTip("翻译一句话，中英日韩都行", TipAction.Feature(FeatureTarget.TRANSLATE))
        FeatureTarget.IMAGE_GEN -> HomeTip("去生成一张图试试", TipAction.Feature(FeatureTarget.IMAGE_GEN))
        FeatureTarget.ROLEPLAY -> HomeTip("去和角色聊两句", TipAction.Feature(FeatureTarget.ROLEPLAY))
        FeatureTarget.ASR -> HomeTip("试试把语音转成文字", TipAction.Feature(FeatureTarget.ASR))
        FeatureTarget.TTS -> HomeTip("让我把文字读出来", TipAction.Feature(FeatureTarget.TTS))
        FeatureTarget.BENCHMARK -> HomeTip("跑个基准看看性能", TipAction.Feature(FeatureTarget.BENCHMARK))
        FeatureTarget.MODULES -> HomeTip("去模块页扩展一个新能力", TipAction.Feature(FeatureTarget.MODULES))
        FeatureTarget.MODELS -> HomeTip("去模型页看看可用模型", TipAction.Feature(FeatureTarget.MODELS))
    }

    private fun featureChatPrompt(target: FeatureTarget): String? = when (target) {
        FeatureTarget.TRANSLATE -> "把「今天天气不错」翻译成英文，并说说用词"
        FeatureTarget.IMAGE_GEN -> "帮我写一段生图提示词"
        FeatureTarget.ROLEPLAY -> "帮我构思一个有意思的角色设定"
        FeatureTarget.ASR -> "帮我把口语化的句子整理成书面语"
        FeatureTarget.TTS -> "帮我把这段话改得更适合朗读"
        FeatureTarget.BENCHMARK -> "帮我解释一下基准测试里的 t/s 是什么意思"
        FeatureTarget.MODULES -> "你现在能调用哪些工具？"
        FeatureTarget.MODELS -> null
    }

    private fun shortTitle(title: String): String {
        val t = title.trim().replace('\n', ' ')
        return if (t.length <= 12) t else t.take(11) + "…"
    }

    private fun seasonPrompt(month: Int): String? = when (month) {
        3, 4, 5 -> "帮我写一段关于春天的短句"
        6, 7, 8 -> "推荐几个夏天消暑的小事"
        9, 10, 11 -> "帮我写一段秋天的朋友圈文案"
        else -> "天冷了，推荐一碗热汤"
    }

    // ===================================================
    // 语料
    // ===================================================

    private val RETURNING_PAIRS = listOf(
        GreetingPair("好久不见，", "这几天还好吗？"),
        GreetingPair("回来啦。", "最近怎么样？")
    )

    private val FRIDAY_NIGHT_PAIRS = listOf(
        GreetingPair("周五晚上，", "周末开始啦"),
        GreetingPair("到周末了。", "今晚放松一下吧")
    )

    private val SUNDAY_NIGHT_PAIRS = listOf(
        GreetingPair("周日晚上，", "收收心，明天慢慢来"),
        GreetingPair("周末要结束了。", "早点休息，明天见")
    )

    private val WEEKEND_GREETINGS: Map<DayPeriod, List<GreetingPair>> = mapOf(
        DayPeriod.MORNING to listOf(
            GreetingPair("周末早呀，", "今天想怎么过？"),
            GreetingPair("周末的早上，", "慢慢起床就好")
        ),
        DayPeriod.NOON to listOf(
            GreetingPair("周末中午好，", "午饭吃点什么？"),
            GreetingPair("到中午了。", "周末不赶时间，慢慢吃")
        ),
        DayPeriod.AFTERNOON to listOf(
            GreetingPair("周末下午好，", "出门走走还是宅着？"),
            GreetingPair("午后了，", "晒晒太阳也不错")
        ),
        DayPeriod.EVENING to listOf(
            GreetingPair("周末晚上好，", "这两天过得开心吗？"),
            GreetingPair("周末的晚上，", "想聊点什么？")
        ),
        DayPeriod.NIGHT to listOf(
            GreetingPair("周末的夜晚，", "明天还能多睡一会儿"),
            GreetingPair("夜深了。", "周末也早点休息")
        )
    )

    private val WEEKEND_CHAT_PROMPTS = listOf(
        "帮我安排一个周末计划",
        "帮我想几个周末不外出也能做的事"
    )

    private val TIME_CHAT_PROMPTS: Map<DayPeriod, List<String>> = mapOf(
        DayPeriod.MORNING to listOf(
            "帮我列一份今天的待办清单",
            "今天有什么值得聊的？"
        ),
        DayPeriod.NOON to listOf(
            "午饭吃什么？给我三个建议",
            "让我快速放松一下，讲个冷知识"
        ),
        DayPeriod.AFTERNOON to listOf(
            "帮我提提神，讲个冷知识",
            "帮我理一下下午要做的事"
        ),
        DayPeriod.EVENING to listOf(
            "今天过得怎么样？帮我复盘一下",
            "给我推荐一部今晚能看的电影"
        ),
        DayPeriod.NIGHT to listOf(
            "给我讲个睡前小故事",
            "帮我放空一下，聊点轻松的"
        )
    )

    private val DEFAULT_HOME_TIPS = listOf(
        HomeTip("帮我把今天要做的事理一理", TipAction.ChatPrompt("帮我把今天要做的事理一理")),
        HomeTip("用三句话解释一下注意力机制", TipAction.ChatPrompt("用三句话解释一下注意力机制")),
        HomeTip("给我讲个冷知识吧", TipAction.ChatPrompt("给我讲个冷知识吧")),
        HomeTip("推荐三本入门书，附一句话理由", TipAction.ChatPrompt("推荐三本入门书，附一句话理由")),
        HomeTip("帮我写一封请假邮件", TipAction.ChatPrompt("帮我写一封请假邮件")),
        HomeTip("给我三个标题选项：关于秋天的短句", TipAction.ChatPrompt("给我三个标题选项：关于秋天的短句")),
        HomeTip("帮我安排一个番茄钟计划", TipAction.ChatPrompt("帮我安排一个番茄钟计划")),
        HomeTip("用表格对比一下 A 和 B 方案", TipAction.ChatPrompt("用表格对比一下 A 和 B 方案")),
        HomeTip("帮我想几个产品名字", TipAction.ChatPrompt("帮我想几个产品名字")),
        HomeTip("写一首关于夜晚的短诗", TipAction.ChatPrompt("写一首关于夜晚的短诗")),
        HomeTip("翻译一句话，中英日韩都行", TipAction.Feature(FeatureTarget.TRANSLATE)),
        HomeTip("去生成一张图试试", TipAction.Feature(FeatureTarget.IMAGE_GEN)),
        HomeTip("去和角色聊两句", TipAction.Feature(FeatureTarget.ROLEPLAY)),
        HomeTip("试试把语音转成文字", TipAction.Feature(FeatureTarget.ASR)),
        HomeTip("让我把文字读出来", TipAction.Feature(FeatureTarget.TTS)),
        HomeTip("跑个基准看看性能", TipAction.Feature(FeatureTarget.BENCHMARK)),
        HomeTip("去模块页扩展一个新能力", TipAction.Feature(FeatureTarget.MODULES)),
        HomeTip("去模型页看看可用模型", TipAction.Feature(FeatureTarget.MODELS))
    )

    /** 通用聊天空态建议池（自包含、不依赖上文）。 */
    private val CHAT_GENERAL_SUGGESTIONS = listOf(
        "最近有啥事",
        "今天有什么值得聊的？",
        "给我讲个冷知识吧",
        "用三句话介绍一下你自己",
        "聊聊你最擅长的三件事",
        "帮我列一份今天的待办清单",
        "把一件复杂的事拆成小步骤",
        "用通俗的话解释一下 MoE 模型",
        "用一个比喻解释注意力机制",
        "什么是本地推理，和云端有什么不一样？",
        "帮我写一段周末出行计划",
        "给我三个标题选项：关于秋天的短句",
        "帮我写一封请假邮件",
        "推荐三本入门书，附一句话理由",
        "我想练口语，陪我聊两句",
        "帮我想几个产品名字",
        "用表格对比一下 A 和 B 方案",
        "帮我安排一个番茄钟计划",
        "为什么手机跑大模型会发热？",
        "给我一个提高专注力的小方法",
        "想学一个新技能，从哪开始？",
        "帮我把一个模糊的想法理清楚",
        "写一首关于夜晚的短诗",
        "给我讲个睡前小故事",
        "如果明天只有一件事要做，该做什么？",
        "帮我想几个周末不外出也能做的事",
        "给我一份简单的自我介绍模板",
        "聊聊最近让你觉得有意思的事",
        "我想认真聊会儿，帮我开个头",
        "随便问点什么，陪我打发会儿时间"
    )
}
