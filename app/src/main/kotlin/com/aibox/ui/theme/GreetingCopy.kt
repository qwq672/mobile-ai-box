package com.aibox.ui.theme

import java.time.LocalDate
import kotlin.random.Random

/**
 * 时段与成对问候语料（主页 + 新对话页共用同一套产品人格）。
 *
 * 语料按「第一行问候 + 第二行落点」成对写死，不做跨句随机拼贴：
 * - 逗号结尾 = 开放邀请，等用户接话（"中午好，/ 吃饭了吗？"）；
 * - 句号结尾 = 一句带主张的话，不一定要用户回应（"晚上好。/ 是时候该睡觉了"）。
 *
 * 深夜允许劝用户别熬——本地推理工具的分寸感，比"我能帮你做什么"更像一个熟人。
 */
enum class DayPeriod { MORNING, NOON, AFTERNOON, EVENING, NIGHT }

fun dayPeriodOf(hour: Int): DayPeriod = when (hour) {
    in 5..10 -> DayPeriod.MORNING
    in 11..13 -> DayPeriod.NOON
    in 14..17 -> DayPeriod.AFTERNOON
    in 18..22 -> DayPeriod.EVENING
    else -> DayPeriod.NIGHT
}

data class GreetingPair(
    /** 第一行：时段问候。 */
    val headline: String,
    /** 第二行：关心 / 劝告 / 轻轻一问，语气比第一行更私密。 */
    val followUp: String
)

private val PAIRED_GREETINGS: Map<DayPeriod, List<GreetingPair>> = mapOf(
    DayPeriod.MORNING to listOf(
        GreetingPair("早上好，", "今天想先做什么？"),
        GreetingPair("早上好。", "慢慢开始就好"),
        GreetingPair("早上好，", "昨晚睡得还好吗？"),
        GreetingPair("新的一天，", "先喝口水，再慢慢来"),
        GreetingPair("早上好，", "今天有什么安排？"),
        GreetingPair("早安。", "不急，一件一件来"),
        GreetingPair("早上好，", "今天也要过得顺一点"),
        GreetingPair("早啊。", "醒透了吗？")
    ),
    DayPeriod.NOON to listOf(
        GreetingPair("中午好，", "吃饭了吗？"),
        GreetingPair("中午好。", "歇一会儿吧"),
        GreetingPair("中午好，", "上午还顺利吗？"),
        GreetingPair("午饭时间，", "别一直盯着屏幕"),
        GreetingPair("中午好，", "想吃点什么？"),
        GreetingPair("正午了。", "给自己留半小时"),
        GreetingPair("中午好，", "下午想做点什么？"),
        GreetingPair("午安。", "先填饱肚子吧")
    ),
    DayPeriod.AFTERNOON to listOf(
        GreetingPair("下午好，", "来杯水吧"),
        GreetingPair("下午好。", "别太累"),
        GreetingPair("下午好，", "接下来想做什么？"),
        GreetingPair("午后了，", "困了就眯一会儿"),
        GreetingPair("下午好，", "手头的事还顺吗？"),
        GreetingPair("下午好。", "慢慢来，来得及"),
        GreetingPair("下午好，", "今天有什么新进展？"),
        GreetingPair("午后好。", "站起来活动一下吧")
    ),
    DayPeriod.EVENING to listOf(
        GreetingPair("晚上好，", "今天过得怎么样？"),
        GreetingPair("晚上好。", "是时候该睡觉了"),
        GreetingPair("晚上好，", "今天辛苦了"),
        GreetingPair("入夜了。", "收个尾，歇一歇吧"),
        GreetingPair("晚上好，", "想聊点什么？"),
        GreetingPair("晚上好。", "把今天放一放吧"),
        GreetingPair("晚上好，", "还打算做点什么？"),
        GreetingPair("傍晚好。", "天黑了，注意休息")
    ),
    DayPeriod.NIGHT to listOf(
        GreetingPair("夜深了。", "是时候该睡觉了"),
        GreetingPair("还没睡呀。", "别熬太晚"),
        GreetingPair("夜深了，", "有什么心事吗？"),
        GreetingPair("这么晚还在。", "先歇会儿吧"),
        GreetingPair("夜猫子时间。", "注意休息"),
        GreetingPair("晚安。", "明天再说也来得及"),
        GreetingPair("夜深了，", "想聊两句再睡吗？"),
        GreetingPair("还没休息？", "别把自己熬太狠")
    )
)

/** 从当前时段语料中抽一对；跨时段时由调用方以 period 为 key 重抽。 */
fun greetingFor(period: DayPeriod): GreetingPair =
    PAIRED_GREETINGS.getValue(period).random()

/** 可复现抽取：同一天同一时段稳定得到同一对问候，避免重组时跳字。 */
fun greetingFor(period: DayPeriod, seed: Long): GreetingPair {
    val list = PAIRED_GREETINGS.getValue(period)
    return list[Random(seed).nextInt(list.size)]
}

/** "12月24日 · 周四"；用固定映射避免不同 ROM 的星期缩写不一致。 */
fun dateLabel(date: LocalDate): String {
    val weekday = when (date.dayOfWeek.value) {
        1 -> "周一"
        2 -> "周二"
        3 -> "周三"
        4 -> "周四"
        5 -> "周五"
        6 -> "周六"
        else -> "周日"
    }
    return "${date.monthValue}月${date.dayOfMonth}日 · $weekday"
}
