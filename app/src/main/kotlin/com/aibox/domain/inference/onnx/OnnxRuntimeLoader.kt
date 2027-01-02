package com.aibox.domain.inference.onnx

import android.content.Context
import dalvik.system.DexClassLoader
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * 按需 ONNX Runtime（libonnxruntime.so）Java 会话加载器。
 *
 * 不依赖编译期 onnxruntime AAR 或 sherpa AAR：
 * - 运行库目录来自 [com.aibox.domain.inference.runtime.RuntimePackageManager] 安装的 onnx 包
 *   （内含官方 AAR 解出的 arm64 libonnxruntime.so 与 libonnxruntime4j_jni.so）。
 * - Java 类用随 APK 内置的预编译 DEX 容器（官方 classes.jar 经 d8 转成 classes.dex 再打包），
 *   释放到私有目录并设为只读后交给 DexClassLoader：
 *   1) 官方 AAR 的 classes.jar 是 JVM .class 字节码，不是 DEX，DexClassLoader 无法直接加载；
 *   2) Android 14+（targetSdk 34）禁止 DexClassLoader 加载可写 dex 文件，
 *      否则直接抛 "Writable dex file ... is not allowed"。
 * - librarySearchPath 指向运行库私有目录，使 System.loadLibrary("onnxruntime4j_jni")
 *   在同一类加载器命名空间内解析依赖，且 JNI_OnLoad 的 FindClass 类加载器正确。
 * - 全程反射调用，签名已对照官方 onnxruntime-android 1.32.0 字节码核对。
 */
class OnnxRuntimeLoader private constructor(
    private val appContext: Context,
    private val runtimeDir: File
) {
    data class TensorSpec(
        val name: String,
        val shape: LongArray,
        val infoText: String
    ) {
        val isInt64: Boolean get() = infoText.contains("int64", ignoreCase = true)
        val isFloatLike: Boolean get() = infoText.contains("float", ignoreCase = true)

        fun normalizedDims(defaultDim: Long = 1L): LongArray =
            LongArray(shape.size) { i -> if (shape[i] <= 0L) defaultDim else shape[i] }

        fun shapeLabel(): String = shape.joinToString(",", "[", "]")
    }

    inner class SessionHandle internal constructor(
        internal val envObj: Any,
        internal val sessionObj: Any,
        internal val optsObj: Any,
        val inputSpecs: List<TensorSpec>,
        val outputSpecs: List<TensorSpec>
    ) : AutoCloseable {
        override fun close() {
            closeQuietly(sessionObj)
            closeQuietly(optsObj)
        }

        /** 执行会话并把所有浮点输出收集为 name -> (flatValues, shape)。输入 tensor 与 result 都在内部正确关闭。 */
        fun runFloatOutputs(feed: Map<String, Any>): Map<String, Pair<FloatArray, LongArray>> {
            return runSessionInternal(this, feed)
        }
    }

    /**
     * 进程级唯一的 DEX ClassLoader（修复 Shared library already opened by ClassLoader 报错）：
     * 原来每次 cache key 变化（如 manifest lastModified 变化）就新建 DexClassLoader，
     * 导致同一个 libonnxruntime4j_jni.so 被第二个 ClassLoader 加载而被 Android 拒绝。
     * 现在整个进程只创建一次 ClassLoader，所有 OnnxRuntimeLoader 实例共享同一份 refs。
     */
    private class LoaderRefs(
        private val appContext: Context,
        private val runtimeDir: File
    ) {
        val dexJar: File = materializeReadOnlyDexJar()
        val loader: DexClassLoader = DexClassLoader(
            dexJar.absolutePath,
            File(appContext.codeCacheDir, "onnx_oat").apply { mkdirs() }.absolutePath,
            runtimeDir.absolutePath,
            appContext.classLoader
        )
        val envCls: Class<*> = Class.forName("ai.onnxruntime.OrtEnvironment", true, loader)
        val optsCls: Class<*> = Class.forName("ai.onnxruntime.OrtSession\$SessionOptions", true, loader)
        val tensorCls: Class<*> = Class.forName("ai.onnxruntime.OnnxTensor", true, loader)
        val envObj: Any = envCls.getMethod("getEnvironment").invoke(null)

        val createFloatTensor: Method = findStaticMethod("createTensor", FloatBuffer::class.java, LongArray::class.java)
        val createLongTensor: Method = findStaticMethod("createTensor", LongBuffer::class.java, LongArray::class.java)

        private fun findStaticMethod(name: String, vararg sig: Class<*>): Method {
            val m = tensorCls.methods.firstOrNull {
                it.name == name && it.parameterTypes.toList() == sig.toList()
            } ?: throw NoSuchMethodException("OnnxTensor.$name(${sig.joinToString { it.simpleName }}) not found")
            return m
        }

        private fun materializeReadOnlyDexJar(): File {
            val bytes = appContext.assets.open(CLASSES_ASSET).use { it.readBytes() }
            val dest = File(runtimeDir, DEX_JAR_NAME)
            val needWrite = !dest.isFile || dest.length() != bytes.size.toLong() || dest.canWrite()
            if (needWrite) {
                if (dest.exists() && !dest.delete()) {
                    throw IllegalStateException("无法更新 ONNX 类容器（删除旧文件失败）：${dest.absolutePath}")
                }
                dest.outputStream().use { it.write(bytes) }
            }
            runCatching { android.system.Os.chmod(dest.absolutePath, 0x124) }
                .onFailure { dest.setReadOnly() }
            if (dest.canWrite()) {
                throw IllegalStateException("无法把 ONNX DEX 容器设为只读：${dest.absolutePath}")
            }
            return dest
        }
    }

    private val refs: LoaderRefs by lazy { sharedRefs(appContext, runtimeDir) }

    val isReady: Boolean
        get() = File(runtimeDir, MAIN_SO).isFile && File(runtimeDir, JNI_SO).isFile

    fun runtimeInfo(): String {
        ensureReady()
        // 先取 refs：类加载失败必须直接暴露，不能塞进 runCatching 被伪装成"(版本未知)"
        val r = refs
        val version = runCatching {
            r.envObj.javaClass.getMethod("getVersion").invoke(r.envObj) as? String
        }.getOrNull().orEmpty()
        return "ONNX Runtime ${version.ifBlank { "(版本未知)" }} · 动态加载自 ${runtimeDir.name}"
    }

    fun inspectSession(modelPath: String): String {
        val sh = openSession(modelPath)
        try {
            return buildString {
                append(runtimeInfo()).append('\n')
                append("模型：").append(File(modelPath).name).append('\n')
                append("输入（").append(sh.inputSpecs.size).append("）：\n")
                sh.inputSpecs.forEach { s ->
                    append("  · ").append(s.name).append("  ").append(s.shapeLabel())
                        .append("  ").append(shortType(s.infoText)).append('\n')
                }
                append("输出（").append(sh.outputSpecs.size).append("）：\n")
                sh.outputSpecs.forEach { s ->
                    append("  · ").append(s.name).append("  ").append(s.shapeLabel())
                        .append("  ").append(shortType(s.infoText)).append('\n')
                }
            }
        } finally {
            sh.close()
        }
    }

    fun openSession(modelPath: String, threads: Int = 2): SessionHandle {
        ensureReady()
        val r = refs
        val opts = tryInvoke {
            r.optsCls.getConstructor().newInstance()
        }
        try {
            runCatching {
                opts.javaClass.getMethod("setIntraOpNumThreads", Int::class.javaPrimitiveType)
                    .invoke(opts, threads.coerceIn(1, 8))
            }
            val session = tryInvoke {
                r.envObj.javaClass.getMethod("createSession", String::class.java, r.optsCls)
                    .invoke(r.envObj, modelPath, opts)
            }
            try {
                val inSpecs = readSpecs(session, isInput = true)
                val outSpecs = readSpecs(session, isInput = false)
                return SessionHandle(r.envObj, session, opts, inSpecs, outSpecs)
            } catch (t: Throwable) {
                closeQuietly(session)
                throw t
            }
        } catch (t: Throwable) {
            closeQuietly(opts)
            throw t
        }
    }

    fun createFloatTensor(data: FloatArray, shape: LongArray): Any {
        val r = refs
        val fb: FloatBuffer = ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        fb.put(data, 0, data.size)
        fb.position(0)
        return tryInvoke { r.createFloatTensor.invoke(null, *arrayOf<Any?>(r.envObj, fb, shape)) }
    }

    fun createLongTensor(data: LongArray, shape: LongArray): Any {
        val r = refs
        val lb: LongBuffer = ByteBuffer.allocateDirect(data.size * 8).order(ByteOrder.nativeOrder()).asLongBuffer()
        lb.put(data, 0, data.size)
        lb.position(0)
        return tryInvoke { r.createLongTensor.invoke(null, *arrayOf<Any?>(r.envObj, lb, shape)) }
    }

    private fun runSessionInternal(
        sh: SessionHandle,
        feed: Map<String, Any>
    ): Map<String, Pair<FloatArray, LongArray>> {
        val sessionObj = sh.sessionObj
        val outputSpecs = sh.outputSpecs
        val result = tryInvoke {
            sessionObj.javaClass.getMethod("run", Map::class.java).invoke(sessionObj, feed)
        }
        try {
            val names = outputSpecs.map { it.name }
            val out = LinkedHashMap<String, Pair<FloatArray, LongArray>>()
            for (name in names) {
                val opt = result.javaClass.getMethod("get", String::class.java).invoke(result, name) as java.util.Optional<*>
                if (!opt.isPresent) continue
                val v = opt.get() ?: continue
                try {
                    val fb = v.javaClass.getMethod("getFloatBuffer").invoke(v) as FloatBuffer
                    val dup = fb.duplicate()
                    val arr = FloatArray(dup.remaining())
                    if (arr.isNotEmpty()) dup.get(arr, 0, arr.size)
                    val shape = runCatching {
                        val ti = v.javaClass.getMethod("getInfo").invoke(v)
                        ti.javaClass.getMethod("getShape").invoke(ti) as LongArray
                    }.getOrElse {
                        outputSpecs.firstOrNull { s -> s.name == name }?.shape ?: longArrayOf(arr.size.toLong())
                    }
                    out[name] = Pair(arr, shape)
                } finally {
                    runCatching { v.javaClass.getMethod("close").invoke(v) }
                }
            }
            return out
        } finally {
            closeQuietly(result)
            // Input tensors are caller-created for one run; close them here to release direct buffers promptly.
            for ((_, t) in feed) closeQuietly(t)
        }
    }

    private fun readSpecs(session: Any, isInput: Boolean): List<TensorSpec> {
        val mapObj = session.javaClass.getMethod(if (isInput) "getInputInfo" else "getOutputInfo").invoke(session) as Map<*, *>
        val out = ArrayList<TensorSpec>()
        for ((k, nodeInfo) in mapObj) {
            val name = k?.toString() ?: continue
            if (nodeInfo == null) continue
            val info = nodeInfo.javaClass.getMethod("getInfo").invoke(nodeInfo) ?: continue
            val shape = runCatching { info.javaClass.getMethod("getShape").invoke(info) as LongArray }.getOrDefault(LongArray(0))
            val txt = runCatching { info.toString() }.getOrDefault("unknown")
            out.add(TensorSpec(name, shape, txt))
        }
        return out
    }

    private fun shortType(info: String): String {
        val l = info.lowercase()
        return when {
            l.contains("int64") -> "int64"
            l.contains("int32") -> "int32"
            l.contains("double") || l.contains("float64") -> "float64"
            l.contains("float16") -> "float16"
            l.contains("float") -> "float32"
            else -> info
        }
    }

    private fun ensureReady() {
        if (!isReady) {
            throw IllegalStateException(
                "ONNX Runtime 未完整安装：需要 $MAIN_SO 与 $JNI_SO（请先在「推理框架与运行库」下载官方 AAR 并安装）"
            )
        }
    }

    private fun closeQuietly(o: Any?) {
        if (o == null) return
        runCatching { o.javaClass.getMethod("close").invoke(o) }
    }

    private inline fun <T> tryInvoke(block: () -> T): T {
        try {
            return block()
        } catch (e: InvocationTargetException) {
            val cause = e.targetException ?: e
            throw RuntimeException(cause.message ?: cause.javaClass.simpleName, cause)
        }
    }

    companion object {
        /** 随 APK 内置的预编译 DEX 容器（官方 classes.jar 经 d8 转换：classes.dex 打包成 jar）。 */
        const val CLASSES_ASSET = "onnx/onnxruntime-classes.dex.jar"
        /** 释放到运行库目录后的文件名（只读）。 */
        const val DEX_JAR_NAME = "onnxruntime-classes.dex.jar"
        const val MAIN_SO = "libonnxruntime.so"
        const val JNI_SO = "libonnxruntime4j_jni.so"

        private val cacheLock = Any()
        private val cache = HashMap<String, OnnxRuntimeLoader>()

        @Volatile private var processRefs: LoaderRefs? = null
        private fun sharedRefs(context: Context, dir: File): LoaderRefs {
            return synchronized(cacheLock) {
                val existing = processRefs
                if (existing != null) {
                    android.util.Log.w("AIBoxOnnx", "reusing process-wide ONNX ClassLoader (requested dir=${dir.name})")
                    existing
                } else {
                    LoaderRefs(context.applicationContext, dir).also { processRefs = it }
                }
            }
        }

        fun installedRuntimeDir(context: Context): File? {
            val d = com.aibox.domain.inference.runtime.RuntimePackageManager(context.applicationContext)
                .installedDir("onnx") ?: return null
            return if (File(d, MAIN_SO).isFile) d else null
        }

        @Throws(IllegalStateException::class)
        fun get(context: Context): OnnxRuntimeLoader {
            val dir = installedRuntimeDir(context)
                ?: throw IllegalStateException("尚未安装 ONNX Runtime 运行库（请在「推理框架与运行库」页下载官方 ONNX Runtime AAR）")
            val key = dir.absolutePath + ":" + File(dir, "manifest.json").lastModified()
            return synchronized(cacheLock) {
                cache[key]?.let { return it }
                val loader = OnnxRuntimeLoader(context.applicationContext, dir)
                cache[key] = loader
                loader
            }
        }
    }
}
