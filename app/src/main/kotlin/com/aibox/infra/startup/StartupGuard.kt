package com.aibox.infra.startup

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import android.os.SystemClock
import com.aibox.util.log.LogSystem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/**
 * 启动诊断与安全模式。
 *
 * 背景：曾出现「启动后长时间进不了主页、机身发热、系统提示未响应，重装也复现」。
 * 这类问题通常不是单一异常，而是启动阶段某个后台任务持续占 CPU + 主线程被初始化阻塞。
 *
 * 本对象做四件事：
 * 1. 记录启动各阶段耗时（相对进程启动 / init 之后）；
 * 2. 主线程 watchdog：超过 8 秒没有首帧就写日志并标记本次启动失败；
 * 3. 下次启动检测上次是否 ANR / native crash，若是则进入安全模式（跳过预加载、插件同步、云端恢复）；
 * 4. 把上一次异常退出的 ANR trace 落盘，方便事后定位。
 *
 * 不依赖 DataStore / Room，避免诊断本身被待诊断的组件拖住。
 */
object StartupGuard {

    private const val TAG = "aibox.startup"
    private const val PREFS = "aibox_startup"
    private const val KEY_LAST_START = "last_start_at"
    private const val KEY_FAILED = "startup_failed"

    /** 超过该时间仍未首帧，判定启动异常。 */
    private const val WATCHDOG_MS = 8_000L

    /** 只看最近 15 分钟内的异常退出，避免很久以前的 ANR 永久触发安全模式。 */
    private const val RECENT_MS = 15 * 60 * 1000L

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    var safeMode: Boolean = false
        private set

    @Volatile
    private var firstFrameReported = false

    private var initUptime = 0L
    private var appContext: Context? = null
    @Volatile private var watchdogStarted = false

    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        initUptime = SystemClock.uptimeMillis()

        logMemory(app, "init")

        val sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val prevStart = sp.getLong(KEY_LAST_START, 0L)
        val prevFailed = sp.getBoolean(KEY_FAILED, false)
        val badExit = findRecentBadExit(app, prevStart)
        safeMode = prevFailed || badExit != null

        // 先记录本次启动时间；startup_failed 保留到首帧成功后再清，
        // 这样本次即使再次卡死，下次仍能进入安全模式。
        sp.edit().putLong(KEY_LAST_START, System.currentTimeMillis()).apply()

        LogSystem.info(
            TAG,
            "init: sinceProcessStart=${sinceProcessStartMs()}ms safeMode=$safeMode " +
                "prevFailed=$prevFailed prevStart=$prevStart badExit=${badExit?.reasonName()}"
        )
        if (badExit != null) dumpExitInfo(app, badExit)
    }

    /** 记录一个启动阶段；detail 可放额外上下文，避免日志只有时间没有信息。 */
    fun phase(name: String, detail: String = "") {
        val sinceInit = if (initUptime > 0L) SystemClock.uptimeMillis() - initUptime else 0L
        val suffix = if (detail.isBlank()) "" else " detail=$detail"
        LogSystem.info(
            TAG,
            "phase=$name sinceInit=${sinceInit}ms sinceProcessStart=${sinceProcessStartMs()}ms$suffix"
        )
    }

    /** 后台 watchdog：启动后 8 秒仍无首帧，写日志 + 标记失败，供下次安全模式使用。 */
    fun startWatchdog() {
        if (watchdogStarted) return
        watchdogStarted = true
        Thread({
            try {
                Thread.sleep(WATCHDOG_MS)
            } catch (_: InterruptedException) {
                return@Thread
            }
            if (firstFrameReported) return@Thread
            val app = appContext
            LogSystem.error(
                TAG,
                "watchdog: no first frame after ${WATCHDOG_MS}ms " +
                    "(sinceProcessStart=${sinceProcessStartMs()}ms, safeMode=$safeMode). " +
                    "下一次启动将进入安全模式（跳过预加载/插件同步/云端恢复）。"
            )
            if (app != null) {
                logMemory(app, "watchdog")
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_FAILED, true).apply()
            }
            LogSystem.emergencyFlushAll()
        }, "aibox-startup-watchdog").apply {
            isDaemon = true
            start()
        }
    }

    /** MainActivity 首帧回调：记录总耗时并清除失败标记。 */
    fun onFirstFrame(source: String) {
        if (firstFrameReported) return
        firstFrameReported = true

        val sinceInit = if (initUptime > 0L) SystemClock.uptimeMillis() - initUptime else 0L
        LogSystem.info(
            TAG,
            "first-frame source=$source sinceInit=${sinceInit}ms " +
                "sinceProcessStart=${sinceProcessStartMs()}ms safeMode=$safeMode"
        )

        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            ?.edit()?.putBoolean(KEY_FAILED, false)?.apply()
    }

    private fun sinceProcessStartMs(): Long = runCatching {
        SystemClock.uptimeMillis() - Process.getStartUptimeMillis()
    }.getOrDefault(0L)

    private fun logMemory(context: Context, stage: String) {
        runCatching {
            val am = context.getSystemService(ActivityManager::class.java) ?: return
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            val mb = 1024L * 1024L
            LogSystem.info(
                TAG,
                "memory@$stage: total=${mi.totalMem / mb}MB avail=${mi.availMem / mb}MB " +
                    "low=${mi.lowMemory} threshold=${mi.threshold / mb}MB"
            )
        }
    }

    private fun findRecentBadExit(context: Context, prevStart: Long): ApplicationExitInfo? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return runCatching {
            val am = context.getSystemService(ActivityManager::class.java) ?: return null
            val now = System.currentTimeMillis()
            am.getHistoricalProcessExitReasons(context.packageName, 0, 8)
                .firstOrNull { info ->
                    val recent = info.timestamp >= now - RECENT_MS
                    val afterPrevStart = prevStart <= 0L || info.timestamp >= prevStart - 5_000L
                    recent && afterPrevStart && info.reason.isBadStartupExit()
                }
        }.getOrNull()
    }

    private fun dumpExitInfo(context: Context, info: ApplicationExitInfo) {
        ioScope.launch {
            runCatching {
                val raw = runCatching { info.traceInputStream?.use { it.readBytes() } }.getOrNull()
                val sb = StringBuilder()
                sb.appendLine("timestamp=${info.timestamp}")
                sb.appendLine("reason=${info.reasonName()}")
                sb.appendLine("description=${info.description}")
                sb.appendLine("importance=${info.importance} pss=${info.pss} rss=${info.rss}")
                if (raw != null && raw.isNotEmpty()) {
                    val head = raw.copyOfRange(0, minOf(64, raw.size))
                    val binary = head.any { it == 0.toByte() }
                    if (binary) {
                        // Android 12+ 对 native crash 返回二进制 tombstone.protobuf，
                        // 直接按 UTF-8 读会得到不可诊断的乱码；保存原始字节并提取可读字段。
                        val binFile = File(context.filesDir, "startup_last_abnormal_exit_trace.bin")
                        binFile.writeBytes(raw)
                        sb.appendLine("---- trace: binary tombstone (${raw.size} bytes, saved to ${binFile.absolutePath}) ----")
                        sb.appendLine("---- readable strings ----")
                        sb.appendLine(extractReadableStrings(raw))
                    } else {
                        sb.appendLine("---- trace ----")
                        sb.appendLine(String(raw, Charsets.UTF_8).take(60_000))
                    }
                }
                // 附上应用自己写的 native 崩溃报告（含符号化栈），启动日志里直接可读
                val nativeCrash = findRecentNativeCrash(context)
                var nativeText: String? = null
                if (nativeCrash != null) {
                    nativeText = runCatching { nativeCrash.readText() }.getOrNull()
                    sb.appendLine("---- native crash report: ${nativeCrash.name} ----")
                    sb.appendLine(nativeText?.take(20_000) ?: "(读取失败)")
                }
                val file = File(context.filesDir, "startup_last_abnormal_exit.txt")
                file.writeText(sb.toString())

                // logcat 单条消息约 4KB 就被截断，整段 sb 塞进去只会像之前那样断在 x28 中途。
                // 因此：完整内容留在文件里，logcat 只发「结构化头 + 崩溃要害」。
                // 结构化头 = sb 里 ---- trace ---- 之前的几行（timestamp/reason/description/importance pss rss）
                val header = sb.lineSequence()
                    .takeWhile { !it.startsWith("---- trace") }
                    .joinToString("\n")
                    .take(1_200)
                LogSystem.error(
                    TAG,
                    "上一次异常退出已落盘：${file.absolutePath}\n$header"
                )
                val nativeBody = nativeText
                if (nativeBody != null) {
                    val brief = nativeBody.lineSequence()
                        .filter { l ->
                            val t = l.trimStart()
                            t.startsWith("Signal") || t.startsWith("Code:") ||
                                t.startsWith("Fault Address") || t.startsWith("TID") ||
                                t.startsWith("PC ") || t.startsWith("LR ") || t.startsWith("SP ") ||
                                t.startsWith("X0 ") || t.startsWith("X1 ")
                        }
                        .take(12)
                        .joinToString("\n")
                    if (brief.isNotBlank()) {
                        LogSystem.error(TAG, "上一次 native 崩溃要害（${nativeCrash?.name}）:\n$brief")
                    }
                }
            }
        }
    }

    /** 从二进制 tombstone（protobuf）中提取可读 ASCII 片段，按首次出现去重。 */
    private fun extractReadableStrings(raw: ByteArray, maxChars: Int = 8_000): String {
        val out = StringBuilder()
        val cur = StringBuilder()
        val seen = HashSet<String>()
        fun flush() {
            if (cur.length >= 4) {
                val s = cur.toString()
                if (seen.add(s) && out.length + s.length + 1 <= maxChars) out.appendLine(s)
            }
            cur.setLength(0)
        }
        for (b in raw) {
            val v = b.toInt() and 0xFF
            if (v in 0x20..0x7E || v == 0x09 || v == 0x0A || v == 0x0D) cur.append(v.toChar())
            else flush()
            if (out.length >= maxChars) break
        }
        flush()
        return out.toString()
    }

    private fun findRecentNativeCrash(context: Context): File? {
        val dirs = ArrayList<File>()
        runCatching { context.getExternalFilesDir(null)?.let { dirs.add(File(it, "aibox/logs/crashes")) } }
        dirs.add(File(context.cacheDir, "native_crashes"))
        val now = System.currentTimeMillis()
        var best: File? = null
        for (dir in dirs) {
            val files = runCatching { dir.listFiles() }.getOrNull() ?: continue
            for (f in files) {
                if (!f.isFile || !f.name.startsWith("native_crash_") || !f.name.endsWith(".txt")) continue
                if (f.lastModified() < now - RECENT_MS) continue
                val cur = best
                if (cur == null || f.lastModified() > cur.lastModified()) best = f
            }
        }
        return best
    }

    private fun Int.isBadStartupExit(): Boolean = when (this) {
        ApplicationExitInfo.REASON_ANR,
        ApplicationExitInfo.REASON_CRASH,
        ApplicationExitInfo.REASON_CRASH_NATIVE,
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> true
        else -> false
    }

    private fun ApplicationExitInfo.reasonName(): String = when (reason) {
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INIT_FAILURE"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        else -> "OTHER($reason)"
    }
}
