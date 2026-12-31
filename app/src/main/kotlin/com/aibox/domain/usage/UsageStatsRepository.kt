package com.aibox.domain.usage

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.aibox.util.log.LogSystem
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.LocalDate

/**
 * 本地使用情况统计（完全离线，仅用于调整主页/聊天空态的建议文案）。
 *
 * 只记录聚合计数，不保存消息内容、不记录具体输入：
 * - 启动次数、累计活跃天数、连续使用天数、本次启动距上次使用的间隔天数（用于「好久不见」）
 * - 各功能入口打开次数（chat / roleplay / imagegen / translate ...，用于偏好功能建议）
 */
private val Context.usageDataStore by preferencesDataStore("usage_stats")

data class UsageSnapshot(
    val launchCount: Int = 0,
    val activeDays: Int = 0,
    val streakDays: Int = 0,
    /** 本次启动距上一次活跃日的间隔天数；首次启动为 0。 */
    val returnGapDays: Int = 0,
    val lastActiveEpochDay: Long = 0L,
    val featureCounts: Map<String, Int> = emptyMap()
)

class UsageStatsRepository(private val context: Context) {

    private val tag = "aibox.usage.stats"

    private val launchCountKey = intPreferencesKey("launch_count")
    private val activeDaysKey = intPreferencesKey("active_days")
    private val streakDaysKey = intPreferencesKey("streak_days")
    private val returnGapKey = intPreferencesKey("return_gap_days")
    private val lastActiveDayKey = longPreferencesKey("last_active_epoch_day")
    private val featureCountsKey = stringSetPreferencesKey("feature_counts")

    val snapshot: Flow<UsageSnapshot> = context.usageDataStore.data.map { p ->
        UsageSnapshot(
            launchCount = p[launchCountKey] ?: 0,
            activeDays = p[activeDaysKey] ?: 0,
            streakDays = p[streakDaysKey] ?: 0,
            returnGapDays = p[returnGapKey] ?: 0,
            lastActiveEpochDay = p[lastActiveDayKey] ?: 0L,
            featureCounts = parseCounts(p[featureCountsKey].orEmpty())
        )
    }

    /** App 进程启动时调用一次：累计打开次数并推进连续使用天数。 */
    suspend fun recordAppLaunch() {
        val today = LocalDate.now().toEpochDay()
        runCatching {
            context.usageDataStore.edit { p ->
                touchActiveDay(p, today)
                p[launchCountKey] = (p[launchCountKey] ?: 0) + 1
            }
        }.onFailure { LogSystem.warn(tag, "recordAppLaunch failed: ${it.message}") }
    }

    /** 记录一次功能入口打开（如 translate / imagegen / chat）。 */
    suspend fun recordFunctionOpen(feature: String) {
        if (feature.isBlank()) return
        val today = LocalDate.now().toEpochDay()
        runCatching {
            context.usageDataStore.edit { p ->
                val counts = parseCounts(p[featureCountsKey].orEmpty()).toMutableMap()
                counts[feature] = (counts[feature] ?: 0) + 1
                p[featureCountsKey] = encodeCounts(counts)
                // 应用跨午夜仍在运行时也推进活跃日（不增加启动次数）
                touchActiveDay(p, today)
            }
        }.onFailure { LogSystem.warn(tag, "recordFunctionOpen($feature) failed: ${it.message}") }
    }

    private fun touchActiveDay(
        p: androidx.datastore.preferences.core.MutablePreferences,
        today: Long
    ) {
        val last = p[lastActiveDayKey] ?: 0L
        if (last == today) return
        val gap = if (last == 0L) 0 else (today - last).coerceAtLeast(0L).toInt()
        p[returnGapKey] = gap
        p[streakDaysKey] = if (last == today - 1) (p[streakDaysKey] ?: 0) + 1 else 1
        p[activeDaysKey] = (p[activeDaysKey] ?: 0) + 1
        p[lastActiveDayKey] = today
    }

    private fun parseCounts(raw: Set<String>): Map<String, Int> {
        val out = LinkedHashMap<String, Int>()
        raw.forEach { entry ->
            val i = entry.indexOf('=')
            if (i <= 0) return@forEach
            val key = entry.substring(0, i)
            val value = entry.substring(i + 1).toIntOrNull() ?: return@forEach
            out[key] = value
        }
        return out
    }

    private fun encodeCounts(counts: Map<String, Int>): Set<String> =
        counts.entries.map { "${it.key}=${it.value}" }.toSet()
}
