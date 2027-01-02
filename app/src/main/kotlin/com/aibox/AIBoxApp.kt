package com.aibox

import kotlinx.coroutines.launch

import android.app.Application
import android.os.Build
import androidx.work.Configuration
import androidx.work.WorkManager
import com.aibox.di.AppContainer
import com.aibox.infra.crash.CrashHandler
import com.aibox.infra.crash.NativeCrashHandler
import com.aibox.infra.jni.NativeBridge
import com.aibox.infra.startup.StartupGuard
import com.aibox.util.log.LogLevel
import com.aibox.util.log.LogSystem

class AIBoxApp : Application(), Configuration.Provider {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        // ===================================================
        // Phase 1: 立即初始化日志系统（最先，不依赖任何其他模块）
        // ===================================================
        LogSystem.init(this)
        // 默认级别设置
        LogSystem.setRootLevel(LogLevel.DEBUG)
        LogSystem.setTagLevel("aibox.benchmark", LogLevel.DEBUG)
        LogSystem.setTagLevel("aibox.ui", LogLevel.INFO)        // UI 噪声降低
        LogSystem.setTagLevel("aibox.thermal", LogLevel.INFO)
        LogSystem.info(TAG, "AIBox Application onCreate starting")
        // 启动诊断：必须在 LogSystem 之后、其他重活之前初始化。
        // 它会读上次是否 ANR/崩溃，决定本次是否进入安全模式。
        StartupGuard.init(this)
        StartupGuard.phase("log-ready")
        // 必须在重活之前启动：后台线程 watchdog，主线程被 AppContainer 卡住时也能记录。
        StartupGuard.startWatchdog()

        // ===================================================
        // Phase 2: 桥接 native 日志到 LogSystem
        // ===================================================
        try {
            NativeBridge.setLogHandler { level, tag, msg ->
                LogSystem.log(LogLevel.fromAndroid(level), tag, msg)
            }
        } catch (e: Throwable) {
            LogSystem.error(TAG, "Failed to install native log bridge", e)
        }
        StartupGuard.phase("native-log-ready")

        // ===================================================
        // Phase 3: 安装崩溃捕获器（在 super.onCreate 之前，确保后续崩溃都能捕获）
        // ===================================================
        installCrashHandlers()

        super.onCreate()
        instance = this
        StartupGuard.phase("container-begin")
        container = AppContainer(this)
        StartupGuard.phase("container-ready", "safeMode=${StartupGuard.safeMode}")

        // ggml 默认只在 /system/bin 和 cwd 找 libggml-*.so，Android 上永远找不到
        // APK 自带的 backend；把 nativeLibraryDir 传给 native 侧按路径加载。
        runCatching { container.nativeBridge.setBackendSearchPath(applicationInfo.nativeLibraryDir) }
            .onFailure { LogSystem.warn(TAG, "setBackendSearchPath failed: ${it.message}") }

        // ===================================================
        // Phase 4: 初始化 WorkManager
        // ===================================================
        runCatching { WorkManager.initialize(this, workManagerConfiguration) }
            .onFailure { LogSystem.error(TAG, "WorkManager init failed", it) }
        StartupGuard.phase("workmanager-ready")

        // ===================================================
        // Phase 5: 启动优化管理器（P3）
        // 非阻塞：内部把所有工作丢到自己的 CoroutineScope 里执行
        // （拉初始设置 + 订阅设置变化 + 订阅热档位 + 启动 idle watchdog + 异步预加载模型）
        // ===================================================
        runCatching { container.optimizationManager.onAppStart(StartupGuard.safeMode) }
            .onFailure { LogSystem.error(TAG, "OptimizationManager onAppStart failed", it) }
        runCatching { com.aibox.ui.textaction.TextActionSync.startObserving(this) }
        StartupGuard.phase("optimization-started")

        // ===================================================
        // Phase 6: 注册全部内置工具（基础 + 高级 + 高德 + 生图 + ZChat，共 26 个）
        // ===================================================
        runCatching { container.toolBootstrap.registerBuiltinTools() }
            .onFailure { LogSystem.error(TAG, "ToolBootstrap registerBuiltinTools failed", it) }

        // 通用插件工具桥：启动时异步发现所有声明 ACTION_BACKEND_PLUGIN 的插件并自动启用，
        // 让提供 getToolProviderBinder 的工具型插件（Linux 沙盒等）无需手动进模块页即可注册工具。
        runCatching {
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO).launch {
                runCatching { container.pluginManager.syncInstalledBackendPlugins() }
                    .onFailure { LogSystem.warn(TAG, "startup plugin sync failed: ${it.message}") }
            }
        }

        LogSystem.info(TAG, "AIBox Application onCreate completed, version=${getAppVersion()}, safeMode=${StartupGuard.safeMode}")
        StartupGuard.phase("onCreate-done")
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setMinimumLoggingLevel(android.util.Log.INFO)
            .build()

    /**
     * 安装两层崩溃捕获：
     * 1. CrashHandler（Java/Kotlin 异常）- 同步刷盘 + 独立崩溃文件
     * 2. NativeCrashHandler（native 信号 SIGSEGV/SIGABRT 等）
     *
     * 两者结合保证崩溃前日志完整保留，闪退也能拿到完整日志。
     */
    private fun installCrashHandlers() {
        try {
            // 1. Java/Kotlin 崩溃捕获
            val crashHandler = CrashHandler(
                appVersion = getAppVersion(),
                buildInfo = "${BuildConfig.VERSION_NAME}-${BuildConfig.VERSION_CODE} (${BuildConfig.BUILD_TYPE})",
                loadedModelsProvider = {
                    runCatching {
                        if (::container.isInitialized) {
                            kotlinx.coroutines.runBlocking { container.modelRepository.listLoaded() }.map { it.name }
                        } else emptyList()
                    }.getOrDefault(emptyList())
                },
                activeBackendsProvider = {
                    runCatching {
                        if (::container.isInitialized) container.backendManager.listActive()
                        else emptyList()
                    }.getOrDefault(emptyList())
                },
                loadedPluginsProvider = {
                    runCatching {
                        if (::container.isInitialized) container.pluginManager.listActive()
                        else emptyList()
                    }.getOrDefault(emptyList())
                }
            )
            crashHandler.install()

            // 2. Native 崩溃捕获
            //    写到外部 files 目录（和日志同处 Android/data/com.aibox/files/aibox/logs/crashes），
            //    这样用户可以直接把 native 崩溃栈导出给我们；之前写在 cacheDir 里，非 root 拿不到。
            val crashDir = runCatching {
                val ext = getExternalFilesDir(null)
                if (ext != null) java.io.File(ext, "aibox/logs/crashes")
                else java.io.File(cacheDir, "native_crashes")
            }.getOrElse { java.io.File(cacheDir, "native_crashes") }
            runCatching { crashDir.mkdirs() }
            NativeCrashHandler.install(crashDir.absolutePath)

            LogSystem.info(TAG, "Crash handlers installed (java + native)")
        } catch (e: Throwable) {
            // 崩溃处理器自身崩溃不能阻塞
            LogSystem.error(TAG, "Failed to install crash handlers", e)
        }
    }

    private fun getAppVersion(): String {
        return try {
            val pkgInfo = packageManager.getPackageInfo(packageName, 0)
            "${pkgInfo.versionName} (${pkgInfo.longVersionCode})"
        } catch (e: Throwable) {
            "unknown"
        }
    }

    /**
     * 系统内存紧张时中断推理，避免继续吃内存被 OOM kill。
     *
     * 端侧加载大模型时，进程被杀往往不会有任何 Java 异常，
     * 所以这里提前收手，比事后看「闪退」可控。
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (this::container.isInitialized) {
            runCatching { container.inferenceEngine.onTrimMemory(level) }
        }
    }

    companion object {
        @Volatile lateinit var instance: AIBoxApp
            private set

        private const val TAG = "aibox.app"
    }
}
