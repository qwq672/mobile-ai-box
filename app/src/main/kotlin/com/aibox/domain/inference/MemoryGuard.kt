package com.aibox.domain.inference

import android.app.ActivityManager
import android.content.Context
import com.aibox.util.log.LogSystem
import java.io.File

/**
 * 内存护栏（v28 mmap/MoE 流式感知版）。
 *
 * 关键区分：GGUF 权重默认走文件 mmap（MAP_SHARED，可回收的文件页缓存），
 * 而 KV cache / compute buffer / 打包权重才是不可回收的匿名内存。
 * 因此：
 * 1. 加载前不再按「文件大小 + 1GB <= 可用内存」一刀切拒绝大于可用内存的 MoE 模型；
 *    只要求 KV/compute 运行余量 + 最低权重工作集在可用内存内，超内存 MoE 交给 native mmap 按需换页。
 * 2. 加载后复核看系统真实低内存信号（lowMemory / availMem 低于阈值）与进程匿名 RSS，
 *    不再把包含 mmap 文件缓存的整体 pressure >= 0.95 当成 OOM 前兆误卸载大模型。
 */
object MemoryGuard {

    private const val TAG = "aibox.memory"
    private const val MB = 1024L * 1024L

    /** 最低保留给系统与其他应用的安全可用内存（MB）。 */
    private const val MIN_AVAIL_MB = 1024L

    data class Snapshot(
        val totalMb: Long,
        val availableMb: Long,
        val usedMb: Long,
        val appRssMb: Long,
        val appAnonRssMb: Long
    ) {
        val pressure: Double get() = if (totalMb <= 0) 0.0 else usedMb.toDouble() / totalMb
    }

    fun snapshot(context: Context?): Snapshot {
        val am = context?.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val mi = ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        val total = mi.totalMem / MB
        val avail = mi.availMem / MB
        return Snapshot(total, avail, (total - avail).coerceAtLeast(0), appRssMb(), appAnonRssMb())
    }

    /**
     * 加载前预检。
     * - KV + compute + 运行时余量 bufferMb（约 1~1.6GB）
     * - 最低权重工作集 workingSetMb（mmap 冷页可被系统随时回收，只需保证热权重与换页空间）
     */
    fun canLoad(context: Context?, modelPath: String): Result<Unit> {
        val snap = snapshot(context)
        if (snap.totalMb <= 0) return Result.success(Unit)

        val fileMb = runCatching { File(modelPath).length() / MB }.getOrDefault(0L)
        val bufferMb = RUN_BUFFER_MB
        // mmap 下只需最低热工作集即可起步；小模型 fileMb 全量计入，超大模型只按 15%（封顶 2GB）估最低工作集
        val workingSetMb = minOf(fileMb, (fileMb * 0.15).toLong().coerceIn(512L, 2048L))
        val minNeedMb = bufferMb + workingSetMb

        if (snap.availableMb < minNeedMb || snap.availableMb < MIN_AVAIL_MB) {
            val msg = "可用内存过低：运行缓冲 ${bufferMb}MB + 权重工作集 ${workingSetMb}MB 约需 ${minNeedMb}MB，" +
                "当前可用仅 ${snap.availableMb}MB（总内存 ${snap.totalMb}MB）。请关闭后台应用后重试。"
            LogSystem.warn(TAG, msg)
            return Result.failure(IllegalStateException(msg))
        }
        LogSystem.info(
            TAG,
            "内存预检通过：model=${fileMb}MB minNeed=${minNeedMb}MB avail=${snap.availableMb}MB total=${snap.totalMb}MB" +
                if (fileMb > snap.availableMb - bufferMb) "（超出可用内存部分将走 mmap 按需换页流式推理）" else ""
        )
        return Result.success(Unit)
    }

    /** 加载后复核；返回非空表示需要立即卸载。 */
    fun postLoadProblem(context: Context?): String? {
        val snap = snapshot(context)
        if (snap.totalMb <= 0) return null

        // 系统低内存信号优先：ActivityManager.lowMemory 或可用内存跌破危险线
        val am = context?.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val mi = ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        val thresholdMb = mi.threshold / MB
        val dangerLineMb = maxOf(thresholdMb, 320L)

        if (mi.lowMemory || (thresholdMb > 0 && snap.availableMb < thresholdMb)) {
            return "系统已进入低内存告警（可用 ${snap.availableMb}MB / 阈值 ${thresholdMb}MB，进程匿名内存 ${snap.appAnonRssMb}MB），" +
                "为避免被系统 OOM 杀掉已自动卸载。请降低上下文长度或改用 mmap 流式 / 更小量化。"
        }
        // 进程自身匿名内存（KV、compute、malloc 权重等不可回收部分）超过总内存 85% 才判危险
        if (snap.appAnonRssMb > snap.totalMb * 85 / 100) {
            return "进程常驻匿名内存达 ${snap.appAnonRssMb}MB（总内存 ${snap.totalMb}MB，系统可用 ${snap.availableMb}MB），" +
                "继续推理会被 OOM 杀掉。已自动卸载，请降低上下文或改用 mmap 流式模式。"
        }
        // 兜底：可用内存已经低于极端警戒线（而非整体 pressure 包含可回收页缓存）
        if (snap.availableMb < dangerLineMb) {
            return "加载后系统可用内存仅剩 ${snap.availableMb}MB，低于安全线 ${dangerLineMb}MB，已自动卸载防 OOM。"
        }
        return null
    }

    private const val RUN_BUFFER_MB = 1024L

    /** 当前进程 RSS（/proc/self/statm 的 resident 页数，含文件映射页）。 */
    private fun appRssMb(): Long = runCatching {
        val statm = File("/proc/self/statm").readText().trim().split(' ')
        val pages = statm.getOrNull(1)?.toLongOrNull() ?: return@runCatching 0L
        val pageSize = android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE)
        pages * pageSize / MB
    }.getOrDefault(0L)

    /** 进程匿名 RSS（不含可回收的文件 mmap 页缓存）；读取失败退回总 RSS。 */
    private fun appAnonRssMb(): Long = runCatching {
        val lines = File("/proc/self/smaps_rollup").useLines { seq -> seq.take(40).toList() }
        val anonKb = lines.firstOrNull { it.startsWith("Anonymous:") }
            ?.split(Regex("\\s+"))?.getOrNull(1)?.toLongOrNull()
        if (anonKb != null) anonKb / 1024L else appRssMb()
    }.getOrDefault(appRssMb())
}
