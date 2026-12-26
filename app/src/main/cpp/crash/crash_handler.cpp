// crash_handler.cpp —— Native 信号崩溃捕获（带 /proc/self/maps 符号化）
//
// 解决的问题：Java 的 UncaughtExceptionHandler 捕获不到 SIGSEGV/SIGABRT 等 native 信号，
// 用户遇到 native crash 时崩溃日志根本写不到文件，只能 adb logcat 抓取。
//
// 本模块的设计：
// 1. 在 JNI 加载时通过 installNativeCrashHandler 安装 signal handler
// 2. 捕获 SIGSEGV/SIGABRT/SIGFPE/SIGILL/SIGBUS
// 3. signal handler 触发时：
//    a. 用 async-signal-safe 函数写 native 栈回溯到 crashDir/native_crash_<pid>_<time>.txt
//    b. 每一帧 pc 通过 /proc/self/maps 换算成 <lib.so>+0x<offset>，便于直接定位崩溃库
//    c. 额外标注 fault address 所属映射（SIGBUS/SIGSEGV 定位 mmap 文件的关键）
//    d. 重新触发信号让系统走默认流程
// 4. 文件路径通过 setCrashDir 传入
//
// 重要约束（POSIX signal handler）：
// - 只能用 async-signal-safe 函数（open/read/write/close/_exit 等）
// - 不能用 malloc、std::string、std::ostringstream、printf 等
// - 不能调用 JNI（不安全）
// - 用静态缓冲 + write 即可，绝不占用大栈

#include <jni.h>
#include <signal.h>
#include <string.h>
#include <unistd.h>
#include <fcntl.h>
#include <time.h>
#include <stdio.h>
#include <stdlib.h>
#include <stdint.h>
#include <sys/types.h>
#include <sys/stat.h>
#include <android/log.h>
#include <unwind.h>  // 替代 execinfo.h,Android NDK 26+ 默认未暴露 execinfo
#include <ucontext.h>

#define TAG "AIBox-Crash"

static char g_crash_dir[512] = {0};
static struct sigaction g_old_handlers[NSIG];

// async-signal-safe 的字符串写入
static void safe_write(int fd, const char* s) {
    if (fd >= 0 && s) {
        size_t len = 0;
        while (s[len]) len++;
        ssize_t ignored = write(fd, s, len);
        (void)ignored;
    }
}

static void safe_write_int(int fd, int v) {
    char buf[32];
    snprintf(buf, sizeof(buf), "%d", v);
    safe_write(fd, buf);
}

static void safe_write_hex(int fd, uintptr_t ptr) {
    char buf[32];
    snprintf(buf, sizeof(buf), "0x%lx", (unsigned long)ptr);
    safe_write(fd, buf);
}

// 不带 0x 前缀的十六进制（拼 "lib.so+0x1234" 时用，避免出现 "+0x0x"）
static void safe_write_hex_bare(int fd, uintptr_t v) {
    char buf[32];
    snprintf(buf, sizeof(buf), "%lx", (unsigned long)v);
    safe_write(fd, buf);
}

static const char* si_code_name(int sig, int code) {
    switch (code) {
#ifdef SI_TKILL
        case SI_TKILL: return "SI_TKILL (raise/tgkill)";
#endif
#ifdef SI_USER
        case SI_USER: return "SI_USER (kill)";
#endif
#ifdef SI_KERNEL
        case SI_KERNEL: return "SI_KERNEL";
#endif
#ifdef SI_QUEUE
        case SI_QUEUE: return "SI_QUEUE";
#endif
        default: break;
    }
    // BUS_* 与 SEGV_* 的数值在 Linux 上重叠，必须按信号分别解释
    if (sig == SIGBUS) {
        switch (code) {
#ifdef BUS_ADRALN
            case BUS_ADRALN: return "BUS_ADRALN (alignment)";
#endif
#ifdef BUS_ADRERR
            case BUS_ADRERR: return "BUS_ADRERR (mmap/page I/O error)";
#endif
#ifdef BUS_OBJERR
            case BUS_OBJERR: return "BUS_OBJERR";
#endif
            default: return "BUS other";
        }
    }
    if (sig == SIGSEGV) {
        switch (code) {
#ifdef SEGV_MAPERR
            case SEGV_MAPERR: return "SEGV_MAPERR (unmapped)";
#endif
#ifdef SEGV_ACCERR
            case SEGV_ACCERR: return "SEGV_ACCERR (permission)";
#endif
            default: return "SEGV other";
        }
    }
    return "other";
}

// ---------------------------------------------------------------------------
// /proc/self/maps 解析：把裸 pc 映射到 <库名>+0x<文件偏移>
// 全部使用静态缓冲，保证 signal handler 内零动态分配、极小栈占用
// ---------------------------------------------------------------------------
struct MapEntry {
    uintptr_t start;
    uintptr_t end;
    uintptr_t offset;
    char path[240];
};

static MapEntry g_maps[1400];
static int g_mapCount = 0;
static char g_mapsBuf[262144];

static uintptr_t parse_hex(const char*& p) {
    uintptr_t v = 0;
    while (*p) {
        char c = *p;
        unsigned int d;
        if (c >= '0' && c <= '9') d = (unsigned int)(c - '0');
        else if (c >= 'a' && c <= 'f') d = (unsigned int)(c - 'a' + 10);
        else if (c >= 'A' && c <= 'F') d = (unsigned int)(c - 'A' + 10);
        else break;
        v = (v << 4) | d;
        p++;
    }
    return v;
}

static void load_proc_maps() {
    g_mapCount = 0;
    int fd = open("/proc/self/maps", O_RDONLY);
    if (fd < 0) return;
    size_t n = 0;
    while (n + 4096 <= sizeof(g_mapsBuf)) {
        ssize_t r = read(fd, g_mapsBuf + n, sizeof(g_mapsBuf) - n - 1);
        if (r <= 0) break;
        n += (size_t)r;
    }
    close(fd);
    g_mapsBuf[n] = '\0';

    const char* p = g_mapsBuf;
    while (*p && g_mapCount < (int)(sizeof(g_maps) / sizeof(g_maps[0]))) {
        const char* lineStart = p;
        while (*p && *p != '\n') p++;
        const char* lineEnd = p;
        if (*p == '\n') p++;

        const char* q = lineStart;
        uintptr_t start = parse_hex(q);
        if (q == lineStart || *q != '-') continue;
        q++;
        uintptr_t end = parse_hex(q);
        if (q == lineStart || *q != ' ') continue;
        while (*q == ' ') q++;
        // 跳过权限字段（rwxp/s）。
        while (*q && *q != ' ') q++;
        while (*q == ' ') q++;
        uintptr_t fileOff = parse_hex(q);
        while (*q && *q != ' ') q++;
        // 跳过 dev 与 inode
        while (*q && *q != ' ') q++;
        while (*q == ' ') q++;
        while (*q && *q != ' ') q++;
        while (*q == ' ') q++;

        MapEntry& e = g_maps[g_mapCount];
        e.start = start;
        e.end = end;
        e.offset = fileOff;
        size_t len = (size_t)(lineEnd - q);
        if (len >= sizeof(e.path)) len = sizeof(e.path) - 1;
        for (size_t i = 0; i < len; i++) e.path[i] = q[i];
        e.path[len] = '\0';
        g_mapCount++;
    }
}

static const char* base_name(const char* path) {
    if (!path || !path[0]) return nullptr;
    const char* slash = strrchr(path, '/');
    return slash ? slash + 1 : path;
}

static void write_symbolized(int fd, const char* prefix, uintptr_t pc) {
    safe_write(fd, prefix);
    safe_write_hex(fd, pc);
    for (int i = 0; i < g_mapCount; i++) {
        if (g_maps[i].start <= pc && pc < g_maps[i].end) {
            safe_write(fd, " ");
            const char* base = base_name(g_maps[i].path);
            if (base && base[0]) {
                safe_write(fd, base);
                safe_write(fd, "+0x");
                safe_write_hex_bare(fd, g_maps[i].offset + (pc - g_maps[i].start));
            } else {
                safe_write(fd, "[anonymous]");
            }
            return;
        }
    }
    safe_write(fd, " [unmapped]");
}

// ---------------------------------------------------------------------------
// 崩溃点寄存器：来自 signal handler 的 ucontext（这是唯一可信的崩溃现场）
// 之前 (void)context 把 ucontext 丢掉，只能靠 _Unwind_Backtrace 从 handler 自己的栈
// 往上走，结果永远只看到 epoll_pwait / ioctl / LockSupport.park 之类等待帧。
// ---------------------------------------------------------------------------
static void write_crash_site(int fd, void* context) {
#if defined(__aarch64__)
    if (!context) { safe_write(fd, "(no ucontext)\n"); return; }
    const ucontext_t* uc = (const ucontext_t*)context;
    uintptr_t pc = (uintptr_t)uc->uc_mcontext.pc;
    uintptr_t sp = (uintptr_t)uc->uc_mcontext.sp;
    uintptr_t lr = (uintptr_t)uc->uc_mcontext.regs[30];
    write_symbolized(fd, "  PC  ", pc);
    safe_write(fd, "\n");
    write_symbolized(fd, "  LR  ", lr);
    safe_write(fd, "\n");
    safe_write(fd, "  SP  "); safe_write_hex(fd, sp); safe_write(fd, "\n");
    // x0-x3：ARM64 C 调用约定下的前 4 个参数，常常就是出错的指针/长度。
    // 这里只打裸地址，不做符号化——长度值（如 0x14000000）可能恰好落在某个映射里，
    // 符号化会误报成 "seg0.bin+0x..."，反而误导判断。
    static const char* names[4] = {"  X0  ", "  X1  ", "  X2  ", "  X3  "};
    for (int i = 0; i < 4; i++) {
        safe_write(fd, names[i]);
        safe_write_hex(fd, (uintptr_t)uc->uc_mcontext.regs[i]);
        safe_write(fd, "\n");
    }
#elif defined(__arm__)
    if (!context) { safe_write(fd, "(no ucontext)\n"); return; }
    const ucontext_t* uc = (const ucontext_t*)context;
    write_symbolized(fd, "  PC  ", (uintptr_t)uc->uc_mcontext.arm_pc);
    safe_write(fd, "\n");
    write_symbolized(fd, "  LR  ", (uintptr_t)uc->uc_mcontext.arm_lr);
    safe_write(fd, "\n");
    write_symbolized(fd, "  SP  ", (uintptr_t)uc->uc_mcontext.arm_sp);
    safe_write(fd, "\n");
#else
    (void)fd; (void)context;
#endif
}

// ============ unwind callback 必须在函数外定义(C 不支持嵌套函数) ============
struct BacktraceContext {
    uintptr_t pcs[64];
    int count;
};

static _Unwind_Reason_Code aibox_unwind_callback(struct _Unwind_Context* ctx, void* data) {
    auto* btCtx = static_cast<BacktraceContext*>(data);
    if (btCtx->count >= 64) return _URC_END_OF_STACK;
    void* pc = (void*)_Unwind_GetIP(ctx);
    if (pc) btCtx->pcs[btCtx->count++] = (uintptr_t)pc;
    return _URC_NO_REASON;
}
// ===========================================================================

// 写崩溃信息到文件（async-signal-safe）
static void write_native_crash(int sig, siginfo_t* info, void* context) {
    if (g_crash_dir[0] == 0) return;

    time_t now = time(NULL);
    struct tm tm_info;
    localtime_r(&now, &tm_info);
    char time_str[32];
    strftime(time_str, sizeof(time_str), "%Y%m%d_%H%M%S", &tm_info);

    char path[640];
    snprintf(path, sizeof(path), "%s/native_crash_%d_%s.txt", g_crash_dir, getpid(), time_str);

    int fd = open(path, O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (fd < 0) return;

    load_proc_maps();

    safe_write(fd, "=== AIBox Native Crash Report ===\n");
    safe_write(fd, "Time: "); safe_write(fd, time_str); safe_write(fd, "\n");
    safe_write(fd, "PID: "); safe_write_int(fd, getpid()); safe_write(fd, "\n");
    safe_write(fd, "TID: "); safe_write_int(fd, gettid()); safe_write(fd, "\n");
    safe_write(fd, "Signal: "); safe_write_int(fd, sig); safe_write(fd, "\n");

    const char* sig_name = "unknown";
    switch (sig) {
        case SIGSEGV: sig_name = "SIGSEGV"; break;
        case SIGABRT: sig_name = "SIGABRT"; break;
        case SIGFPE:  sig_name = "SIGFPE";  break;
        case SIGILL:  sig_name = "SIGILL";  break;
        case SIGBUS:  sig_name = "SIGBUS";  break;
    }
    safe_write(fd, "Signal Name: "); safe_write(fd, sig_name); safe_write(fd, "\n");
    int code = info ? info->si_code : 0;
    safe_write(fd, "Code: "); safe_write_int(fd, code); safe_write(fd, " (");
    safe_write(fd, si_code_name(sig, code)); safe_write(fd, ")\n");
    safe_write(fd, "Fault Address: ");
    write_symbolized(fd, "", (uintptr_t)(info ? info->si_addr : NULL));
    safe_write(fd, "\n");

    safe_write(fd, "=== Crash Site (from ucontext: the ACTUAL faulting instruction) ===\n");
    write_crash_site(fd, context);
    safe_write(fd, "\n\n");

    safe_write(fd, "=== Handler-side Backtrace (unreliable: starts in the signal handler, NOT the crash site) ===\n");
    BacktraceContext btCtx = {{0}, 0};
    _Unwind_Backtrace(aibox_unwind_callback, &btCtx);
    if (btCtx.count == 0) {
        safe_write(fd, "(stack trace unavailable)\n");
    }
    for (int i = 0; i < btCtx.count; i++) {
        char prefix[24];
        snprintf(prefix, sizeof(prefix), "  #%d pc ", i);
        write_symbolized(fd, prefix, btCtx.pcs[i]);
        safe_write(fd, "\n");
    }
    safe_write(fd, "\n=== End of Native Crash Report ===\n");
    close(fd);

    // 同时输出到 logcat
    __android_log_print(ANDROID_LOG_FATAL, TAG, "Native crash signal=%d code=%d written to %s", sig, code, path);
}

static void aibox_signal_handler(int sig, siginfo_t* info, void* context) {
    write_native_crash(sig, info, context);

    // 恢复默认处理（Android 上通常是 debuggerd 的 handler）
    sigaction(sig, &g_old_handlers[sig], NULL);

    // 关键修复：不要无条件 raise(sig)。
    // raise() 会把 siginfo 换成 si_code=SI_TKILL、si_addr=0，系统写出的 tombstone
    // 只剩「二次信号」的信息，原始 si_code / si_addr 永久丢失（用户日志正是如此）。
    //  - si_code > 0：内核产生的同步信号（SEGV_MAPERR / BUS_ADRERR ...）。
    //    直接 return 会重新执行那条指令，内核用【原始 si_code/si_addr】再投递一次，
    //    debuggerd 于是能写出真实的崩溃现场。
    //  - si_code <= 0：raise()/kill 发来的异步信号，无从重放，只能照旧重发。
    if (info && info->si_code > 0) {
        return;  // 重新执行 fault 指令 → 内核重投原始 SIGBUS/SIGSEGV
    }
    raise(sig);
}

// 安装 native 信号 handler
extern "C" {

JNIEXPORT void JNICALL
Java_com_aibox_infra_crash_NativeCrashHandler_installNativeCrashHandler(
    JNIEnv* env, jclass clazz, jstring crashDirJ) {
    (void)clazz;
    const char* crash_dir = env->GetStringUTFChars(crashDirJ, NULL);
    if (crash_dir) {
        strncpy(g_crash_dir, crash_dir, sizeof(g_crash_dir) - 1);
        g_crash_dir[sizeof(g_crash_dir) - 1] = 0;
        // 确保目录存在
        mkdir(g_crash_dir, 0755);
    }
    env->ReleaseStringUTFChars(crashDirJ, crash_dir);

    // 注册感兴趣的信号
    int signals[] = { SIGSEGV, SIGABRT, SIGFPE, SIGILL, SIGBUS };
    for (size_t i = 0; i < sizeof(signals) / sizeof(signals[0]); i++) {
        struct sigaction sa;
        memset(&sa, 0, sizeof(sa));
        sa.sa_sigaction = aibox_signal_handler;
        sa.sa_flags = SA_SIGINFO | SA_RESTART;
        sigemptyset(&sa.sa_mask);
        if (sigaction(signals[i], &sa, &g_old_handlers[signals[i]]) == 0) {
            __android_log_print(ANDROID_LOG_INFO, TAG, "Installed handler for signal %d", signals[i]);
        }
    }
}

}  // extern "C"
