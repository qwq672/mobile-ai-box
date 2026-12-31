package com.aibox.ui.theme

import java.time.LocalDate

/**
 * 本地离线节日日历（无网络、无权限依赖）。
 *
 * - 农历主要节日：除夕、春节、元宵、端午、七夕、中秋、重阳、腊八
 *   使用 2010–2070 年的公历日期表（每年 8 个节日，值 = 月*100 + 日，0 表示该公历年份没有该节日）。
 *   表内为事实日期数据，运行时纯本地查表。
 * - 公历节日：元旦、跨年夜、情人节、劳动节、儿童节、国庆节、平安夜、圣诞节
 * - 清明：按公历公式计算（2000–2099 准确）
 */
data class Festival(
    val id: String,
    /** 用于日期标签和文案的名字，如「春节」。 */
    val name: String,
    /** 节日专属成对问候（第一行 + 第二行）。 */
    val lines: List<GreetingPair>,
    /** 聊天空态建议池（自包含 prompt）。 */
    val chatSuggestions: List<String>,
    /** 主页可点击建议池（点击后作为聊天 prompt 发出）。 */
    val homePrompts: List<String> = chatSuggestions
)

object FestivalCalendar {

    private val NEW_YEAR_EVE = Festival(
        id = "chuxi",
        name = "除夕",
        lines = listOf(
            GreetingPair("除夕快乐，", "今晚好好陪陪家人"),
            GreetingPair("到除夕了。", "这一年辛苦了")
        ),
        chatSuggestions = listOf(
            "帮我写一条除夕祝福",
            "帮我写一副春联",
            "帮我构思几个年夜饭菜名"
        ),
        homePrompts = listOf(
            "帮我写一条除夕祝福",
            "帮我构思几个年夜饭菜名"
        )
    )

    private val YEAR_END_NIGHT = Festival(
        id = "new_year_eve",
        name = "跨年夜",
        lines = listOf(
            GreetingPair("跨年夜，", "这一年辛苦了"),
            GreetingPair("又到年末了。", "明年想做的事，先记下来")
        ),
        chatSuggestions = listOf(
            "帮我把这一年总结成三句话",
            "帮我写一段新年愿望清单",
            "给明年的自己写一句话"
        ),
        homePrompts = listOf(
            "帮我把这一年总结成三句话",
            "给明年的自己写一句话"
        )
    )

    private val NEW_YEAR = Festival(
        id = "new_year",
        name = "元旦",
        lines = listOf(
            GreetingPair("新年好，", "新的一年慢慢来"),
            GreetingPair("元旦快乐。", "新一年有什么想做的？"),
            GreetingPair("新的一年，", "先给自己定个小目标")
        ),
        chatSuggestions = listOf(
            "帮我列一份新年目标清单",
            "给朋友写一条新年祝福",
            "用三个词总结我的去年"
        ),
        homePrompts = listOf(
            "帮我列一份新年目标清单",
            "给朋友写一条新年祝福"
        )
    )

    private val SPRING_FESTIVAL = Festival(
        id = "spring_festival",
        name = "春节",
        lines = listOf(
            GreetingPair("新年好，", "新的一年慢慢来"),
            GreetingPair("过年好。", "吃好喝好，别太累"),
            GreetingPair("春节快乐，", "今天想聊点什么？")
        ),
        chatSuggestions = listOf(
            "帮我写一副春联",
            "给家人发一条新年祝福",
            "帮我安排一下春节假期",
            "用三句话总结我的这一年"
        ),
        homePrompts = listOf(
            "帮我写一副春联",
            "给家人发一条新年祝福"
        )
    )

    private val LANTERN = Festival(
        id = "lantern",
        name = "元宵节",
        lines = listOf(
            GreetingPair("元宵节快乐，", "吃汤圆了吗？"),
            GreetingPair("元宵到了。", "今晚要不要猜个灯谜？")
        ),
        chatSuggestions = listOf(
            "给我出三个灯谜",
            "帮我写一句元宵节祝福",
            "汤圆和元宵有什么区别？"
        ),
        homePrompts = listOf(
            "给我出三个灯谜",
            "汤圆和元宵有什么区别？"
        )
    )

    private val QINGMING = Festival(
        id = "qingming",
        name = "清明",
        lines = listOf(
            GreetingPair("清明到了，", "出门走走吧"),
            GreetingPair("清明。", "记得看看身边的人")
        ),
        chatSuggestions = listOf(
            "帮我写一段清明踏青的计划",
            "清明有哪些传统习俗？",
            "推荐几首关于清明的诗"
        ),
        homePrompts = listOf(
            "清明有哪些传统习俗？",
            "帮我写一段清明踏青的计划"
        )
    )

    private val DRAGON_BOAT = Festival(
        id = "dragon_boat",
        name = "端午节",
        lines = listOf(
            GreetingPair("端午节了，", "吃粽子了吗？"),
            GreetingPair("端午安康。", "记得歇一歇")
        ),
        chatSuggestions = listOf(
            "甜粽子和咸粽子，帮我站个队",
            "帮我写一条端午节祝福",
            "端午节的习俗有哪些？",
            "帮我安排一个小长假出行计划"
        ),
        homePrompts = listOf(
            "甜粽子和咸粽子，帮我站个队",
            "帮我安排一个小长假出行计划"
        )
    )

    private val QIXI = Festival(
        id = "qixi",
        name = "七夕",
        lines = listOf(
            GreetingPair("七夕快乐，", "今天有什么安排？"),
            GreetingPair("七夕了。", "不管怎么过，对自己好一点")
        ),
        chatSuggestions = listOf(
            "帮我写一句不油腻的七夕祝福",
            "给喜欢的人写一段自然的话",
            "推荐几部适合今天看的电影"
        ),
        homePrompts = listOf(
            "给喜欢的人写一段自然的话",
            "推荐几部适合今天看的电影"
        )
    )

    private val MID_AUTUMN = Festival(
        id = "mid_autumn",
        name = "中秋节",
        lines = listOf(
            GreetingPair("中秋快乐，", "今晚看月亮了吗？"),
            GreetingPair("中秋节到了。", "记得吃块月饼")
        ),
        chatSuggestions = listOf(
            "帮我写一条中秋节祝福",
            "五仁月饼为什么有争议？",
            "推荐几首写月亮的好诗",
            "帮我想一个中秋赏月计划"
        ),
        homePrompts = listOf(
            "帮我写一条中秋节祝福",
            "推荐几首写月亮的好诗"
        )
    )

    private val DOUBLE_NINTH = Festival(
        id = "double_ninth",
        name = "重阳节",
        lines = listOf(
            GreetingPair("重阳了，", "记得给家里打个电话"),
            GreetingPair("重阳安康。", "秋高气爽，适合走走")
        ),
        chatSuggestions = listOf(
            "帮我写一句重阳节祝福",
            "重阳节有哪些习俗？",
            "推荐一条适合秋天散步的路线"
        ),
        homePrompts = listOf(
            "帮我写一句重阳节祝福",
            "重阳节有哪些习俗？"
        )
    )

    private val LABA = Festival(
        id = "laba",
        name = "腊八节",
        lines = listOf(
            GreetingPair("腊八到了，", "喝碗粥暖暖胃"),
            GreetingPair("腊八节。", "年味慢慢开始了")
        ),
        chatSuggestions = listOf(
            "腊八粥一般放哪些食材？",
            "帮我写一段腊八的祝福",
            "怎么煮一锅简单的腊八粥？"
        ),
        homePrompts = listOf(
            "怎么煮一锅简单的腊八粥？",
            "腊八粥一般放哪些食材？"
        )
    )

    private val VALENTINE = Festival(
        id = "valentine",
        name = "情人节",
        lines = listOf(
            GreetingPair("情人节快乐，", "今天想怎么过？"),
            GreetingPair("情人节。", "不管有没有人陪，对自己好一点")
        ),
        chatSuggestions = listOf(
            "帮我写一句不俗气的情人节表白",
            "推荐几部适合今天看的电影",
            "给喜欢的人挑一份小礼物，有什么建议？"
        ),
        homePrompts = listOf(
            "帮我写一句不俗气的情人节表白",
            "推荐几部适合今天看的电影"
        )
    )

    private val LABOR_DAY = Festival(
        id = "labor_day",
        name = "劳动节",
        lines = listOf(
            GreetingPair("劳动节快乐，", "今天好好休息"),
            GreetingPair("五一了。", "给自己放个假吧")
        ),
        chatSuggestions = listOf(
            "帮我安排一个五一假期计划",
            "推荐几个适合短途出游的地方",
            "帮我写一条劳动节祝福"
        ),
        homePrompts = listOf(
            "帮我安排一个五一假期计划",
            "推荐几个适合短途出游的地方"
        )
    )

    private val CHILDREN_DAY = Festival(
        id = "children_day",
        name = "儿童节",
        lines = listOf(
            GreetingPair("儿童节快乐，", "今天当一回小孩吧"),
            GreetingPair("六一了。", "小时候的今天，你在做什么？")
        ),
        chatSuggestions = listOf(
            "给我讲一个童年小故事",
            "推荐几部适合今天重温的动画",
            "帮我写一条儿童节祝福"
        ),
        homePrompts = listOf(
            "给我讲一个童年小故事",
            "推荐几部适合今天重温的动画"
        )
    )

    private val NATIONAL_DAY = Festival(
        id = "national_day",
        name = "国庆节",
        lines = listOf(
            GreetingPair("国庆节快乐，", "假期打算去哪？"),
            GreetingPair("国庆了。", "好好放松几天吧")
        ),
        chatSuggestions = listOf(
            "帮我安排一个国庆假期计划",
            "推荐几个适合秋天去的地方",
            "帮我写一条国庆节祝福"
        ),
        homePrompts = listOf(
            "帮我安排一个国庆假期计划",
            "推荐几个适合秋天去的地方"
        )
    )

    private val CHRISTMAS_EVE = Festival(
        id = "christmas_eve",
        name = "平安夜",
        lines = listOf(
            GreetingPair("平安夜，", "今晚怎么过？"),
            GreetingPair("平安夜到了。", "不管在哪，记得吃点好的")
        ),
        chatSuggestions = listOf(
            "帮我写一句平安夜祝福",
            "推荐几首适合今晚听的歌",
            "帮我准备一个简单的圣诞交换礼物清单"
        ),
        homePrompts = listOf(
            "帮我写一句平安夜祝福",
            "推荐几首适合今晚听的歌"
        )
    )

    private val CHRISTMAS = Festival(
        id = "christmas",
        name = "圣诞节",
        lines = listOf(
            GreetingPair("圣诞快乐，", "今天开心吗？"),
            GreetingPair("圣诞节。", "给自己也准备一份小礼物吧")
        ),
        chatSuggestions = listOf(
            "帮我写一张圣诞贺卡",
            "圣诞电影有什么推荐？",
            "帮我做一个简单的圣诞计划"
        ),
        homePrompts = listOf(
            "帮我写一张圣诞贺卡",
            "圣诞电影有什么推荐？"
        )
    )

    /** 农历节日在年度表中的顺序：除夕、春节、元宵、端午、七夕、中秋、重阳、腊八。 */
    private val LUNAR_ORDER = listOf(
        NEW_YEAR_EVE, SPRING_FESTIVAL, LANTERN, DRAGON_BOAT,
        QIXI, MID_AUTUMN, DOUBLE_NINTH, LABA
    )

    /** 指定日期命中的节日；同一天既是农历又是公历节日时合并显示（如中秋 · 国庆）。 */
    fun festivalFor(date: LocalDate): Festival? {
        val lunar = lunarFestival(date)
        val solar = solarFestival(date)
        return when {
            lunar != null && solar != null && lunar.id != solar.id ->
                lunar.copy(name = "${lunar.name} · ${solar.name}")
            lunar != null -> lunar
            else -> solar
        }
    }

    private fun lunarFestival(date: LocalDate): Festival? {
        val row = LUNAR_FESTIVAL_TABLE[date.year] ?: return null
        val code = date.monthValue * 100 + date.dayOfMonth
        val idx = row.indexOf(code)
        if (idx < 0) return null
        return LUNAR_ORDER.getOrNull(idx)
    }

    private fun solarFestival(date: LocalDate): Festival? {
        if (date.monthValue == 4 && date.dayOfMonth == qingmingDay(date.year)) return QINGMING
        return when (date.monthValue to date.dayOfMonth) {
            12 to 31 -> YEAR_END_NIGHT
            1 to 1 -> NEW_YEAR
            2 to 14 -> VALENTINE
            5 to 1 -> LABOR_DAY
            6 to 1 -> CHILDREN_DAY
            10 to 1 -> NATIONAL_DAY
            12 to 24 -> CHRISTMAS_EVE
            12 to 25 -> CHRISTMAS
            else -> null
        }
    }

    /** 清明公历日期（21 世纪公式，2000–2099 准确）。 */
    private fun qingmingDay(year: Int): Int {
        if (year !in 2000..2099) return 5
        val y = year % 100
        return ((y * 0.2422 + 4.81).toInt() - y / 4).coerceIn(4, 6)
    }

    /**
     * 公历年份 -> [除夕, 春节, 元宵, 端午, 七夕, 中秋, 重阳, 腊八] 的 MMdd 值（0 = 该公历年份无此节日）。
     */
    private val LUNAR_FESTIVAL_TABLE: Map<Int, IntArray> = mapOf(
        2010 to intArrayOf(213, 214, 228, 616, 816, 922, 1016, 122),
        2011 to intArrayOf(202, 203, 217, 606, 806, 912, 1005, 111),
        2012 to intArrayOf(122, 123, 206, 623, 823, 930, 1023, 101),
        2013 to intArrayOf(209, 210, 224, 612, 813, 919, 1013, 119),
        2014 to intArrayOf(130, 131, 214, 602, 802, 908, 1002, 108),
        2015 to intArrayOf(218, 219, 305, 620, 820, 927, 1021, 127),
        2016 to intArrayOf(207, 208, 222, 609, 809, 915, 1009, 117),
        2017 to intArrayOf(127, 128, 211, 530, 828, 1004, 1028, 105),
        2018 to intArrayOf(215, 216, 302, 618, 817, 924, 1017, 124),
        2019 to intArrayOf(204, 205, 219, 607, 807, 913, 1007, 113),
        2020 to intArrayOf(124, 125, 208, 625, 825, 1001, 1025, 102),
        2021 to intArrayOf(211, 212, 226, 614, 814, 921, 1014, 120),
        2022 to intArrayOf(131, 201, 215, 603, 804, 910, 1004, 110),
        2023 to intArrayOf(121, 122, 205, 622, 822, 929, 1023, 0),
        2024 to intArrayOf(209, 210, 224, 610, 810, 917, 1011, 118),
        2025 to intArrayOf(128, 129, 212, 531, 829, 1006, 1029, 107),
        2026 to intArrayOf(216, 217, 303, 619, 819, 925, 1018, 126),
        2027 to intArrayOf(205, 206, 220, 609, 808, 915, 1008, 115),
        2028 to intArrayOf(125, 126, 209, 528, 826, 1003, 1026, 104),
        2029 to intArrayOf(212, 213, 227, 616, 816, 922, 1016, 122),
        2030 to intArrayOf(202, 203, 217, 605, 805, 912, 1005, 111),
        2031 to intArrayOf(122, 123, 206, 624, 824, 1001, 1024, 101),
        2032 to intArrayOf(210, 211, 225, 612, 812, 919, 1012, 120),
        2033 to intArrayOf(130, 131, 214, 601, 801, 908, 1001, 108),
        2034 to intArrayOf(218, 219, 305, 620, 820, 927, 1020, 127),
        2035 to intArrayOf(207, 208, 222, 610, 810, 916, 1009, 116),
        2036 to intArrayOf(127, 128, 211, 530, 828, 1004, 1027, 105),
        2037 to intArrayOf(214, 215, 301, 618, 817, 924, 1017, 123),
        2038 to intArrayOf(203, 204, 218, 607, 807, 913, 1007, 112),
        2039 to intArrayOf(123, 124, 207, 527, 826, 1002, 1026, 102),
        2040 to intArrayOf(211, 212, 226, 614, 814, 920, 1014, 121),
        2041 to intArrayOf(131, 201, 215, 603, 803, 910, 1003, 110),
        2042 to intArrayOf(121, 122, 205, 622, 822, 928, 1022, 0),
        2043 to intArrayOf(209, 210, 224, 611, 811, 917, 1011, 118),
        2044 to intArrayOf(129, 130, 213, 531, 731, 1005, 1029, 107),
        2045 to intArrayOf(216, 217, 303, 619, 819, 925, 1018, 125),
        2046 to intArrayOf(205, 206, 220, 608, 808, 915, 1008, 114),
        2047 to intArrayOf(125, 126, 209, 529, 827, 1004, 1027, 103),
        2048 to intArrayOf(213, 214, 228, 615, 816, 922, 1016, 122),
        2049 to intArrayOf(201, 202, 216, 604, 805, 911, 1005, 111),
        2050 to intArrayOf(122, 123, 206, 623, 823, 930, 1024, 101),
        2051 to intArrayOf(210, 211, 225, 613, 812, 919, 1013, 120),
        2052 to intArrayOf(131, 201, 215, 601, 801, 907, 1030, 109),
        2053 to intArrayOf(218, 219, 305, 620, 820, 926, 1020, 127),
        2054 to intArrayOf(207, 208, 222, 610, 810, 916, 1009, 116),
        2055 to intArrayOf(127, 128, 211, 530, 829, 1005, 1028, 105),
        2056 to intArrayOf(214, 215, 229, 617, 817, 924, 1017, 124),
        2057 to intArrayOf(203, 204, 218, 606, 806, 913, 1006, 112),
        2058 to intArrayOf(123, 124, 207, 625, 825, 1002, 1025, 102),
        2059 to intArrayOf(211, 212, 226, 614, 814, 921, 1014, 121),
        2060 to intArrayOf(201, 202, 216, 603, 802, 909, 1002, 111),
        2061 to intArrayOf(120, 121, 204, 622, 821, 928, 1021, 0),
        2062 to intArrayOf(208, 209, 223, 611, 811, 917, 1011, 118),
        2063 to intArrayOf(128, 129, 212, 601, 801, 1006, 1030, 107),
        2064 to intArrayOf(216, 217, 302, 619, 819, 925, 1018, 125),
        2065 to intArrayOf(204, 205, 219, 608, 808, 915, 1008, 114),
        2066 to intArrayOf(125, 126, 209, 528, 827, 1003, 1027, 103),
        2067 to intArrayOf(213, 214, 228, 616, 816, 923, 1016, 122),
        2068 to intArrayOf(202, 203, 217, 604, 804, 911, 1004, 112),
        2069 to intArrayOf(122, 123, 206, 623, 823, 929, 1023, 0),
        2070 to intArrayOf(210, 211, 225, 613, 812, 919, 1012, 119)
    )
}
