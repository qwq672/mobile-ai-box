// native_bridge.cpp —— JNI 入口，桥接 llama.cpp 与 Java 侧 NativeBridge
//
// 设计要点（内存优化 + 稳定性）：
// 1. 权重加载按 MoE 策略分流：超内存/省内存走 mmap 零拷贝（专家不复制进匿名页），
//    内存充裕可走 RAM repack 提速；MoE 支持专家留 CPU + 非专家上 NPU/Vulkan 混合卸载。
// 2. CPU 后端采用 GGML_BACKEND_DL 多指令集变体，按 ggml_backend_score() 动态选最优库；
//    KV cache 量化通过 context_params.type_k/type_v 设置，无 FA 时 Q8_0_K + F16_V。
// 3. completion 在当前线程同步跑（CpuBackend 已经在 Dispatchers.Default 中调用），
//    不再 detach 新线程 —— 避免跨线程 FindClass 找不到 Kotlin 类的 native crash。
// 4. token 回调路径：缓存 Function1.invoke jmethodID 到全局 ref；
//    每次回调 ExceptionCheck + DeleteLocalRef 返回值，避免 local ref table 溢出。
// 5. 全程加锁保护 g_model/g_ctx，避免 unload 与生成并发 use-after-free。
// 6. 编译期兼容：v0.4.1 用 flash_attn_type + llama_memory_clear。

#include <jni.h>
#include <android/log.h>
#include <dirent.h>
#include <dlfcn.h>
#include <unistd.h>
#include <sys/stat.h>
#include <algorithm>
#include <chrono>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>
#include <map>
#include <memory>
#include <mutex>
#include <atomic>
#include <exception>

#include "llama.h"
#include "ggml.h"
#include "ggml-backend.h"
#include "gguf.h"
#if defined(AIBOX_MTMD)
#include "mtmd.h"
#include "mtmd-helper.h"
#endif
#if defined(POCKET_NPU)
#include "ggml-hexagon.h"
#endif
#include "memory_pool.h"
#include "bridge.h"
#include "aibox_jinja.h"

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

    // 性能：INFO/DEBUG 只写 logcat，不再通过 JNI 回调进 Kotlin LogSystem 写文件。
    // 旧实现每次 INFO 日志都跨 JNI 创建字符串并触发磁盘写入，prefill 分块热循环里
    // 每块两次回调，实测会造成明显停顿。WARN/ERROR 才转发给 Kotlin 落盘。
    if (priority >= ANDROID_LOG_WARN && g_vm) {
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
#define LOGW(...) native_log(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

// 把 ggml / llama 的日志也接进 LogSystem，方便用户日志里直接看到
// hexagon 后端初始化失败的原因（libcdsprpc、skel、unsigned PD 等）。
static void ggml_log_forward(enum ggml_log_level level, const char* text, void* /*user_data*/) {
    if (!text) return;
    // 直接丢弃 DEBUG（含 Hexagon 每 op 调试信息）与无价值 INFO，避免日志本身拖慢 prefill/decode。
    if (level == GGML_LOG_LEVEL_DEBUG || level == GGML_LOG_LEVEL_NONE) return;
    if (level == GGML_LOG_LEVEL_INFO) {
        // 只把 hexagon 初始化和关键错误信息写 logcat，不转发 Kotlin 文件日志
        if (strstr(text, "ggml-hex") != nullptr || strstr(text, "error") != nullptr) {
            __android_log_print(ANDROID_LOG_INFO, "AIBox-ggml", "%s", text);
        }
        return;
    }
    int prio = (level == GGML_LOG_LEVEL_ERROR) ? ANDROID_LOG_ERROR : ANDROID_LOG_WARN;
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
// 精确记录当前 KV/recurrent cache 中实际已 decode 的 token 序列（位置严格为 0..size-1）。
// 每次只有 llama_decode 成功返回 0 才追加，失败/中断则清空内存并清空本数组，
// 保证任意退出点 g_kv_tokens 都与上下文内存状态完全一致（不依赖字符串前缀猜测）。
static std::vector<llama_token> g_kv_tokens;
// 多模态路径专用 KV 位置镜像：索引即绝对位置 pos（0..pos-1）。
// 文本/生成 token 存 token id；图片位置存 (图片哈希 + 位置) 编码，用于跨轮精确 LCP 复用。
// 与 g_kv_tokens 互斥维护：多模态路径运行时清空 g_kv_tokens，纯文本路径运行时清空本数组。
static std::vector<uint64_t> g_mm_pos_keys;
static jlong g_kv_session_id = -1; // 当前 KV/位置镜像归属的会话 id（跨会话禁止复用）
// 本地工具协议模式：开启后 <tool_call> 未闭合段使用无重复惩罚采样，并在 </tool_call> 完成后立即收尾。
static std::atomic<bool> g_tool_mode{false};
// 本地工具协议家族：0=QWEN/ChatML, 1=LLAMA3, 2=MISTRAL, 3=GENERIC
static std::atomic<int> g_tool_style{0};
static int compute_tool_style(llama_model* m, const std::string& arch) {
    const char* t = llama_model_chat_template(m, nullptr);
    std::string tmpl = t ? t : "";
    std::string a = arch; for (auto& ch : a) ch = (char)tolower(ch);
    if (a.find("qwen") != std::string::npos || tmpl.find("<|im_start|>") != std::string::npos) return 0;
    if (tmpl.find("<|start_header_id|>") != std::string::npos) return 1;
    if (tmpl.find("[AVAILABLE_TOOLS]") != std::string::npos) return 2;
    if (tmpl.find("[INST]") != std::string::npos) return 3;
    return 3;
}
static int g_n_ubatch_cfg = 512;
static std::atomic<int> g_max_gen_tokens{8192};
static std::atomic<float> g_prefill_tps{0.0f};
static std::string g_effective_moe_mode = "none";

// 精确完成统计（基准测试专用）：全部来自 native 实际 token 数与计时，
// 不依赖上层按文本 chunk 估算。每次 completion 结束时原子替换。
struct CompletionStats {
    size_t prompt_tokens = 0;
    size_t reused_tokens = 0;
    int prefill_new = 0;
    double prefill_ms = 0.0;
    float prefill_tps = 0.0f;
    int gen_tokens = 0;
    double decode_ms = 0.0;
    float decode_tps = 0.0f;
    std::string stop_reason = "none";
    std::string backend = "unknown";
    std::string kv = "unknown";
    bool fa = false;
    int n_ubatch = 0;
    int n_ctx = 0;
    int64_t finished_ms = 0;
};
static CompletionStats g_last_stats;
static std::mutex g_stats_mtx;

// 自建大核线程池（非 OpenMP）。g_tp_fns 通过已加载 CPU 后端 reg 的 get_proc_address 取得，
// 避免 GGML_BACKEND_DL 模式下直接链接 MODULE 库里的符号。
using TpNewFn = struct ggml_threadpool * (*)(struct ggml_threadpool_params *);
using TpFreeFn = void (*)(struct ggml_threadpool *);
static TpFreeFn g_tp_free_fn = nullptr;
static struct ggml_threadpool * g_tp_gen = nullptr;
static struct ggml_threadpool * g_tp_batch = nullptr;
static std::vector<int> g_perf_cores; // 性能核 cpu 编号（相对最高频 >= 0.8 的核）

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
// HTP 性能档位：performance / balanced / powersave / auto
static std::string g_hex_power_mode = "performance";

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

    // 真实下发 HTP 电源/性能档位（ggml-hexagon.cpp 读取 GGML_HEXAGON_POWER_MODE 字符串）。
    // 旧实现只在 Kotlin 层削减 batch 大小，DSP 本身一直跑默认 burst 或低档位。
    if (g_hex_power_mode == "performance") {
        // v270102：performance 对齐上游默认的 DCVS "burst" 而非 sustained_high_performance。
        // burst 给瞬时峰值频率（预填充爆发更快），负载间隙由 DCVS 快速降档；
        // sustained_high_performance 会把 DSP 长时间锁在持续高频角，空档期也在发热耗电，能耗比更差。
        setenv("GGML_HEXAGON_POWER_MODE", "burst", 1);
    } else if (g_hex_power_mode == "balanced") {
        setenv("GGML_HEXAGON_POWER_MODE", "balanced", 1);
    } else if (g_hex_power_mode == "powersave") {
        setenv("GGML_HEXAGON_POWER_MODE", "high_power_saver", 1);
    } else {
        unsetenv("GGML_HEXAGON_POWER_MODE");
    }
    // OPPOLL=0：host CPU 用阻塞等待而非自旋轮询 FastRPC 完成。
    // 对 MoE 混合推理尤其关键：HTP 算非专家层时若 CPU 自旋轮询，会和 CPU 跑的专家矩阵乘抢核，
    // 既慢又费电发热。统一设为 0（多会话下旧代码曾强制 OPPOLL=1）。
    setenv("GGML_HEXAGON_OPPOLL", "0", 1);
    // 队列与批次参数（host 侧软件参数，不改数值精度、不抬功耗）：
    // OPBATCH 2048 -> 4096：预填充大 ubatch 下减少图切分与 FastRPC 提交次数，降低 host 往返与唤醒开销。
    // OPQUEUE 8 -> 16：加深未决批次队列，让 host 提交与 DSP 执行更充分重叠，减少 host 空等功耗。
    // 其余关键性能开关上游默认已开，保持跟随上游而不 pin 死：OPFUSION=1、OPLOWER=1、RT_REPACK=1、
    // FA_SPLIT=1（head-split + team-split）、GDN_SELECT=2（HMX->HVX）、MM_SELECT=3、FA_SELECT=3、MM_FWHT=1。
    setenv("GGML_HEXAGON_OPBATCH", "4096", 1);
    setenv("GGML_HEXAGON_OPQUEUE", "16", 1);

    // v12：恢复多会话（v11 的强制单会话已撤销——那是基于误判 v10 日志的错误决定）。
    // v10 那次 backend=vulkan 是 UI 手动选了 Vulkan 触发 hybrid 保护，与 ndev=3 无关。
    bool enable = (g_hex_session_mode == "auto" || g_hex_session_mode == "manual");
    int n = g_hex_session_count < 1 ? 1 : (g_hex_session_count > 8 ? 8 : g_hex_session_count);
    if (!enable || n <= 1) {
        unsetenv("GGML_HEXAGON_DEVICES");
        unsetenv("GGML_HEXAGON_NDEV");
        setenv("GGML_HEXAGON_OPPOLL", "0", 1);
        LOGI("apply_hexagon_session_env: v12 MBUF=,256M HOSTBUF=0 DMA64=0, single-session (mode=%s)",
             g_hex_session_mode.c_str());
        return;
    }
    std::string devices = "HTP0:0";
    for (int i = 1; i < n; ++i) devices += ",HTP0:" + std::to_string(i);
    setenv("GGML_HEXAGON_DEVICES", devices.c_str(), 1);
    setenv("GGML_HEXAGON_OPPOLL", "0", 1);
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

// 按 ggml_backend_score() 挑选当前 CPU 支持的最高指令集变体库（libggml-cpu-android_*.so）。
// 必须在 llama_backend_init() 之前调用：reg_count()>0 后 llama_backend_init 就不会再去
// 错误的默认目录（可执行文件目录 / cwd）扫描后端。
static ggml_backend_reg_t ensure_cpu_backend_loaded() {
    if (ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU) != nullptr) {
        ggml_backend_dev_t d = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
        return ggml_backend_dev_backend_reg(d);
    }
    if (g_native_lib_dir.empty()) {
        // 兜底：通过已加载的 libggml.so 路径反推 nativeLibraryDir，防止未先调 setBackendSearchPath
        Dl_info info{};
        if (dladdr(reinterpret_cast<void*>(&ggml_backend_load), &info) && info.dli_fname) {
            std::string p = info.dli_fname;
            size_t slash = p.rfind('/');
            if (slash != std::string::npos && slash > 0) {
                g_native_lib_dir = p.substr(0, slash);
                LOGI("ensure_cpu_backend: inferred native_lib_dir=%s", g_native_lib_dir.c_str());
            }
        }
    }
    ggml_backend_reg_t best_reg = nullptr;
    int best_score = 0;
    std::string best_path;

    if (!g_native_lib_dir.empty()) {
        DIR* dir = opendir(g_native_lib_dir.c_str());
        if (dir) {
            struct dirent* ent = nullptr;
            while ((ent = readdir(dir)) != nullptr) {
                const char* fn = ent->d_name;
                if (strncmp(fn, "libggml-cpu-", 12) != 0) continue;
                size_t len = strlen(fn);
                if (len < 4 || strcmp(fn + len - 3, ".so") != 0) continue;
                std::string path = g_native_lib_dir + "/" + fn;
                // 先只 dlopen 取 score 再 dlclose，不注册非最优变体（避免把低分 CPU backend 留在 registry）
                void* h = dlopen(path.c_str(), RTLD_NOW | RTLD_LOCAL);
                if (!h) {
                    LOGE("ensure_cpu_backend: dlopen score failed for %s: %s", fn, dlerror());
                    continue;
                }
                typedef int (*ScoreFn)();
                ScoreFn sfn = reinterpret_cast<ScoreFn>(dlsym(h, "ggml_backend_score"));
                int score = sfn ? sfn() : 0;
                dlclose(h);
                LOGI("ensure_cpu_backend: variant %s score=%d", fn, score);
                if (score > best_score) {
                    best_score = score;
                    best_path = path;
                }
            }
            closedir(dir);
        }
    }
    if (!best_path.empty()) {
        best_reg = ggml_backend_load(best_path.c_str());
        LOGI("ensure_cpu_backend: selected %s -> reg=%p score=%d", best_path.c_str(), (void*)best_reg, best_score);
    }
    if (!best_reg) {
        best_reg = load_backend_lib("cpu");
    }
    return best_reg;
}

// 读取 /proc/meminfo（MB）
static uint64_t read_meminfo_mb(const char* key) {
    FILE* f = fopen("/proc/meminfo", "r");
    if (!f) return 0;
    char line[256];
    size_t key_len = strlen(key);
    uint64_t val_mb = 0;
    while (fgets(line, sizeof(line), f)) {
        if (strncmp(line, key, key_len) == 0 && line[key_len] == ':') {
            unsigned long long kb = 0;
            if (sscanf(line + key_len + 1, "%llu", &kb) == 1) val_mb = (uint64_t)(kb / 1024ULL);
            break;
        }
    }
    fclose(f);
    return val_mb;
}

// 找出 SoC 性能核（cpuinfo_max_freq >= 全局最大频率的 80%），并返回性能核数量。
// 避免把 1.8GHz+ 的 A520 能效核误判成大核。
static std::vector<int> detect_perf_cores() {
    long ncpu = sysconf(_SC_NPROCESSORS_ONLN);
    if (ncpu < 1) ncpu = 4;
    if (ncpu > 64) ncpu = 64;
    long freqs[64] = {0};
    long max_f = 0;
    for (int i = 0; i < ncpu; ++i) {
        char p[128];
        snprintf(p, sizeof(p), "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", i);
        FILE* f = fopen(p, "r");
        if (!f) {
            snprintf(p, sizeof(p), "/sys/devices/system/cpu/cpu%d/cpufreq/scaling_max_freq", i);
            f = fopen(p, "r");
        }
        if (f) {
            if (fscanf(f, "%ld", &freqs[i]) != 1) freqs[i] = 0;
            fclose(f);
        }
        if (freqs[i] > max_f) max_f = freqs[i];
    }
    std::vector<int> perf;
    if (max_f > 0) {
        const long thresh = (max_f * 8) / 10;
        for (int i = 0; i < ncpu; ++i) {
            if (freqs[i] >= thresh) perf.push_back(i);
        }
    }
    if (perf.empty()) {
        for (int i = 0; i < std::min<long>(ncpu, 8); ++i) perf.push_back(i);
    }
    return perf;
}

static bool ensure_perf_cores_detected() {
    if (!g_perf_cores.empty()) return true;
    g_perf_cores = detect_perf_cores();
    return !g_perf_cores.empty();
}

// 释放当前线程池（必须在 llama_free(g_ctx) / detach 之后调用）。
static void release_threadpools() {
    if (g_tp_free_fn) {
        if (g_tp_gen)   { g_tp_free_fn(g_tp_gen);   g_tp_gen = nullptr; }
        if (g_tp_batch) { g_tp_free_fn(g_tp_batch); g_tp_batch = nullptr; }
    } else {
        g_tp_gen = nullptr;
        g_tp_batch = nullptr;
    }
}

#if defined(AIBOX_MTMD)
// libmtmd 视觉/音频投影器上下文。依赖 g_model，必须在释放模型前释放。
static mtmd_context* g_mtmd = nullptr;

// 视觉塔输出 embedding 缓存：键 = 解码后 RGB 像素哈希（存为 bitmap id，贯穿 mtmd chunk id）。
// 命中时跳过视觉塔，直接把缓存 embd 交给 mtmd_helper_decode_image_chunk 灌入 KV。
// 缓存官方编码批次 mtmd_batch 与独立拷贝的 chunk：
// 解码统一走 mtmd_helper_decode_batch_chunk（内部 mtmd_batch_transfer_output 支持 host/device tensor
// 与 deepstack state，绝不像裸 float* 那样在设备输出或宽行布局下失效/错位）。
struct MmEmbdEntry {
    mtmd_batch* mb = nullptr;
    mtmd_input_chunk* chunk = nullptr;
    size_t nbytes = 0;
    size_t n_tokens = 0;
    uint64_t last_used_ms = 0;
};
static std::map<std::string, MmEmbdEntry> g_mm_embd_cache; // std::map 节点地址稳定，存取指针安全
static size_t g_mm_embd_bytes = 0;
static constexpr size_t MM_EMBD_CACHE_MAX_BYTES = 256ULL * 1024 * 1024; // 256MB 容量上限（LRU 淘汰）

static void clear_mm_embd_cache() {
    for (auto& kv : g_mm_embd_cache) {
        if (kv.second.mb) mtmd_batch_free(kv.second.mb);
        if (kv.second.chunk) mtmd_input_chunk_free(kv.second.chunk);
    }
    g_mm_embd_cache.clear();
    g_mm_embd_bytes = 0;
}

static void release_mtmd() {
    // 必须先释放依赖 g_mtmd 的缓存 batch，再释放 g_mtmd 本体，避免析构访问悬空 ctx
    clear_mm_embd_cache();
    if (g_mtmd) {
        mtmd_free(g_mtmd);
        g_mtmd = nullptr;
    }
}
#endif

static void cleanup_context_threadpools_and_model() {
#if defined(AIBOX_MTMD)
    release_mtmd();
#endif
    if (g_ctx) {
        llama_detach_threadpool(g_ctx);
        llama_free(g_ctx);
        g_ctx = nullptr;
    }
    release_threadpools();
    if (g_model) {
        llama_model_free(g_model);
        g_model = nullptr;
    }
    g_vocab = nullptr;
    bridge_set_vocab(nullptr);
    g_kv_tokens.clear();
    g_mm_pos_keys.clear();
    g_ctx_used.store(0);
    g_kv_session_id = -1;
}

// 基于 CPU 后端 proc_address 创建并挂载大核线程池。
static void attach_big_core_threadpools(llama_context* ctx, ggml_backend_reg_t cpu_reg,
                                        int n_gen, int n_batch) {
    if (!ctx || !cpu_reg) return;
    TpNewFn tp_new = reinterpret_cast<TpNewFn>(
        ggml_backend_reg_get_proc_address(cpu_reg, "ggml_threadpool_new"));
    TpFreeFn tp_free = reinterpret_cast<TpFreeFn>(
        ggml_backend_reg_get_proc_address(cpu_reg, "ggml_threadpool_free"));
    if (!tp_new || !tp_free) {
        LOGI("attach_big_core_threadpools: proc_address missing, fallback to llama default pool");
        return;
    }
    ensure_perf_cores_detected();
    const int n_big = (int)g_perf_cores.size();
    if (n_gen <= 0) n_gen = std::min(n_big, 4);
    n_gen = std::max(1, std::min(n_gen, n_big));
    if (n_batch <= 0) n_batch = n_big;
    n_batch = std::max(1, std::min(n_batch, std::min(n_big, 16)));

    auto make_pool = [&](int nthreads) -> struct ggml_threadpool* {
        struct ggml_threadpool_params tpp;
        ggml_threadpool_params_init(&tpp, nthreads);
        memset(tpp.cpumask, 0, sizeof(tpp.cpumask));
        for (int i = 0; i < nthreads && i < GGML_MAX_N_THREADS; ++i) {
            int cpu = g_perf_cores[i % n_big];
            if (cpu >= 0 && cpu < GGML_MAX_N_THREADS) tpp.cpumask[cpu] = true;
        }
        tpp.n_threads = nthreads;
        tpp.strict_cpu = true; // 严格按掩码绑定性能核，不迁移到小核
        tpp.poll = 20;         // 短自旋后即休眠，兼顾延迟与能耗（NPU 混合时不空转抢电）
        return tp_new(&tpp);
    };
    g_tp_free_fn = tp_free;
    g_tp_gen = make_pool(n_gen);
    g_tp_batch = make_pool(n_batch);
    if (g_tp_gen) {
        llama_attach_threadpool(ctx, g_tp_gen, g_tp_batch ? g_tp_batch : g_tp_gen);
        LOGI("attach_big_core_threadpools: attached gen=%d batch=%d big_cores=%d",
             n_gen, n_batch, n_big);
    }
}

// 加载前直接读 GGUF 元数据（不需要先创建 llama_model），用于精确识别 MoE 与架构。
struct GgufMeta {
    std::string arch;
    uint32_t n_expert = 0;
    uint32_t n_layer = 0;
};

static GgufMeta read_gguf_meta(const char* path) {
    GgufMeta m;
    if (!path) return m;
    struct ggml_context* cctx = nullptr;
    struct gguf_init_params gp = { true, &cctx };
    gguf_context* g = gguf_init_from_file(path, gp);
    if (!g) {
        if (cctx) ggml_free(cctx);
        return m;
    }
    int64_t ka = gguf_find_key(g, "general.architecture");
    if (ka >= 0 && gguf_get_kv_type(g, ka) == GGUF_TYPE_STRING) {
        const char* s = gguf_get_val_str(g, ka);
        if (s) m.arch = s;
    }
    if (!m.arch.empty()) {
        std::string ek = m.arch + ".expert_count";
        int64_t ke = gguf_find_key(g, ek.c_str());
        if (ke >= 0 && gguf_get_kv_type(g, ke) == GGUF_TYPE_UINT32) {
            m.n_expert = gguf_get_val_u32(g, ke);
        }
        std::string lk = m.arch + ".block_count";
        int64_t kl = gguf_find_key(g, lk.c_str());
        if (kl >= 0 && gguf_get_kv_type(g, kl) == GGUF_TYPE_UINT32) {
            m.n_layer = gguf_get_val_u32(g, kl);
        }
    }
    gguf_free(g);
    if (cctx) ggml_free(cctx);
    return m;
}

// CPU abort callback：llama_decode 在 CPU 算子间轮询它，用户停止或卸载时立即中断。
static bool llama_abort_cb(void*) {
    return g_interrupt.load(std::memory_order_relaxed) || g_unloading.load(std::memory_order_relaxed);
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
    // GGML_BACKEND_DL=ON 时 ggml_backend_hexagon_reg 不在主库链接符号里，必须走
    // load_backend_lib("hexagon") -> ggml_backend_load() 动态加载并内部注册。
#if defined(GGML_BACKEND_DL)
    if (!htp_device_present()) {
        apply_hexagon_session_env();
        load_backend_lib("hexagon");
    }
    return htp_device_present();
#else
    apply_hexagon_session_env();
    ggml_backend_reg_t reg = ggml_backend_hexagon_reg();
    LOGI("retry_hexagon_registration: reg=%p", (void*) reg);
    if (!reg) return false;
    ggml_backend_register(reg);
    return htp_device_present();
#endif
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

static bool fastrpc_node_present() {
    static const char* kFastRpcNodes[] = {
        "/dev/fastrpc-cdsp",
        "/dev/fastrpc-cdsp-secure",
        "/dev/fastrpc-sdsp",
        "/dev/fastrpc-adsp",
        "/dev/adsprpc-smd",
        "/dev/adsprpc-smd-secure",
    };
    for (const char* node : kFastRpcNodes) {
        if (access(node, F_OK) == 0) return true;
    }
    return false;
}

// 轻量探测：只查 FastRPC 节点，绝不加载 hexagon backend。
// ggml-hexagon 在首次加载时读取 GGML_HEXAGON_DEVICES/NDEV 并永久固化 HTP 设备列表；
// 设置页启动探测若提前触发加载，就会把默认 3 会话固化下来，导致之后按模型体积
// 计算的会话数完全失效（所有模型 NPU 加载失败 → 静默回退 GPU）。
extern "C" JNIEXPORT jboolean JNICALL
Java_com_aibox_infra_jni_NativeBridge_fastRpcAvailable(JNIEnv*, jclass) {
#if defined(POCKET_NPU)
    return fastrpc_node_present() ? JNI_TRUE : JNI_FALSE;
#else
    return JNI_FALSE;
#endif
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_aibox_infra_jni_NativeBridge_npuAvailable(JNIEnv*, jclass) {
#if defined(POCKET_NPU)
    ensure_cpu_backend_loaded();
    // FastRPC 节点存在只是必要条件；真正的判据是 ggml 里有没有注册出 HTP 设备。
    // 之前只看 /dev 节点，导致「NPU 可用」但实际回退到 Vulkan/CPU，最后在推理时崩溃。
    if (!fastrpc_node_present()) {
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
    // 尽早加载最优 CPU 指令集变体，避免后续 llama_backend_init() 触发默认路径盲扫
    ensure_cpu_backend_loaded();
    llama_backend_init();
}

extern "C" JNIEXPORT void JNICALL
Java_com_aibox_infra_jni_NativeBridge_setHexagonPowerMode(JNIEnv* env, jclass, jstring jmode) {
    std::string mode = "performance";
    if (jmode) {
        const char* s = env->GetStringUTFChars(jmode, nullptr);
        if (s) { mode = s; env->ReleaseStringUTFChars(jmode, s); }
    }
    if (mode != "performance" && mode != "balanced" && mode != "powersave" && mode != "auto") {
        mode = "performance";
    }
    g_hex_power_mode = mode;
    apply_hexagon_session_env();
    LOGI("setHexagonPowerMode: %s (若 hexagon 已加载则下次加载后端前生效)", mode.c_str());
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
static bool is_gdn_hybrid_arch_name(const std::string& a) {
    return a == "qwen35" || a == "qwen35moe" || a == "qwen3next" ||
           a == "qwen4exp" || a == "qwen3_5" || a == "qwen3_5moe";
}
static bool is_lfm2_arch_name(const std::string& a) {
    return a == "lfm2" || a == "lfm2moe" || a == "lfm2_moe";
}
static bool is_other_ssm_arch_name(const std::string& a) {
    return a == "mamba" || a == "mamba2" || a.rfind("rwkv", 0) == 0 ||
           a == "ssm" || a == "jamba";
}

// 专家张量正则：匹配 gate/up/down_exps（含 gate_up_exps 与 *_ch_exps）。
// 用 static 数组保证字符串指针常驻（llama_model_load 期间只保存指针）。
static llama_model_tensor_buft_override s_moe_cpu_overrides[2] = {
    { "\\.ffn_(up|down|gate|gate_up)_(ch|)exps", nullptr },
    { nullptr, nullptr }
};

extern "C" JNIEXPORT jboolean JNICALL
Java_com_aibox_infra_jni_NativeBridge_llamaLoad(
    JNIEnv* env, jclass, jstring jpath, jstring jbackend,
    jint nGpuLayers, jint threads,
    jint physicalBatch, jint batch,
    jint ctxLen, jstring jkvq,
    jboolean jforceFa, jstring jmoePolicy,
    jint jmoeCacheMb, jfloat jmoeCacheCpuShare)
{
    if (!jpath || !jbackend || !jkvq) {
        LOGE("llamaLoad: null string argument");
        return JNI_FALSE;
    }
    auto read_jstr = [&](jstring js) -> std::string {
        if (!js) return "";
        const char* c = env->GetStringUTFChars(js, nullptr);
        if (!c) return "";
        std::string out(c);
        env->ReleaseStringUTFChars(js, c);
        return out;
    };
    const std::string sp_path = read_jstr(jpath);
    const std::string s_backend_req = read_jstr(jbackend);
    const std::string s_kvq_req = read_jstr(jkvq);
    const std::string s_moe_policy = jmoePolicy ? read_jstr(jmoePolicy) : "auto";
    const int moe_cache_mb = jmoeCacheMb < 0 ? 0 : (int)jmoeCacheMb;
    const float moe_cache_cpu_share = std::max(0.0f, std::min(1.0f, (float)jmoeCacheCpuShare));
    if (sp_path.empty() || s_backend_req.empty()) {
        set_last_error("llamaLoad: empty path or backend");
        return JNI_FALSE;
    }

    const bool forceFa = (jforceFa == JNI_TRUE);
    std::lock_guard<std::mutex> lk(g_mutex);
    set_last_error("");

    // 检测 1-bit / ternary 模型
    std::string path_str = sp_path;
    std::string low_name = path_str;
    for (auto& c : low_name) c = (char)tolower((unsigned char)c);
    auto name_has = [&low_name](const char* s) { return low_name.find(s) != std::string::npos; };
    bool is_1bit = name_has("bonsai") || name_has("q1_0") || name_has("ternary");

    g_interrupt.store(false);
    g_unloading.store(false);
    cleanup_context_threadpools_and_model();
    set_last_error("");

    // 1) 先加载 CPU 最优指令集变体，保证 reg_count > 0 后再调 llama_backend_init()
    ggml_backend_reg_t cpu_reg = ensure_cpu_backend_loaded();
    ggml_backend_dev_t cpu_dev = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);

    // 2) 按请求后端显式加载对应动态后端库
    std::string g_backend = s_backend_req;
    if (g_backend == "npu" && !htp_device_present()) {
        apply_hexagon_session_env();
        if (!retry_hexagon_registration()) load_backend_lib("hexagon");
    } else if (g_backend == "vulkan" && !device_present("Vulkan")) {
        load_backend_lib("vulkan");
    } else if (g_backend == "opencl" && !device_present("OpenCL")) {
        load_backend_lib("opencl");
    }
    llama_backend_init();
    dump_backends("llamaLoad:init");

    // 3) GGUF 元数据预读（精确 arch / expert_count，不依赖文件名猜测）
    GgufMeta meta = read_gguf_meta(path_str.c_str());
    std::string arch = meta.arch;
    for (auto& c : arch) c = (char)tolower((unsigned char)c);
    if (arch.empty()) {
        if (name_has("qwen3.5") || name_has("qwen35")) arch = "qwen35";
        else if (name_has("qwen4")) arch = "qwen4exp";
        else if (name_has("lfm2moe")) arch = "lfm2moe";
        else if (name_has("lfm2") || name_has("lfm")) arch = "lfm2";
        else if (name_has("mamba")) arch = "mamba";
        else if (name_has("rwkv")) arch = "rwkv";
    }
    const uint32_t n_expert_meta = meta.n_expert;
    const bool is_moe = (n_expert_meta > 0) || name_has("moe");
    const bool is_gdn = is_gdn_hybrid_arch_name(arch);
    const bool is_lfm2 = is_lfm2_arch_name(arch);
    const bool is_ssm_other = is_other_ssm_arch_name(arch);
    // LFM2 / LFM2MOE 也是 hybrid（shortconv + 周期 attention），FA 关闭、前缀缓存只走纯追加
    const bool is_hybrid_all = is_gdn || is_lfm2 ||
        (name_has("qwen3.5") || name_has("qwen35") || name_has("qwen4")) || name_has("clef");
    g_hybrid_arch = is_hybrid_all;
    const bool is_non_transformer_fa_block = is_hybrid_all || is_ssm_other ||
        (arch == "gemma2");

    // 4) 参数合法性校正
    const int ctx_len = ctxLen < 256 ? 256 : (int)ctxLen;
    int n_batch = batch > 0 ? (int)batch : 2048;
    int n_ubatch = physicalBatch > 0 ? (int)physicalBatch : 512;
    if (n_ubatch > n_batch) n_ubatch = n_batch;
    if (n_batch > ctx_len) n_batch = ctx_len;
    if (n_ubatch > n_batch) n_ubatch = n_batch;
    g_n_ubatch_cfg = n_ubatch;

    ensure_perf_cores_detected();
    const int n_big = std::max(1, (int)g_perf_cores.size());
    int n_threads_gen = threads > 0 ? (int)threads : std::min(n_big, 4);
    n_threads_gen = std::max(1, std::min(n_threads_gen, 16));
    int n_threads_batch = std::max(n_threads_gen, std::min(n_big, 16));

    // 5) GPU/NPU 层数与架构护栏
    int n_gpu_layers = (g_backend == "cpu") ? 0 : (int)nGpuLayers;
    if (n_gpu_layers > 0 && !llama_supports_gpu_offload()) {
        LOGI("llamaLoad: backend=%s 但未检测到 GPU/NPU offload 设备，ngl -> 0", g_backend.c_str());
        n_gpu_layers = 0;
    }
    bool gpu_fallback_cpu = false;
    if (is_1bit && g_backend != "cpu" && g_backend != "npu") {
        LOGI("llamaLoad: 1-bit/ternary 在 Vulkan/OpenCL 上易崩驱动，强制 CPU");
        n_gpu_layers = 0;
        g_backend = "cpu";
        gpu_fallback_cpu = true;
    }
    // GDN（qwen35/qwen3next/qwen4exp）与 Mamba/RWKV 在 Vulkan/OpenCL 上不稳定 -> CPU；
    // NPU（HTP）保留卸载；LFM2/LFM2MOE 允许 Vulkan 卸载非专家层（支持 SSM_CONV + MUL_MAT_ID）。
    if (is_gdn || is_ssm_other) {
        if (g_backend == "vulkan" || g_backend == "opencl") {
            LOGI("llamaLoad: GDN/SSM arch '%s' on %s forced to CPU", arch.c_str(), g_backend.c_str());
            n_gpu_layers = 0;
            g_backend = "cpu";
            gpu_fallback_cpu = true;
        } else if (is_ssm_other && g_backend == "npu") {
            LOGI("llamaLoad: pure SSM arch '%s' on NPU forced to CPU", arch.c_str());
            n_gpu_layers = 0;
            g_backend = "cpu";
            gpu_fallback_cpu = true;
        }
    }

    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = n_gpu_layers;
    mp.split_mode = LLAMA_SPLIT_MODE_LAYER; // moe_cache 不支持 TENSOR split

    // 设备钉选：CPU 或 GPU/NPU
    static ggml_backend_dev_t s_selected[9] = { nullptr };
    for (auto& d : s_selected) d = nullptr;
    static float s_tensor_split[16] = { 0.0f };
    for (auto& f : s_tensor_split) f = 0.0f;

    auto pin_cpu_device = [&]() {
        for (auto& d : s_selected) d = nullptr;
        if (cpu_dev) {
            s_selected[0] = cpu_dev;
            mp.devices = s_selected;
        } else {
            mp.devices = nullptr;
        }
        mp.n_gpu_layers = 0;
        mp.no_host = true;
        n_gpu_layers = 0;
        g_backend = "cpu";
    };

    if (g_backend == "cpu") {
        pin_cpu_device();
    } else {
        const char* want_dev = g_backend == "npu" ? "HTP" : (g_backend == "vulkan" ? "Vulkan" : "OpenCL");
        int nsel = 0;
        for (size_t i = 0; i < ggml_backend_dev_count() && nsel < 8; ++i) {
            ggml_backend_dev_t d = ggml_backend_dev_get(i);
            if (!d) continue;
            ggml_backend_reg_t r = ggml_backend_dev_backend_reg(d);
            const char* rn = r ? ggml_backend_reg_name(r) : nullptr;
            const char* dn = ggml_backend_dev_name(d);
            if ((rn && strstr(rn, want_dev)) || (dn && strstr(dn, want_dev))) {
                s_selected[nsel++] = d;
                if (g_backend == "npu") {
                    size_t fmb = 0, tmb = 0;
                    ggml_backend_dev_memory(d, &fmb, &tmb);
                    LOGI("llamaLoad: HTP[%d]=%s free=%lluMiB total=%lluMiB", nsel - 1,
                         dn ? dn : "?", (unsigned long long)(fmb >> 20), (unsigned long long)(tmb >> 20));
                }
                if (g_backend != "npu") break;
            }
        }
        if (nsel > 0) {
            s_selected[nsel] = nullptr;
            mp.devices = s_selected;
            mp.no_host = false;
            if (g_backend == "npu" && nsel > 1) {
                const float share = 1.0f / (float)nsel;
                for (int i = 0; i < nsel; ++i) s_tensor_split[i] = share;
                mp.tensor_split = s_tensor_split;
            }
        } else {
            LOGE("llamaLoad: 没有匹配的 %s 设备", want_dev);
            if (g_backend == "npu") {
                set_last_error("HTP 设备未注册：请检查 skel 架构、ADSP_LIBRARY_PATH 与 FastRPC 权限");
                return JNI_FALSE;
            }
            pin_cpu_device();
            gpu_fallback_cpu = true;
        }
    }

    // 6) MoE 专项策略：纯内存 repack / 纯 mmap 流式 / NPU或Vulkan非专家 + CPU mmap 专家
    // 预估内存：只有纯内存（load_mode=NONE 打包进 malloc）才真正把专家全部变为不可回收匿名页。
    struct stat stf;
    uint64_t file_mb = (stat(path_str.c_str(), &stf) == 0 && stf.st_size > 0)
                       ? (uint64_t)(stf.st_size / (1024LL * 1024LL)) : 0;
    uint64_t avail_mb = read_meminfo_mb("MemAvailable");
    uint64_t total_mb = read_meminfo_mb("MemTotal");
    const uint64_t overhead_mb = std::max<uint64_t>(1200, (uint64_t)(ctx_len / 3));
    const bool fits_ram_comfortably =
        (file_mb > 0) && (avail_mb > 0) &&
        (file_mb + overhead_mb <= (avail_mb * 78ULL) / 100ULL) &&
        (total_mb == 0 || file_mb <= (total_mb * 60ULL) / 100ULL);

    std::string moe_mode = "none";
    bool moe_use_host_experts = false;
    // MoE 关闭 lazy 张量读取，确保专家 override 与 mmap buffer_from_host_ptr 生效
    if (is_moe) mp.lazy_mode = LLAMA_LAZY_MODE_OFF;

    const bool accel_active = (g_backend == "npu" || g_backend == "vulkan" || g_backend == "opencl") && n_gpu_layers != 0;
    bool do_hybrid_moe = false;
    bool do_ram_moe = false;

    if (is_moe) {
        if (s_moe_policy == "hybrid") {
            do_hybrid_moe = accel_active;
        } else if (s_moe_policy == "ram") {
            do_ram_moe = fits_ram_comfortably && g_backend == "cpu";
        } else if (s_moe_policy == "mmap") {
            do_hybrid_moe = accel_active; // mmap 在加速器上 = 专家仍走 CPU mmap 零拷贝
        } else {
            // auto：加速器可用且已卸载层 -> 非专家上加速器 + 专家 CPU mmap；纯 CPU 则按容量选 RAM repack 或 mmap 流式
            if (accel_active) {
                do_hybrid_moe = true;
            } else if (g_backend == "cpu" && fits_ram_comfortably) {
                do_ram_moe = true;
            }
        }
    }

    if (is_moe && do_hybrid_moe && accel_active) {
        s_moe_cpu_overrides[0].buft = ggml_backend_cpu_buffer_type();
        mp.tensor_buft_overrides = s_moe_cpu_overrides;
        mp.load_mode = LLAMA_LOAD_MODE_MMAP;
        mp.use_extra_bufts = false; // 关键：不打包进 malloc，专家零拷贝驻留文件 mmap
        mp.lazy_mode = LLAMA_LAZY_MODE_OFF;
        moe_use_host_experts = true;
        moe_mode = g_backend == "npu" ? "hybrid-npu-experts_mmap" : "hybrid-vulkan-experts_mmap";
        LOGI("llamaLoad: MoE hybrid mode -> non-expert on %s (ngl=%d), experts on CPU zero-copy mmap",
             g_backend.c_str(), n_gpu_layers);
    } else if (is_moe && do_ram_moe && g_backend == "cpu") {
        pin_cpu_device();
        mp.load_mode = LLAMA_LOAD_MODE_NONE; // 不走 mmap，权重读入 repack/CPU 缓冲，避免 mmap 页缓存双占
        mp.use_extra_bufts = !is_gdn;        // 开启 i8mm/dotprod repack 打包内核（MUL_MAT_ID 原生支持）
        mp.lazy_mode = LLAMA_LAZY_MODE_OFF;
        moe_mode = "cpu-ram-repack";
        LOGI("llamaLoad: MoE RAM fit (file=%lluMB avail=%lluMB total=%lluMB) -> LOAD_MODE_NONE + repack",
             (unsigned long long)file_mb, (unsigned long long)avail_mb, (unsigned long long)total_mb);
    } else if (is_moe) {
        // 超内存 / 内存偏紧 / 显式 mmap：纯 CPU mmap 零拷贝按需换页（若原在 GPU 非专家也统一走纯 mmap CPU 或保留非专家 GPU）
        if (s_moe_policy == "ram" && !fits_ram_comfortably) {
            LOGI("llamaLoad: MoE policy=ram 但当前可用内存不足以安全全量常驻，自动退回 mmap 流式保护内存");
        }
        if (g_backend == "cpu") {
            pin_cpu_device();
        }
        mp.load_mode = LLAMA_LOAD_MODE_MMAP;
        mp.use_extra_bufts = false; // 保持纯 mmap，不额外 malloc 复制专家
        mp.lazy_mode = LLAMA_LAZY_MODE_OFF;
        moe_mode = (g_backend == "cpu") ? "cpu-mmap-stream" : ("hybrid-" + g_backend + "-experts_mmap");
        if (g_backend != "cpu") {
            // 加速器路径但没走 do_hybrid_moe（例如 policy=mmap 的非加速器分支）：专家也钉到 CPU mmap
            s_moe_cpu_overrides[0].buft = ggml_backend_cpu_buffer_type();
            mp.tensor_buft_overrides = s_moe_cpu_overrides;
            mp.use_extra_bufts = false;
            moe_use_host_experts = true;
        }
        LOGI("llamaLoad: MoE mmap streaming mode (%s), file=%lluMB avail=%lluMB",
             moe_mode.c_str(), (unsigned long long)file_mb, (unsigned long long)avail_mb);
    } else {
        // 非 MoE：CPU 保持默认 mmap 零拷贝，非 GDN 架构开启 per-tensor repack 提速
        mp.load_mode = LLAMA_LOAD_MODE_AUTO;
        mp.use_extra_bufts = (g_backend == "cpu") ? (!is_gdn && !is_ssm_other) : mp.use_extra_bufts;
        if (mp.no_host && g_backend != "cpu") mp.no_host = false;
        (void)gpu_fallback_cpu;
    }

    // 模型加载（可带一次去覆盖重试，防特殊设备/布局不兼容）
    auto try_load_model = [&]() -> llama_model* {
        try {
            return llama_model_load_from_file(path_str.c_str(), mp);
        } catch (const std::exception& e) {
            set_last_error(std::string("model_load: ") + e.what());
            LOGE("llama_model_load_from_file threw: %s", e.what());
            return nullptr;
        } catch (...) {
            set_last_error("model_load: unknown exception");
            LOGE("llama_model_load_from_file threw unknown exception");
            return nullptr;
        }
    };

    g_model = try_load_model();
    if (!g_model && mp.tensor_buft_overrides != nullptr) {
        LOGE("llamaLoad: 带专家 CPU override 加载失败，去除 override 重试");
        mp.tensor_buft_overrides = nullptr;
        mp.use_extra_bufts = false;
        moe_use_host_experts = false;
        if (g_model) { llama_model_free(g_model); g_model = nullptr; }
        g_model = try_load_model();
    }
    if (!g_model && moe_mode == "cpu-ram-repack") {
        LOGE("llamaLoad: RAM repack 加载失败，退回纯 mmap 流式");
        mp.load_mode = LLAMA_LOAD_MODE_MMAP;
        mp.use_extra_bufts = false;
        moe_mode = "cpu-mmap-stream";
        g_model = try_load_model();
    }
    if (!g_model) {
        LOGE("llama_model_load_from_file failed: %s", path_str.c_str());
        if (get_last_error().empty()) set_last_error("model_load failed (请检查 GGUF 文件完整性或更换后端)");
        return JNI_FALSE;
    }

    g_vocab = llama_model_get_vocab(g_model);
    bridge_set_vocab(g_vocab);

    // 7) Context 参数
    // 上游 ggml-hexagon（#29974 / #33831）已支持 Qwen3.5 / GDN 在 HTP 上的
    // head-parallel Flash Attention，且这是 v75 Qwen3.5-2B Q4_0 达到 ~1415 t/s 的必要条件。
    // 旧的「hybrid 一律禁 FA」护栏只对 CPU / Vulkan / OpenCL 保留；
    // NPU 上 GDN 允许 FA（含 forceFa 开关真正生效），下方 init_ctx 失败会自动回退到
    // FA=false + F16 KV，避免旧后端或不支持的量化组合导致加载失败。
    const bool npu_gdn_fa_allowed = (g_backend == "npu") &&
        (is_gdn || name_has("qwen3.5") || name_has("qwen35") || name_has("qwen4"));
    bool effectiveFa = (is_non_transformer_fa_block && !npu_gdn_fa_allowed) ? false : forceFa;
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = ctx_len;
    cp.n_batch = n_batch;
    cp.n_ubatch = n_ubatch;
    cp.n_threads = n_threads_gen;
    cp.n_threads_batch = n_threads_batch;
    if (effectiveFa) POCKET_SET_FLASH_ATTN(cp);
    cp.no_perf = false;
    cp.abort_callback = llama_abort_cb;
    cp.abort_callback_data = nullptr;

    // MoE 热专家缓存（实验可选，默认 0 关闭）：专家必须在 host buffer 才有效
    if (is_moe && moe_use_host_experts && moe_cache_mb > 0 && n_gpu_layers != 0) {
        cp.moe_cache_size = (size_t)moe_cache_mb * 1024ULL * 1024ULL;
        cp.moe_cache_cpu_share = moe_cache_cpu_share;
        LOGI("llamaLoad: moe_cache enabled budget=%dMB cpu_share=%.2f", moe_cache_mb, moe_cache_cpu_share);
    }

    std::string kvq_str = s_kvq_req;
    if (effectiveFa) {
        if (kvq_str == "q8_0")      { cp.type_k = cp.type_v = GGML_TYPE_Q8_0; }
        else if (kvq_str == "q4_0") { cp.type_k = cp.type_v = GGML_TYPE_Q4_0; }
        else { kvq_str = "f16"; cp.type_k = cp.type_v = GGML_TYPE_F16; }
    } else {
        // 无 FA（LFM2/hybrid）时量化 V 不被支持，但 K 可以单独用 Q8_0 减半 K cache 带宽；
        // 若模型对 type_k != type_v 有限制（如 MLA）则下面自动回退 F16/F16。
        cp.type_v = GGML_TYPE_F16;
        cp.type_k = (kvq_str == "f16" || kvq_str == "fp16") ? GGML_TYPE_F16 : GGML_TYPE_Q8_0;
        kvq_str = (cp.type_k == GGML_TYPE_Q8_0) ? "q8_0_k/f16_v" : "f16";
    }

    auto init_ctx = [&]() -> llama_context* {
        try {
            return llama_init_from_model(g_model, cp);
        } catch (const std::exception& e) {
            set_last_error(std::string("context_init: ") + e.what());
            LOGE("llama_init_from_model threw: %s", e.what());
            return nullptr;
        } catch (...) {
            set_last_error("context_init: unknown exception");
            LOGE("llama_init_from_model threw unknown exception");
            return nullptr;
        }
    };

    g_ctx = init_ctx();
    if (!g_ctx && (cp.moe_cache_size > 0)) {
        LOGI("llamaLoad: moe_cache 初始化失败，关闭 moe_cache 重试 context");
        cp.moe_cache_size = 0;
        cp.moe_cache_cpu_share = 0.0f;
        g_ctx = init_ctx();
    }
    if (!g_ctx && cp.type_k != GGML_TYPE_F16) {
        LOGI("llamaLoad: 量化 K cache 初始化失败，回退 F16 KV 重试 context");
        cp.type_k = cp.type_v = GGML_TYPE_F16;
        kvq_str = "f16";
        g_ctx = init_ctx();
    }
    if (!g_ctx && effectiveFa) {
        LOGI("llamaLoad: 开启 FA context 失败，关闭 FA 并以 F16 KV 重试");
        cp.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_DISABLED;
        cp.type_k = cp.type_v = GGML_TYPE_F16;
        kvq_str = "f16";
        effectiveFa = false;
        g_ctx = init_ctx();
    }
    if (!g_ctx) {
        LOGE("llama_init_from_model failed");
        cleanup_context_threadpools_and_model();
        return JNI_FALSE;
    }

    {
        std::lock_guard<std::mutex> effLk(g_effective_mtx);
        g_effective_kv = kvq_str;
        g_effective_moe_mode = moe_mode;
    }
    g_effective_fa.store(effectiveFa);
    g_backend_str = g_backend;

    attach_big_core_threadpools(g_ctx, cpu_reg, n_threads_gen, n_threads_batch);
    g_effective_threads.store(n_threads_gen);
    llama_perf_context_reset(g_ctx);

    g_pool.warmup(ctx_len, n_ubatch, n_batch, s_kvq_req);
    g_kv_tokens.clear();
    g_mm_pos_keys.clear();
    g_ctx_used.store(0);
    g_kv_session_id = -1;

    g_tool_style.store(compute_tool_style(g_model, arch));
    LOGI("llamaLoad: toolStyle=%d", (int)g_tool_style.load());
    LOGI("llamaLoad: ready arch=%s backend=%s n_ctx=%d n_batch=%d n_ubatch=%d ngl=%d threads=%d/%d kv=%s fa=%d moe=%s(%s, expert_count=%u)",
         arch.c_str(), g_backend.c_str(), ctx_len, n_batch, n_ubatch, n_gpu_layers,
         n_threads_gen, n_threads_batch, kvq_str.c_str(), effectiveFa ? 1 : 0,
         moe_mode.c_str(), is_moe ? "MoE" : "dense", n_expert_meta);
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_aibox_infra_jni_NativeBridge_llamaUnload(JNIEnv*, jclass) {
    g_unloading.store(true);
    g_interrupt.store(true);
    std::lock_guard<std::mutex> lk(g_mutex);
    cleanup_context_threadpools_and_model();
    {
        std::lock_guard<std::mutex> effLk(g_effective_mtx);
        g_effective_kv = "unknown";
        g_effective_moe_mode = "none";
    }
    g_effective_fa.store(false);
    g_effective_threads.store(0);
    g_pool.releaseAll();
    g_unloading.store(false);
    g_interrupt.store(false);
    LOGI("unloaded");
}

// ---------- 多模态投影器（mmproj / libmtmd）----------
// 视觉编码器首选 Vulkan（GPU），失败回退 CPU：
// 1) HTP 上 CLIP/mmproj 在 v75 有已知数值错误（llama.cpp #31104，图像形状相关乱码）；
// 2) mmproj 与 LLM 共用 HTP 会话会互相抢会话（GenieX #1548）；
// 3) CPU 单图编码可达数十秒，Vulkan 可降到秒级。
extern "C" JNIEXPORT jboolean JNICALL
Java_com_aibox_infra_jni_NativeBridge_mmprojLoad(JNIEnv* env, jclass, jstring jpath, jboolean jpreferGpu) {
#if defined(AIBOX_MTMD)
    if (!g_model) {
        set_last_error("mmprojLoad: 模型未加载，无法初始化视觉组件");
        return JNI_FALSE;
    }
    if (!jpath) return JNI_FALSE;
    const char* cp = env->GetStringUTFChars(jpath, nullptr);
    std::string path = cp ? cp : "";
    if (cp) env->ReleaseStringUTFChars(jpath, cp);
    if (path.empty()) {
        set_last_error("mmprojLoad: 空路径");
        return JNI_FALSE;
    }
    std::lock_guard<std::mutex> lk(g_mutex);
    release_mtmd();

    auto try_init = [&](bool prefer_gpu) -> mtmd_context* {
        mtmd_context_params p = mtmd_context_params_default();
        p.n_threads = 4;
        p.use_gpu = false;
        p.device = nullptr;
        // 动态分辨率 VLM 一张高分辨率截图可能切出数千 vision token，
        // 端侧会造成几十秒等待与 KV 暴涨；限制默认上限，清晰度/耗时由该值平衡。
        const int curCtx = g_ctx ? (int)llama_n_ctx(g_ctx) : 8192;
        p.image_max_tokens = std::max(512, std::min(1280, curCtx / 8));
        p.batch_max_tokens = 1024;
        if (prefer_gpu) {
#if defined(POCKET_VULKAN)
            if (!device_present("Vulkan")) load_backend_lib("vulkan");
            ggml_backend_dev_t gpu = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_GPU);
            if (gpu) {
                p.use_gpu = true;
                p.device = gpu;
            }
#endif
        }
        return mtmd_init_from_file(path.c_str(), g_model, p);
    };

    const bool preferGpu = (jpreferGpu == JNI_TRUE);
    g_mtmd = try_init(preferGpu);
    if (!g_mtmd && preferGpu) {
        LOGI("mmprojLoad: Vulkan 视觉编码初始化失败，回退 CPU");
        g_mtmd = try_init(false);
    }
    // 视觉组件更换/重新挂载后，旧 KV 中的视觉 embedding 不再可信：统一清空 KV 与镜像
    if (g_ctx && llama_get_memory(g_ctx)) llama_memory_clear(llama_get_memory(g_ctx), true);
    g_kv_tokens.clear();
    g_mm_pos_keys.clear();
    g_ctx_used.store(0);
    g_kv_session_id = -1;
    if (!g_mtmd) {
        set_last_error("mmprojLoad: 无法加载 mmproj: " + path);
        return JNI_FALSE;
    }
    LOGI("mmprojLoad: ready vision=%d audio=%d preferGpu=%d path=%s",
         mtmd_support_vision(g_mtmd) ? 1 : 0, mtmd_support_audio(g_mtmd) ? 1 : 0,
         preferGpu ? 1 : 0, path.c_str());
    return JNI_TRUE;
#else
    (void)env; (void)jpath; (void)jpreferGpu;
    set_last_error("mmprojLoad: 此构建未启用 libmtmd");
    return JNI_FALSE;
#endif
}

extern "C" JNIEXPORT void JNICALL
Java_com_aibox_infra_jni_NativeBridge_mmprojUnload(JNIEnv*, jclass) {
#if defined(AIBOX_MTMD)
    std::lock_guard<std::mutex> lk(g_mutex);
    if (g_ctx && llama_get_memory(g_ctx)) llama_memory_clear(llama_get_memory(g_ctx), true);
    g_kv_tokens.clear();
    g_mm_pos_keys.clear();
    g_ctx_used.store(0);
    g_kv_session_id = -1;
    release_mtmd();
#endif
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_aibox_infra_jni_NativeBridge_mmprojReady(JNIEnv*, jclass) {
#if defined(AIBOX_MTMD)
    return g_mtmd ? JNI_TRUE : JNI_FALSE;
#else
    return JNI_FALSE;
#endif
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_aibox_infra_jni_NativeBridge_mmprojSupportsVision(JNIEnv*, jclass) {
#if defined(AIBOX_MTMD)
    return (g_mtmd && mtmd_support_vision(g_mtmd)) ? JNI_TRUE : JNI_FALSE;
#else
    return JNI_FALSE;
#endif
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

// ---------- 流式补全统一热路径（同步执行，由 Kotlin 协程在 Dispatchers.Default 调用） ----------

// 返回可安全转 jstring 的完整 UTF-8 前缀字节数（截断处绝不落在多字节字符中间）
static size_t utf8_complete_prefix_len(const std::string& s) {
    const size_t n = s.size();
    size_t i = 0;
    while (i < n) {
        unsigned char b = (unsigned char)s[i];
        size_t need = 0;
        if (b < 0x80) need = 1;
        else if ((b & 0xE0) == 0xC0) need = 2;
        else if ((b & 0xF0) == 0xE0) need = 3;
        else if ((b & 0xF8) == 0xF0) need = 4;
        else { ++i; continue; }
        if (i + need > n) break;
        bool cont_ok = true;
        for (size_t k = 1; k < need; ++k) {
            if (((unsigned char)s[i + k] & 0xC0) != 0x80) { cont_ok = false; break; }
        }
        if (!cont_ok) { ++i; continue; }
        i += need;
    }
    return i;
}

struct ExplicitBatch {
    std::vector<llama_pos> pos;
    std::vector<int32_t> n_seq;
    std::vector<llama_seq_id> seq_vals;
    std::vector<llama_seq_id*> seq_ids;
    std::vector<int8_t> logits;

    llama_batch make(llama_token* tokens, int n, llama_pos start_pos, bool only_last_logits) {
        pos.resize(n); n_seq.resize(n); seq_vals.resize(n); seq_ids.resize(n); logits.resize(n);
        for (int j = 0; j < n; ++j) {
            pos[j] = start_pos + j;
            n_seq[j] = 1;
            seq_vals[j] = 0;
            seq_ids[j] = &seq_vals[j];
            logits[j] = (only_last_logits && j == n - 1) ? 1 : 0;
        }
        llama_batch b{};
        b.n_tokens = n;
        b.token = tokens;
        b.embd = nullptr;
        b.pos = pos.data();
        b.n_seq_id = n_seq.data();
        b.seq_id = seq_ids.data();
        b.logits = logits.data();
        return b;
    }
};

static bool detect_text_eog_cut(const std::string& s, size_t& cut_out) {
    size_t cut = std::string::npos;
    for (const char* eog : {"<|im_end|>", "<|endoftext|>", "<|eot_id|>", "<|eom_id|>"}) {
        size_t p = s.find(eog);
        if (p != std::string::npos && (cut == std::string::npos || p < cut)) cut = p;
    }
    if (cut != std::string::npos) { cut_out = cut; return true; }
    return false;
}

// 工具块专用采样器：去掉 repeat_penalty（避免压制 JSON 的 name/arguments/花括号/工具名重复出现），
// 低温度提高小模型参数格式保真度。仅在 <tool_call> 未闭合段使用。
static llama_sampler* build_tool_sampler() {
    llama_sampler* chain = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(chain, llama_sampler_init_top_k(20));
    llama_sampler_chain_add(chain, llama_sampler_init_top_p(0.95f, 1));
    llama_sampler_chain_add(chain, llama_sampler_init_min_p(0.05f, 1));
    llama_sampler_chain_add(chain, llama_sampler_init_temp(0.3f));
    llama_sampler_chain_add(chain, llama_sampler_init_dist(0));
    return chain;
}

struct ToolBlockTracker {
    std::string tail;   // 最近 64 字节原始解码文本（足够识别开/闭标签）
    bool open = false;  // 是否处于未闭合 <tool_call> 内

    // 返回 true 表示本 token 让工具块完成闭合（可在 </tool_call> 后立即收尾）
    bool append(const char* data, size_t len, bool tool_mode_on) {
        if (!tool_mode_on || len == 0) return false;
        tail.append(data, len);
        if (tail.size() > 128) tail.erase(0, tail.size() - 64);
        bool just_closed = false;
        const size_t last_open = tail.rfind("<tool_call>");
        const size_t last_close = tail.rfind("</tool_call>");
        if (last_open != std::string::npos || last_close != std::string::npos) {
            if (last_close != std::string::npos &&
                (last_open == std::string::npos || last_close > last_open)) {
                if (open) just_closed = true;
                open = false;
            } else {
                open = true;
            }
        }
        if (tail.size() > 64) tail.erase(0, tail.size() - 64);
        return just_closed;
    }
};

// 前置条件：已持有 g_mutex
static void run_completion_locked(JNIEnv* env, const std::string& sp, bool add_special,
                                  jobject tokenCb, jobject stopCb, jlong chatSessionId = 0) {
    if (!g_ctx || !g_model || !g_vocab) {
        call_string_cb(env, stopCb, "no_model");
        return;
    }
    if (g_unloading.load()) {
        call_string_cb(env, stopCb, "no_model");
        return;
    }
    g_interrupt.store(false);
    // 从多模态路径切回纯文本，或切换到另一个会话时：必须同步清空底层 KV 内存与两套镜像，
    // 绝不允许只清数组而留下旧会话/旧图片的 KV 单元。
    if (!g_mm_pos_keys.empty() || (chatSessionId > 0 && chatSessionId != g_kv_session_id)) {
        if (g_ctx && llama_get_memory(g_ctx)) llama_memory_clear(llama_get_memory(g_ctx), true);
        g_kv_tokens.clear();
        g_ctx_used.store(0);
    }
    g_mm_pos_keys.clear();
    g_kv_session_id = chatSessionId;
    const bool tool_mode_on = g_tool_mode.load();
    g_tool_mode.store(false); // 单次消费：避免工具模式残留到后续直接调用 native 的轮次

    // 1. Tokenize（保留模板自带 BOS 判断由调用方通过 add_special 控制）
    std::vector<llama_token> tokens;
    {
        int32_t n = llama_tokenize(g_vocab, sp.c_str(), (int32_t)sp.size(), nullptr, 0, add_special, true);
        if (n < 0) n = -n;
        tokens.resize((size_t)std::max<int32_t>(n, 1));
        int32_t actual = llama_tokenize(g_vocab, sp.c_str(), (int32_t)sp.size(), tokens.data(), (int32_t)tokens.size(), add_special, true);
        if (actual < 0) actual = -actual;
        tokens.resize((size_t)actual);
    }
    if (tokens.empty()) {
        call_string_cb(env, stopCb, "empty_tokens");
        return;
    }

    const int maxCtx = (int)llama_n_ctx(g_ctx);
    llama_memory_t mem = llama_get_memory(g_ctx);

    // 超长截断：保留尾部窗口并全量重建 KV（保证位置从 0 连续，不破坏 recurrent 状态约束）
    bool truncated = false;
    const size_t max_prompt = (size_t)std::max(32, maxCtx - 8);
    if (tokens.size() > max_prompt) {
        tokens.erase(tokens.begin(), tokens.end() - (long)max_prompt);
        truncated = true;
    }

    // 2. 精确 token 级最长公共前缀（LCP）复用
    size_t lcp = 0;
    const size_t common_max = std::min(tokens.size(), g_kv_tokens.size());
    while (lcp < common_max && tokens[lcp] == g_kv_tokens[lcp]) ++lcp;
    if (lcp == tokens.size() && lcp > 0) --lcp; // 至少 decode 最后一个 prompt token 以拿到采样 logits

    bool cleared = false;
    auto clear_kv_state = [&]() {
        if (mem) llama_memory_clear(mem, true);
        g_kv_tokens.clear();
        g_ctx_used.store(0);
        cleared = true;
    };

    if (truncated || lcp == 0 || g_kv_tokens.empty()) {
        if (!g_kv_tokens.empty() || !cleared) clear_kv_state();
        lcp = 0;
    } else if (lcp == g_kv_tokens.size()) {
        // 纯追加（最常见多轮对话：历史未变、新增尾部 token）——KV 与 conv state 原样复用
    } else {
        // 前缀发生分歧：hybrid/recurrent 不支持低成本任意位置回滚（n_rs_seq=0 时 seq_rm 必失败），
        // 对标准 Transformer KV 才尝试 seq_rm，hybrid 直接全清重算保证状态绝对正确。
        if (g_hybrid_arch || !mem) {
            clear_kv_state();
            lcp = 0;
        } else {
            bool ok_rm = false;
            try { ok_rm = llama_memory_seq_rm(mem, 0, (llama_pos)lcp, -1); } catch (...) { ok_rm = false; }
            if (ok_rm) {
                g_kv_tokens.resize(lcp);
            } else {
                clear_kv_state();
                lcp = 0;
            }
        }
    }
    int n_past = (int)g_kv_tokens.size();

    // 3. Prefill：按 n_ubatch 分块，显式 pos + 仅末 token 计算 logits（省掉全 prompt 词表 LM head 投影）
    std::string stop_reason = "stop";
    bool stopped = false;
    // 上游 ggml-hexagon HMX/head-split FA 在 n_ubatch=1024 下 prefill 吞吐显著提升，
    // 不应再硬钳在 512；上限交给 n_ubatch(<=n_batch<=n_ctx) 与 2048 保护。
    const size_t chunk_size = (size_t)std::max(64, std::min(g_n_ubatch_cfg, 2048));
    const size_t total_prompt = tokens.size();
    const size_t reused_tokens = (size_t)n_past;
    const size_t eval_start = (size_t)n_past;
    const auto prefill_t0 = std::chrono::steady_clock::now();
    ExplicitBatch pb;

    for (size_t i = eval_start; i < total_prompt; i += chunk_size) {
        if (g_interrupt.load() || g_unloading.load()) {
            stop_reason = "interrupted";
            stopped = true;
            break;
        }
        const int n = (int)std::min(chunk_size, total_prompt - i);
        const bool last_chunk = (i + (size_t)n == total_prompt);
        llama_batch batch = pb.make(tokens.data() + i, n, (llama_pos)n_past, last_chunk);
        int rc = -1;
        try {
            rc = llama_decode(g_ctx, batch);
        } catch (const std::exception& e) {
            set_last_error(std::string("prefill decode: ") + e.what());
            LOGE("prefill decode threw: %s", e.what());
            rc = -99;
        } catch (...) {
            set_last_error("prefill decode: unknown exception");
            rc = -99;
        }
        if (rc != 0) {
            if (rc == 2 || g_interrupt.load() || g_unloading.load()) {
                stop_reason = "interrupted";
            } else if (rc == 1) {
                stop_reason = "context_full";
                set_last_error("prefill KV slot allocation failed (context_full)");
            } else {
                stop_reason = "decode_failed";
                set_last_error("prefill decode failed rc=" + std::to_string(rc));
            }
            // 部分 ubatch 可能已写入内存，清空以确保 KV 与 g_kv_tokens 严格一致
            clear_kv_state();
            n_past = 0;
            stopped = true;
            break;
        }
        g_kv_tokens.insert(g_kv_tokens.end(), tokens.begin() + (long)i, tokens.begin() + (long)(i + n));
        n_past = (int)g_kv_tokens.size();
        g_ctx_used.store(n_past);
    }
    const double prefill_ms = std::chrono::duration<double, std::milli>(
        std::chrono::steady_clock::now() - prefill_t0).count();
    const int eval_tokens = stopped ? 0 : (int)(total_prompt - eval_start);
    const float prefill_tps = (prefill_ms > 1.0 && eval_tokens > 0)
        ? (float)(eval_tokens * 1000.0 / prefill_ms) : 0.0f;
    g_prefill_tps.store(prefill_tps);

    // 4. Decode 循环：只在 decode 成功后更新 KV 镜像，UTF-8 完整边界回调，内置复读与 EOG 兜底
    int gen_count = 0;
    float decode_tps = 0.0f;
    if (!stopped) {
        if (n_past >= maxCtx - 1) {
            stop_reason = "length";
        } else {
            llama_perf_context_reset(g_ctx);
            llama_sampler* s = bridge_build_sampler();
            llama_sampler* ts = tool_mode_on ? build_tool_sampler() : nullptr;
            ToolBlockTracker tb;
            std::string utf8_pending;
            utf8_pending.reserve(128);
            std::vector<llama_token> recent;
            recent.reserve(24);
            ExplicitBatch db;
            int max_gen = std::min((int)g_max_gen_tokens.load(), std::max(1, maxCtx - n_past - 1));
            bool close_tool_block = false;

            for (int i = 0; i < max_gen; ++i) {
                if (g_interrupt.load() || g_unloading.load()) { stop_reason = "interrupted"; break; }

                llama_token id = llama_sampler_sample((tool_mode_on && tb.open && ts) ? ts : s, g_ctx, -1);
                if (llama_vocab_is_eog(g_vocab, id)) { stop_reason = "stop"; break; }

                // 工具块内部不做 8-token 复读截断：嵌套 JSON 参数合法重复不应误判
                if (!(tool_mode_on && tb.open)) {
                    recent.push_back(id);
                    if (recent.size() > 24) recent.erase(recent.begin());
                    if (recent.size() == 24) {
                        bool repeated = true;
                        for (int k = 0; k < 8; ++k) {
                            if (recent[8 + k] != recent[k] || recent[16 + k] != recent[k]) { repeated = false; break; }
                        }
                        if (repeated) { stop_reason = "repetition"; break; }
                    }
                }

                char piece_buf[256];
                int r = llama_token_to_piece(g_vocab, id, piece_buf, sizeof(piece_buf), 0, true);
                if (r > (int)sizeof(piece_buf)) {
                    std::vector<char> big((size_t)r + 1);
                    int r2 = llama_token_to_piece(g_vocab, id, big.data(), r, 0, true);
                    if (r2 > 0) {
                        utf8_pending.append(big.data(), (size_t)r2);
                        close_tool_block = tb.append(big.data(), (size_t)r2, tool_mode_on);
                    }
                } else if (r > 0) {
                    utf8_pending.append(piece_buf, (size_t)r);
                    close_tool_block = tb.append(piece_buf, (size_t)r, tool_mode_on);
                }

                // 结束标记字符串兜底：命中即截断并停止（该 token 不进 KV，保持镜像一致）
                size_t cut = 0;
                if (detect_text_eog_cut(utf8_pending, cut)) {
                    std::string head = utf8_pending.substr(0, cut);
                    size_t hlen = utf8_complete_prefix_len(head);
                    if (hlen > 0) call_string_cb(env, tokenCb, head.substr(0, hlen));
                    stop_reason = "stop";
                    break;
                }

                // 先 decode 进 KV 再回调文本：任何退出点 g_kv_tokens 都等于 KV 实际内容
                llama_token dec_tok = id;
                llama_batch dbatch = db.make(&dec_tok, 1, (llama_pos)g_kv_tokens.size(), true);
                int rc = 0;
                try {
                    rc = llama_decode(g_ctx, dbatch);
                } catch (const std::exception& e) {
                    set_last_error(std::string("gen decode: ") + e.what());
                    LOGE("gen decode threw: %s", e.what());
                    rc = -99;
                } catch (...) {
                    set_last_error("gen decode: unknown exception");
                    rc = -99;
                }
                if (rc != 0) {
                    stop_reason = (rc == 2 || g_interrupt.load() || g_unloading.load()) ? "interrupted"
                                  : (rc == 1 ? "context_full" : "decode_failed");
                    clear_kv_state();
                    break;
                }
                g_kv_tokens.push_back(id);
                g_ctx_used.store((int)g_kv_tokens.size());
                ++gen_count;

                const size_t clen = utf8_complete_prefix_len(utf8_pending);
                if (clen > 0) {
                    std::string out = utf8_pending.substr(0, clen);
                    utf8_pending.erase(0, clen);
                    if (!call_string_cb(env, tokenCb, out)) {
                        stop_reason = "callback_error";
                        break;
                    }
                }
                if (close_tool_block) { stop_reason = "stop"; break; }
                if ((int)g_kv_tokens.size() >= maxCtx - 1) { stop_reason = "length"; break; }
            }

            // 收尾：吐出尾部已完整但未因 buffer 截断送出的字符（不含残缺多字节序列）
            const size_t clen_tail = utf8_complete_prefix_len(utf8_pending);
            if (clen_tail > 0 && stop_reason != "callback_error") {
                call_string_cb(env, tokenCb, utf8_pending.substr(0, clen_tail));
            }
            llama_sampler_free(s);
            if (ts) llama_sampler_free(ts);

            auto pd = llama_perf_context(g_ctx);
            if (pd.t_eval_ms > 0.0 && pd.n_eval > 0) decode_tps = (float)(pd.n_eval / (pd.t_eval_ms / 1000.0));
        }
    }

    LOGI("completion summary: backend=%s prompt=%zu reused=%zu prefill_new=%d prefill_tps=%.1f gen=%d decode_tps=%.2f reason=%s moe=%s",
         g_backend_str.c_str(), total_prompt, reused_tokens, eval_tokens, prefill_tps,
         gen_count, decode_tps, stop_reason.c_str(), g_effective_moe_mode.c_str());

    {
        CompletionStats st;
        st.prompt_tokens = total_prompt;
        st.reused_tokens = reused_tokens;
        st.prefill_new = eval_tokens;
        st.prefill_ms = prefill_ms;
        st.prefill_tps = prefill_tps;
        st.gen_tokens = gen_count;
        st.decode_ms = (gen_count > 0 && decode_tps > 0.0f)
                       ? (gen_count * 1000.0 / decode_tps) : 0.0;
        st.decode_tps = decode_tps;
        st.stop_reason = stop_reason;
        st.backend = g_backend_str;
        st.fa = g_effective_fa.load();
        st.n_ubatch = g_n_ubatch_cfg;
        st.n_ctx = maxCtx;
        st.finished_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
            std::chrono::system_clock::now().time_since_epoch()).count();
        {
            std::lock_guard<std::mutex> effLk(g_effective_mtx);
            st.kv = g_effective_kv;
        }
        std::lock_guard<std::mutex> lk(g_stats_mtx);
        g_last_stats = st;
    }
    call_string_cb(env, stopCb, stop_reason);
}

#if defined(AIBOX_MTMD)
static uint64_t now_wall_ms() {
    return (uint64_t)std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::system_clock::now().time_since_epoch()).count();
}

// FNV-1a 64：对解码后 RGB 字节 + 尺寸哈希，作为 bitmap id（进而成为 image chunk id 与缓存键）。
static std::string mm_bitmap_cache_key(const mtmd_bitmap* b) {
    uint64_t h = 14695981039346656037ULL;
    auto mix = [&](const void* p, size_t n) {
        const unsigned char* s = (const unsigned char*)p;
        for (size_t i = 0; i < n; ++i) { h ^= s[i]; h *= 1099511628211ULL; }
    };
    uint32_t nx = mtmd_bitmap_get_nx(b), ny = mtmd_bitmap_get_ny(b);
    mix(&nx, sizeof(nx));
    mix(&ny, sizeof(ny));
    size_t nb = mtmd_bitmap_get_n_bytes(b);
    if (nb > 0) mix(mtmd_bitmap_get_data(b), nb);
    char buf[24];
    snprintf(buf, sizeof(buf), "img_%016llx", (unsigned long long)h);
    return std::string(buf);
}

// 纯文本 token 位置键：高两位 01；图片位置键：高两位 10。索引本身即绝对 KV 位置 pos，
// 因此图片键不需要再嵌入 pos（避免 M-RoPE 位移或分块偏移造成伪分歧）。
static uint64_t mm_text_pos_key(llama_token t) {
    return 0x4000000000000000ULL | (uint64_t)(uint32_t)t;
}
static uint64_t mm_image_pos_key_from_cid(const std::string& cid, size_t sliceOrdinal) {
    uint64_t h = 14695981039346656037ULL;
    for (unsigned char c : cid) { h ^= c; h *= 1099511628211ULL; }
    h ^= (sliceOrdinal + 0x9E3779B97F4A7C15ULL + (h << 6) + (h >> 2));
    return 0x8000000000000000ULL | (h & 0x7FFFFFFFFFFFFFFFULL);
}

static void evict_mm_embd_if_needed(const std::string& protect_key) {
    while (g_mm_embd_bytes > MM_EMBD_CACHE_MAX_BYTES && g_mm_embd_cache.size() > 1) {
        auto oldest = g_mm_embd_cache.end();
        for (auto it = g_mm_embd_cache.begin(); it != g_mm_embd_cache.end(); ++it) {
            if (it->first == protect_key) continue;
            if (oldest == g_mm_embd_cache.end() || it->second.last_used_ms < oldest->second.last_used_ms) oldest = it;
        }
        if (oldest == g_mm_embd_cache.end()) break;
        g_mm_embd_bytes -= oldest->second.nbytes;
        if (oldest->second.mb) mtmd_batch_free(oldest->second.mb);
        if (oldest->second.chunk) mtmd_input_chunk_free(oldest->second.chunk);
        g_mm_embd_cache.erase(oldest);
    }
}

// 命中缓存批次则复用；未命中则编码并保存 batch + chunk 拷贝（所有权入缓存，LRU/卸载时释放）。
static MmEmbdEntry* mm_get_or_encode_batch(const mtmd_input_chunk* chunk, const std::string& key,
                                           double* encode_ms_acc, int* hit_cnt, int* miss_cnt) {
    const uint64_t now_ms = now_wall_ms();
    const size_t n_tokens = mtmd_input_chunk_get_n_tokens(chunk);
    auto it = g_mm_embd_cache.find(key);
    if (it != g_mm_embd_cache.end() && it->second.mb && it->second.chunk &&
        it->second.n_tokens == n_tokens) {
        it->second.last_used_ms = now_ms;
        if (hit_cnt) ++(*hit_cnt);
        return &it->second;
    }
    // 键冲突但 token 数不同（极端防御）：先删旧项再重新编码
    if (it != g_mm_embd_cache.end()) {
        if (it->second.mb) mtmd_batch_free(it->second.mb);
        if (it->second.chunk) mtmd_input_chunk_free(it->second.chunk);
        g_mm_embd_bytes = (g_mm_embd_bytes >= it->second.nbytes) ? (g_mm_embd_bytes - it->second.nbytes) : 0;
        g_mm_embd_cache.erase(it);
    }

    const auto t0 = std::chrono::steady_clock::now();
    mtmd_batch* mb = mtmd_batch_init(g_mtmd);
    if (!mb) { if (miss_cnt) ++(*miss_cnt); return nullptr; }
    int32_t rc = mtmd_batch_add_chunk(mb, chunk);
    if (rc == 0) rc = mtmd_batch_encode(mb);
    if (rc != 0) {
        LOGE("multimodal: mtmd_batch_encode 失败 rc=%d key=%s", (int)rc, key.c_str());
        mtmd_batch_free(mb);
        if (miss_cnt) ++(*miss_cnt);
        return nullptr;
    }
    if (encode_ms_acc) {
        *encode_ms_acc += std::chrono::duration<double, std::milli>(
            std::chrono::steady_clock::now() - t0).count();
    }
    mtmd_input_chunk* chunk_copy = mtmd_input_chunk_copy(chunk);
    if (!chunk_copy) {
        mtmd_batch_free(mb);
        if (miss_cnt) ++(*miss_cnt);
        return nullptr;
    }
    const size_t n_embd = (size_t)llama_model_n_embd_inp(g_model);
    MmEmbdEntry entry;
    entry.mb = mb;
    entry.chunk = chunk_copy;
    entry.n_tokens = n_tokens;
    entry.nbytes = n_tokens * n_embd * sizeof(float);
    entry.last_used_ms = now_ms;
    if (miss_cnt) ++(*miss_cnt);
    auto ins = g_mm_embd_cache.emplace(key, std::move(entry));
    g_mm_embd_bytes += ins.first->second.nbytes;
    evict_mm_embd_if_needed(key);
    return &ins.first->second;
}

// 使用 llama_batch_ext / llama_process 解码文本段（与 mtmd_helper_decode_image_chunk 内部路径一致，
// 避免 legacy llama_batch 与 batch_ext 混用在 IMROPE/hybrid 模型上的图复用与状态问题）。
static int32_t mm_decode_text_tokens(llama_batch_ext* eb, const llama_token* tk, size_t n,
                                     llama_pos start_pos, llama_pos& io_pos, bool last_logits,
                                     size_t n_batch) {
    size_t off = 0;
    while (off < n) {
        const int cur = (int)std::min(n_batch, n - off);
        llama_batch_ext_clear(eb);
        for (int j = 0; j < cur; ++j) {
            int32_t idx = llama_batch_ext_add_token(eb, 0, tk[off + (size_t)j]);
            if (idx < 0) return -10;
            llama_pos p = io_pos + (llama_pos)j;
            llama_batch_ext_set_pos(eb, idx, &p);
            bool wantLogits = last_logits && (off + (size_t)j + 1 == n);
            llama_batch_ext_set_output_logits(eb, idx, wantLogits);
        }
        int32_t rc = llama_process(g_ctx, LLAMA_PROCESS_TYPE_DECODE, eb);
        if (rc != 0) return rc;
        io_pos += (llama_pos)cur;
        off += (size_t)cur;
    }
    return 0;
}

static int32_t mm_decode_one_token(llama_batch_ext* eb, llama_token tok, llama_pos pos) {
    llama_batch_ext_clear(eb);
    int32_t idx = llama_batch_ext_add_token(eb, 0, tok);
    if (idx < 0) return -10;
    llama_pos p = pos;
    llama_batch_ext_set_pos(eb, idx, &p);
    llama_batch_ext_set_output_logits(eb, idx, true);
    return llama_process(g_ctx, LLAMA_PROCESS_TYPE_DECODE, eb);
}

static void run_multimodal_chat_locked(JNIEnv* env, const std::string& sp,
                                       const std::vector<std::string>& image_paths,
                                       bool add_special, jobject tokenCb, jobject stopCb,
                                       jlong chatSessionId = 0) {
    if (!g_ctx || !g_model || !g_vocab || !g_mtmd) {
        call_string_cb(env, stopCb, "no_model");
        return;
    }
    if (g_unloading.load()) {
        call_string_cb(env, stopCb, "no_model");
        return;
    }
    g_interrupt.store(false);
    const bool tool_mode_on = g_tool_mode.load();
    g_tool_mode.store(false); // 单次消费

    const int maxCtx = (int)llama_n_ctx(g_ctx);
    llama_memory_t mem = llama_get_memory(g_ctx);
    auto clear_mm_kv = [&]() {
        if (mem) llama_memory_clear(mem, true);
        g_kv_tokens.clear();
        g_mm_pos_keys.clear();
        g_ctx_used.store(0);
    };
    // 关键修复：只要上一轮是纯文本路径（g_kv_tokens 非空）、会话发生变化、或位置镜像为空，
    // 一律物理清空底层 KV，杜绝旧会话/旧图片残留 KV 被新提示词当作前缀复用（跨会话串图根因）。
    if (!g_kv_tokens.empty() || g_mm_pos_keys.empty() || (chatSessionId > 0 && chatSessionId != g_kv_session_id)) {
        clear_mm_kv();
    }
    g_kv_tokens.clear();
    g_kv_session_id = chatSessionId;
    llama_perf_context_reset(g_ctx);

    // 图片解码（Wuffs 格式解码，不含视觉塔前向）
    const auto load_t0 = std::chrono::steady_clock::now();
    std::vector<mtmd_bitmap*> bitmaps;
    bitmaps.reserve(image_paths.size());
    mtmd_helper_init_opt hopt = mtmd_helper_init_opt_default();
    for (const auto& raw : image_paths) {
        std::string p = raw;
        if (p.rfind("file://", 0) == 0) p = p.substr(7);
        struct mtmd_helper_bitmap_wrapper w =
            mtmd_helper_bitmap_init_from_file(g_mtmd, p.c_str(), false, hopt);
        if (!w.bitmap) {
            LOGE("multimodal: 图片解码失败: %s", p.c_str());
            for (auto* b : bitmaps) mtmd_bitmap_free(b);
            set_last_error("multimodal: 图片解码失败: " + p);
            call_string_cb(env, stopCb, "image_decode_failed");
            return;
        }
        const std::string key = mm_bitmap_cache_key(w.bitmap);
        mtmd_bitmap_set_id(w.bitmap, key.c_str());
        bitmaps.push_back(w.bitmap);
    }
    const double bitmap_load_ms = std::chrono::duration<double, std::milli>(
        std::chrono::steady_clock::now() - load_t0).count();

    mtmd_input_chunks* chunks = mtmd_input_chunks_init();
    int32_t tok_rc = 1;
    if (chunks) {
        mtmd_input_text in_txt{ sp.c_str(), sp.size(), add_special, true };
        const mtmd_bitmap* const* bp = const_cast<const mtmd_bitmap* const*>(bitmaps.data());
        tok_rc = mtmd_tokenize(g_mtmd, chunks, &in_txt, bp, bitmaps.size());
    }
    for (auto* b : bitmaps) mtmd_bitmap_free(b);
    if (!chunks || tok_rc != 0) {
        LOGE("multimodal: mtmd_tokenize 失败 rc=%d", (int)tok_rc);
        if (chunks) mtmd_input_chunks_free(chunks);
        clear_mm_kv();
        set_last_error("multimodal: mtmd_tokenize 失败 rc=" + std::to_string(tok_rc));
        call_string_cb(env, stopCb, "vision_tokenize_failed");
        return;
    }

    const size_t n_chunks = mtmd_input_chunks_size(chunks);
    std::vector<llama_pos> chunk_start(n_chunks, 0);
    std::vector<llama_pos> chunk_npos(n_chunks, 0);
    std::vector<std::string> chunk_cache_keys(n_chunks);
    std::vector<uint64_t> new_pos_keys;
    llama_pos total_pos = 0;
    size_t n_img_chunks_total = 0;
    for (size_t i = 0; i < n_chunks; ++i) {
        const mtmd_input_chunk* ch = mtmd_input_chunks_get(chunks, i);
        const llama_pos np = mtmd_input_chunk_get_n_pos(ch);
        chunk_start[i] = total_pos;
        chunk_npos[i] = np;
        if (mtmd_input_chunk_get_type(ch) == MTMD_INPUT_CHUNK_TYPE_TEXT) {
            size_t nt = 0;
            const llama_token* tk = mtmd_input_chunk_get_tokens_text(ch, &nt);
            for (llama_pos j = 0; j < np && (size_t)j < nt; ++j) new_pos_keys.push_back(mm_text_pos_key(tk[j]));
        } else {
            const char* cid_c = mtmd_input_chunk_get_id(ch);
            const std::string cid = cid_c ? cid_c : std::string();
            // 同一切图（UHD/tiling）会产生多个共享同一 cid 的 image chunk：按出现序号区分切片缓存键与位置键
            size_t sliceOrd = 0;
            for (size_t prev = 0; prev < i; ++prev) {
                const mtmd_input_chunk* pch = mtmd_input_chunks_get(chunks, prev);
                if (mtmd_input_chunk_get_type(pch) == MTMD_INPUT_CHUNK_TYPE_TEXT) continue;
                const char* pcid = mtmd_input_chunk_get_id(pch);
                if ((pcid ? pcid : "") == cid) ++sliceOrd;
            }
            chunk_cache_keys[i] = (cid.empty() ? ("anon_" + std::to_string(n_img_chunks_total)) : cid)
                                  + "#slice" + std::to_string(sliceOrd);
            for (llama_pos p = 0; p < np; ++p) {
                new_pos_keys.push_back(mm_image_pos_key_from_cid(cid.empty() ? chunk_cache_keys[i] : cid, sliceOrd));
            }
            ++n_img_chunks_total;
        }
        total_pos += np;
    }

    if (total_pos <= 0 || total_pos >= maxCtx - 4) {
        mtmd_input_chunks_free(chunks);
        clear_mm_kv();
        call_string_cb(env, stopCb, "context_full");
        return;
    }

    // 精确位置 LCP + 图片边界对齐（绝不对同一图片 chunk 做半段复用）
    size_t lcp = 0;
    const size_t common_max = std::min(g_mm_pos_keys.size(), new_pos_keys.size());
    while (lcp < common_max && g_mm_pos_keys[lcp] == new_pos_keys[lcp]) ++lcp;
    llama_pos reuse_pos = (llama_pos)std::min(lcp, new_pos_keys.size() - 1);
    for (size_t i = 0; i < n_chunks; ++i) {
        const mtmd_input_chunk* ch = mtmd_input_chunks_get(chunks, i);
        if (mtmd_input_chunk_get_type(ch) == MTMD_INPUT_CHUNK_TYPE_TEXT) continue;
        const llama_pos cs = chunk_start[i], ce = cs + chunk_npos[i];
        if (cs < reuse_pos && reuse_pos < ce) reuse_pos = cs;
    }

    if (reuse_pos <= 0) {
        clear_mm_kv(); // 无条件清真实 KV 内存（原实现镜像为空时会漏清）
        reuse_pos = 0;
    } else if ((size_t)reuse_pos < g_mm_pos_keys.size()) {
        if (g_hybrid_arch || !mem) {
            clear_mm_kv();
            reuse_pos = 0;
        } else {
            bool ok_rm = false;
            try { ok_rm = llama_memory_seq_rm(mem, 0, reuse_pos, -1); } catch (...) { ok_rm = false; }
            if (ok_rm) g_mm_pos_keys.resize((size_t)reuse_pos);
            else { clear_mm_kv(); reuse_pos = 0; }
        }
    } else if ((size_t)reuse_pos > g_mm_pos_keys.size()) {
        clear_mm_kv();
        reuse_pos = 0;
    }

    llama_pos pos = reuse_pos;
    const size_t reused_pos = (size_t)reuse_pos;
    const size_t n_batch = (size_t)(g_n_ubatch_cfg > 0 ? std::max(64, std::min(g_n_ubatch_cfg, 1024)) : 512);

    const auto prefill_t0 = std::chrono::steady_clock::now();
    double encode_ms = 0.0;
    int embd_hit = 0, embd_miss = 0, n_text_chunks_eval = 0, n_img_chunks_eval = 0;
    std::string stop_reason = "stop";
    llama_batch_ext* textEb = llama_batch_ext_init(g_ctx);
    bool prefill_ok = (textEb != nullptr);

    size_t ci = 0;
    while (ci < n_chunks && prefill_ok) {
        const size_t i = ci;
        if (g_interrupt.load() || g_unloading.load()) {
            stop_reason = "interrupted";
            prefill_ok = false;
            break;
        }
        const mtmd_input_chunk* ch = mtmd_input_chunks_get(chunks, i);
        const llama_pos cs = chunk_start[i], ce = cs + chunk_npos[i];
        if (ce <= reuse_pos) { ++ci; continue; } // 已在 KV 中，直接跳过

        const auto ctype = mtmd_input_chunk_get_type(ch);
        if (ctype == MTMD_INPUT_CHUNK_TYPE_TEXT) {
            size_t nt = 0;
            const llama_token* tk = mtmd_input_chunk_get_tokens_text(ch, &nt);
            size_t off = (pos > cs) ? (size_t)(pos - cs) : 0;
            if (off > nt) off = nt;
            size_t rem = nt - off;
            if (rem == 0) { ++ci; continue; }
            ++n_text_chunks_eval;
            llama_pos beforePos = pos;
            int rc = 0;
            try {
                rc = mm_decode_text_tokens(textEb, tk + off, rem, pos, pos,
                                           (i == n_chunks - 1), n_batch);
            } catch (const std::exception& e) { set_last_error(std::string("mm prefill decode: ") + e.what()); rc = -99; }
            catch (...) { set_last_error("mm prefill decode: unknown exception"); rc = -99; }
            if (rc != 0) {
                stop_reason = (rc == 2 || g_interrupt.load() || g_unloading.load()) ? "interrupted"
                              : (rc == 1 ? "context_full" : "decode_failed");
                prefill_ok = false;
                break;
            }
            const size_t decodedN = (size_t)(pos - beforePos);
            for (size_t k = 0; k < decodedN && off + k < nt; ++k) {
                g_mm_pos_keys.push_back(mm_text_pos_key(tk[off + k]));
            }
            g_ctx_used.store((int)pos);
        } else {
            if (pos < cs) {
                // 防御性对齐（正常不应发生）：全清后从 chunk 0 完整重评，绝不跳位续写
                clear_mm_kv();
                reuse_pos = 0;
                pos = 0;
                ci = 0;
                continue;
            }
            ++n_img_chunks_eval;
            MmEmbdEntry* entry = mm_get_or_encode_batch(ch, chunk_cache_keys[i], &encode_ms, &embd_hit, &embd_miss);
            if (!entry || !entry->mb || !entry->chunk) {
                LOGE("multimodal: 视觉编码失败 chunk=%zu", i);
                set_last_error("multimodal: 视觉编码失败");
                stop_reason = "vision_encode_failed";
                prefill_ok = false;
                break;
            }
            llama_pos new_pos = pos;
            int32_t drc = 0;
            try {
                drc = mtmd_helper_decode_batch_chunk(
                    g_mtmd, g_ctx, entry->chunk, entry->mb, pos, 0, (int)n_batch, &new_pos, nullptr, nullptr);
            } catch (const std::exception& e) {
                set_last_error(std::string("mm image decode: ") + e.what());
                drc = -99;
            } catch (...) {
                set_last_error("mm image decode: unknown exception");
                drc = -99;
            }
            if (drc != 0) {
                stop_reason = (g_interrupt.load() || g_unloading.load()) ? "interrupted"
                              : (drc == 1 ? "context_full" : "vision_eval_failed");
                if (drc != 1) set_last_error("mm image batch decode failed rc=" + std::to_string(drc));
                prefill_ok = false;
                break;
            }
            const char* cid_c = mtmd_input_chunk_get_id(ch);
            const std::string cid = cid_c ? cid_c : std::string();
            const std::string& ckey = chunk_cache_keys[i];
            size_t sliceOrd = 0;
            { auto hp = ckey.rfind("#slice"); if (hp != std::string::npos) sliceOrd = (size_t)strtoull(ckey.c_str() + hp + 6, nullptr, 10); }
            for (llama_pos p = pos; p < new_pos; ++p) {
                g_mm_pos_keys.push_back(mm_image_pos_key_from_cid(cid.empty() ? ckey : cid, sliceOrd));
            }
            pos = new_pos;
            g_ctx_used.store((int)pos);
        }
        ++ci;
    }
    if (textEb) llama_batch_ext_free(textEb);
    llama_batch_ext* genEb = nullptr;

    const double prefill_ms = std::chrono::duration<double, std::milli>(
        std::chrono::steady_clock::now() - prefill_t0).count();
    const int64_t prefill_new_pos = (int64_t)total_pos - (int64_t)reuse_pos;
    const float prefill_tps = (prefill_ms > 1.0 && prefill_new_pos > 0)
        ? (float)((double)prefill_new_pos * 1000.0 / prefill_ms) : 0.0f;
    g_prefill_tps.store(prefill_tps);

    if (!prefill_ok) {
        clear_mm_kv();
        mtmd_input_chunks_free(chunks);
        if (stop_reason == "decode_failed" || stop_reason == "vision_eval_failed") {
            const std::string lastErr = get_last_error();
            if (!lastErr.empty()) LOGW("multimodal prefill failed: %s", lastErr.c_str());
        }
        call_string_cb(env, stopCb, stop_reason);
        return;
    }
    mtmd_input_chunks_free(chunks);

    // Decode 循环（与文本路径同策略 + 工具块采样/早停）；正常结束后保留 KV 与位置镜像供下一轮增量续接
    int gen_count = 0;
    llama_perf_context_reset(g_ctx);
    const auto decode_t0 = std::chrono::steady_clock::now();
    if ((int)pos >= maxCtx - 1) {
        stop_reason = "length";
    } else {
        genEb = llama_batch_ext_init(g_ctx);
        llama_sampler* s = bridge_build_sampler();
        llama_sampler* ts = tool_mode_on ? build_tool_sampler() : nullptr;
        ToolBlockTracker tb;
        std::string utf8_pending;
        utf8_pending.reserve(128);
        std::vector<llama_token> recent;
        recent.reserve(24);
        int max_gen = std::min((int)g_max_gen_tokens.load(), std::max(1, maxCtx - (int)pos - 1));
        bool close_tool_block = false;

        for (int i = 0; i < max_gen && genEb != nullptr; ++i) {
            if (g_interrupt.load() || g_unloading.load()) { stop_reason = "interrupted"; break; }
            llama_token id = llama_sampler_sample((tool_mode_on && tb.open && ts) ? ts : s, g_ctx, -1);
            if (llama_vocab_is_eog(g_vocab, id)) { stop_reason = "stop"; break; }

            if (!(tool_mode_on && tb.open)) {
                recent.push_back(id);
                if (recent.size() > 24) recent.erase(recent.begin());
                if (recent.size() == 24) {
                    bool repeated = true;
                    for (int k = 0; k < 8; ++k) {
                        if (recent[8 + k] != recent[k] || recent[16 + k] != recent[k]) { repeated = false; break; }
                    }
                    if (repeated) { stop_reason = "repetition"; break; }
                }
            }
            char piece_buf[256];
            int r = llama_token_to_piece(g_vocab, id, piece_buf, sizeof(piece_buf), 0, true);
            if (r > (int)sizeof(piece_buf)) {
                std::vector<char> big((size_t)r + 1);
                int r2 = llama_token_to_piece(g_vocab, id, big.data(), r, 0, true);
                if (r2 > 0) {
                    utf8_pending.append(big.data(), (size_t)r2);
                    close_tool_block = tb.append(big.data(), (size_t)r2, tool_mode_on);
                }
            } else if (r > 0) {
                utf8_pending.append(piece_buf, (size_t)r);
                close_tool_block = tb.append(piece_buf, (size_t)r, tool_mode_on);
            }
            size_t cut = 0;
            if (detect_text_eog_cut(utf8_pending, cut)) {
                std::string head = utf8_pending.substr(0, cut);
                size_t hlen = utf8_complete_prefix_len(head);
                if (hlen > 0) call_string_cb(env, tokenCb, head.substr(0, hlen));
                stop_reason = "stop";
                break;
            }
            int rc = 0;
            try { rc = mm_decode_one_token(genEb, id, pos); }
            catch (const std::exception& e) { set_last_error(std::string("mm gen decode: ") + e.what()); rc = -99; }
            catch (...) { set_last_error("mm gen decode: unknown exception"); rc = -99; }
            if (rc != 0) {
                stop_reason = (rc == 2 || g_interrupt.load() || g_unloading.load()) ? "interrupted"
                              : (rc == 1 ? "context_full" : "decode_failed");
                clear_mm_kv();
                break;
            }
            ++pos;
            g_mm_pos_keys.push_back(mm_text_pos_key(id));
            g_ctx_used.store((int)pos);
            ++gen_count;
            const size_t clen = utf8_complete_prefix_len(utf8_pending);
            if (clen > 0) {
                std::string out = utf8_pending.substr(0, clen);
                utf8_pending.erase(0, clen);
                if (!call_string_cb(env, tokenCb, out)) { stop_reason = "callback_error"; break; }
            }
            if (close_tool_block) { stop_reason = "stop"; break; }
            if ((int)pos >= maxCtx - 1) { stop_reason = "length"; break; }
        }
        const size_t clen_tail = utf8_complete_prefix_len(utf8_pending);
        if (clen_tail > 0 && stop_reason != "callback_error") {
            call_string_cb(env, tokenCb, utf8_pending.substr(0, clen_tail));
        }
        llama_sampler_free(s);
        if (ts) llama_sampler_free(ts);
        if (genEb) llama_batch_ext_free(genEb);
    }
    const double decode_ms = std::chrono::duration<double, std::milli>(
        std::chrono::steady_clock::now() - decode_t0).count();
    const float decode_tps = (decode_ms > 1.0 && gen_count > 0)
        ? (float)((double)gen_count * 1000.0 / decode_ms) : 0.0f;

    LOGI("multimodal summary: prompt_pos=%lld reused=%d new_pos=%lld pos_end=%lld bm_load_ms=%.1f encode_ms=%.1f (hit=%d miss=%d img_eval=%d txt_eval=%d) prefill_ms=%.1f prefill_tps=%.1f gen=%d decode_tps=%.2f reason=%s",
         (long long)total_pos, (int)reused_pos, (long long)prefill_new_pos, (long long)pos,
         bitmap_load_ms, encode_ms, embd_hit, embd_miss, n_img_chunks_eval, n_text_chunks_eval,
         prefill_ms, prefill_tps, gen_count, decode_tps, stop_reason.c_str());
    {
        CompletionStats st;
        st.prompt_tokens = (size_t)total_pos;
        st.reused_tokens = reused_pos;
        st.prefill_new = (int)std::max<int64_t>(0, prefill_new_pos);
        st.prefill_ms = prefill_ms;
        st.prefill_tps = prefill_tps;
        st.gen_tokens = gen_count;
        st.decode_ms = decode_ms;
        st.decode_tps = decode_tps;
        st.stop_reason = stop_reason;
        st.backend = g_backend_str;
        st.fa = g_effective_fa.load();
        st.n_ubatch = g_n_ubatch_cfg;
        st.n_ctx = maxCtx;
        st.finished_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
            std::chrono::system_clock::now().time_since_epoch()).count();
        {
            std::lock_guard<std::mutex> effLk(g_effective_mtx);
            st.kv = g_effective_kv;
        }
        std::lock_guard<std::mutex> lk(g_stats_mtx);
        g_last_stats = st;
    }
    call_string_cb(env, stopCb, stop_reason);
}

// 预编码 JNI：选图后后台调用，只把视觉塔输出写入 embd 缓存，不触碰 LLM KV。
extern "C" JNIEXPORT jint JNICALL
Java_com_aibox_infra_jni_NativeBridge_llamaPreencodeImages(JNIEnv* env, jclass, jobjectArray jPaths) {
    if (!jPaths || !g_mtmd || !g_model) return 0;
    std::vector<std::string> paths;
    const jsize n = env->GetArrayLength(jPaths);
    for (jsize i = 0; i < n; ++i) {
        jstring js = (jstring)env->GetObjectArrayElement(jPaths, i);
        if (!js) continue;
        const char* s = env->GetStringUTFChars(js, nullptr);
        if (s) { paths.emplace_back(s); env->ReleaseStringUTFChars(js, s); }
        env->DeleteLocalRef(js);
    }
    if (paths.empty()) return 0;

    std::lock_guard<std::mutex> lk(g_mutex);
    if (!g_mtmd || !g_model || g_unloading.load()) return 0;
    const char* mk = mtmd_default_marker();
    if (!mk) return 0;
    const std::string mk_str(mk);

    int newly_encoded = 0;
    for (const auto& raw : paths) {
        std::string p = raw;
        if (p.rfind("file://", 0) == 0) p = p.substr(7);
        if (access(p.c_str(), R_OK) != 0) continue;
        mtmd_helper_init_opt hopt = mtmd_helper_init_opt_default();
        struct mtmd_helper_bitmap_wrapper w =
            mtmd_helper_bitmap_init_from_file(g_mtmd, p.c_str(), false, hopt);
        if (!w.bitmap) continue;
        const std::string key = mm_bitmap_cache_key(w.bitmap);
        if (g_mm_embd_cache.find(key + "#slice0") != g_mm_embd_cache.end()) {
            mtmd_bitmap_free(w.bitmap);
            continue;
        }
        mtmd_bitmap_set_id(w.bitmap, key.c_str());
        mtmd_input_chunks* chs = mtmd_input_chunks_init();
        const mtmd_input_chunk* img_chunk = nullptr;
        if (chs) {
            mtmd_input_text it{ mk_str.c_str(), mk_str.size(), false, true };
            const mtmd_bitmap* bp[1] = { w.bitmap };
            if (mtmd_tokenize(g_mtmd, chs, &it, bp, 1) == 0) {
                const size_t nc = mtmd_input_chunks_size(chs);
                for (size_t k = 0; k < nc; ++k) {
                    const mtmd_input_chunk* c = mtmd_input_chunks_get(chs, k);
                    if (mtmd_input_chunk_get_type(c) == MTMD_INPUT_CHUNK_TYPE_IMAGE) { img_chunk = c; break; }
                }
            }
        }
        if (img_chunk) {
            MmEmbdEntry* ent = mm_get_or_encode_batch(img_chunk, key + "#slice0", nullptr, nullptr, nullptr);
            if (ent && ent->mb) ++newly_encoded;
        }
        if (chs) mtmd_input_chunks_free(chs);
        mtmd_bitmap_free(w.bitmap);
    }
    LOGI("mmproj preencode: requested=%zu newly_cached=%d cache_entries=%zu cache_mb=%zu",
         paths.size(), newly_encoded, g_mm_embd_cache.size(), g_mm_embd_bytes / (1024 * 1024));
    return (jint)newly_encoded;
}
#endif

extern "C" JNIEXPORT void JNICALL
Java_com_aibox_infra_jni_NativeBridge_llamaCompletion(
    JNIEnv* env, jclass, jstring jprompt,
    jobject tokenCb, jobject stopCb)
{
    if (!jprompt) { call_string_cb(env, stopCb, "empty_prompt"); return; }
    const char* prompt = env->GetStringUTFChars(jprompt, nullptr);
    if (!prompt) { call_string_cb(env, stopCb, "oom"); return; }
    std::string sp(prompt);
    env->ReleaseStringUTFChars(jprompt, prompt);

    std::lock_guard<std::mutex> lk(g_mutex);
    run_completion_locked(env, sp, true, tokenCb, stopCb);
}

// ---------- chat template 版补全 ----------
static std::string vocab_token_piece(llama_token id) {
    if (id == LLAMA_TOKEN_NULL || !g_vocab) return "";
    char buf[64];
    int n = llama_token_to_piece(g_vocab, id, buf, sizeof(buf), 0, true);
    if (n < 0) return "";
    if (n <= (int)sizeof(buf)) return std::string(buf, n);
    std::string out((size_t)n, '\0');
    int n2 = llama_token_to_piece(g_vocab, id, out.data(), n, 0, true);
    if (n2 < 0) return "";
    out.resize((size_t)n2);
    return out;
}

static void runChatCompletionImpl(
    JNIEnv* env, jobjectArray jMessages, jboolean jThinkingMode,
    jstring jToolsJson, jstring jReasoningEffort, jlong jChatSessionId,
    jobject tokenCb, jobject stopCb
) {
    if (!jMessages) { call_string_cb(env, stopCb, "empty_messages"); return; }
    jsize n_msg = env->GetArrayLength(jMessages);
    if (n_msg <= 0) { call_string_cb(env, stopCb, "empty_messages"); return; }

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
    jfieldID imagesFid = env->GetFieldID(msgCls, "images", "Ljava/util/List;");
    if (env->ExceptionCheck()) { env->ExceptionClear(); imagesFid = nullptr; }
    jfieldID tcJsonFid = env->GetFieldID(msgCls, "toolCallsJson", "Ljava/lang/String;");
    if (env->ExceptionCheck()) { env->ExceptionClear(); tcJsonFid = nullptr; }
    jfieldID tcIdFid = env->GetFieldID(msgCls, "toolCallId", "Ljava/lang/String;");
    if (env->ExceptionCheck()) { env->ExceptionClear(); tcIdFid = nullptr; }

    auto readJStringField = [&](jobject obj, jfieldID fid) -> std::string {
        if (!fid) return "";
        jstring js = (jstring)env->GetObjectField(obj, fid);
        std::string out;
        if (js) {
            const char* c = env->GetStringUTFChars(js, nullptr);
            if (c) { out = c; env->ReleaseStringUTFChars(js, c); }
            env->DeleteLocalRef(js);
        }
        return out;
    };

    std::vector<aibox::JinjaMessage> jmsgs;
    std::vector<std::string> msg_images_flat_all;
    jmsgs.reserve(n_msg);
    std::vector<std::vector<std::string>> msg_images(n_msg);
    bool lastUserHasImages = false;
    bool anyImages = false;
    size_t lastUserIdx = SIZE_MAX;
    for (jsize i = 0; i < n_msg; i++) if (true) {
        jobject msg = env->GetObjectArrayElement(jMessages, i);
        if (!msg) continue;
        std::string role = readJStringField(msg, roleFid);
        std::string content = readJStringField(msg, contentFid);
        if (role.empty()) role = "user";
        std::vector<std::string> imgs;
        if (imagesFid) {
            jobject jlist = env->GetObjectField(msg, imagesFid);
            if (jlist) {
                jclass listCls = env->GetObjectClass(jlist);
                jmethodID sizeMid = env->GetMethodID(listCls, "size", "()I");
                jmethodID getMid = env->GetMethodID(listCls, "get", "(I)Ljava/lang/Object;");
                if (sizeMid && getMid) {
                    jint nimg = env->CallIntMethod(jlist, sizeMid);
                    for (jint k = 0; k < nimg; ++k) {
                        jobject js = env->CallObjectMethod(jlist, getMid, k);
                        if (!js) continue;
                        const char* p = env->GetStringUTFChars((jstring)js, nullptr);
                        if (p) { imgs.emplace_back(p); env->ReleaseStringUTFChars((jstring)js, p); }
                        env->DeleteLocalRef(js);
                    }
                }
                if (env->ExceptionCheck()) env->ExceptionClear();
                env->DeleteLocalRef(listCls);
                env->DeleteLocalRef(jlist);
            }
        }
        if (role == "user") lastUserIdx = jmsgs.size();
        aibox::JinjaMessage jm;
        jm.role = role;
        jm.content = std::move(content);
        jm.toolCallsJson = readJStringField(msg, tcJsonFid);
        jm.toolCallId = readJStringField(msg, tcIdFid);
        jmsgs.push_back(std::move(jm));
        msg_images[jmsgs.size() - 1] = std::move(imgs);
        env->DeleteLocalRef(msg);
    }
    env->DeleteLocalRef(msgCls);
    if (jmsgs.empty()) { call_string_cb(env, stopCb, "empty_messages"); return; }
    // 按 jmsgs 实际长度统一汇总全部图片路径（保持消息先后顺序，供 mtmd 按 marker 顺序切分）
    for (size_t i = 0; i < jmsgs.size() && i < msg_images.size(); ++i) {
        if (!msg_images[i].empty()) {
            anyImages = true;
            msg_images_flat_all.insert(msg_images_flat_all.end(), msg_images[i].begin(), msg_images[i].end());
        }
    }
    if (lastUserIdx != SIZE_MAX && lastUserIdx < msg_images.size()) {
        lastUserHasImages = !msg_images[lastUserIdx].empty();
    }

    std::string toolsJson;
    std::string reasoningEffort;
    if (jToolsJson) { const char* s = env->GetStringUTFChars(jToolsJson, nullptr); if (s) { toolsJson = s; env->ReleaseStringUTFChars(jToolsJson, s); } }
    if (jReasoningEffort) { const char* s = env->GetStringUTFChars(jReasoningEffort, nullptr); if (s) { reasoningEffort = s; env->ReleaseStringUTFChars(jReasoningEffort, s); } }
    const jlong chatSessionId = jChatSessionId;
    const bool thinkingMode = (jThinkingMode == JNI_TRUE);

    const char* tmpl_c = llama_model_chat_template(g_model, nullptr);
    std::string tmpl = tmpl_c ? tmpl_c : "";

    // 若开启了视觉组件则把 media marker 放在对应消息文本前，mtmd_tokenize 按 marker 数量切分
    {
        std::string mk;
#if defined(AIBOX_MTMD)
        if (g_mtmd && mtmd_support_vision(g_mtmd) && mtmd_default_marker()) mk = mtmd_default_marker();
#endif
        if (!mk.empty()) {
            for (size_t i = 0; i < jmsgs.size(); ++i) {
                if (!msg_images[i].empty()) {
                    std::string markers;
                    for (size_t k = 0; k < msg_images[i].size(); ++k) markers += mk;
                    jmsgs[i].content = markers + jmsgs[i].content;
                }
            }
        }
    }

    std::string sp;
    bool usedJinja = false;
    bool jinjaRenderedTools = false;

    if (!tmpl.empty()) {
        aibox::JinjaCapsInfo caps = aibox::jinjaCaps(tmpl);
        const bool toolsNonEmpty = !toolsJson.empty() && toolsJson != "[]";
        // 仅当模型 Jinja 模板本身支持 tools 时才把 tools 交给模板原生渲染；
        // 不支持 tools 的模板由 Kotlin 在 system 里追加紧凑 toolPrompt，此处避免重复注入。
        const bool passTools = toolsNonEmpty && caps.supportsTools;
        std::string bos = vocab_token_piece(llama_vocab_bos(g_vocab));
        std::string eos = vocab_token_piece(llama_vocab_eos(g_vocab));
        aibox::RenderedPrompt rendered;
        std::string jerr;
        if (aibox::renderJinjaTemplate(tmpl, jmsgs, passTools ? toolsJson : std::string(""),
                                       thinkingMode, reasoningEffort, bos, eos, rendered, jerr)) {
            sp = std::move(rendered.full);
            usedJinja = true;
            jinjaRenderedTools = passTools;
        } else {
            LOGW("jinja render failed, fallback to builtin apply_template: %s", jerr.c_str());
        }
    }

    const bool prompt_has_bos = [&]() -> bool {
        std::string bos = vocab_token_piece(llama_vocab_bos(g_vocab));
        if (!bos.empty() && sp.rfind(bos, 0) == 0) return true;
        return sp.rfind("<s>", 0) == 0 || sp.rfind("<bos>", 0) == 0 ||
               sp.rfind("<|begin_of_text|>", 0) == 0 || sp.rfind("<|startoftext|>", 0) == 0;
    }();

    if (!usedJinja) {
        // 内置 C++ 模板兜底（非 Jinja 的极简 GGUF 或 minja 执行失败）
        std::vector<std::pair<std::string, std::string>> strings;
        strings.reserve(jmsgs.size());
        for (auto& m : jmsgs) {
            if (m.role == "tool") {
                strings.emplace_back("user", "<tool_response>\n" + m.content + "\n</tool_response>");
            } else {
                strings.emplace_back(m.role, m.content);
            }
        }
        auto buildPromptBuiltin = [&](const std::string& extraSysSuffix, std::string& outSp) -> bool {
            std::vector<std::pair<std::string, std::string>> st = strings;
            if (!extraSysSuffix.empty()) {
                bool foundSys = false;
                for (auto& kv : st) if (kv.first == "system") { kv.second += "\n\n" + extraSysSuffix; foundSys = true; break; }
                if (!foundSys) st.insert(st.begin(), {"system", extraSysSuffix});
            }
            std::vector<llama_chat_message> chat;
            chat.reserve(st.size());
            for (auto& kv : st) chat.push_back({kv.first.c_str(), kv.second.c_str()});
            std::vector<char> buf(16384);
            int32_t needed = llama_chat_apply_template(tmpl.c_str(), chat.data(), chat.size(), true, buf.data(), (int32_t)buf.size());
            if (needed < 0) return false;
            if (needed > (int32_t)buf.size()) {
                buf.resize((size_t)needed + 1);
                needed = llama_chat_apply_template(tmpl.c_str(), chat.data(), chat.size(), true, buf.data(), (int32_t)buf.size());
                if (needed < 0) return false;
            }
            outSp.assign(buf.data(), (size_t)needed);
            return true;
        };
        std::string extraToolsFallback;
        if (!toolsJson.empty() && toolsJson != "[]" && !aibox::jinjaCaps(tmpl).supportsTools) {
            // minja 不支持或执行失败时的兜底工具块（紧凑格式）
            aibox::JinjaCapsInfo cps = aibox::jinjaCaps(tmpl);
            if (!cps.parsed || !cps.supportsTools) {
                extraToolsFallback = ""; // Kotlin 非原生模板时已在 system 注入紧凑 toolPrompt
            }
        }
        if (!buildPromptBuiltin(extraToolsFallback, sp) || sp.empty()) {
            call_string_cb(env, stopCb, tmpl.empty() ? "no_chat_template" : "template_failed");
            return;
        }
        // 内置模板不支持 enable_thinking 参数，手动注入非思考空块
        const bool template_supports_thinking =
            tmpl.find("no_think") != std::string::npos || tmpl.find("enable_thinking") != std::string::npos || tmpl.find("think") != std::string::npos;
        if (!thinkingMode && template_supports_thinking) {
            const std::string tail = sp.size() > 32 ? sp.substr(sp.size() - 32) : sp;
            if (tail.find("</think>") == std::string::npos && tail.find("<|/think|>") == std::string::npos) {
                if (!sp.empty() && sp.back() != '\n') sp += "\n";
                sp += "<think>\n\n</think>\n\n";
            }
        }
    }

#if defined(AIBOX_MTMD)
    {
        bool hasVision = (g_mtmd && mtmd_support_vision(g_mtmd));
        // 最新一条用户消息带图但当前没有可用视觉组件：明确报 no_vision_mmproj，绝不静默走纯文本让模型假装看图。
        if (lastUserHasImages && !hasVision) {
            std::lock_guard<std::mutex> lk(g_mutex);
            if (g_ctx && llama_get_memory(g_ctx)) llama_memory_clear(llama_get_memory(g_ctx), true);
            g_kv_tokens.clear();
            g_mm_pos_keys.clear();
            g_ctx_used.store(0);
            g_kv_session_id = -1;
            set_last_error("user attached images but no bound vision mmproj is loaded");
            call_string_cb(env, stopCb, "no_vision_mmproj");
            return;
        }
        if (!msg_images_flat_all.empty() && hasVision) {
            std::lock_guard<std::mutex> lk(g_mutex);
            // 跨会话 KV 严格隔离（双保险：多模态函数内部也检查一次）
            if (chatSessionId > 0 && chatSessionId != g_kv_session_id && g_ctx && llama_get_memory(g_ctx)) {
                llama_memory_clear(llama_get_memory(g_ctx), true);
                g_kv_tokens.clear();
                g_mm_pos_keys.clear();
                g_ctx_used.store(0);
            }
            run_multimodal_chat_locked(env, sp, msg_images_flat_all, !prompt_has_bos, tokenCb, stopCb, chatSessionId);
            return;
        }
    }
#endif

    std::lock_guard<std::mutex> lk(g_mutex);
    run_completion_locked(env, sp, !prompt_has_bos, tokenCb, stopCb, chatSessionId);
}

extern "C" JNIEXPORT void JNICALL
Java_com_aibox_infra_jni_NativeBridge_llamaCompletionChat(
    JNIEnv* env, jclass,
    jobjectArray jMessages, jboolean jThinkingMode,
    jobject tokenCb, jobject stopCb)
{
    runChatCompletionImpl(env, jMessages, jThinkingMode, nullptr, nullptr, 0L, tokenCb, stopCb);
}

extern "C" JNIEXPORT void JNICALL
Java_com_aibox_infra_jni_NativeBridge_llamaCompletionChatEx(
    JNIEnv* env, jclass,
    jobjectArray jMessages, jboolean jThinkingMode,
    jstring jToolsJson, jstring jReasoningEffort, jlong jChatSessionId,
    jobject tokenCb, jobject stopCb)
{
    runChatCompletionImpl(env, jMessages, jThinkingMode, jToolsJson, jReasoningEffort, jChatSessionId, tokenCb, stopCb);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_aibox_infra_jni_NativeBridge_llamaChatTemplateInfo(JNIEnv* env, jclass) {
    std::string tmpl;
    if (g_model) {
        const char* t = llama_model_chat_template(g_model, nullptr);
        if (t) tmpl = t;
    }
    aibox::JinjaCapsInfo cps = tmpl.empty() ? aibox::JinjaCapsInfo{} : aibox::jinjaCaps(tmpl);
    bool nativeJinja = !tmpl.empty() && cps.parsed;
    std::string json = std::string("{\"native_jinja\":") + (nativeJinja ? "true" : "false")
        + ",\"supports_tools\":" + (nativeJinja && cps.supportsTools ? "true" : "false")
        + ",\"supports_tool_calls\":" + (nativeJinja && cps.supportsToolCalls ? "true" : "false")
        + "}";
    return env->NewStringUTF(json.c_str());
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

extern "C" JNIEXPORT jstring JNICALL
Java_com_aibox_infra_jni_NativeBridge_llamaEffectiveMoeMode(JNIEnv* env, jclass) {
    std::string m;
    {
        std::lock_guard<std::mutex> lk(g_effective_mtx);
        m = g_effective_moe_mode;
    }
    return env->NewStringUTF(m.c_str());
}

extern "C" JNIEXPORT jfloat JNICALL
Java_com_aibox_infra_jni_NativeBridge_llamaPrefillTokensPerSecond(JNIEnv*, jclass) {
    return (jfloat)g_prefill_tps.load();
}

/** 最近一次 completion 的精确统计（JSON），供基准测试读取真实 token 数/分项耗时。 */
extern "C" JNIEXPORT jstring JNICALL
Java_com_aibox_infra_jni_NativeBridge_llamaLastCompletionStatsJson(JNIEnv* env, jclass) {
    CompletionStats s;
    {
        std::lock_guard<std::mutex> lk(g_stats_mtx);
        s = g_last_stats;
    }
    auto esc = [](const std::string& in) -> std::string {
        std::string out;
        out.reserve(in.size() + 8);
        for (char c : in) {
            if (c == '"' || c == '\\') { out.push_back('\\'); out.push_back(c); }
            else if (c == '\n') out += "\\n";
            else if (c == '\r') out += "\\r";
            else if (c == '\t') out += "\\t";
            else out.push_back(c);
        }
        return out;
    };
    char buf[1024];
    snprintf(buf, sizeof(buf),
        "{\"prompt_tokens\":%zu,\"reused_tokens\":%zu,\"prefill_new\":%d,"
        "\"prefill_ms\":%.3f,\"prefill_tps\":%.3f,\"gen_tokens\":%d,"
        "\"decode_ms\":%.3f,\"decode_tps\":%.3f,\"stop_reason\":\"%s\","
        "\"backend\":\"%s\",\"kv\":\"%s\",\"fa\":%s,\"n_ubatch\":%d,"
        "\"n_ctx\":%d,\"finished_ms\":%lld}",
        s.prompt_tokens, s.reused_tokens, s.prefill_new,
        s.prefill_ms, (double)s.prefill_tps, s.gen_tokens,
        s.decode_ms, (double)s.decode_tps, esc(s.stop_reason).c_str(),
        esc(s.backend).c_str(), esc(s.kv).c_str(), s.fa ? "true" : "false",
        s.n_ubatch, s.n_ctx, (long long)s.finished_ms);
    return env->NewStringUTF(buf);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_aibox_infra_jni_NativeBridge_llamaToolStyle(JNIEnv*, jclass) {
    return (jint)g_tool_style.load();
}
extern "C" JNIEXPORT void JNICALL
Java_com_aibox_infra_jni_NativeBridge_llamaSetToolMode(JNIEnv*, jclass, jboolean enabled) {
    g_tool_mode.store(enabled == JNI_TRUE);
}

extern "C" JNIEXPORT void JNICALL
Java_com_aibox_infra_jni_NativeBridge_llamaClearKv(JNIEnv*, jclass) {
    std::lock_guard<std::mutex> lk(g_mutex);
    if (g_ctx) {
        llama_memory_t mem = llama_get_memory(g_ctx);
        if (mem) llama_memory_clear(mem, true);
        llama_perf_context_reset(g_ctx);
    }
    g_kv_tokens.clear();
    g_mm_pos_keys.clear();
    g_ctx_used.store(0);
    g_kv_session_id = -1;
}

extern "C" JNIEXPORT void JNICALL
Java_com_aibox_infra_jni_NativeBridge_llamaSetMaxGenTokens(JNIEnv*, jclass, jint n) {
    g_max_gen_tokens.store(n > 0 ? n : 8192);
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
