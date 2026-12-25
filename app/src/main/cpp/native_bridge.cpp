// native_bridge.cpp —— JNI 入口，桥接 llama.cpp 与 Java 侧 NativeBridge
//
// 设计要点（内存优化 + 稳定性）：
// 1. 模型用 mmap 加载（llama.cpp 0.4.x 默认即 mmap，已无 use_mmap 开关）
// 2. KV cache 量化通过 context_params.type_k/type_v 设置
// 3. completion 在当前线程同步跑（CpuBackend 已经在 Dispatchers.Default 中调用），
//    不再 detach 新线程 —— 避免跨线程 FindClass 找不到 Kotlin 类的 native crash。
// 4. token 回调路径：缓存 Function1.invoke jmethodID 到全局 ref；
//    每次回调 ExceptionCheck + DeleteLocalRef 返回值，避免 local ref table 溢出。
// 5. 全程加锁保护 g_model/g_ctx，避免 unload 与生成并发 use-after-free。
// 6. 编译期兼容：v0.4.1 用 flash_attn_type + llama_memory_clear。

#include <jni.h>
#include <android/log.h>
#include <dlfcn.h>
#include <unistd.h>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>
#include <memory>
#include <mutex>
#include <atomic>
#include <exception>

#include "llama.h"
#include "ggml-backend.h"
#if defined(POCKET_NPU)
#include "ggml-hexagon.h"
#endif
#include "memory_pool.h"
#include "bridge.h"

#define TAG "AIBox-Native"

// 双路日志：__android_log_print + 通过 JNI 回调传给 Kotlin LogSystem 写文件。
// g_vm 必须在 native_log 之前声明（native_log 内部用 g_vm attach 线程调到 Kotlin）
static JavaVM* g_vm = nullptr;

// native_log_cb 由 setNativeLogCallback 注入；如果未注册则只走 logcat。
static jobject g_log_cb = nullptr;       // 全局 ref to Kotlin lambda（保留接口供将来扩展）
static jclass    g_log_cls = nullptr;    // Kotlin NativeBridge class for onNativeLog
static jmethodID g_on_native_log_mid = nullptr;

static void native_log(int priority, const char* tag, const char* fmt, ...) {
    char buf[1024];
    va_list args;
    va_start(args, fmt);
    vsnprintf(buf, sizeof(buf), fmt, args);
    va_end(args);
    __android_log_print(priority, tag, "%s", buf);

    // 通过 JNI 回调到 Kotlin NativeBridge.onNativeLog
    if (g_vm) {
        JNIEnv* env = nullptr;
        bool attached = false;
        if (g_vm->GetEnv((void**)&env, JNI_VERSION_1_6) == JNI_OK) {
            // 当前线程已 attach
        } else if (g_vm->AttachCurrentThread(&env, nullptr) == JNI_OK) {
            attached = true;
        }
        if (env && g_log_cls && g_on_native_log_mid) {
            jstring jtag = env->NewStringUTF(tag);
            jstring jmsg  = env->NewStringUTF(buf);
            env->CallStaticVoidMethod(g_log_cls, g_on_native_log_mid,
                                      (jint)priority, jtag, jmsg);
            if (env->ExceptionCheck()) env->ExceptionClear();
            if (jtag) env->DeleteLocalRef(jtag);
            if (jmsg)  env->DeleteLocalRef(jmsg);
        }
        if (attached) g_vm->DetachCurrentThread();
    }
}

#define LOGI(...) native_log(ANDROID_LOG_INFO,  TAG, __VA_ARGS__)
#define LOGE(...) native_log(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

// 把 ggml / llama 的日志也接进 LogSystem，方便用户日志里直接看到
// hexagon 后端初始化失败的原因（libcdsprpc、skel、unsigned PD 等）。
static void ggml_log_forward(enum ggml_log_level level, const char* text, void* /*user_data*/) {
    if (!text) return;
    int prio = ANDROID_LOG_INFO;
    switch (level) {
        case GGML_LOG_LEVEL_ERROR: prio = ANDROID_LOG_ERROR; break;
        case GGML_LOG_LEVEL_WARN:  prio = ANDROID_LOG_WARN;  break;
        case GGML_LOG_LEVEL_DEBUG: prio = ANDROID_LOG_DEBUG; break;
        default: break;
    }
    native_log(prio, "AIBox-ggml", "%s", text);
}

// ---------- llama.cpp 0.4.x 兼容层 ----------
#define POCKET_SET_FLASH_ATTN(cp) (cp).flash_attn_type = LLAMA_FLASH_ATTN_TYPE_ENABLED
#define POCKET_KV_CLEAR(ctx)      llama_memory_clear(llama_get_memory(ctx), true)

// ---------- 全局状态 ----------
static std::mutex g_mutex;            // 保护 load/unload 与 completion 的串行
static llama_model*     g_model  = nullptr;
static llama_context*   g_ctx    = nullptr;
static const llama_vocab* g_vocab = nullptr;
static std::atomic<bool> g_interrupt{false};
// 卸载进行中：unload 会先置位再抢锁，生成线程拿到锁后看到它就直接退出，
// 否则生成末尾的 g_interrupt.store(false) 会把 unload 的取消请求吃掉。
static std::atomic<bool> g_unloading{false};
static std::atomic<int>  g_ctx_used{0};
// KV cache 中已 eval 的 token 数（用于增量 eval，避免每次都从头重新 tokenize+eval）
static int g_n_past_total = 0;
// 上次 completion 用的完整 prompt（用于检测 prompt 前缀是否变化，变化则重置 KV cache）
static std::string g_last_prompt;

// g_vm 已在文件早期声明（native_log 之前），这里不再重复

// g_cb_cls / g_cb_mid（StringCallback.onValue）在 ensure_cb_cache 中按需初始化。

// 内存池
static MemoryPool g_pool;

// 后端字符串（仅供日志）
static std::string g_backend_str = "cpu";
// 实际生效的加载参数（用于 UI 显示"真实生效值"，避免请求 Q8_0 实际被降级 F16 这类黑盒）
static std::string g_effective_kv = "unknown";
static std::mutex g_effective_mtx;
static std::atomic<bool> g_effective_fa{false};
static std::atomic<int>  g_effective_threads{0};
// 当前模型是否为 hybrid（SSM + attention）架构；影响 prompt 分块大小等保守策略
static bool g_hybrid_arch = false;

// APK 的 nativeLibraryDir。ggml 的默认搜索路径是 /system/bin 和 cwd（Android 上
// 分别是 /system/bin 和 /），找不到 app 自带的 libggml-*.so；所以由 Kotlin 侧
// 显式传进来，按需加载对应后端。
static std::string g_native_lib_dir;

// Hexagon 虚拟会话配置（全局状态）。
// ggml-hexagon 在 backend 首次加载(load_backend_lib("hexagon"))时读取
// GGML_HEXAGON_DEVICES 并固化 HTP 设备列表，之后 setenv 无效。因此必须在任何
// 可能触发 hexagon 加载的入口(npuAvailable 探测 / llamaLoad)之前应用会话 env。
// Kotlin 侧通过 setHexagonNpuSessions 更新这两个值；默认值 auto/3 覆盖到 9B Q4_0。
static std::string g_hex_session_mode = "auto";
static int g_hex_session_count = 3;

/** 按当前全局会话配置写/清 ggml-hexagon 环境变量。可重复调用，幂等。 */
static void apply_hexagon_session_env() {
    // ===== fastrpc_mmap failed / error 0x1 的正解（v12，权威资料+内核 kprobe 实证）=====
    // 每个 HTP session 是独立的 SMMU context bank，32-bit DMA mask → 约 3GiB IOVA 可用。
    // 4.5GiB 级模型的权重+KV+compute 单会话物理装不下，mmap 时 iommu_dma_map_sg
    // 返回 -ENOMEM，ggml 打印 error 0x1 与 "possibly out of IOVA space"。
    // 唯一可行路径：多个虚拟会话分摊 + 显式 tensor_split（见 llamaLoad 设备选择）。
    // MBUF=,256M 让权重按 256MiB 对齐（3GiB 内 12 槽不浪费），是多会话的叠加优化。
    // 格式 dyn,static,total；前导逗号=dyn/compute 保持默认，只把 static 改成 256M。
    // 这些 env 必须在 hexagon registry 首次注册前设好（四处 apply 保证），之后固化无效。
    setenv("GGML_HEXAGON_MBUF", ",256M", 1);
    // 源码 ggml-hexagon.cpp:485 mmap 失败提示 "try --no-host"；host buffer 放到 CPU，
    // 减少 HTP 会话需要映射的 buffer 数量（issue #33277 实测有效）。
    setenv("GGML_HEXAGON_HOSTBUF", "0", 1);
    // v75 上 opt_dma64 默认已 disabled（opt_arch>79 才开），设 0 保证一致。
    setenv("GGML_HEXAGON_DMA64", "0", 1);

    // v12：恢复多会话（v11 的强制单会话已撤销——那是基于误判 v10 日志的错误决定）。
    // v10 那次 backend=vulkan 是 UI 手动选了 Vulkan 触发 hybrid 保护，与 ndev=3 无关。
    bool enable = (g_hex_session_mode == "auto" || g_hex_session_mode == "manual");
    int n = g_hex_session_count < 1 ? 1 : (g_hex_session_count > 8 ? 8 : g_hex_session_count);
    if (!enable || n <= 1) {
        unsetenv("GGML_HEXAGON_DEVICES");
        unsetenv("GGML_HEXAGON_NDEV");
        unsetenv("GGML_HEXAGON_OPPOLL");
        LOGI("apply_hexagon_session_env: v12 MBUF=,256M HOSTBUF=0 DMA64=0, single-session (mode=%s)",
             g_hex_session_mode.c_str());
        return;
    }
    std::string devices = "HTP0:0";
    for (int i = 1; i < n; ++i) devices += ",HTP0:" + std::to_string(i);
    setenv("GGML_HEXAGON_DEVICES", devices.c_str(), 1);
    setenv("GGML_HEXAGON_OPPOLL", "1", 1);
    char ndev[8];
    snprintf(ndev, sizeof(ndev), "%d", n);
    setenv("GGML_HEXAGON_NDEV", ndev, 1);
    LOGI("apply_hexagon_session_env: v12 mode=%s count=%d MBUF=,256M HOSTBUF=0 DMA64=0 -> %s",
         g_hex_session_mode.c_str(), n, devices.c_str());
}

// 按完整路径加载 ggml 后端 .so，并打印结果。
static ggml_backend_reg_t load_backend_lib(const char* name) {
    if (g_native_lib_dir.empty()) {
        LOGI("load_backend_lib(%s): nativeLibraryDir 未设置", name);
        return nullptr;
    }
    // hexagon backend 加载即固化设备列表；加载前先应用会话 env（幂等）。
    if (std::strcmp(name, "hexagon") == 0) apply_hexagon_session_env();
    std::string path = g_native_lib_dir + "/libggml-" + name + ".so";
    if (access(path.c_str(), F_OK) != 0) {
        LOGI("load_backend_lib(%s): 不存在 %s", name, path.c_str());
        return nullptr;
    }
    ggml_backend_reg_t reg = ggml_backend_load(path.c_str());
    LOGI("load_backend_lib(%s): %s -> %s", name, path.c_str(), reg ? "ok" : "failed");
    return reg;
}

// 遍历当前注册的 backend / device，排查"后端没被加载"时最有用的一条日志。
static void dump_backends(const char* tag) {
    const size_t n_reg  = ggml_backend_reg_count();
    const size_t n_dev  = ggml_backend_dev_count();
    LOGI("%s: ggml regs=%zu devices=%zu", tag, n_reg, n_dev);
    for (size_t i = 0; i < n_reg; ++i) {
        ggml_backend_reg_t r = ggml_backend_reg_get(i);
        LOGI("  reg[%zu]=%s", i, r ? ggml_backend_reg_name(r) : "(null)");
    }
    for (size_t i = 0; i < n_dev; ++i) {
        ggml_backend_dev_t d = ggml_backend_dev_get(i);
        if (!d) continue;
        ggml_backend_reg_t r = ggml_backend_dev_backend_reg(d);
        LOGI("  dev[%zu]=%s type=%d reg=%s desc=%s", i,
             ggml_backend_dev_name(d), (int) ggml_backend_dev_type(d),
             r ? ggml_backend_reg_name(r) : "?",
             ggml_backend_dev_description(d));
    }
}

static bool device_present(const char* needle) {
    for (size_t i = 0; i < ggml_backend_dev_count(); ++i) {
        ggml_backend_dev_t d = ggml_backend_dev_get(i);
        if (!d) continue;
        ggml_backend_reg_t r = ggml_backend_dev_backend_reg(d);
        const char* rn = r ? ggml_backend_reg_name(r) : nullptr;
        const char* dn = ggml_backend_dev_name(d);
        if ((rn && strstr(rn, needle)) || (dn && strstr(dn, needle))) {
            return true;
        }
    }
    return false;
}

static bool htp_device_present() {
    return device_present("HTP") || device_present("Hexagon");
}

// GGML_BACKEND_DL 关闭时 hexagon 是由 ggml 静态注册的：Registry 构造时调用
// ggml_backend_hexagon_reg()，如果那一刻 htpdrv_init 失败（例如 ADSP 环境还没就绪），
// 返回 NULL 就不会注册，后面设备列表里永远没有 HTP。这里在环境准备好后重试一次，
// 成功后手动注册进 ggml 的全局 registry。
static bool retry_hexagon_registration() {
#if defined(POCKET_NPU)
    // ggml_backend_hexagon_reg() 构造 registry 时会读取 GGML_HEXAGON_DEVICES/MBUF 等 env
    // 并固化（之后 setenv 无效）。这条重试路径绕过 load_backend_lib()（那里才有 apply），
    // 必须在 reg() 之前 apply，让多会话 + MBUF=,256M 在首次注册时就生效。
    // 多会话把 4.5GiB 权重分摊到各自约 3GiB IOVA 的独立会话，是跑大模型的唯一路径。
    apply_hexagon_session_env();
    ggml_backend_reg_t reg = ggml_backend_hexagon_reg();
    LOGI("retry_hexagon_registration: reg=%p", (void*) reg);
    if (!reg) return false;
    ggml_backend_register(reg);
    return htp_device_present();
#else
    return false;
#endif
}

// 最近一次加载失败的原始原因（C++ 异常文本），供 Kotlin 侧展示到「诊断」里。
// llama.cpp 在 Vulkan 设备初始化失败、KV 量化与 FA 冲突等场景下会 throw，
// 这些异常如果跨过 JNI 边界就会直接 abort（表现为闪退），所以必须就地捕获。
static std::mutex g_err_mutex;
static std::string g_last_error;

static void set_last_error(const std::string& msg) {
    std::lock_guard<std::mutex> lk(g_err_mutex);
    g_last_error = msg;
}

static std::string get_last_error() {
    std::lock_guard<std::mutex> lk(g_err_mutex);
    return g_last_error;
}

// ---------- 后端可用性 ----------
extern "C" JNIEXPORT jboolean JNICALL
Java_com_aibox_infra_jni_NativeBridge_vulkanAvailable(JNIEnv*, jclass) {
#if defined(POCKET_VULKAN)
    void* h = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    if (h) { dlclose(h); return JNI_TRUE; }
#endif
    return JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_aibox_infra_jni_NativeBridge_npuAvailable(JNIEnv*, jclass) {
#if defined(POCKET_NPU)
    // FastRPC 节点存在只是必要条件；真正的判据是 ggml 里有没有注册出 HTP 设备。
    // 之前只看 /dev 节点，导致「NPU 可用」但实际回退到 Vulkan/CPU，最后在推理时崩溃。
    static const char* kFastRpcNodes[] = {
        "/dev/fastrpc-cdsp",
        "/dev/fastrpc-cdsp-secure",
        "/dev/fastrpc-sdsp",
        "/dev/fastrpc-adsp",
        "/dev/adsprpc-smd",
        "/dev/adsprpc-smd-secure",
    };
    bool has_node = false;
    for (const char* node : kFastRpcNodes) {
        if (access(node, F_OK) == 0) { has_node = true; break; }
    }
    if (!has_node) {
        LOGI("npuAvailable: 没有 FastRPC 节点");
        return JNI_FALSE;
    }
    // hexagon 后端默认没有被静态注册（只随 APK 以 .so 形式存在），
    // 需要显式按路径 dlopen 一次，设备列表里才会出现 HTP。
    if (!htp_device_present()) {
        retry_hexagon_registration();
    }
    if (!htp_device_present()) {
        // 兜底：动态加载（GGML_BACKEND_DL 构建时 ggml_backend_init 才存在）
        load_backend_lib("hexagon");
    }
    const bool ok = htp_device_present();
    LOGI("npuAvailable: fastrpc=1 htp=%d", ok ? 1 : 0);
    if (!ok) dump_backends("npuAvailable");
    return ok ? JNI_TRUE : JNI_FALSE;
#else
    return JNI_FALSE;
#endif
}

/**
 * 探测 NPU 类型(Qualcomm HTP / MediaTek APU / Samsung Exynos NPU / unknown)
 * 返回:
 *  - "qcom_htp":   高通 Hexagon HTP(ggml-hexagon 走 FastRPC)
 *  - "mediatek_apu":  联发科 APU(libneuron_adapter.so)
 *  - "samsung_exynos":  三星 Exynos NPU(libeden_nn.so)
 *  - "unknown":    找到 .so 但不识别类型
 *  - "":           无 NPU 或编译时未启用
 */
extern "C" JNIEXPORT jstring JNICALL
Java_com_aibox_infra_jni_NativeBridge_npuType(JNIEnv* env, jclass) {
#if defined(POCKET_NPU)
    // 高通 Hexagon：ggml-hexagon 不需要 QNN 的 libQnnHtp.so，只要 FastRPC 通道在
    if (Java_com_aibox_infra_jni_NativeBridge_npuAvailable(env, nullptr) == JNI_TRUE) {
        return env->NewStringUTF("qcom_htp");
    }
    // 联发科 APU
    void* h3 = dlopen("libneuron_adapter.so", RTLD_NOW | RTLD_LOCAL);
    if (h3) {
        dlclose(h3);
        return env->NewStringUTF("mediatek_apu");
    }
    // 三星 Exynos
    void* h4 = dlopen("libeden_nn.so", RTLD_NOW | RTLD_LOCAL);
    if (h4) {
        dlclose(h4);
        return env->NewStringUTF("samsung_exynos");
    }
    return env->NewStringUTF("unknown");
#else
    return env->NewStringUTF("");
#endif
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_aibox_infra_jni_NativeBridge_openclAvailable(JNIEnv*, jclass) {
    // 只有「驱动」和「ggml backend」两者都在才报可用：
    //  - libOpenCL.so      由 GPU 驱动提供（运行时 dlopen）
    //  - libggml-opencl.so 必须编进 APK（普通 CI 包未编入，此时选 OpenCL 会回退 CPU）
    // 原来只探测驱动就返回 true，导致 UI 误报可用、用户选了却静默回退 CPU。
    void* driver = dlopen("libOpenCL.so", RTLD_NOW | RTLD_LOCAL);
    if (!driver) return JNI_FALSE;
    dlclose(driver);

    // app 自带 so 位于系统搜索路径，直接按 soname 探测 backend 是否已编进 APK。
    void* backend = dlopen("libggml-opencl.so", RTLD_NOW | RTLD_LOCAL);
    if (backend) { dlclose(backend); return JNI_TRUE; }
    return JNI_FALSE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_aibox_infra_jni_NativeBridge_nativeVersion(JNIEnv* env, jclass) {
#ifndef AIBOX_VERSION_NAME
#define AIBOX_VERSION_NAME "unknown"
#endif
    std::string v = std::string(llama_print_system_info()) + " aibox=" AIBOX_VERSION_NAME;
    return env->NewStringUTF(v.c_str());
}

/**
 * APK 的 nativeLibraryDir（`applicationInfo.nativeLibraryDir`）。
 *
 * ggml 默认只在可执行文件目录与 cwd 里找 `libggml-*.so`，Android 上分别是
 * /system/bin 和 /，永远找不到 APK 自带的 backend。由 Kotlin 侧在启动时传入，
 * 后端加载时按 `dir/libggml-<name>.so` 精确 dlopen。
 */
extern "C" JNIEXPORT void JNICALL
Java_com_aibox_infra_jni_NativeBridge_setBackendSearchPath(JNIEnv* env, jclass, jstring jdir) {
    if (!jdir) return;
    const char* dir = env->GetStringUTFChars(jdir, nullptr);
    if (!dir) return;
    g_native_lib_dir = dir;
    LOGI("setBackendSearchPath: %s", dir);
    env->ReleaseStringUTFChars(jdir, dir);
}

/**
 * 设置高通 HTP skel 的搜索路径（ADSP_LIBRARY_PATH）。
 *
 * ggml-hexagon 的 FastRPC 层通过该环境变量在 DSP 侧查找
 * `libggml-htp-vXX.so`；必须在加载 hexagon backend 之前调用。
 * 只有 AIBOX_NPU 构建才会真正用到，普通构建调用也无副作用。
 */
extern "C" JNIEXPORT void JNICALL
Java_com_aibox_infra_jni_NativeBridge_setAdspLibraryPath(JNIEnv* env, jclass, jstring jdir) {
    if (!jdir) return;
    const char* dir = env->GetStringUTFChars(jdir, nullptr);
    if (!dir) return;
    setenv("ADSP_LIBRARY_PATH", dir, 1);
    LOGI("setAdspLibraryPath: %s", dir);
    env->ReleaseStringUTFChars(jdir, dir);
}

/**
 * 设置 Hexagon 虚拟 NPU 会话数（ggml-hexagon 多会话拆分）。
 *
 * ggml-hexagon 通过 GGML_HEXAGON_DEVICES 在加载后端时枚举设备：
 *  - "HTP0:0"               单会话（默认）
 *  - "HTP0:0,HTP0:1"        单物理 NPU 上的 2 个虚拟会话（层切分，突破 3.5GB 窗口）
 *
 * 关键：必须在 hexagon backend 枚举 HTP 设备之前设置（与 ADSP_LIBRARY_PATH 同理），
 * 否则 ggml 会把「0/1 个设备」缓存下来，之后补设无效。因此本方法由 NpuBackend
 * 在 isAvailable()/load() 里于 setAdspLibraryPath 之后、llamaLoad 之前调用。
 *
 * @param mode  "auto" / "manual" / "off"
 *              - off：不设置环境变量，走 ggml 默认单会话
 *              - auto：由 Kotlin 侧按模型体积算好 count 传入，语义同 manual
 *              - manual：按 count 建立虚拟会话
 * @param count 虚拟会话数（1-8）。<=1 时等价于 off（单会话）。
 */
extern "C" JNIEXPORT void JNICALL
Java_com_aibox_infra_jni_NativeBridge_setHexagonNpuSessions(
        JNIEnv* env, jclass, jstring jmode, jint count) {
    const char* mode = jmode ? env->GetStringUTFChars(jmode, nullptr) : nullptr;
    std::string mode_str = mode ? mode : "off";
    if (mode) env->ReleaseStringUTFChars(jmode, mode);

    g_hex_session_mode = mode_str;
    g_hex_session_count = count;
    apply_hexagon_session_env();
    LOGI("setHexagonNpuSessions: mode=%s count=%d (applied to env; "
         "若 hexagon 已加载则下次启动生效)",
         g_hex_session_mode.c_str(), g_hex_session_count);
}

// ---------- 架构检测 ----------
// 读取 GGUF 元数据 general.architecture,返回小写字符串
// llama.cpp v0.4.1 暴露 llama_model_meta_val_str(model, key, buf, size)
// 如果未导出,降级用文件名启发式(路径包含 mamba/rwkv 等关键词)
static std::string detect_model_arch(const llama_model* model) {
    if (!model) return "unknown";
    // 尝试用 llama_model_meta_val_str 读 general.architecture
    // 不同 llama.cpp 版本可能 API 名略不同,这里试两个常见名
    char buf[64] = {0};
    int n = -1;
    // v0.4.1: llama_model_meta_val_str(model, key, buf, size) → 字节数
    n = llama_model_meta_val_str(model, "general.architecture", buf, sizeof(buf));
    if (n > 0) {
        std::string s(buf, (size_t)n);
        // 转小写
        for (auto& c : s) c = (char)tolower((unsigned char)c);
        return s;
    }
    return "unknown";
}

// 最近一次加载/解码失败的原因（空字符串表示没有错误）。
// 之前这类错误只打 logcat，用户只看到「闪退」；现在可以直接显示在设置页的诊断里。
extern "C" JNIEXPORT jstring JNICALL
Java_com_aibox_infra_jni_NativeBridge_nativeLastError(JNIEnv* env, jclass) {
    return env->NewStringUTF(get_last_error().c_str());
}

// ---------- 加载 ----------
extern "C" JNIEXPORT jboolean JNICALL
Java_com_aibox_infra_jni_NativeBridge_llamaLoad(
    JNIEnv* env, jclass, jstring jpath, jstring jbackend,
    jint nGpuLayers, jint threads,
    jint physicalBatch, jint batch,
    jint ctxLen, jstring jkvq,
    jboolean jforceFa)
{
    if (!jpath || !jbackend || !jkvq) {
        LOGE("llamaLoad: null string argument");
        return JNI_FALSE;
    }
    const char* path = env->GetStringUTFChars(jpath, nullptr);
    const char* backend = env->GetStringUTFChars(jbackend, nullptr);
    const char* kvq = env->GetStringUTFChars(jkvq, nullptr);
    if (!path || !backend || !kvq) {
        if (path)    env->ReleaseStringUTFChars(jpath, path);
        if (backend) env->ReleaseStringUTFChars(jbackend, backend);
        if (kvq)     env->ReleaseStringUTFChars(jkvq, kvq);
        LOGE("llamaLoad: GetStringUTFChars returned null");
        return JNI_FALSE;
    }
    const bool forceFa = (jforceFa == JNI_TRUE);
    g_backend_str = backend;

    std::lock_guard<std::mutex> lk(g_mutex);
    bool ok = false;

    // 检测是否为 1-bit / ternary 模型（Bonsai 等），日志提示
    std::string path_str(path);
    bool is_1bit = path_str.find("bonsai") != std::string::npos ||
                   path_str.find("q1_0") != std::string::npos ||
                   path_str.find("ternary") != std::string::npos;
    if (is_1bit) {
        LOGI("llamaLoad: detected 1-bit/ternary model, GPU backend strongly recommended");
    }

    // 上一次 unload / 生成被中断后，这两个标志可能还留着，会让新加载后的第一次
    // 生成直接走 "unloading in progress, abort" 分支（表现为加载完立刻结束/卡住）。
    g_interrupt.store(false);
    g_unloading.store(false);
    g_n_past_total = 0;
    g_last_prompt.clear();

    if (g_ctx)   { llama_free(g_ctx); g_ctx = nullptr; }
    if (g_model) { llama_model_free(g_model); g_model = nullptr; }
    g_vocab = nullptr;
    g_ctx_used.store(0);

    llama_backend_init();

    // llama.cpp 的默认后端搜索路径在 Android 上不包含 APK 的 nativeLibraryDir，
    // 所以 libggml-hexagon / libggml-vulkan 不会被自动注册。按用户选择显式加载一次。
    if (g_backend_str == "npu" && !htp_device_present()) {
        load_backend_lib("hexagon");
    } else if (g_backend_str == "vulkan" && !device_present("Vulkan")) {
        load_backend_lib("vulkan");
    } else if (g_backend_str == "opencl" && !device_present("OpenCL")) {
        // 修复：原来 OpenCL 没有加载分支，即使 openclAvailable()=true、用户选了 OpenCL，
        // backend 也从未被 dlopen，最终静默回退 CPU。现在显式加载 libggml-opencl.so；
        // 若该 so 未编进 APK（普通 CI 包），load_backend_lib 会打日志并安全返回 null，
        // 后续设备钉选发现没有 OpenCL 设备会自动回退 CPU，不会崩溃。
        load_backend_lib("opencl");
    }
    dump_backends("llamaLoad:init");
    set_last_error("");

    // ---- 参数合法性校正 ----
    // llama.cpp 对非法参数是 throw / GGML_ABORT，而不是返回错误码；跨过 JNI 就会 abort，
    // 在用户看来就是「闪退」。所以这里先钳制到合法区间。
    const int ctx_len = ctxLen < 256 ? 256 : ctxLen;
    int n_batch  = batch > 0 ? batch : 2048;
    int n_ubatch = physicalBatch > 0 ? physicalBatch : 512;
    if (n_ubatch > n_batch) {
        LOGI("llamaLoad: n_ubatch(%d) > n_batch(%d), clamp to n_batch", n_ubatch, n_batch);
        n_ubatch = n_batch;
    }
    if (n_batch > ctx_len) {
        LOGI("llamaLoad: n_batch(%d) > n_ctx(%d), clamp to n_ctx", n_batch, ctx_len);
        n_batch = ctx_len;
        if (n_ubatch > n_batch) n_ubatch = n_batch;
    }

    // 该 .so 里到底有没有可用的 GPU 后端（Vulkan/OpenCL 没编进来时 ggml 会静默忽略层数，
    // 但某些驱动初始化失败会直接抛异常）
    int n_gpu_layers = nGpuLayers;
    if (n_gpu_layers > 0 && !llama_supports_gpu_offload()) {
        LOGI("llamaLoad: backend=%s 但本库未注册 GPU 后端，n_gpu_layers 置 0", backend);
        n_gpu_layers = 0;
    }
    // 1-bit / ternary 量化（Q1_0 等）在 Vulkan 上缺少完整的内核覆盖，
    // 设备驱动会在 prompt eval 阶段直接 SIGSEGV（日志里连异常都没有）。
    // 这类模型强制走 CPU，稳定优先。同时把 g_backend_str 改成 cpu，让下面的设备钉选
    // 走"仅 CPU + no_host"路径，避免零 offload 时权重仍被放进 Vulkan_Host buffer
    // （这正是 565-573 行注释描述、会导致 prompt eval 闪退的场景）。
    bool is_1bit_gpu = is_1bit &&
        (std::string(backend) == "vulkan" || std::string(backend) == "opencl");
    if (is_1bit_gpu) {
        LOGI("llamaLoad: 1-bit/ternary 模型在 GPU 上易触发驱动崩溃，强制走 CPU (ngl=0, device=CPU, no_host)");
        n_gpu_layers = 0;
        g_backend_str = "cpu";
    }

    // ---- 加载前的保守架构判断（只能看文件名）----
    // 真正的 general.architecture 要 load 之后才能读到，但 GPU 层数 / host buffer
    // / repack 这些决策必须在 load 之前定下来，否则模型已经被放到 GPU 上再改就晚了
    // （这正是之前 mamba/rwkv「回退 CPU」只改了日志、实际权重仍在 Vulkan_Host 的原因）。
    std::string low_name = path_str;
    for (auto& c : low_name) c = (char)tolower((unsigned char)c);
    auto name_has = [&low_name](const char* s) {
        return low_name.find(s) != std::string::npos;
    };
    bool name_hybrid = name_has("qwen3.5") || name_has("qwen35") ||
                       name_has("qwen3next") || name_has("qwen3-next") ||
                       name_has("lfm2") || name_has("clef") ||
                       // LFM2.5-8B-A1B 等 MoE 变体：general.architecture = lfm2moe，
                       // 文件名含 lfm2 已能覆盖；这里显式列出便于审阅与将来按子串精确匹配。
                       name_has("lfm2moe") ||
                       // Qwen4-35B-A3B：Gated DeltaNet + QSA 混合注意力，
                       // general.architecture = qwen4exp，与 qwen35 同属 hybrid 家族。
                       name_has("qwen4");
    bool name_non_transformer = name_hybrid || name_has("mamba") ||
                                name_has("rwkv") || name_has("ssm") ||
                                name_has("jamba");
    // 注意：NPU（Hexagon）是 hybrid 模型的官方推荐路径，不能一刀切降级 CPU。
    // 只有 Vulkan/OpenCL/CPU 这些路径才对 hybrid 强制 CPU。
    bool npu_backend = (std::string(backend) == "npu");
    bool npu_hybrid = name_hybrid && npu_backend;
    if (name_non_transformer) {
        if (npu_hybrid) {
            LOGI("llamaLoad: hybrid 模型 + NPU 后端，保留 HTP 卸载");
        } else {
            if (n_gpu_layers > 0) {
                LOGI("llamaLoad: 文件名显示是 non-transformer/hybrid，强制 CPU（ngl -> 0）");
            }
            n_gpu_layers = 0;
            g_backend_str = "cpu";
        }
    }

    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = n_gpu_layers;
    // hybrid / SSM 关掉 repack 额外 buffer：
    // arm64 上 qwen35 系模型 + repack 会在 graph 调度阶段 GGML_ASSERT（上游 issue #30583），
    // 而且这批模型常见的 Q4_K_M 本来也吃不到 repack 收益。
    if (name_non_transformer) {
        mp.use_extra_bufts = false;
    }

    // Hexagon 和 Vulkan 在 ggml 里都注册为 GPU 类型。如果不显式指定设备，
    // llama.cpp 会把所有 GPU 设备都纳入默认列表，模型可能被拆到 NPU 上
    // （或反过来选错设备）。按用户选择的后端强制只用一个设备。
    // 最多 8 个虚拟会话 + 1 个 nullptr 终止符。
    // 之前这里是 [2] 且只取第一个 HTP 设备就 break —— 即使 GGML_HEXAGON_DEVICES
    // 开了多个虚拟会话，llama.cpp 也只会看到 1 个设备，层切分形同虚设，大模型仍
    // 因单个 3.5GB 窗口装不下而回退/失败。现在 NPU 路径收集所有 HTP* 设备，
    // 让多会话真正生效（每个会话独立地址窗口，突破大模型加载上限）。
    static ggml_backend_dev_t s_selected[9] = { nullptr };
    for (auto& d : s_selected) d = nullptr;
    // 多 HTP 会话必须显式均分 tensor_split：否则 llama.cpp 走 all_zero 分支，
    // 按设备 free memory 分配；HTP 虚拟会话常报 0 free，导致 splits 异常、
    // 全部层压到第一个会话 → 单会话 IOVA 耗尽 → fastrpc_mmap failed → SIGABRT。
    // llama_max_devices()=16；未选中的设备保持 0。
    static float s_tensor_split[16] = { 0.0f };
    for (auto& f : s_tensor_split) f = 0.0f;
    const char* want_dev = nullptr;
    if (g_backend_str == "npu")         want_dev = "HTP";
    else if (g_backend_str == "vulkan") want_dev = "Vulkan";
    else if (g_backend_str == "opencl") want_dev = "OpenCL";

    if (want_dev != nullptr) {
        int nsel = 0;
        for (size_t i = 0; i < ggml_backend_dev_count() && nsel < 8; ++i) {
            ggml_backend_dev_t d = ggml_backend_dev_get(i);
            if (d == nullptr) continue;
            ggml_backend_reg_t r = ggml_backend_dev_backend_reg(d);
            const char* reg_name = r ? ggml_backend_reg_name(r) : nullptr;
            const char* dev_name = ggml_backend_dev_name(d);
            if ((reg_name && strstr(reg_name, want_dev)) ||
                (dev_name && strstr(dev_name, want_dev))) {
                s_selected[nsel++] = d;
                // 逐个打印，便于诊断"设置了多会话实际只有 1 个设备"的问题
                if (g_backend_str == "npu") {
                    size_t free_mb = 0, total_mb = 0;
                    ggml_backend_dev_memory(d, &free_mb, &total_mb);
                    LOGI("llamaLoad: HTP device[%d]=%s free=%dMiB total=%dMiB",
                         nsel - 1, dev_name ? dev_name : "?",
                         (int)(free_mb / (1024 * 1024)), (int)(total_mb / (1024 * 1024)));
                }
                // Vulkan/OpenCL 只需一个设备；NPU(HTP) 需收集全部虚拟会话
                if (g_backend_str != "npu") break;
            }
        }
        if (nsel > 0) {
            s_selected[nsel] = nullptr;  // mp.devices 以 nullptr 结尾
            mp.devices = s_selected;
            // 显式均分：让 all_zero=false，splits 直接用我们的比例，
            // 绕开 HTP 会话 free memory=0 导致的错误分层。
            if (g_backend_str == "npu" && nsel > 1) {
                const float share = 1.0f / static_cast<float>(nsel);
                for (int i = 0; i < nsel; ++i) s_tensor_split[i] = share;
                mp.tensor_split = s_tensor_split;
                LOGI("llamaLoad: NPU %d session(s), tensor_split=%.3f each", nsel, share);
            }
            LOGI("llamaLoad: backend=%s -> %d device(s), first=%s (%s)", backend, nsel,
                 ggml_backend_dev_name(s_selected[0]),
                 ggml_backend_dev_description(s_selected[0]));
        } else {
            LOGE("llamaLoad: backend=%s 没有匹配的 %s 设备", backend, want_dev);
            if (g_backend_str == "npu") {
                // 不能再"假装加载成功"：之前会用默认设备（Vulkan/CPU）跑，
                // 界面显示 NPU，实际在别的后端上崩掉。
                set_last_error("HTP 设备未注册：hexagon 后端没有产生 HTP 设备，"
                               "请检查 skel 架构、ADSP_LIBRARY_PATH 与 FastRPC 权限");
                env->ReleaseStringUTFChars(jpath, path);
                env->ReleaseStringUTFChars(jbackend, backend);
                env->ReleaseStringUTFChars(jkvq, kvq);
                return JNI_FALSE;
            }
            // 用户选的后端没有可用设备：退到纯 CPU，避免 llama.cpp 自行挑一个 GPU
            ggml_backend_dev_t fallback_cpu = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
            if (fallback_cpu != nullptr) {
                s_selected[0] = fallback_cpu;
                mp.devices = s_selected;
                mp.no_host = true;
                LOGI("llamaLoad: no %s device, fallback to CPU only", want_dev);
            }
        }
    } else {
        // backend=cpu 时也要显式钉住 CPU 设备，否则 llama.cpp 会把第一个 GPU
        // （Vulkan）当作 host buffer：权重被放进 Vulkan_Host 的显存映射里，
        // CPU 每次矩阵乘都要读 Adreno 驱动分配的内存，prompt eval 时直接闪退。
        // 日志证据：offloaded 0/25 layers，但 Vulkan_Host model buffer = 813MB。
        ggml_backend_dev_t cpu_dev = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
        if (cpu_dev != nullptr) {
            s_selected[0] = cpu_dev;
            mp.devices = s_selected;
            mp.no_host = true;
            LOGI("llamaLoad: backend=cpu -> 仅使用 CPU 设备（禁用 Vulkan host buffer）");
        }
    }

    try {
        g_model = llama_model_load_from_file(path, mp);
    } catch (const std::exception& e) {
        // Vulkan/Metal 设备初始化失败时走这里，之前会直接 abort 掉进程
        set_last_error(std::string("model_load: ") + e.what());
        LOGE("llama_model_load_from_file threw: %s", e.what());
        g_model = nullptr;
    } catch (...) {
        set_last_error("model_load: unknown exception");
        LOGE("llama_model_load_from_file threw unknown exception");
        g_model = nullptr;
    }
    if (!g_model) {
        LOGE("llama_model_load_from_file failed: %s", path);
        // 不能用 goto(后面有 std::string 局部变量,跨 scope 跳转会编译失败)
        env->ReleaseStringUTFChars(jpath, path);
        env->ReleaseStringUTFChars(jbackend, backend);
        env->ReleaseStringUTFChars(jkvq, kvq);
        return JNI_FALSE;
    }

    g_vocab = llama_model_get_vocab(g_model);

    // ============ 架构检测 ============
    // 检测 Mamba/RWKV/SSM 等非 Transformer 架构
    // 这些架构与 Vulkan 后端不兼容(已知 bug),与 FlashAttention 也不兼容
    // 检测到后:
    //   - 若用户请求 Vulkan/OpenCL,自动降级到 CPU
    //   - 强制 forceFa = false(覆盖调用方)
    std::string model_arch = detect_model_arch(g_model);
    // 如果读不到 metadata,降级用文件名启发式
    if (model_arch == "unknown") {
        std::string low_path = path_str;
        for (auto& c : low_path) c = (char)tolower((unsigned char)c);
        if (low_path.find("mamba") != std::string::npos)       model_arch = "mamba";
        else if (low_path.find("rwkv") != std::string::npos)   model_arch = "rwkv";
        // LFM2.5 系列是 hybrid（卷积 + 注意力），不是纯 Mamba。此前误判为 mamba
        // 虽也走 CPU，但会丢失架构语义；改为按实际架构字符串归类。
        else if (low_path.find("lfm2moe") != std::string::npos) model_arch = "lfm2moe";
        else if (low_path.find("lfm") != std::string::npos)     model_arch = "lfm2";
        else if (low_path.find("qwen4") != std::string::npos)  model_arch = "qwen4exp";
        else if (low_path.find("jamba") != std::string::npos)  model_arch = "mamba";
        LOGI("llamaLoad: metadata arch unknown, fallback to filename heuristic: '%s'", model_arch.c_str());
    }
    // Qwen3.5 / Qwen3-Next 这类 hybrid（SSM + full attention）架构：
    // 部分层带 recurrent state，与 GPU 部分卸载混跑时容易在 prompt eval 阶段
    // 直接 SIGSEGV（Adreno 驱动连异常都不给）。稳定优先，统一走 CPU。
    bool is_hybrid_arch = (model_arch == "qwen35" ||
                           model_arch == "qwen35moe" ||
                           model_arch == "qwen3next" ||
                           model_arch == "lfm2" ||
                           model_arch == "lfm2moe" ||   // LFM2.5-8B-A1B 等 MoE 变体
                           model_arch == "qwen4exp" ||  // Qwen4-35B-A3B（Deltanet+QSA hybrid）
                           model_arch == "clef");
    bool is_non_transformer = (model_arch == "mamba" ||
                                model_arch == "rwkv6" ||
                                model_arch == "rwkv" ||
                                model_arch == "ssm" ||
                                model_arch == "jamba" ||
                                model_arch == "gemma2" /* gemma2 也偶有 FA 兼容问题 */ ||
                                is_hybrid_arch);
    g_hybrid_arch = is_hybrid_arch || name_hybrid;
    if (is_non_transformer) {
        LOGI("llamaLoad: detected non-transformer/hybrid arch '%s', FA forced off",
             model_arch.c_str());
    }
    // 文件名没提示、但实际架构是 hybrid/non-transformer：模型此时已经按 GPU 放置了，
    // 必须重新以 CPU 加载，否则会出现「日志说 CPU、权重却在 Vulkan_Host」的崩溃。
    if ((is_non_transformer || is_hybrid_arch) && n_gpu_layers > 0 &&
        !(is_hybrid_arch && npu_backend)) {
        LOGI("llamaLoad: arch '%s' 必须走 CPU，重新加载且不卸载到 GPU", model_arch.c_str());
        llama_model_free(g_model);
        g_model = nullptr;
        g_vocab = nullptr;
        bridge_set_vocab(nullptr);
        n_gpu_layers = 0;
        g_backend_str = "cpu";
        mp.n_gpu_layers = 0;
        mp.use_extra_bufts = false;
        ggml_backend_dev_t reload_cpu = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
        if (reload_cpu != nullptr) {
            s_selected[0] = reload_cpu;
            s_selected[1] = nullptr;
            mp.devices = s_selected;
            mp.no_host = true;
        }
        try {
            g_model = llama_model_load_from_file(path, mp);
        } catch (const std::exception& e) {
            set_last_error(std::string("model_reload: ") + e.what());
            LOGE("llamaLoad: CPU reload threw: %s", e.what());
            g_model = nullptr;
        } catch (...) {
            set_last_error("model_reload: unknown exception");
            g_model = nullptr;
        }
        if (!g_model) {
            // 这里不能用 goto fail：会跨过下面 effectiveFa 的初始化
            env->ReleaseStringUTFChars(jpath, path);
            env->ReleaseStringUTFChars(jbackend, backend);
            env->ReleaseStringUTFChars(jkvq, kvq);
            return JNI_FALSE;
        }
        g_vocab = llama_model_get_vocab(g_model);
        bridge_set_vocab(g_vocab);
    }
    bool effectiveFa = is_non_transformer ? false : forceFa;

    // 若架构是 Mamba/RWKV/SSM/hybrid、或 1-bit 量化，且 backend 是 vulkan/opencl，
    // 强制保持 cpu（is_1bit_gpu 已在前面把 g_backend_str 置 cpu，这里避免被 else 分支覆盖回去）。
    // (在 native 层修改 g_backend_str + 后续逻辑用 cpu 路径)
    bool need_fallback_to_cpu = (is_1bit_gpu || is_non_transformer || is_hybrid_arch) &&
                                 (std::string(backend) == "vulkan" ||
                                  std::string(backend) == "opencl");
    if (need_fallback_to_cpu) {
        LOGI("llamaLoad: arch '%s' incompatible with %s backend, fallback to cpu",
             model_arch.c_str(), backend);
        g_backend_str = "cpu";
    } else {
        g_backend_str = backend;
    }
    bridge_set_vocab(g_vocab);

    {
        llama_context_params cp = llama_context_default_params();
        cp.n_ctx        = ctx_len;
        cp.n_batch      = n_batch;
        cp.n_ubatch     = n_ubatch;
        cp.n_threads    = threads > 0 ? threads : 4;
        cp.n_threads_batch = threads > 0 ? threads : 4;
        // 关键修复: 只在 effectiveFa=true 时启用 FlashAttention
        // LFM2.5 / Mamba / RWKV 等非 Transformer 架构不兼容 FA, 强制开会导致输出问号
        // effectiveFa 在前面由 detect_model_arch + 调用方 forceFa 综合得出
        if (effectiveFa) {
            POCKET_SET_FLASH_ATTN(cp);
        }
        cp.no_perf      = false;

        std::string kvq_str(kvq);
        // llama.cpp v1.0.0 起：量化 V cache 必须先开 FlashAttention，否则
        // llama-context.cpp 直接 throw std::runtime_error → 跨 JNI abort（闪退）。
        // 非 Transformer 架构又不能开 FA，所以这里降级成 f16 而不是硬开 FA。
        if (kvq_str != "f16" && kvq_str != "fp16" && !effectiveFa) {
            LOGI("llamaLoad: kv=%s 需要 FlashAttention，本模型未启用 FA → 降级为 f16",
                 kvq_str.c_str());
            kvq_str = "f16";
        }
        if (kvq_str == "q8_0")       cp.type_k = cp.type_v = GGML_TYPE_Q8_0;
        else if (kvq_str == "q4_0")  cp.type_k = cp.type_v = GGML_TYPE_Q4_0;
        else                         cp.type_k = cp.type_v = GGML_TYPE_F16;
        // 记录真正生效的值（kvq_str 可能刚被降级成 f16）
        {
            std::lock_guard<std::mutex> effLk(g_effective_mtx);
            g_effective_kv = kvq_str;
        }
        g_effective_fa.store(effectiveFa);
        g_effective_threads.store(cp.n_threads);

        try {
            g_ctx = llama_init_from_model(g_model, cp);
        } catch (const std::exception& e) {
            set_last_error(std::string("context_init: ") + e.what());
            LOGE("llama_init_from_model threw: %s", e.what());
            g_ctx = nullptr;
        } catch (...) {
            set_last_error("context_init: unknown exception");
            LOGE("llama_init_from_model threw unknown exception");
            g_ctx = nullptr;
        }
    }
    if (!g_ctx) {
        LOGE("llama_init_from_model failed");
        llama_model_free(g_model); g_model = nullptr;
        g_vocab = nullptr; bridge_set_vocab(nullptr);
        goto fail;
    }

    g_pool.warmup(ctx_len, n_ubatch, n_batch, std::string(kvq));


    ok = true;
    LOGI("loaded via %s, ctx=%d, threads=%d, kv=%s", g_backend_str.c_str(), ctxLen, threads, kvq);
    LOGI("llamaLoad: ready arch=%s backend=%s n_ctx=%d n_batch=%d n_ubatch=%d ngl=%d hybrid=%d",
         model_arch.c_str(), g_backend_str.c_str(), ctx_len, n_batch, n_ubatch, n_gpu_layers,
         g_hybrid_arch ? 1 : 0);

fail:
    env->ReleaseStringUTFChars(jpath, path);
    env->ReleaseStringUTFChars(jbackend, backend);
    env->ReleaseStringUTFChars(jkvq, kvq);
    return ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_aibox_infra_jni_NativeBridge_llamaUnload(JNIEnv*, jclass) {
    // 先置中断标志，再抢锁：否则生成线程会一直持有 g_mutex 跑到 EOG，
    // 切模型时主线程卡住 → ANR（用户同样感知为「闪退」）。
    g_unloading.store(true);
    g_interrupt.store(true);
    std::lock_guard<std::mutex> lk(g_mutex);
    if (g_ctx)   { llama_free(g_ctx); g_ctx = nullptr; }
    if (g_model) { llama_model_free(g_model); g_model = nullptr; }
    g_vocab = nullptr;
    bridge_set_vocab(nullptr);
    g_ctx_used.store(0);
    g_n_past_total = 0;
    g_last_prompt.clear();
    {
        std::lock_guard<std::mutex> effLk(g_effective_mtx);
        g_effective_kv = "unknown";
    }
    g_effective_fa.store(false);
    g_effective_threads.store(0);
    g_pool.releaseAll();
    g_unloading.store(false);
    LOGI("unloaded");
}

extern "C" JNIEXPORT void JNICALL
Java_com_aibox_infra_jni_NativeBridge_llamaSetSampler(
    JNIEnv*, jclass, jfloat temp, jint topK, jfloat topP, jfloat repeat,
    jfloat minP, jint repeatLastN)
{
    bridge_sampler_t s{ temp, topK, topP, repeat, minP, repeatLastN };
    bridge_set_sampler(s);
}

// ---------- 回调辅助 ----------
// 用 Java interface StringCallback（无 generic）替代 Kotlin Function1，
// 因为某些 NDK/ART 版本下 GetMethodID 在 Kotlin Function1.invoke 上失败。
// StringCallback.onValue(String) 的签名固定：'(Ljava/lang/String;)V'
static jclass    g_cb_cls       = nullptr;  // 全局 ref to com.aibox.infra.jni.StringCallback
static jmethodID g_cb_mid       = nullptr;  // StringCallback.onValue methodID

static bool ensure_cb_cache(JNIEnv* env) {
    if (g_cb_cls && g_cb_mid) return true;
    if (!env) return false;
    if (!g_cb_cls) {
        jclass local = env->FindClass("com/aibox/infra/jni/StringCallback");
        if (!local || env->ExceptionCheck()) {
            env->ExceptionClear();
            LOGE("ensure_cb_cache: FindClass(StringCallback) failed");
            return false;
        }
        g_cb_cls = (jclass) env->NewGlobalRef(local);
        env->DeleteLocalRef(local);
    }
    if (!g_cb_mid) {
        g_cb_mid = env->GetMethodID(g_cb_cls, "onValue", "(Ljava/lang/String;)V");
        if (!g_cb_mid || env->ExceptionCheck()) {
            env->ExceptionClear();
            LOGE("ensure_cb_cache: GetMethodID(onValue) failed");
            return false;
        }
    }
    return true;
}

// 安全回调：返回 true 表示成功，false 表示出现 pending exception 或未初始化
static bool call_string_cb(JNIEnv* env, jobject cb, const std::string& s) {
    if (!env || !cb) return false;
    if (!ensure_cb_cache(env)) return false;
    if (env->ExceptionCheck()) env->ExceptionClear();
    jstring js = env->NewStringUTF(s.c_str());
    env->CallVoidMethod(cb, g_cb_mid, js);
    if (env->ExceptionCheck()) {
        env->ExceptionDescribe();
        env->ExceptionClear();
        if (js) env->DeleteLocalRef(js);
        return false;
    }
    if (js) env->DeleteLocalRef(js);
    return true;
}

// ---------- 流式补全（同步执行，由 Kotlin 协程在 Dispatchers.Default 调用） ----------
extern "C" JNIEXPORT void JNICALL
Java_com_aibox_infra_jni_NativeBridge_llamaCompletion(
    JNIEnv* env, jclass, jstring jprompt,
    jobject tokenCb, jobject stopCb)
{
    if (!g_ctx || !g_model || !g_vocab) {
        LOGE("llamaCompletion: no_model");
        call_string_cb(env, stopCb, "no_model");
        return;
    }
    if (!jprompt) {
        LOGE("llamaCompletion: empty_prompt");
        call_string_cb(env, stopCb, "empty_prompt");
        return;
    }

    const char* prompt = env->GetStringUTFChars(jprompt, nullptr);
    if (!prompt) {
        LOGE("llamaCompletion: GetStringUTFChars failed");
        call_string_cb(env, stopCb, "oom");
        return;
    }
    std::string sp(prompt);
    env->ReleaseStringUTFChars(jprompt, prompt);

    // 锁住全局状态，避免 unload 与生成并发（use-after-free → SIGSEGV）
    std::lock_guard<std::mutex> lk(g_mutex);
    // 上面的空指针检查是无锁的快速失败；拿到锁后必须再检查一次，
    // 因为 close() 可能刚好在两次检查之间把 g_ctx 释放掉。
    if (!g_ctx || !g_model || !g_vocab) {
        LOGE("llamaCompletion: model unloaded during start");
        call_string_cb(env, stopCb, "no_model");
        return;
    }
    if (g_unloading.load()) {
        LOGE("llamaCompletion: unloading in progress, abort");
        call_string_cb(env, stopCb, "no_model");
        return;
    }
    LOGI("llamaCompletion: prompt_len=%zu  ctx=%p  n_past_total=%d  last_len=%zu",
         sp.size(), (void*)g_ctx, g_n_past_total, g_last_prompt.size());

    g_interrupt.store(false);


    // 判断是否需要清空 KV cache 重头 eval：
    // 1. 当前 prompt 不是上次 prompt 的前缀扩展（即前缀变化或缩短）
    // 2. 当前 prompt 为空
    // 否则增量 eval：跳过前 g_n_past_total 个 token，只 eval 新增部分。
    bool need_clear = false;
    if (sp.empty()) {
        need_clear = true;
        LOGI("llamaCompletion: empty prompt, clear KV");
    } else if (g_n_past_total == 0) {
        need_clear = false;  // 第一次，无需 clear
    } else if (sp.size() < g_last_prompt.size() ||
               sp.compare(0, g_last_prompt.size(), g_last_prompt) != 0) {
        // 前缀不匹配（比如用户改了 system prompt 或清空了对话），重置
        need_clear = true;
        LOGI("llamaCompletion: prompt prefix changed, clear KV (last_len=%zu new_len=%zu)",
             g_last_prompt.size(), sp.size());
    } else {
        LOGI("llamaCompletion: incremental eval (skip %d tokens, eval %zu new tokens)",
             g_n_past_total, sp.size() - g_last_prompt.size());
    }

    if (need_clear) {
        llama_memory_t mem = llama_get_memory(g_ctx);
        if (mem) llama_memory_clear(mem, true);
        g_n_past_total = 0;
        g_ctx_used.store(0);
    }
    g_last_prompt = sp;

    // tokenize 整个 prompt
    std::vector<llama_token> tokens;
    {
        int32_t n = llama_tokenize(g_vocab, sp.c_str(), (int32_t)sp.size(),
                                   nullptr, 0, true, true);
        if (n < 0) n = -n;
        tokens.resize((size_t)n);
        int32_t actual = llama_tokenize(g_vocab, sp.c_str(), (int32_t)sp.size(),
                                        tokens.data(), n, true, true);
        if (actual < 0) actual = -actual;
        tokens.resize((size_t)actual);
    }
    LOGI("llamaCompletion: total_tokens=%zu  skip=%d  eval=%zu",
         tokens.size(), g_n_past_total, (size_t)(tokens.size() > (size_t)g_n_past_total ? tokens.size() - g_n_past_total : 0));
    if (tokens.empty()) {
        call_string_cb(env, stopCb, "empty_tokens");
        return;
    }

    const int maxCtx = (int)llama_n_ctx(g_ctx);
    if ((int)tokens.size() > maxCtx - 4) {
        tokens.erase(tokens.begin(), tokens.end() - (maxCtx - 4));
        // 截断后 KV cache 中的 token 和新 prompt 不再匹配，必须清空
        llama_memory_t mem = llama_get_memory(g_ctx);
        if (mem) llama_memory_clear(mem, true);
        g_n_past_total = 0;
        g_ctx_used.store(0);
        LOGI("llamaCompletion: prompt truncated, KV cleared");
    }

    std::string stop_reason = "stop";
    bool stopped = false;
    int n_past = g_n_past_total;  // 从上次结束的位置开始

    // 1. prompt 阶段：只 eval 新增的 token（跳过前 g_n_past_total 个）
    LOGI("llamaCompletion: prompt eval begin, skip %d tokens", g_n_past_total);
    for (size_t i = (size_t)g_n_past_total; i < tokens.size(); i += 256) {
        if (g_interrupt.load()) { stop_reason = "interrupted"; stopped = true; break; }
        int n = std::min((int)256, (int)(tokens.size() - i));
        llama_batch batch = llama_batch_get_one(&tokens[i], n);
        int rc = -1;
        try {
            rc = llama_decode(g_ctx, batch);
        } catch (const std::exception& e) {
            // Vulkan 设备/显存异常会以 C++ 异常形式抛出，跨 JNI 就是 abort（闪退）
            set_last_error(std::string("decode: ") + e.what());
            LOGE("llamaCompletion: prompt decode threw: %s", e.what());
        } catch (...) {
            set_last_error("decode: unknown exception");
            LOGE("llamaCompletion: prompt decode threw unknown exception");
        }
        if (rc != 0) {
            LOGE("llamaCompletion: prompt decode failed rc=%d at i=%zu", rc, i);
            stop_reason = "decode_failed"; stopped = true; break;
        }
        n_past += n;
        g_ctx_used.store(n_past);
    }
    g_n_past_total = n_past;
    LOGI("llamaCompletion: prompt eval done, n_past=%d", n_past);

    // 2. generation 阶段
    if (!stopped) {
        llama_sampler* s = bridge_build_sampler();
        char piece_buf[256];
        int gen_count = 0;
        LOGI("llamaCompletion: generation begin (max 2048 tokens)");
        for (int i = 0; i < 2048; i++) {
            if (g_interrupt.load()) { stop_reason = "interrupted"; break; }
            llama_token id = llama_sampler_sample(s, g_ctx, -1);
            if (llama_vocab_is_eog(g_vocab, id)) { stop_reason = "stop"; LOGI("llamaCompletion: EOG at i=%d", i); break; }

            int r = llama_token_to_piece(g_vocab, id, piece_buf, sizeof(piece_buf), 0, true);
            std::string piece(r > 0 ? piece_buf : "", r > 0 ? (size_t)r : 0);
            if (!call_string_cb(env, tokenCb, piece)) {
                LOGE("llamaCompletion: token callback failed at i=%d", i);
                stop_reason = "callback_error"; break;
            }
            gen_count++;

            llama_batch batch = llama_batch_get_one(&id, 1);
            int rc = 0;
            try {
                rc = llama_decode(g_ctx, batch);
            } catch (const std::exception& e) {
                set_last_error(std::string("decode: ") + e.what());
                LOGE("llamaCompletion: gen decode threw: %s", e.what());
                rc = -1;
            } catch (...) {
                set_last_error("decode: unknown exception");
                LOGE("llamaCompletion: gen decode threw unknown exception");
                rc = -1;
            }
            if (rc != 0) {
                LOGE("llamaCompletion: gen decode failed at i=%d", i);
                stop_reason = "decode_failed"; break;
            }
            n_past++;
            g_n_past_total = n_past;
            g_ctx_used.store(n_past);
            if (n_past >= maxCtx - 1) { stop_reason = "length"; break; }
        }
        LOGI("llamaCompletion: generation done, generated=%d reason=%s", gen_count, stop_reason.c_str());
        llama_sampler_free(s);
    }

    // 最终回调 stop
    LOGI("llamaCompletion: calling stop_cb reason=%s", stop_reason.c_str());
    call_string_cb(env, stopCb, stop_reason);
}

// ---------- chat template 版补全 ----------
// 把 messages 数组用模型内置 chat template 格式化，然后走相同的增量 eval + 生成流程
extern "C" JNIEXPORT void JNICALL
Java_com_aibox_infra_jni_NativeBridge_llamaCompletionChat(
    JNIEnv* env, jclass,
    jobjectArray jMessages, jboolean jThinkingMode,
    jobject tokenCb, jobject stopCb)
{
    if (!g_ctx || !g_model || !g_vocab) {
        LOGE("llamaCompletionChat: no_model");
        call_string_cb(env, stopCb, "no_model");
        return;
    }
    if (!jMessages) {
        call_string_cb(env, stopCb, "empty_messages");
        return;
    }

    // 1. 把 jMessages (Array<ChatMsg>) 拆成 std::vector<llama_chat_message>
    jsize n_msg = env->GetArrayLength(jMessages);
    if (n_msg <= 0) {
        call_string_cb(env, stopCb, "empty_messages");
        return;
    }

    // 找 ChatMsg class 的 role / content 字段
    jclass msgCls = env->FindClass("com/aibox/infra/jni/NativeBridge$ChatMsg");
    if (!msgCls || env->ExceptionCheck()) {
        env->ExceptionClear();
        LOGE("llamaCompletionChat: cannot find ChatMsg class");
        call_string_cb(env, stopCb, "no_chatmsg_class");
        return;
    }
    jfieldID roleFid = env->GetFieldID(msgCls, "role", "Ljava/lang/String;");
    jfieldID contentFid = env->GetFieldID(msgCls, "content", "Ljava/lang/String;");
    if (!roleFid || !contentFid) {
        env->ExceptionClear();
        LOGE("llamaCompletionChat: cannot find ChatMsg.role/content");
        env->DeleteLocalRef(msgCls);
        call_string_cb(env, stopCb, "no_chatmsg_fields");
        return;
    }

    std::vector<llama_chat_message> chat;
    chat.reserve(n_msg);
    // 持久化 string 内容到 std::string，chat[i].role/content 指向 .c_str()
    std::vector<std::pair<std::string, std::string>> strings;
    strings.reserve(n_msg);

    bool thinkingMode = (jThinkingMode == JNI_TRUE);

    for (jsize i = 0; i < n_msg; i++) {
        jobject msg = env->GetObjectArrayElement(jMessages, i);
        if (!msg) continue;
        jstring jrole = (jstring) env->GetObjectField(msg, roleFid);
        jstring jcontent = (jstring) env->GetObjectField(msg, contentFid);
        std::string role = "user";
        std::string content;
        if (jrole) {
            const char* r = env->GetStringUTFChars(jrole, nullptr);
            if (r) { role = r; env->ReleaseStringUTFChars(jrole, r); }
        }
        if (jcontent) {
            const char* c = env->GetStringUTFChars(jcontent, nullptr);
            if (c) { content = c; env->ReleaseStringUTFChars(jcontent, c); }
        }

        // 不再往 system message 里塞 /think：Qwen3 等模板只识别 user turn 里的标志，
        // 且系统提示词为空时会被整条跳过。统一在下面追加到最后一条 user message。
        strings.emplace_back(std::move(role), std::move(content));
        if (jrole) env->DeleteLocalRef(jrole);
        if (jcontent) env->DeleteLocalRef(jcontent);
        env->DeleteLocalRef(msg);
    }
    env->DeleteLocalRef(msgCls);

    // 2. 拿模型内置 chat template（同时用它判断是否支持思考开关）
    const char* tmpl = llama_model_chat_template(g_model, nullptr);

    // 只有模板本身带思考逻辑（Qwen3 / Qwen3.5 的 enable_thinking、<think>）时才做硬开关。
    // LFM / Llama / Bonsai 等没有思考模式的模型，预填 </think> 只会污染 prompt。
    const bool template_supports_thinking =
        tmpl && (strstr(tmpl, "no_think") != nullptr ||
                 strstr(tmpl, "enable_thinking") != nullptr ||
                 strstr(tmpl, "think") != nullptr);

    // 关闭思考时不往用户消息里塞 /no_think（Qwen3.5 会把它当普通文本，而且不生效），
    // 改成在 assistant 起始后预填 </think>（等价于 enable_thinking=false 的硬开关）。
    for (auto& p : strings) {
        chat.push_back({p.first.c_str(), p.second.c_str()});
    }
    LOGI("llamaCompletionChat: n_msg=%zu  thinking=%d template_think=%d",
         chat.size(), thinkingMode ? 1 : 0, template_supports_thinking ? 1 : 0);

    if (!tmpl) {
        LOGE("llamaCompletionChat: model has no chat template, fallback to llamaCompletion");
        // 拼简化 prompt
        std::string sp;
        for (auto& p : strings) {
            sp += p.first + ": " + p.second + "\n";
        }
        sp += "Assistant: ";
        // 走原有逻辑（用 sp 作为 prompt）
        // 这里简化：直接调 call_string_cb 报错，让 Kotlin 侧用旧路径
        call_string_cb(env, stopCb, "no_chat_template");
        return;
    }

    // 3. 用 llama_chat_apply_template 格式化 prompt
    std::vector<char> buf(8192);
    int32_t needed = llama_chat_apply_template(tmpl, chat.data(), chat.size(),
                                                /*add_ass=*/true,
                                                buf.data(), (int32_t)buf.size());
    if (needed < 0) {
        LOGE("llamaCompletionChat: apply template failed");
        call_string_cb(env, stopCb, "template_failed");
        return;
    }
    if (needed > (int32_t)buf.size()) {
        buf.resize(needed + 1);
        needed = llama_chat_apply_template(tmpl, chat.data(), chat.size(),
                                            true, buf.data(), (int32_t)buf.size());
        if (needed < 0) {
            LOGE("llamaCompletionChat: apply template (retry) failed");
            call_string_cb(env, stopCb, "template_failed");
            return;
        }
    }
    std::string sp(buf.data(), needed);

    // 思考关：assistant 起始后预填一个“空思考块”，等价于 enable_thinking=false。
    // 只写 </think> 时部分模型会把它当普通文本继续“思考”，必须给成完整空块。
    // （llama_chat_apply_template 不走 Jinja，无法传 enable_thinking，只能用预填实现硬开关）
    if (!thinkingMode && template_supports_thinking) {
        const std::string tail = sp.size() > 32 ? sp.substr(sp.size() - 32) : sp;
        const bool already_closed = tail.find("</think>") != std::string::npos ||
                                    tail.find("<|/think|>") != std::string::npos;
        if (!already_closed) {
            if (!sp.empty() && sp.back() != '\n') sp += "\n";
            sp += "<think>\n\n</think>\n\n";
            LOGI("llamaCompletionChat: thinking off, prefilled empty think block");
        }
    }
    LOGI("llamaCompletionChat: formatted prompt_len=%zu", sp.size());

    // 4. 锁 + 增量 eval + 生成（复用 llamaCompletion 逻辑）
    std::lock_guard<std::mutex> lk(g_mutex);
    // 与 llamaCompletion 相同的二次检查：tokenize 期间模型可能已被 close()
    if (!g_ctx || !g_model || !g_vocab) {
        LOGE("llamaCompletionChat: model unloaded during start");
        call_string_cb(env, stopCb, "no_model");
        return;
    }
    if (g_unloading.load()) {
        LOGE("llamaCompletionChat: unloading in progress, abort");
        call_string_cb(env, stopCb, "no_model");
        return;
    }
    g_interrupt.store(false);

    // 增量 eval 判断
    bool need_clear = false;
    if (sp.empty()) {
        need_clear = true;
    } else if (g_n_past_total == 0) {
        need_clear = false;
    } else if (sp.size() < g_last_prompt.size() ||
               sp.compare(0, g_last_prompt.size(), g_last_prompt) != 0) {
        need_clear = true;
        LOGI("llamaCompletionChat: prompt prefix changed, clear KV");
    }
    if (need_clear) {
        llama_memory_t mem = llama_get_memory(g_ctx);
        if (mem) llama_memory_clear(mem, true);
        g_n_past_total = 0;
        g_ctx_used.store(0);
    }
    g_last_prompt = sp;

    // tokenize
    // 模板可能已经自带 BOS（Llama3 的 <|begin_of_text|>、ChatML 的 <|im_start|>、
    // Gemma 的 <bos> 等），这时再让 tokenizer 加一次就会重复起始符，部分模型
    // 会因此复读或答非所问；只有模板没带起始标记时才按模型默认补。
    const bool prompt_has_bos =
        sp.rfind("<s>", 0) == 0 ||
        sp.rfind("<bos>", 0) == 0 ||
        sp.rfind("<|begin_of_text|>", 0) == 0 ||
        sp.rfind("<|startoftext|>", 0) == 0 ||
        sp.rfind("<|im_start|>", 0) == 0 ||
        sp.rfind("<|start_header_id|>", 0) == 0 ||
        sp.rfind("<|start|>", 0) == 0;
    const bool add_special = !prompt_has_bos;
    LOGI("llamaCompletionChat: prompt_has_bos=%d add_special=%d",
         prompt_has_bos ? 1 : 0, add_special ? 1 : 0);
    std::vector<llama_token> tokens;
    {
        int32_t n = llama_tokenize(g_vocab, sp.c_str(), (int32_t)sp.size(),
                                   nullptr, 0, add_special, true);
        if (n < 0) n = -n;
        tokens.resize((size_t)n);
        int32_t actual = llama_tokenize(g_vocab, sp.c_str(), (int32_t)sp.size(),
                                        tokens.data(), n, add_special, true);
        if (actual < 0) actual = -actual;
        tokens.resize((size_t)actual);
    }
    LOGI("llamaCompletionChat: tokens=%zu skip=%d eval=%zu arch_backend=%s",
         tokens.size(), g_n_past_total,
         (size_t)(tokens.size() > (size_t)g_n_past_total ? tokens.size() - g_n_past_total : 0),
         g_backend_str.c_str());
    if (tokens.empty()) {
        call_string_cb(env, stopCb, "empty_tokens");
        return;
    }

    const int maxCtx = (int)llama_n_ctx(g_ctx);
    if ((int)tokens.size() > maxCtx - 4) {
        tokens.erase(tokens.begin(), tokens.end() - (maxCtx - 4));
        llama_memory_t mem = llama_get_memory(g_ctx);
        if (mem) llama_memory_clear(mem, true);
        g_n_past_total = 0;
        g_ctx_used.store(0);
    }

    std::string stop_reason = "stop";
    bool stopped = false;
    int n_past = g_n_past_total;

    // prompt eval
    // hybrid(SSM) 模型用更小的 prefill 分块：这类架构的 recurrent state
    // 在大 ubatch 下更容易触发驱动/内核问题，宁可慢一点也要稳。
    const int prompt_chunk = g_hybrid_arch ? 64 : 256;
    LOGI("llamaCompletionChat: prompt chunk=%d hybrid=%d", prompt_chunk, g_hybrid_arch ? 1 : 0);
    for (size_t i = (size_t)g_n_past_total; i < tokens.size(); i += prompt_chunk) {
        if (g_interrupt.load()) { stop_reason = "interrupted"; stopped = true; break; }
        int n = std::min(prompt_chunk, (int)(tokens.size() - i));
        // 分块日志：native 崩溃时能看出是在第几块、第几个 token 挂掉的
        LOGI("llamaCompletionChat: prompt eval chunk i=%zu/%zu n=%d n_past=%d",
             i, tokens.size(), n, n_past);
        llama_batch batch = llama_batch_get_one(&tokens[i], n);
        int rc = llama_decode(g_ctx, batch);
        if (rc != 0) {
            LOGE("llamaCompletionChat: prompt decode failed rc=%d at i=%zu", rc, i);
            stop_reason = "decode_failed"; stopped = true; break;
        }
        n_past += n;
        g_ctx_used.store(n_past);
        LOGI("llamaCompletionChat: chunk done n_past=%d", n_past);
    }
    g_n_past_total = n_past;
    LOGI("llamaCompletionChat: prompt eval done, n_past=%d", n_past);

    // generation
    if (!stopped) {
        // 只统计“本次生成”：prefill 的 n_eval 会把 t/s 拉高，UI 上看到的
        // 就不是真实出字速度了。生成结束后由外部读取 llama_perf_context。
        llama_perf_context_reset(g_ctx);
        llama_sampler* s = bridge_build_sampler();
        char piece_buf[256];
        int gen_count = 0;
        std::vector<llama_token> recent;
        recent.reserve(64);
        for (int i = 0; i < 2048; i++) {
            if (g_interrupt.load()) { stop_reason = "interrupted"; break; }
            llama_token id = llama_sampler_sample(s, g_ctx, -1);
            if (llama_vocab_is_eog(g_vocab, id)) { stop_reason = "stop"; break; }

            // 退化复读检测：连续 8 个 token 原样重复 3 次即判定为循环。
            // 比字符串级检测更早、更省，也不会被空格 / 标点变化绕过。
            recent.push_back(id);
            if (recent.size() > 24) recent.erase(recent.begin());
            if (recent.size() == 24) {
                bool repeated = true;
                for (int k = 0; k < 8; k++) {
                    if (recent[8 + k] != recent[k] || recent[16 + k] != recent[k]) {
                        repeated = false;
                        break;
                    }
                }
                if (repeated) { stop_reason = "repetition"; break; }
            }

            int r = llama_token_to_piece(g_vocab, id, piece_buf, sizeof(piece_buf), 0, true);
            std::string piece(r > 0 ? piece_buf : "", r > 0 ? (size_t)r : 0);

            // 部分模型的结束符没有被 vocab 标成 EOG（或模板把结束符当文本输出），
            // 做一层字符串兜底：命中就截断并结束，避免 <|im_end|> 泄漏到气泡里。
            size_t cut = std::string::npos;
            for (const char* eog : {"<|im_end|>", "<|endoftext|>", "<|eot_id|>", "<|eom_id|>"}) {
                size_t p = piece.find(eog);
                if (p != std::string::npos && (cut == std::string::npos || p < cut)) cut = p;
            }
            if (cut != std::string::npos) {
                if (cut > 0) call_string_cb(env, tokenCb, piece.substr(0, cut));
                stop_reason = "stop";
                break;
            }

            if (!call_string_cb(env, tokenCb, piece)) {
                stop_reason = "callback_error"; break;
            }
            gen_count++;

            llama_batch batch = llama_batch_get_one(&id, 1);
            if (llama_decode(g_ctx, batch) != 0) {
                stop_reason = "decode_failed"; break;
            }
            n_past++;
            g_n_past_total = n_past;
            g_ctx_used.store(n_past);
            if (n_past >= maxCtx - 1) { stop_reason = "length"; break; }
        }
        LOGI("llamaCompletionChat: generation done, generated=%d reason=%s", gen_count, stop_reason.c_str());
        llama_sampler_free(s);
    }

    call_string_cb(env, stopCb, stop_reason);
}

extern "C" JNIEXPORT void JNICALL
Java_com_aibox_infra_jni_NativeBridge_llamaInterrupt(JNIEnv*, jclass) {
    g_interrupt.store(true);
}

// ---------- 状态 ----------
extern "C" JNIEXPORT jstring JNICALL
Java_com_aibox_infra_jni_NativeBridge_llamaEffectiveKv(JNIEnv* env, jclass) {
    std::string kv;
    {
        std::lock_guard<std::mutex> lk(g_effective_mtx);
        kv = g_effective_kv;
    }
    return env->NewStringUTF(kv.c_str());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_aibox_infra_jni_NativeBridge_llamaEffectiveFlashAttn(JNIEnv*, jclass) {
    return g_effective_fa.load() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_aibox_infra_jni_NativeBridge_llamaEffectiveThreads(JNIEnv*, jclass) {
    return (jint)g_effective_threads.load();
}

extern "C" JNIEXPORT jfloat JNICALL
Java_com_aibox_infra_jni_NativeBridge_llamaTokensPerSecond(JNIEnv*, jclass) {
    if (!g_ctx) return 0.f;
    auto pd = llama_perf_context(g_ctx);
    if (pd.t_eval_ms <= 0.0 || pd.n_eval <= 0) return 0.f;
    return (jfloat)(pd.n_eval / (pd.t_eval_ms / 1000.0));
}

extern "C" JNIEXPORT jint JNICALL
Java_com_aibox_infra_jni_NativeBridge_llamaContextUsed(JNIEnv*, jclass) {
    return (jint)g_ctx_used.load();
}

extern "C" JNIEXPORT jint JNICALL
Java_com_aibox_infra_jni_NativeBridge_llamaContextMax(JNIEnv*, jclass) {
    if (!g_ctx) return 0;
    return (jint)llama_n_ctx(g_ctx);
}

// ---------- 内存池 ----------
extern "C" JNIEXPORT void JNICALL
Java_com_aibox_infra_jni_NativeBridge_memoryPoolWarmup(JNIEnv*, jclass, jlong kv, jlong comp) {
    g_pool.warmup_bytes(kv, comp);
}

extern "C" JNIEXPORT void JNICALL
Java_com_aibox_infra_jni_NativeBridge_memoryPoolRelease(JNIEnv*, jclass) {
    g_pool.releaseAll();
}

extern "C" JNIEXPORT void JNICALL
Java_com_aibox_infra_jni_NativeBridge_memoryPoolShrinkIdle(JNIEnv*, jclass, jlong idleMs, jint keep) {
    g_pool.shrink_idle(idleMs, keep);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_aibox_infra_jni_NativeBridge_memoryPoolPeakMb(JNIEnv*, jclass) {
    return (jlong)g_pool.peak_mb();
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_aibox_infra_jni_NativeBridge_borrowDirectBuffer(JNIEnv* env, jclass, jint size) {
    return g_pool.borrow_direct(env, size);
}

extern "C" JNIEXPORT void JNICALL
Java_com_aibox_infra_jni_NativeBridge_returnDirectBuffer(JNIEnv* env, jclass, jobject buf) {
    g_pool.return_direct(env, buf);
}

// ---------- 热感知 ----------
extern "C" JNIEXPORT jint JNICALL
Java_com_aibox_infra_jni_NativeBridge_thermalPercent(JNIEnv*, jclass) {
    return (jint)bridge_read_thermal_percent();
}

// ---------- native log callback ----------
// native_log() 直接调 NativeBridge.onNativeLog(level, tag, msg) 静态方法，
// 不再需要 JNI setNativeLogCallback 接口（Kotlin 端通过 setLogHandler 注册 handler）。

// ---------- JNI_OnLoad ----------
JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    g_vm = vm;
    // ggml/llama 的日志走统一通道，hexagon 初始化失败的原因才能进到用户日志里
    ggml_log_set(ggml_log_forward, nullptr);
    llama_log_set(ggml_log_forward, nullptr);
    JNIEnv* env = nullptr;
    if (vm->GetEnv((void**)&env, JNI_VERSION_1_6) != JNI_OK) return JNI_VERSION_1_6;
    // 在主线程 ClassLoader 上下文预缓存 StringCallback.onValue（后续 completion 回调用）
    // 这里调 ensure_cb_cache 在主线程做 FindClass，避免运行时在 Dispatchers.Default
    // 线程上 FindClass 失败（虽然项目类一般能找到，但保险起见）。
    ensure_cb_cache(env);
    // 缓存 NativeBridge.onNativeLog 静态方法用于 native_log 回调
    jclass local = env->FindClass("com/aibox/infra/jni/NativeBridge");
    if (local && !env->ExceptionCheck()) {
        g_log_cls = (jclass) env->NewGlobalRef(local);
        env->DeleteLocalRef(local);
        g_on_native_log_mid = env->GetStaticMethodID(g_log_cls, "onNativeLog",
            "(ILjava/lang/String;Ljava/lang/String;)V");
        if (!g_on_native_log_mid || env->ExceptionCheck()) {
            env->ExceptionClear();
            LOGE("JNI_OnLoad: cannot find NativeBridge.onNativeLog");
            g_on_native_log_mid = nullptr;
        }
    } else {
        env->ExceptionClear();
        LOGE("JNI_OnLoad: cannot find NativeBridge class");
    }
    LOGI("JNI_OnLoad: cb_cache=%s  log_mid=%p",
         ensure_cb_cache(env) ? "ok" : "FAIL",
         (void*)g_on_native_log_mid);
    // hexagon registry 可能在任何 JNI 调用之前被 ggml 静态初始化，一旦固化，
    // 之后 setenv 全部无效。在 native 库最早入口（log callback 已就绪、
    // npuAvailable/llamaLoad 之前）就写好 env，保证多会话 + MBUF=,256M 在首次注册时生效。
    // v12 恢复多会话：单会话 3GiB IOVA 装不下 4.5GiB 模型（v11 日志实证）。
    apply_hexagon_session_env();
    return JNI_VERSION_1_6;
}
