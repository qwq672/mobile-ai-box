package com.aibox.domain.inference.qnn

/**
 * QNN / Genie native 桥（对应 libaibox_qnn.so 中的 JNI 导出）。
 *
 * 不链接任何 Qualcomm 专有库；所有 QNN / Genie 符号均在运行时从用户导入或按需下载的
 * QAIRT 官方 `.so` 中 dlopen + dlsym 解析。
 */
object QnnNativeBridge {

    @Volatile
    private var libraryLoaded: Boolean = false

    init {
        libraryLoaded = try {
            System.loadLibrary("aibox_qnn")
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun isAvailable(): Boolean =
        libraryLoaded && runCatching { nativeAvailable() }.getOrDefault(false)

    fun safeLoad(
        mode: String,
        runtimeDir: String,
        skelDir: String,
        archVer: Int,
        binPathsJson: String,
        genieJson: String,
        graphCfgJson: String,
        embedPath: String
    ): Long {
        if (!isAvailable()) return 0L
        return try {
            nativeLoad(mode, runtimeDir, skelDir, archVer, binPathsJson, genieJson, graphCfgJson, embedPath)
        } catch (t: Throwable) {
            0L
        }
    }

    fun safeLastError(): String = try {
        if (isAvailable()) nativeLastError() else "libaibox_qnn.so 未加载"
    } catch (_: Throwable) {
        ""
    }

    fun safeInspect(runtimeDir: String, binPaths: Array<String>): String {
        if (!isAvailable()) return "{\"ok\":false,\"error\":\"native 桥库不可用\"}"
        return try {
            nativeInspect(runtimeDir, binPaths)
        } catch (t: Throwable) {
            "{\"ok\":false,\"error\":\"inspect 异常: ${t.message}\"}"
        }
    }

    fun safeHtpProbe(runtimeDir: String, skelDir: String, archVer: Int, binPaths: Array<String>): String {
        if (!isAvailable()) return "{\"ok\":false,\"error\":\"native 桥库不可用\"}"
        return try {
            nativeHtpProbe(runtimeDir, skelDir, archVer, binPaths)
        } catch (t: Throwable) {
            "{\"ok\":false,\"error\":\"HTP probe 异常: ${t.message}\"}"
        }
    }

    fun safeClose(handle: Long) {
        if (handle == 0L || !isAvailable()) return
        runCatching { nativeClose(handle) }
    }

    private external fun nativeAvailable(): Boolean
    external fun nativeInspect(runtimeDir: String, binPaths: Array<String>): String
    external fun nativeHtpProbe(runtimeDir: String, skelDir: String, archVer: Int, binPaths: Array<String>): String
    external fun nativeLoad(
        mode: String,
        runtimeDir: String,
        skelDir: String,
        archVer: Int,
        binPathsJson: String,
        genieJson: String,
        graphCfgJson: String,
        embedPath: String
    ): Long
    external fun nativeLastError(): String
    external fun nativeStartGeneration(
        handle: Long,
        tokens: IntArray,
        maxTokens: Int,
        temp: Float,
        topK: Int,
        topP: Float,
        repeatPenalty: Float
    ): Boolean
    external fun nativePollTokens(handle: Long, timeoutMs: Int): IntArray
    external fun nativeIsDone(handle: Long): Boolean
    external fun nativeInterrupt(handle: Long)
    external fun nativeReset(handle: Long): Boolean
    external fun nativeStatsJson(handle: Long): String
    external fun nativeClose(handle: Long)
}
