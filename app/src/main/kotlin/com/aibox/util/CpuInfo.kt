package com.aibox.util

import android.os.Build
import java.io.File

/**
 * CPU 信息工具。
 *
 * - 大核数：用于自动选择 CPU 线程数（不抢小核，避免系统卡顿与功耗浪费）
 * - 总核数：用于上限
 *
 * Android 没有公开 API 直接拿大核数。旧实现把所有 cpuinfo_max_freq >= 1.8GHz 的核都算大核，
 * 但现代骁龙 8 系的能效核 A520 最高频率也常达 1.8~2.3GHz，导致 8 核全被算成大核，
 * 推理线程被调度到小核上严重拖慢速度。现改为相对阈值：cpuinfo_max_freq >= 全局最大频率的 80%
 * （与 native 线程池绑核策略一致），无法读频率时回退 cpu_capacity 或半数核。
 */
object CpuInfo {

    val totalCores: Int by lazy { Runtime.getRuntime().availableProcessors().coerceAtLeast(1) }

    val bigCores: Int by lazy {
        val n = totalCores.coerceAtMost(64)
        val freqs = LongArray(n)
        for (i in 0 until n) {
            freqs[i] = readMaxFreqKhz(i)
        }
        val maxF = freqs.maxOrNull() ?: 0L
        var count = 0
        if (maxF > 0L) {
            val thresh = (maxF * 8L) / 10L
            for (i in 0 until n) {
                if (freqs[i] >= thresh) count++
            }
        } else {
            // 部分厂商内核屏蔽 cpufreq，回退读 cpu_capacity（ARM 相对算力分）
            val caps = IntArray(n) { i ->
                runCatching { File("/sys/devices/system/cpu/cpu$i/cpu_capacity").readText().trim().toInt() }.getOrDefault(0)
            }
            val maxC = caps.maxOrNull() ?: 0
            if (maxC > 0) {
                for (c in caps) if (c >= maxC * 4 / 5) count++
            }
        }
        if (count <= 0) (totalCores / 2).coerceIn(2, totalCores) else count
    }

    private fun readMaxFreqKhz(cpu: Int): Long {
        val paths = arrayOf("cpuinfo_max_freq", "scaling_max_freq")
        for (name in paths) {
            try {
                val f = File("/sys/devices/system/cpu/cpu$cpu/cpufreq/$name")
                if (f.exists()) return f.readText().trim().toLong()
            } catch (_: Exception) { /* ignore */ }
        }
        return 0L
    }

    /** SoC 名称，用于 UI 显示 */
    val socName: String by lazy {
        try {
            val hardware = File("/proc/cpuinfo").useLines { seq ->
                seq.firstOrNull { it.startsWith("Hardware") }?.split(":")?.lastOrNull()?.trim()
            }
            hardware ?: Build.HARDWARE
        } catch (_: Exception) {
            Build.HARDWARE
        }
    }
}
