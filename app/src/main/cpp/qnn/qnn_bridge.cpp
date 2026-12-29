// QNN / Genie runtime bridge for AIBox.
// Loaded at runtime via dlopen/dlsym; no link-time dependency on QAIRT libraries.
#include "qnn_abi.h"

#include <android/log.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <functional>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <cstdarg>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <deque>
#include <jni.h>
#include <map>
#include <memory>
#include <mutex>
#include <numeric>
#include <random>
#include <set>
#include <sstream>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>

namespace {

#define AQ_LOGI(...) __android_log_print(ANDROID_LOG_INFO, "AIBoxQnn", __VA_ARGS__)
#define AQ_LOGW(...) __android_log_print(ANDROID_LOG_WARN, "AIBoxQnn", __VA_ARGS__)
#define AQ_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "AIBoxQnn", __VA_ARGS__)

struct ScopeExitGuard { std::function<void()> fn; ~ScopeExitGuard() { if (fn) fn(); } };

// ---------------------------------------------------------------------------
// Small JSON parser / writer (for config and metadata strings)
// ---------------------------------------------------------------------------
struct Json {
    enum Type { NUL, BOOL, NUM, STR, ARR, OBJ } type = NUL;
    bool b = false;
    double num = 0.0;
    std::string s;
    std::vector<Json> arr;
    std::map<std::string, Json> obj;

    const Json& operator[](const std::string& k) const {
        static const Json kNull;
        auto it = obj.find(k);
        return (type == OBJ && it != obj.end()) ? it->second : kNull;
    }
    bool has(const std::string& k) const { return type == OBJ && obj.find(k) != obj.end(); }
    std::string str(const std::string& def = "") const { return type == STR ? s : def; }
    double number(double def = 0.0) const { return type == NUM ? num : def; }
    int integer(int def = 0) const { return type == NUM ? (int)num : def; }
    bool boolean(bool def = false) const { return type == BOOL ? b : def; }
};

struct JsonParser {
    const std::string& src;
    size_t p = 0;
    bool ok = true;
    explicit JsonParser(const std::string& s) : src(s) {}
    void ws() { while (p < src.size() && (src[p] == ' ' || src[p] == '\n' || src[p] == '\r' || src[p] == '\t')) ++p; }
    bool eat(char c) { ws(); if (p < src.size() && src[p] == c) { ++p; return true; } ok = false; return false; }
    std::string parseStr() {
        std::string out;
        if (!eat('"')) return out;
        while (p < src.size()) {
            char c = src[p++];
            if (c == '"') return out;
            if (c == '\\' && p < src.size()) {
                char e = src[p++];
                switch (e) {
                    case '"': out.push_back('"'); break;
                    case '\\': out.push_back('\\'); break;
                    case '/': out.push_back('/'); break;
                    case 'b': out.push_back('\b'); break;
                    case 'f': out.push_back('\f'); break;
                    case 'n': out.push_back('\n'); break;
                    case 'r': out.push_back('\r'); break;
                    case 't': out.push_back('\t'); break;
                    case 'u': {
                        if (p + 4 <= src.size()) {
                            unsigned cp = (unsigned)strtoul(src.substr(p, 4).c_str(), nullptr, 16);
                            p += 4;
                            if (cp < 0x80) out.push_back((char)cp);
                            else if (cp < 0x800) {
                                out.push_back((char)(0xC0 | (cp >> 6)));
                                out.push_back((char)(0x80 | (cp & 0x3F)));
                            } else {
                                out.push_back((char)(0xE0 | (cp >> 12)));
                                out.push_back((char)(0x80 | ((cp >> 6) & 0x3F)));
                                out.push_back((char)(0x80 | (cp & 0x3F)));
                            }
                        }
                        break;
                    }
                    default: out.push_back(e);
                }
            } else out.push_back(c);
        }
        ok = false;
        return out;
    }
    Json parse(int depth = 0) {
        Json v;
        if (depth > 64) { ok = false; return v; }
        ws();
        if (p >= src.size()) { ok = false; return v; }
        char c = src[p];
        if (c == '{') {
            ++p; v.type = Json::OBJ;
            ws();
            if (p < src.size() && src[p] == '}') { ++p; return v; }
            while (p < src.size()) {
                std::string k = parseStr();
                eat(':');
                v.obj[k] = parse(depth + 1);
                ws();
                if (p < src.size() && src[p] == ',') { ++p; continue; }
                eat('}');
                return v;
            }
            ok = false;
        } else if (c == '[') {
            ++p; v.type = Json::ARR;
            ws();
            if (p < src.size() && src[p] == ']') { ++p; return v; }
            while (p < src.size()) {
                v.arr.push_back(parse(depth + 1));
                ws();
                if (p < src.size() && src[p] == ',') { ++p; continue; }
                eat(']');
                return v;
            }
            ok = false;
        } else if (c == '"') {
            v.type = Json::STR; v.s = parseStr();
        } else if (src.compare(p, 4, "true") == 0) {
            v.type = Json::BOOL; v.b = true; p += 4;
        } else if (src.compare(p, 5, "false") == 0) {
            v.type = Json::BOOL; v.b = false; p += 5;
        } else if (src.compare(p, 4, "null") == 0) {
            v.type = Json::NUL; p += 4;
        } else {
            char* end = nullptr;
            double d = strtod(src.c_str() + p, &end);
            if (end == src.c_str() + p) { ok = false; return v; }
            v.type = Json::NUM; v.num = d;
            p = (size_t)(end - src.c_str());
        }
        return v;
    }
};

std::string jesc(const std::string& s) {
    std::string o = "\"";
    for (unsigned char c : s) {
        switch (c) {
            case '"': o += "\\\""; break;
            case '\\': o += "\\\\"; break;
            case '\n': o += "\\n"; break;
            case '\r': o += "\\r"; break;
            case '\t': o += "\\t"; break;
            default:
                if (c < 0x20) {
                    char b[8]; snprintf(b, sizeof(b), "\\u%04x", c); o += b;
                } else o.push_back((char)c);
        }
    }
    o += "\"";
    return o;
}

[[maybe_unused]] std::string jgetStringOrNull(const Json& j) { return j.type == Json::STR ? j.s : ""; }

std::mutex g_errMutex;
std::string g_lastError;
void setLastError(const std::string& e) {
    { std::lock_guard<std::mutex> lk(g_errMutex); g_lastError = e; }
    if (!e.empty()) AQ_LOGE("error: %s", e.c_str());
}
std::string getLastError() { std::lock_guard<std::mutex> lk(g_errMutex); return g_lastError; }

long long nowMs() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now().time_since_epoch()).count();
}

// ---------------------------------------------------------------------------
// Helpers: file mmap, dtype sizes, FP16 conversion
// ---------------------------------------------------------------------------
struct MappedFile {
    void* addr = nullptr;
    size_t size = 0;
    int fd = -1;
    // 用于崩溃诊断：当前映射的文件名（signal handler 里可读）
    std::string name;
    bool map(const std::string& path, std::string& err) {
        closeAll();
        bool dupOk = false;
        if (path.rfind("fd:", 0) == 0) {
            int rawFd = atoi(path.c_str() + 3);
            fd = dup(rawFd);
            dupOk = (fd >= 0);
        } else if (path.rfind("/proc/self/fd/", 0) == 0) {
            int rawFd = atoi(path.c_str() + 14);
            fd = dup(rawFd);
            dupOk = (fd >= 0);
        }
        if (!dupOk) {
            if (fd >= 0) { close(fd); fd = -1; }
            fd = open(path.c_str(), O_RDONLY);
            if (fd < 0) { err = "无法打开文件: " + path; return false; }
        }
        struct stat st {};
        if (fstat(fd, &st) != 0 || st.st_size <= 0) { err = "文件大小异常: " + path; closeAll(); return false; }
        size = (size_t)st.st_size;
        name = path;

        // ---- 崩溃诊断：SIGBUS 最常见的来源是 mmap 之后文件尾部（最后一页）不可读 ----
        // 这里只做记录 + 提前告警，不改动原有映射行为（保持向后兼容）。
        {
            const size_t pageSize = 4096;
            const size_t tail = size % pageSize;
            AQ_LOGI("mmap: %s size=%zu (%.2f MiB) mod4k=%zu fd=%d",
                    path.c_str(), size, (double)size / (1024.0 * 1024.0), tail, fd);
            if (tail != 0) {
                AQ_LOGW("mmap: %s 长度 %zu 不是 4K 对齐（尾页仅 %zu 字节有效），"
                        "若 SDK/QNN 按页读取尾部，会触发 SIGBUS(BUS_ADRERR)", path.c_str(), size, tail);
            }
        }

        addr = mmap(nullptr, size, PROT_READ, MAP_PRIVATE, fd, 0);
        if (addr == MAP_FAILED) { addr = nullptr; err = "mmap 失败: " + path; closeAll(); return false; }

        // ---- 映射后复核：mmap 期间文件是否被截断/替换（SAF 免复制挂载最怕这个）----
        // FUSE/SAF provider 的内存映射如果跟不上真实文件尾部，访问尾页就是 SIGBUS。
        struct stat st2 {};
        if (fstat(fd, &st2) == 0 && (size_t)st2.st_size != size) {
            AQ_LOGW("mmap: %s 映射期间文件大小发生变化 %zu -> %zu，卸载以避免 SIGBUS",
                    path.c_str(), size, (size_t)st2.st_size);
            err = "模型分片在映射期间被修改/截断: " + path;
            closeAll();
            return false;
        }
        return true;
    }
    void closeAll() {
        if (addr) { munmap(addr, size); addr = nullptr; }
        if (fd >= 0) { close(fd); fd = -1; }
        size = 0;
    }
    ~MappedFile() { closeAll(); }
};

int bitsPerElement(uint32_t dt) {
    switch (dt) {
        case 0x0002: case 0x0102: case 0x0302: case 0x0402: return 2;
        case 0x0004: case 0x0104: case 0x0304: case 0x0404: case 0x0204: return 4;
        case 0x0208: case 0x0008: case 0x0108: case 0x0308: case 0x0408: case 0x0508: return 8;
        case 0x0016: case 0x0116: case 0x0216: case 0x0226: case 0x0316: case 0x0416: return 16;
        case 0x0032: case 0x0132: case 0x0232: case 0x0322: case 0x0332: case 0x0422: case 0x0432: return 32;
        case 0x0064: case 0x0164: case 0x0264: return 64;
        default: return 32;
    }
}

[[maybe_unused]] size_t tensorByteSize(uint32_t rank, const uint32_t* dims, uint32_t dtype) {
    if (rank == 0) return (size_t)bitsPerElement(dtype) / 8;
    if (rank > 32 || !dims) return 0;
    uint64_t elems = 1;
    for (uint32_t i = 0; i < rank; ++i) {
        if (dims[i] == 0) return 0;  // dynamic/unknown dims treated as 0 here
        elems *= dims[i];
        if (elems > (1ULL << 36)) return 0;
    }
    int bpe = bitsPerElement(dtype);
    return (size_t)((elems * (uint64_t)bpe + 7ULL) / 8ULL);
}

size_t elemByteSize(uint32_t dtype) {
    int bpe = bitsPerElement(dtype);
    return bpe >= 8 ? (size_t)(bpe / 8) : 1;
}

float halfToFloat(uint16_t h) {
    uint32_t sign = ((uint32_t)h & 0x8000u) << 16;
    uint32_t exp = (h >> 10) & 0x1Fu;
    uint32_t mant = h & 0x3FFu;
    uint32_t f;
    if (exp == 0) {
        if (mant == 0) f = sign;
        else {
            exp = 1;
            while (!(mant & 0x400)) { mant <<= 1; --exp; }
            mant &= 0x3FF;
            f = sign | ((exp + 112) << 23) | (mant << 13);
        }
    } else if (exp == 0x1F) f = sign | 0x7F800000u | (mant << 13);
    else f = sign | ((exp + 112) << 23) | (mant << 13);
    float out; memcpy(&out, &f, sizeof(out)); return out;
}

uint16_t floatToHalf(float v) {
    uint32_t x; memcpy(&x, &v, 4);
    uint32_t sign = (x >> 16) & 0x8000u;
    int exp = (int)((x >> 23) & 0xFFu) - 127 + 15;
    uint32_t mant = x & 0x7FFFFFu;
    if (exp <= 0) return (uint16_t)sign;
    if (exp >= 0x1F) return (uint16_t)(sign | 0x7C00u);
    return (uint16_t)(sign | ((uint32_t)exp << 10) | (mant >> 13));
}

float bf16ToFloat(uint16_t h) { uint32_t v = ((uint32_t)h) << 16; float f; memcpy(&f, &v, 4); return f; }

float readElemAsFloat(const uint8_t* p, uint32_t dtype, float scale, int32_t offset, bool hasQuant) {
    switch (dtype) {
        case aq::kDataTypeFloat32: { float v; memcpy(&v, p, 4); return v; }
        case aq::kDataTypeFloat16: { uint16_t h; memcpy(&h, p, 2); return halfToFloat(h); }
        case aq::kDataTypeBFloat16: { uint16_t h; memcpy(&h, p, 2); return bf16ToFloat(h); }
        case aq::kDataTypeInt32: { int32_t v; memcpy(&v, p, 4); return hasQuant ? (float)(v + offset) * scale : (float)v; }
        case aq::kDataTypeInt64: { int64_t v; memcpy(&v, p, 8); return hasQuant ? (float)(v + offset) * scale : (float)v; }
        case aq::kDataTypeUint32: { uint32_t v; memcpy(&v, p, 4); return hasQuant ? (float)(v + offset) * scale : (float)v; }
        case aq::kDataTypeInt8: case aq::kDataTypeSFixed8: { int8_t v; memcpy(&v, p, 1); return hasQuant ? (float)((int)v + offset) * scale : (float)v; }
        case aq::kDataTypeUint8: case aq::kDataTypeUFixed8: { uint8_t v; memcpy(&v, p, 1); return hasQuant ? (float)((int)v + offset) * scale : (float)v; }
        case aq::kDataTypeInt16: case aq::kDataTypeSFixed16: { int16_t v; memcpy(&v, p, 2); return hasQuant ? (float)((int)v + offset) * scale : (float)v; }
        case aq::kDataTypeUint16: case aq::kDataTypeUFixed16: { uint16_t v; memcpy(&v, p, 2); return hasQuant ? (float)((int)v + offset) * scale : (float)v; }
        case aq::kDataTypeSFixed32: { int32_t v; memcpy(&v, p, 4); return hasQuant ? (float)(v + offset) * scale : (float)v; }
        default: return 0.0f;
    }
}

void writeFloatAsElem(uint8_t* p, uint32_t dtype, float v) {
    switch (dtype) {
        case aq::kDataTypeFloat32: memcpy(p, &v, 4); break;
        case aq::kDataTypeFloat16: { uint16_t h = floatToHalf(v); memcpy(p, &h, 2); break; }
        case aq::kDataTypeBFloat16: { uint32_t u; memcpy(&u, &v, 4); uint16_t h = (uint16_t)(u >> 16); memcpy(p, &h, 2); break; }
        default: {
            int32_t iv = (int32_t)llroundf(v);
            if (dtype == aq::kDataTypeInt32 || dtype == aq::kDataTypeUint32) memcpy(p, &iv, 4);
            else if (dtype == aq::kDataTypeInt64 || dtype == aq::kDataTypeUint64) { int64_t l = iv; memcpy(p, &l, 8); }
            else { uint32_t u = (uint32_t)iv; memcpy(p, &u, std::min(elemByteSize(dtype), (size_t)4)); }
        }
    }
}

bool isIntDtype(uint32_t dt) {
    return dt == aq::kDataTypeInt32 || dt == aq::kDataTypeUint32 ||
           dt == aq::kDataTypeInt64 || dt == aq::kDataTypeUint64 ||
           dt == aq::kDataTypeInt16 || dt == aq::kDataTypeUint16 ||
           dt == aq::kDataTypeInt8 || dt == aq::kDataTypeUint8 ||
           dt == aq::kDataTypeBool8;
}

bool isFloatDtype(uint32_t dt) {
    return dt == aq::kDataTypeFloat32 || dt == aq::kDataTypeFloat16 || dt == aq::kDataTypeBFloat16;
}

// ---------------------------------------------------------------------------
// QNN / Genie dynamic library table
// ---------------------------------------------------------------------------
struct GenieFns {
    aq::GenieDialogConfigCreateFromJsonFn configCreate = nullptr;
    aq::GenieDialogConfigFreeFn configFree = nullptr;
    aq::GenieDialogCreateFn create = nullptr;
    aq::GenieDialogFreeFn freeDlg = nullptr;
    aq::GenieDialogResetFn reset = nullptr;
    aq::GenieDialogSetPriorityFn setPriority = nullptr;
    aq::GenieDialogSetMaxNumTokensFn setMaxTokens = nullptr;
    aq::GenieDialogSignalFn signal = nullptr;
    aq::GenieDialogTokenQueryFn tokenQuery = nullptr;
    using ConfigBindLoggerFn = aq::GenieStatus (*)(const void*, const void*);
    ConfigBindLoggerFn configBindLogger = nullptr;
    using LogCreateFn = aq::GenieStatus (*)(const void*, void*, int32_t, const void**);
    using LogFreeFn = aq::GenieStatus (*)(const void*);
    LogCreateFn logCreate = nullptr;
    LogFreeFn logFree = nullptr;
};

struct RuntimeApi {
    void* hHtp = nullptr;
    void* hSys = nullptr;
    void* hGenie = nullptr;
    void* hStub = nullptr;
    void* hExt = nullptr;
    std::string loadNotes;

    // QNN HTP interface fn pointers
    aq::BackendCreateFn backendCreate = nullptr;
    aq::BackendFreeFn backendFree = nullptr;
    aq::ContextCreateFromBinaryFn contextCreateFromBinary = nullptr;
    aq::ContextGetPropertyFn contextGetProperty = nullptr;
    aq::ContextCreateFromBinaryListAsyncFn contextCreateFromBinaryListAsync = nullptr;
    aq::DeviceGetInfrastructureFn deviceGetInfrastructure = nullptr;
    aq::ContextFreeFn contextFree = nullptr;
    aq::GraphRetrieveFn graphRetrieve = nullptr;
    aq::GraphExecuteFn graphExecute = nullptr;
    aq::SignalCreateFn signalCreate = nullptr;
    aq::SignalTriggerFn signalTrigger = nullptr;
    aq::SignalFreeFn signalFree = nullptr;
    aq::ErrorGetVerboseMessageFn errorVerbose = nullptr;
    aq::ErrorFreeVerboseMessageFn errorFreeVerbose = nullptr;
    aq::DeviceCreateFn deviceCreate = nullptr;
    aq::DeviceFreeFn deviceFree = nullptr;
    aq::LogCreateFn logCreate = nullptr;
    aq::LogSetLogLevelFn logSetLogLevel = nullptr;
    aq::LogFreeFn logFree = nullptr;
    aq::LogHandle logH = nullptr;

    // QNN System interface fn pointers
    aq::SystemContextCreateFn sysCreate = nullptr;
    aq::SystemContextGetMetaDataFn sysGetMetaData = nullptr;
    aq::SystemContextFreeFn sysFree = nullptr;

    GenieFns genie;
};

std::mutex g_rtMutex;
std::map<std::string, std::shared_ptr<RuntimeApi>> g_rtCache;

std::string qnnErrText(RuntimeApi* rt, aq::ErrorHandle e) {
    if (rt && rt->errorVerbose && rt->errorFreeVerbose) {
        const char* msg = nullptr;
        if (rt->errorVerbose(e, &msg) == aq::kSuccess && msg) {
            std::string s(msg);
            rt->errorFreeVerbose(msg);
            return s + " (code=" + std::to_string(e) + ")";
        }
    }
    return "QNN error code=" + std::to_string(e);
}

std::mutex g_htpLogMutex;
std::deque<std::string> g_htpLogs;

void qnnHtpLogCallback(const char* fmt, int32_t level, uint64_t /*ts*/, va_list args) {
    char buf[1024];
    va_list copy1;
    va_copy(copy1, args);
    int n = vsnprintf(buf, sizeof(buf), fmt ? fmt : "", copy1);
    va_end(copy1);
    if (n < 0) return;
    __android_log_print(level <= 1 ? ANDROID_LOG_ERROR : (level == 2 ? ANDROID_LOG_WARN : ANDROID_LOG_INFO),
                        "AIBoxQnnHtp", "%s", buf);
    buf[sizeof(buf) - 1] = '\0';
    // Filter known-benign spam out of the diagnostic ring buffer so root-cause lines survive (GenieX same policy).
    if (strstr(buf, "[SetBufName]") || strstr(buf, "UnMapping buffer fd") ||
        strstr(buf, "memory failed to unmap") || strstr(buf, "memory unmap error reporting failed") ||
        strstr(buf, "m_CFBCallbackInfoObj")) {
        return;
    }
    std::lock_guard<std::mutex> lk(g_htpLogMutex);
    if (g_htpLogs.size() >= 2000) g_htpLogs.pop_front();
    g_htpLogs.emplace_back(buf);
}

void htpLogClear() {
    std::lock_guard<std::mutex> lk(g_htpLogMutex);
    g_htpLogs.clear();
}

std::string htpLogTail(int maxLines = 40) {
    std::lock_guard<std::mutex> lk(g_htpLogMutex);
    std::string out;
    int start = std::max(0, (int)g_htpLogs.size() - maxLines);
    for (size_t i = (size_t)start; i < g_htpLogs.size(); ++i) {
        if (!out.empty()) out += "\n";
        std::string line = g_htpLogs[i];
        while (!line.empty() && (line.back() == '\n' || line.back() == '\r')) line.pop_back();
        if (line.size() > 320) line = line.substr(0, 320) + "...";
        out += line;
    }
    return out;
}

template <typename T>
T fnAt(const void* table, size_t off) {
    T fn = nullptr;
    if (table) memcpy(&fn, (const char*)table + off, sizeof(void*));
    return fn;
}

std::vector<std::string> splitPathAny(const std::string& s) {
    std::vector<std::string> out;
    std::string cur;
    for (char c : s) {
        // 读取旧值时同时兼容 ';'（FastRPC 标准）与 ':'（历史误写值），保证同进程内修正也能生效
        if (c == ';' || c == ':') {
            if (!cur.empty()) { out.push_back(cur); cur.clear(); }
        } else cur.push_back(c);
    }
    if (!cur.empty()) out.push_back(cur);
    return out;
}

void mergeEnvPath(const char* name, const std::vector<std::string>& addFront, char sep = ';') {
    std::vector<std::string> parts;
    const char* old = getenv(name);
    if (old) parts = splitPathAny(old);
    std::vector<std::string> merged = addFront;
    merged.push_back("/vendor/lib/rfsa/adsp");
    merged.push_back("/vendor/lib/rfsa/cdsp");
    merged.push_back("/vendor/dsp/cdsp");
    merged.push_back("/vendor/dsp/adsp");
    for (const auto& p : parts) merged.push_back(p);
    std::vector<std::string> uniq;
    for (const auto& p : merged) if (std::find(uniq.begin(), uniq.end(), p) == uniq.end()) uniq.push_back(p);
    std::string joined;
    for (size_t i = 0; i < uniq.size(); ++i) { if (i) joined += sep; joined += uniq[i]; }
    setenv(name, joined.c_str(), 1);
}

void* dlopenFull(const std::string& path, int flags, std::string* why) {
    dlerror();
    void* h = dlopen(path.c_str(), flags);
    if (!h && why) { const char* e = dlerror(); *why = e ? e : "unknown dlerror"; }
    return h;
}

std::shared_ptr<RuntimeApi> ensureRuntime(
        const std::string& runtimeDir, const std::string& skelDir, int archVer,
        bool needGenie, bool needHtp, std::string& err) {
    std::lock_guard<std::mutex> lk(g_rtMutex);
    std::string key = runtimeDir + "|" + std::to_string(archVer);
    auto it = g_rtCache.find(key);
    std::shared_ptr<RuntimeApi> rt;
    bool isNewRt = false;
    if (it != g_rtCache.end()) rt = it->second;
    // 不在字段填充前放入缓存：加载失败返回 nullptr 时不得留下半成品 RuntimeApi 污染后续调用
    else { rt = std::make_shared<RuntimeApi>(); isNewRt = true; }

    if (!rt->hSys) {
        rt->hSys = dlopenFull(runtimeDir + "/libQnnSystem.so", RTLD_NOW | RTLD_GLOBAL, &err);
        if (!rt->hSys) { err = "加载 libQnnSystem.so 失败: " + err; return nullptr; }
        auto getSysProviders = reinterpret_cast<aq::GetSystemInterfaceProvidersFn>(dlsym(rt->hSys, "QnnSystemInterface_getProviders"));
        if (getSysProviders) {
            const void** providers = nullptr; uint32_t count = 0;
            if (getSysProviders(&providers, &count) == aq::kSuccess && providers) {
                for (uint32_t i = 0; i < count; ++i) {
                    const char* p = (const char*)providers[i];
                    if (!p) continue;
                    const void* table = p + aq::kSystemFnsOffset;  // 函数表按值内嵌在结构体内，这里直接取内联地址，不能再解引用
                    if (!table) continue;
                    auto c = fnAt<aq::SystemContextCreateFn>(table, aq::kSysFnSystemContextCreate);
                    auto g = fnAt<aq::SystemContextGetMetaDataFn>(table, aq::kSysFnSystemContextGetMetaData);
                    auto f = fnAt<aq::SystemContextFreeFn>(table, aq::kSysFnSystemContextFree);
                    if (c && g && f) { rt->sysCreate = c; rt->sysGetMetaData = g; rt->sysFree = f; break; }
                }
            }
        }
        if (!rt->sysCreate) { err = "libQnnSystem.so 未找到可用 SystemContext 接口"; return nullptr; }
    }

    if (!needHtp && !needGenie) { if (isNewRt) g_rtCache[key] = rt; return rt; }

    if (!rt->hHtp) {
        // FastRPC 官方源码 apps_std_get_search_paths_with_env 使用分号 ";" 分隔 ADSP_LIBRARY_PATH，不是冒号！
        mergeEnvPath("ADSP_LIBRARY_PATH", {skelDir}, ';');
        mergeEnvPath("DSP_LIBRARY_PATH", {skelDir}, ';');
        // FastRPC host library (best effort by soname first, then standard vendor path)
        void* cdsprpc = dlopen("libcdsprpc.so", RTLD_NOW | RTLD_GLOBAL);
        if (!cdsprpc) cdsprpc = dlopen("/vendor/lib64/libcdsprpc.so", RTLD_NOW | RTLD_GLOBAL);

        std::string arch = std::to_string(archVer);
        std::string stubErr, htpErr, extErr;
        rt->hStub = dlopenFull(runtimeDir + "/libQnnHtpV" + arch + "Stub.so", RTLD_NOW | RTLD_GLOBAL, &stubErr);
        rt->hHtp = dlopenFull(runtimeDir + "/libQnnHtp.so", RTLD_NOW | RTLD_GLOBAL, &htpErr);
        if (!rt->hHtp) {
            err = "加载 libQnnHtp.so 失败: " + htpErr + (stubErr.empty() ? "" : ("; stub: " + stubErr)) +
                  "; ADSP_LIBRARY_PATH=" + (getenv("ADSP_LIBRARY_PATH") ? getenv("ADSP_LIBRARY_PATH") : "");
            return nullptr;
        }
        rt->hExt = dlopenFull(runtimeDir + "/libQnnHtpNetRunExtensions.so", RTLD_NOW | RTLD_LOCAL, &extErr);

        auto getProviders = reinterpret_cast<aq::GetInterfaceProvidersFn>(dlsym(rt->hHtp, "QnnInterface_getProviders"));
        if (getProviders) {
            const void** providers = nullptr; uint32_t count = 0;
            if (getProviders(&providers, &count) == aq::kSuccess && providers) {
                for (uint32_t i = 0; i < count; ++i) {
                    const char* p = (const char*)providers[i];
                    if (!p) continue;
                    const aq::ApiVersion* api = reinterpret_cast<const aq::ApiVersion*>(p + aq::kInterfaceApiVersionOffset);
                    if (api->coreApiVersion.major != 2) continue;
                    const void* table = p + aq::kInterfaceFnsOffset;  // 函数表按值内嵌在 QnnInterface_t 内（sizeof 640B），直接取 p+40 而非 *(p+40)
                    if (!table) continue;
                    rt->backendCreate = fnAt<aq::BackendCreateFn>(table, aq::kFnBackendCreate);
                    rt->backendFree = fnAt<aq::BackendFreeFn>(table, aq::kFnBackendFree);
                    rt->contextCreateFromBinary = fnAt<aq::ContextCreateFromBinaryFn>(table, aq::kFnContextCreateFromBinary);
                    rt->contextGetProperty = fnAt<aq::ContextGetPropertyFn>(table, aq::kFnContextGetProperty);
                    rt->contextCreateFromBinaryListAsync = fnAt<aq::ContextCreateFromBinaryListAsyncFn>(table, aq::kFnContextCreateFromBinaryListAsync);
                    rt->deviceGetInfrastructure = fnAt<aq::DeviceGetInfrastructureFn>(table, aq::kFnDeviceGetInfrastructure);
                    rt->contextFree = fnAt<aq::ContextFreeFn>(table, aq::kFnContextFree);
                    rt->graphRetrieve = fnAt<aq::GraphRetrieveFn>(table, aq::kFnGraphRetrieve);
                    rt->graphExecute = fnAt<aq::GraphExecuteFn>(table, aq::kFnGraphExecute);
                    rt->signalCreate = fnAt<aq::SignalCreateFn>(table, aq::kFnSignalCreate);
                    rt->signalTrigger = fnAt<aq::SignalTriggerFn>(table, aq::kFnSignalTrigger);
                    rt->signalFree = fnAt<aq::SignalFreeFn>(table, aq::kFnSignalFree);
                    rt->errorVerbose = fnAt<aq::ErrorGetVerboseMessageFn>(table, aq::kFnErrorGetVerboseMessage);
                    rt->errorFreeVerbose = fnAt<aq::ErrorFreeVerboseMessageFn>(table, aq::kFnErrorFreeVerboseMessage);
                    rt->deviceCreate = fnAt<aq::DeviceCreateFn>(table, aq::kFnDeviceCreate);
                    rt->deviceFree = fnAt<aq::DeviceFreeFn>(table, aq::kFnDeviceFree);
                    rt->logCreate = fnAt<aq::LogCreateFn>(table, aq::kFnLogCreate);
                    rt->logSetLogLevel = fnAt<aq::LogSetLogLevelFn>(table, aq::kFnLogSetLogLevel);
                    rt->logFree = fnAt<aq::LogFreeFn>(table, aq::kFnLogFree);
                    break;
                }
            }
        }
        if (!rt->backendCreate) {
            err = "libQnnHtp.so 未导出可用的 QNN 2.x 接口 (coreApiVersion.major != 2 或符号缺失)";
            return nullptr;
        }
        if (!stubErr.empty()) rt->loadNotes += "stub预载告警: " + stubErr + "; ";
    }

    if (rt->hHtp && rt->logCreate && !rt->logH) {
        if (rt->logCreate(reinterpret_cast<void*>(qnnHtpLogCallback), aq::kLogLevelVerbose, &rt->logH) != aq::kSuccess) {
            rt->logH = nullptr;
        } else if (rt->logSetLogLevel) {
            rt->logSetLogLevel(rt->logH, aq::kLogLevelWarn);
        }
    }

    if (needGenie && !rt->hGenie) {
        std::string gErr;
        rt->hGenie = dlopenFull(runtimeDir + "/libGenie.so", RTLD_NOW | RTLD_GLOBAL, &gErr);
        if (!rt->hGenie) { err = "加载 libGenie.so 失败: " + gErr; return nullptr; }
        auto d = [&](const char* n) { return dlsym(rt->hGenie, n); };
        rt->genie.configCreate = reinterpret_cast<aq::GenieDialogConfigCreateFromJsonFn>(d("GenieDialogConfig_createFromJson"));
        rt->genie.configFree = reinterpret_cast<aq::GenieDialogConfigFreeFn>(d("GenieDialogConfig_free"));
        rt->genie.create = reinterpret_cast<aq::GenieDialogCreateFn>(d("GenieDialog_create"));
        rt->genie.freeDlg = reinterpret_cast<aq::GenieDialogFreeFn>(d("GenieDialog_free"));
        rt->genie.reset = reinterpret_cast<aq::GenieDialogResetFn>(d("GenieDialog_reset"));
        rt->genie.setPriority = reinterpret_cast<aq::GenieDialogSetPriorityFn>(d("GenieDialog_setPriority"));
        rt->genie.setMaxTokens = reinterpret_cast<aq::GenieDialogSetMaxNumTokensFn>(d("GenieDialog_setMaxNumTokens"));
        rt->genie.signal = reinterpret_cast<aq::GenieDialogSignalFn>(d("GenieDialog_signal"));
        rt->genie.tokenQuery = reinterpret_cast<aq::GenieDialogTokenQueryFn>(d("GenieDialog_tokenQuery"));
        rt->genie.configBindLogger = reinterpret_cast<GenieFns::ConfigBindLoggerFn>(d("GenieDialogConfig_bindLogger"));
        rt->genie.logCreate = reinterpret_cast<GenieFns::LogCreateFn>(d("GenieLog_create"));
        rt->genie.logFree = reinterpret_cast<GenieFns::LogFreeFn>(d("GenieLog_free"));
        if (!rt->genie.configCreate || !rt->genie.create || !rt->genie.tokenQuery || !rt->genie.freeDlg) {
            err = "libGenie.so 缺少必需的 GenieDialog 导出函数";
            return nullptr;
        }
    }
    if (isNewRt) g_rtCache[key] = rt;
    return rt;
}

// ---------------------------------------------------------------------------
// Metadata model shared by inspect and graph runner
// ---------------------------------------------------------------------------
struct TensorMeta {
    uint32_t id = 0;
    std::string name;
    int32_t type = 0;
    uint32_t dataFormat = 0;
    uint32_t dataType = 0;
    uint32_t encDef = 0, quantEnc = 0;
    float scale = 0.0f;
    int32_t offset = 0;
    std::vector<uint32_t> dims;

    size_t bytes() const {
        if (dims.empty()) return elemByteSize(dataType);
        uint64_t n = 1;
        for (uint32_t d : dims) { if (d == 0) return 0; n *= d; }
        int bpe = bitsPerElement(dataType);
        return (size_t)((n * bpe + 7ULL) / 8ULL);
    }
};

bool tensorHasQuant(const TensorMeta& m) {
    return m.encDef == aq::kDefinitionDefined && m.scale > 0.0f && !isFloatDtype(m.dataType);
}

float readTensorElem(const uint8_t* p, const TensorMeta& m) {
    return readElemAsFloat(p, m.dataType, m.scale, m.offset, tensorHasQuant(m));
}

void writeQuantElem(uint8_t* p, const TensorMeta& m, float v) {
    if (!tensorHasQuant(m)) { writeFloatAsElem(p, m.dataType, v); return; }
    int64_t q = (int64_t)llroundf(v / m.scale) - (int64_t)m.offset;
    switch (m.dataType) {
        case aq::kDataTypeInt8: case aq::kDataTypeSFixed8:
            q = std::max<int64_t>(-128, std::min<int64_t>(127, q)); break;
        case aq::kDataTypeUint8: case aq::kDataTypeUFixed8: case aq::kDataTypeBool8:
            q = std::max<int64_t>(0, std::min<int64_t>(255, q)); break;
        case aq::kDataTypeInt16: case aq::kDataTypeSFixed16:
            q = std::max<int64_t>(-32768, std::min<int64_t>(32767, q)); break;
        case aq::kDataTypeUint16: case aq::kDataTypeUFixed16:
            q = std::max<int64_t>(0, std::min<int64_t>(65535, q)); break;
        default:
            q = std::max<int64_t>(-2147483648LL, std::min<int64_t>(2147483647LL, q)); break;
    }
    switch (m.dataType) {
        case aq::kDataTypeInt8: case aq::kDataTypeSFixed8: { int8_t x = (int8_t)q; memcpy(p, &x, 1); break; }
        case aq::kDataTypeUint8: case aq::kDataTypeUFixed8: case aq::kDataTypeBool8: { uint8_t x = (uint8_t)q; memcpy(p, &x, 1); break; }
        case aq::kDataTypeInt16: case aq::kDataTypeSFixed16: { int16_t x = (int16_t)q; memcpy(p, &x, 2); break; }
        case aq::kDataTypeUint16: case aq::kDataTypeUFixed16: { uint16_t x = (uint16_t)q; memcpy(p, &x, 2); break; }
        default: { int32_t x = (int32_t)q; memcpy(p, &x, 4); break; }
    }
}

TensorMeta copyTensor(const aq::Tensor* t) {
    TensorMeta m;
    if (!t) return m;
    const auto& v = t->v1;
    m.id = v.id;
    if (v.name) m.name = v.name;
    m.type = v.type;
    m.dataFormat = v.dataFormat;
    m.dataType = v.dataType;
    m.encDef = (uint32_t)v.quantizeParams.encodingDefinition;
    m.quantEnc = (uint32_t)v.quantizeParams.quantizationEncoding;
    m.scale = v.quantizeParams.scaleOffsetEncoding.scale;
    m.offset = v.quantizeParams.scaleOffsetEncoding.offset;
    if (v.rank > 0 && v.rank <= 32 && v.dimensions) {
        m.dims.assign(v.dimensions, v.dimensions + v.rank);
    }
    return m;
}

std::string dimsJson(const std::vector<uint32_t>& dims) {
    std::string s = "[";
    for (size_t i = 0; i < dims.size(); ++i) { if (i) s += ","; s += std::to_string(dims[i]); }
    return s + "]";
}

std::string tensorMetaJson(const TensorMeta& m) {
    std::ostringstream os;
    os << "{\"id\":" << m.id << ",\"name\":" << jesc(m.name) << ",\"type\":" << m.type
       << ",\"dataType\":" << m.dataType << ",\"dims\":" << dimsJson(m.dims)
       << ",\"bytes\":" << (unsigned long long)m.bytes();
    if (m.encDef == 1) os << ",\"scale\":" << m.scale << ",\"offset\":" << m.offset;
    os << "}";
    return os.str();
}

// Parse BinaryInfo via libQnnSystem; builds JSON and optionally fills graph metas.
struct RawGraphInfo {
    std::string name;
    std::vector<TensorMeta> ins, outs;
};

bool readBinaryMetadata(RuntimeApi* rt, const MappedFile& mf, std::vector<RawGraphInfo>& out, std::string& err) {
    aq::SystemContextHandle sysCtx = nullptr;
    if (rt->sysCreate(&sysCtx) != aq::kSuccess || !sysCtx) { err = "QnnSystemContext_create 失败"; return false; }
    const void* binInfo = nullptr;
    auto e = rt->sysGetMetaData(sysCtx, mf.addr, mf.size, &binInfo);
    if (e != aq::kSuccess || !binInfo) {
        rt->sysFree(sysCtx);
        err = "systemContextGetMetaData 失败: " + qnnErrText(rt, e);
        return false;
    }
    const char* base = (const char*)binInfo;
    int32_t version = *(const int32_t*)base;
    size_t numOff = 120, ptrOff = 128;
    if (version == 3) { numOff = 96; ptrOff = 104; }
    else if (version != 1 && version != 2) {
        rt->sysFree(sysCtx);
        err = "未知的 BinaryInfo version=" + std::to_string(version);
        return false;
    }
    uint32_t numGraphs = *(const uint32_t*)(base + numOff);
    const char* graphs = *(const char* const*)(base + ptrOff);
    const size_t graphStride = sizeof(aq::SystemGraphInfo);  // 88 on LP64, verified
    if (numGraphs > 256 || (numGraphs > 0 && !graphs)) {
        rt->sysFree(sysCtx);
        err = "BinaryInfo 图数量异常: " + std::to_string(numGraphs);
        return false;
    }
    for (uint32_t g = 0; g < numGraphs; ++g) {
        const char* gp = graphs + (size_t)g * graphStride;
        const aq::SystemGraphInfo* gi = reinterpret_cast<const aq::SystemGraphInfo*>(gp);
        RawGraphInfo rg;
        if (gi->graphName) rg.name = gi->graphName;
        if (gi->graphInputs && gi->numGraphInputs <= 512) {
            const char* arr = reinterpret_cast<const char*>(gi->graphInputs);
            for (uint32_t i = 0; i < gi->numGraphInputs; ++i)
                rg.ins.push_back(copyTensor(reinterpret_cast<const aq::Tensor*>(arr + i * sizeof(aq::Tensor))));
        }
        if (gi->graphOutputs && gi->numGraphOutputs <= 512) {
            const char* arr = reinterpret_cast<const char*>(gi->graphOutputs);
            for (uint32_t i = 0; i < gi->numGraphOutputs; ++i)
                rg.outs.push_back(copyTensor(reinterpret_cast<const aq::Tensor*>(arr + i * sizeof(aq::Tensor))));
        }
        out.push_back(std::move(rg));
    }
    rt->sysFree(sysCtx);
    return true;
}

// ---------------------------------------------------------------------------
// Base engine with background worker and token queue
// ---------------------------------------------------------------------------
struct EngineBase {
    std::mutex stateM;
    std::mutex opM;
    std::condition_variable cv;
    std::deque<int32_t> queue;
    std::thread worker;
    bool done = true;
    bool cleaned = false;
    std::atomic<bool> abortFlag{false};
    std::atomic<bool> leakedWorker{false};
    std::string errMsg;
    int lastStatus = 0;
    long long startMs = 0, firstTokMs = 0, lastTokMs = 0;
    int promptTokens = 0, genTokens = 0, totalGen = 0;
    int contextUsed = 0, contextMax = 0;

    virtual ~EngineBase() {}
    virtual void interruptImpl() = 0;
    virtual void releaseResources() = 0;
    virtual bool startGeneration(const std::vector<int32_t>& tokens, int maxTokens,
                                 float temp, int topK, float topP, float repeatPenalty,
                                 std::string& err) = 0;

    void pushTokens(const int32_t* t, size_t n) {
        if (!t || n == 0) return;
        std::lock_guard<std::mutex> lk(stateM);
        for (size_t i = 0; i < n; ++i) queue.push_back(t[i]);
        long long now = nowMs();
        if (firstTokMs == 0) firstTokMs = now;
        lastTokMs = now;
        genTokens += (int)n;
        totalGen += (int)n;
        contextUsed = promptTokens + totalGen;
        cv.notify_all();
    }

    void finishWith(int status, const std::string& err) {
        {
            std::lock_guard<std::mutex> lk(stateM);
            lastStatus = status;
            if (!err.empty()) errMsg = err;
            done = true;
        }
        cv.notify_all();
    }

    void stopWorker() {
        abortFlag.store(true);
        if (!worker.joinable()) return;
        // Never signalTrigger an abort signal from reset/stop: nativeReset calls this right before
        // starting a new generation, and a pre-triggered signal handle must not enter graphExecute.
        {
            std::unique_lock<std::mutex> lk(stateM);
            cv.wait_for(lk, std::chrono::milliseconds(2500), [&]() { return done; });
        }
        if (!done) {
            AQ_LOGW("QNN worker stuck >2500ms in native execution; detaching and quarantining engine");
            {
                std::lock_guard<std::mutex> lk(stateM);
                leakedWorker.store(true);
                lastStatus = -12;
                errMsg = "上一次推理在 HTP 内超时未退出，已隔离会话，请重新加载模型";
                done = true;
            }
            cv.notify_all();
            try { worker.detach(); } catch (...) {}
            return;
        }
        worker.join();
    }

    void shutdown() {
        stopWorker();
        if (leakedWorker.load()) {
            AQ_LOGW("QNN engine quarantined: skip releaseResources to avoid UAF on stuck worker");
            return;
        }
        std::lock_guard<std::mutex> lk(opM);
        if (!cleaned) { cleaned = true; releaseResources(); }
    }

    virtual std::string statsJson() {
        std::lock_guard<std::mutex> lk(stateM);
        long long now = nowMs();
        double dtSec = (now - startMs) / 1000.0;
        double tokSec = 0.0;
        if (firstTokMs > 0 && lastTokMs > firstTokMs) tokSec = genTokens * 1000.0 / (double)(lastTokMs - firstTokMs);
        else if (genTokens > 0 && dtSec > 0.01) tokSec = genTokens / dtSec;
        std::ostringstream os;
        os << "{\"done\":" << (done ? "true" : "false") << ",\"status\":" << lastStatus
           << ",\"promptTokens\":" << promptTokens << ",\"genTokens\":" << genTokens
           << ",\"tokensPerSecond\":" << tokSec << ",\"contextUsed\":" << contextUsed
           << ",\"contextMax\":" << contextMax << ",\"error\":" << jesc(errMsg) << "}";
        return os.str();
    }
};

// ---------------------------------------------------------------------------
// Genie engine (libGenie.so)
// ---------------------------------------------------------------------------
std::mutex g_gLogMutex;
std::deque<std::string> g_gLogs;

void genieLogCallback(const void* /*handle*/, const char* fmt, int32_t level, uint64_t /*ts*/, va_list args) {
    char buf[1024];
    va_list copy1, copy2;
    va_copy(copy1, args);
    va_copy(copy2, args);
    int n = vsnprintf(buf, sizeof(buf), fmt ? fmt : "", copy1);
    va_end(copy1);
    if (n >= 0) {
        __android_log_vprint(level <= 1 ? ANDROID_LOG_ERROR : (level == 2 ? ANDROID_LOG_WARN : ANDROID_LOG_INFO),
                             "Genie", fmt ? fmt : "", copy2);
    }
    va_end(copy2);
    if (n < 0) return;
    std::lock_guard<std::mutex> lk(g_gLogMutex);
    if (g_gLogs.size() > 64) g_gLogs.pop_front();
    g_gLogs.push_back(std::string(buf));
}

std::string genieLogTail(int maxLines = 5) {
    std::lock_guard<std::mutex> lk(g_gLogMutex);
    std::string out;
    int start = std::max(0, (int)g_gLogs.size() - maxLines);
    for (size_t i = (size_t)start; i < g_gLogs.size(); ++i) {
        if (!out.empty()) out += " | ";
        std::string line = g_gLogs[i];
        if (line.size() > 220) line = line.substr(0, 220);
        out += line;
    }
    return out;
}

struct GenieRunner : EngineBase {
    std::shared_ptr<RuntimeApi> rt;
    const void* dialog = nullptr;
    const void* loggerH = nullptr;
    std::atomic<int> lastSentenceCode{0};

    ~GenieRunner() override { shutdown(); }

    void releaseResources() override {
        if (dialog && rt && rt->genie.freeDlg) {
            rt->genie.freeDlg(dialog);
            dialog = nullptr;
        }
        if (loggerH && rt && rt->genie.logFree) {
            rt->genie.logFree(loggerH);
            loggerH = nullptr;
        }
    }

    void interruptImpl() override {
        if (dialog && rt && rt->genie.signal) {
            rt->genie.signal(dialog, aq::kGenieDialogActionAbort);
        }
    }

    static void tokenCallback(const uint32_t* tokens, uint32_t numTokens, int32_t code, const void* ud) {
        if (!ud) return;
        auto* self = reinterpret_cast<GenieRunner*>(const_cast<void*>(ud));
        self->lastSentenceCode.store(code);
        if (tokens && numTokens > 0) self->pushTokens(reinterpret_cast<const int32_t*>(tokens), numTokens);
    }

    bool open(const std::shared_ptr<RuntimeApi>& rtIn, const std::string& genieJson, std::string& err) {
        rt = rtIn;
        contextMax = 0;
        try {
            Json root = JsonParser(genieJson).parse(0);
            const Json* ctx = nullptr;
            if (root.type == Json::OBJ) {
                auto dit = root.obj.find("dialog");
                if (dit != root.obj.end() && dit->second.type == Json::OBJ) {
                    auto cit = dit->second.obj.find("context");
                    if (cit != dit->second.obj.end() && cit->second.type == Json::OBJ) ctx = &cit->second;
                }
            }
            if (ctx) {
                auto sit = ctx->obj.find("size");
                if (sit != ctx->obj.end()) contextMax = (int)sit->second.num;
            }
        } catch (...) {}
        {
            std::lock_guard<std::mutex> lk(g_gLogMutex);
            g_gLogs.clear();
        }
        if (rt->genie.logCreate) {
            rt->genie.logCreate(nullptr, reinterpret_cast<void*>(&genieLogCallback), 2, &loggerH);  // WARN and above
        }
        const void* cfg = nullptr;
        auto st = rt->genie.configCreate(genieJson.c_str(), &cfg);
        if (st != aq::kGenieSuccess || !cfg) {
            err = "GenieDialogConfig_createFromJson 失败 status=" + std::to_string(st) +
                  (genieLogTail().empty() ? "" : ("\nGenie日志: " + genieLogTail()));
            releaseResources();
            return false;
        }
        if (loggerH && rt->genie.configBindLogger) rt->genie.configBindLogger(cfg, loggerH);
        st = rt->genie.create(cfg, &dialog);
        if (rt->genie.configFree) rt->genie.configFree(cfg);
        if (st != aq::kGenieSuccess || !dialog) {
            err = "GenieDialog_create 失败 status=" + std::to_string(st) +
                  (genieLogTail().empty() ? "" : ("\nGenie日志: " + genieLogTail()));
            releaseResources();
            return false;
        }
        if (rt->genie.setPriority) rt->genie.setPriority(dialog, nullptr, aq::kGenieDialogPriorityHigh);
        return true;
    }

    bool startGeneration(const std::vector<int32_t>& tokens, int maxTokens,
                         float, int, float, float, std::string& err) override {
        std::lock_guard<std::mutex> lk(opM);
        if (!dialog) { err = "Genie dialog 未初始化"; return false; }
        if (worker.joinable()) worker.join();
        {
            std::lock_guard<std::mutex> slk(stateM);
            queue.clear(); done = false; errMsg.clear(); lastStatus = 0;
            startMs = nowMs(); firstTokMs = 0; lastTokMs = startMs;
            promptTokens = (int)tokens.size(); genTokens = 0;
            contextUsed = promptTokens;
        }
        abortFlag.store(false);
        lastSentenceCode.store(0);
        int mt = std::max(1, maxTokens);
        worker = std::thread([this, tokens, mt]() {
            if (rt->genie.setMaxTokens) rt->genie.setMaxTokens(dialog, (uint32_t)mt);
            int st = rt->genie.tokenQuery(dialog, reinterpret_cast<const uint32_t*>(tokens.data()),
                                          (uint32_t)tokens.size(), aq::kGenieSentenceComplete,
                                          &GenieRunner::tokenCallback, this);
            if (abortFlag.load() || st == aq::kGenieWarningAborted) {
                finishWith(1, "");
            } else if (st == aq::kGenieSuccess || st == aq::kGenieWarningContextExceeded) {
                finishWith(st == aq::kGenieWarningContextExceeded ? 4 : 0, "");
            } else {
                finishWith(st, "Genie tokenQuery 失败 status=" + std::to_string(st) +
                               (genieLogTail().empty() ? "" : ("\nGenie日志: " + genieLogTail())));
            }
        });
        return true;
    }

    bool resetDialog() {
        std::lock_guard<std::mutex> lk(opM);
        if (!done) return false;
        if (dialog && rt->genie.reset) return rt->genie.reset(dialog) == aq::kGenieSuccess;
        return true;
    }
};

// ---------------------------------------------------------------------------
// Raw QNN graph engine (for non-Genie context binaries)
// ---------------------------------------------------------------------------
// 注意：不要通过 QnnDevice_Infrastructure_t 里的函数指针做 DVCS/性能配置。
// 该结构是 clean-room 猜测布局，与 QAIRT 实际 ABI 不一致时会把普通字段当函数指针调用，
// 直接跳到非法地址（SIGBUS BUS_ADRALN）。性能配置请走 Genie / HTP backend extensions JSON。

struct GraphInst {
    std::string name;
    aq::GraphHandle handle = nullptr;
    std::vector<TensorMeta> ins, outs;
    std::vector<std::string> outLogical;
    std::string outName(size_t i) const {
        if (i < outLogical.size() && !outLogical[i].empty()) return outLogical[i];
        return i < outs.size() ? outs[i].name : std::string();
    }
    int tokenIdx = -1, embedIdx = -1, logitsIdx = -1;
    int blockLen = 1, vocabSize = 0;
};

struct ContextOpenOut {
    aq::ContextHandle context = nullptr;
    aq::DeviceHandle device = nullptr;  // owned by caller only when non-null (created via deviceCreate)
    std::string usedMode;
    std::string attemptsJson = "[]";
};

// Try explicit unsigned-PD device / default device handle / null device combined with
// high-priority vs default context config. Some devices reject QNN_PRIORITY_HIGH or implicit
// device config for unsigned AOT binaries with QNN_DEVICE_ERROR_INVALID_CONFIG (14001).
struct HtpLogLevelGuard {
    RuntimeApi* rt;
    explicit HtpLogLevelGuard(RuntimeApi* r, int32_t level = aq::kLogLevelInfo) : rt(r) {
        if (rt && rt->logH && rt->logSetLogLevel) rt->logSetLogLevel(rt->logH, level);
    }
    ~HtpLogLevelGuard() {
        if (rt && rt->logH && rt->logSetLogLevel) rt->logSetLogLevel(rt->logH, aq::kLogLevelWarn);
    }
};

bool openHtpContextAuto(RuntimeApi* rt, aq::BackendHandle backend, const void* binAddr, uint64_t binSize,
                        bool weightSharing, ContextOpenOut& out, std::string& err) {
    HtpLogLevelGuard logGuard(rt);
    struct Cand { const char* label; int devMode; bool usePrio; bool wsExtra; };
    const Cand cands[] = {
        {"unsignedPdCustom+prio", 0, true, false},
        {"unsignedPdCustom+defaultCfg", 0, false, false},
        {"defaultDeviceHandle+defaultCfg", 1, false, false},
        {"nullDevice+defaultCfg", 2, false, false},
        {"defaultDeviceHandle+prio", 1, true, false},
        {"nullDevice+prio", 2, true, false},
        {"unsignedPdCustom+prio+ws", 0, true, true},
        {"nullDevice+defaultCfg+ws", 2, false, true},
    };
    std::string attemptsJson = "[";
    bool firstJson = true;
    std::string brief;
    std::string lastLogs;

    for (const auto& c : cands) {
        htpLogClear();
        std::string devErr;
        aq::DeviceHandle dev = nullptr;
        bool haveOwnedDev = false;

        if (c.devMode == 0) {
            if (rt->deviceCreate) {
                aq::HtpSignedPdCustomConfig htpDc{};
                htpDc.option = aq::kHtpDeviceOptionSignedPd;
                htpDc.deviceId = 0;
                htpDc.useSignedPd = 0;
                aq::DeviceConfig dc{};
                dc.option = aq::kDeviceConfigOptionCustom;
                dc.customConfig = &htpDc;
                const void* dcArr[2] = {&dc, nullptr};
                aq::ErrorHandle de = rt->deviceCreate(rt->logH, dcArr, &dev);
                if (de == aq::kSuccess && dev) haveOwnedDev = true;
                else { devErr = "deviceCreate(unsignedPD): " + qnnErrText(rt, de); dev = nullptr; }
            } else devErr = "deviceCreate 符号不可用";
        } else if (c.devMode == 1) {
            if (rt->deviceCreate) {
                aq::ErrorHandle de = rt->deviceCreate(rt->logH, nullptr, &dev);
                if (de == aq::kSuccess && dev) haveOwnedDev = true;
                else { devErr = "deviceCreate(default): " + qnnErrText(rt, de); dev = nullptr; }
            } else devErr = "deviceCreate 符号不可用";
        }

        if (!devErr.empty()) {
            std::string lt = htpLogTail(30);
            if (!firstJson) attemptsJson += ",";
            firstJson = false;
            attemptsJson += "{\"mode\":" + jesc(c.label) + ",\"ok\":false,\"stage\":\"deviceCreate\",\"error\":" + jesc(devErr) + ",\"htpLogs\":" + jesc(lt) + "}";
            if (!brief.empty()) brief += "\n";
            brief += std::string(c.label) + " deviceCreate 失败: " + devErr;
            continue;
        }

        aq::ContextConfig prio{}; prio.option = aq::kContextOptionPriority; prio.priority = aq::kPriorityHigh;
        aq::HtpContextCustomConfig ws{}; ws.option = aq::kHtpContextWeightSharing;
        ws.weightSharingEnabled = (weightSharing || c.wsExtra) ? 1 : 0;
        aq::ContextConfig wsWrap{}; wsWrap.option = 0; wsWrap.customConfig = &ws;
        const void* cfgArr[3] = {nullptr, nullptr, nullptr};
        int nCfg = 0;
        if (c.usePrio) cfgArr[nCfg++] = &prio;
        if (ws.weightSharingEnabled) cfgArr[nCfg++] = &wsWrap;
        cfgArr[nCfg] = nullptr;

        aq::ContextHandle ctx = nullptr;
        aq::ErrorHandle ce = rt->contextCreateFromBinary(backend, c.devMode == 2 ? nullptr : dev,
                                                         cfgArr, binAddr, (aq::ContextBinarySize)binSize,
                                                         &ctx, nullptr);
        std::string lt = htpLogTail(60);
        if (ce == aq::kSuccess && ctx) {
            if (!firstJson) attemptsJson += ",";
            firstJson = false;
            attemptsJson += "{\"mode\":" + jesc(c.label) + ",\"ok\":true}";
            attemptsJson += "]";
            out.context = ctx;
            out.device = haveOwnedDev ? dev : nullptr;
            out.usedMode = c.label;
            out.attemptsJson = attemptsJson;
            AQ_LOGI("QNN contextCreateFromBinary ok via %s (dev=%p)", c.label, (void*)out.device);
            return true;
        }

        if (ctx && rt->contextFree) rt->contextFree(ctx, nullptr);
        if (haveOwnedDev && dev && rt->deviceFree) rt->deviceFree(dev);
        std::string msg = qnnErrText(rt, ce);
        if (!firstJson) attemptsJson += ",";
        firstJson = false;
        attemptsJson += "{\"mode\":" + jesc(c.label) + ",\"ok\":false,\"stage\":\"contextCreateFromBinary\",\"error\":" +
                        jesc(msg) + ",\"htpLogs\":" + jesc(lt) + "}";
        if (!brief.empty()) brief += "\n";
        std::string shortMsg = msg.size() > 180 ? msg.substr(0, 180) + "..." : msg;
        brief += std::string(c.label) + ": " + shortMsg;
        lastLogs = lt;
    }

    attemptsJson += "]";
    out.attemptsJson = attemptsJson;
    if (!lastLogs.empty()) brief += "\n最后尝试的 HTP 日志:\n" + lastLogs;
    err = brief;
    return false;
}

// Reads max per-graph spill-fill requirement from context binary metadata (GraphInfo V3 graphBlobInfo V1).
// Returns 0 when metadata does not expose graph blobs; caller then skips group registration.
uint64_t readBinaryMaxSpillFill(RuntimeApi* rt, const MappedFile& mf) {
    if (!rt || !rt->sysCreate || !rt->sysGetMetaData || !rt->sysFree) return 0;
    aq::SystemContextHandle sysCtx = nullptr;
    if (rt->sysCreate(&sysCtx) != aq::kSuccess || !sysCtx) return 0;
    uint64_t maxSf = 0;
    const void* binInfo = nullptr;
    auto e = rt->sysGetMetaData(sysCtx, mf.addr, mf.size, &binInfo);
    if (e == aq::kSuccess && binInfo) {
        const char* base = (const char*)binInfo;
        int32_t version = *(const int32_t*)base;
        size_t numOff = 120, ptrOff = 128;
        if (version == 3) { numOff = 96; ptrOff = 104; }
        else if (version != 1 && version != 2) { rt->sysFree(sysCtx); return 0; }
        uint32_t numGraphs = *(const uint32_t*)(base + numOff);
        const char* graphs = *(const char* const*)(base + ptrOff);
        if (numGraphs <= 256 && (numGraphs == 0 || graphs)) {
            const size_t graphStride = sizeof(aq::SystemGraphInfo);
            for (uint32_t g = 0; g < numGraphs; ++g) {
                const char* gp = graphs + (size_t)g * graphStride;
                uint32_t gv = *(const uint32_t*)gp;
                if (gv != 3) continue;  // QNN_SYSTEM_CONTEXT_GRAPH_INFO_VERSION_3
                uint32_t blobSize = *(const uint32_t*)(gp + 64);
                const char* blob = *(const char* const*)(gp + 72);
                if (!blob || blobSize < 16) continue;
                uint32_t bv = *(const uint32_t*)blob;
                if (bv != 1) continue;  // QNN_SYSTEM_CONTEXT_HTP_GRAPH_INFO_BLOB_VERSION_V1
                uint64_t sf = 0;
                memcpy(&sf, blob + 8, sizeof(uint64_t));
                if (sf > maxSf && sf < (8ULL << 30)) maxSf = sf;
            }
        }
    }
    rt->sysFree(sysCtx);
    return maxSf;
}

aq::DeviceHandle createGroupSharedDevice(RuntimeApi* rt) {
    if (!rt || !rt->deviceCreate) return nullptr;
    aq::DeviceHandle dev = nullptr;
    aq::HtpSignedPdCustomConfig htpDc{};
    htpDc.option = aq::kHtpDeviceOptionSignedPd;
    htpDc.deviceId = 0;
    htpDc.useSignedPd = 0;
    aq::DeviceConfig dc{};
    dc.option = aq::kDeviceConfigOptionCustom;
    dc.customConfig = &htpDc;
    const void* dcArr[2] = {&dc, nullptr};
    if (rt->deviceCreate(rt->logH, dcArr, &dev) == aq::kSuccess && dev) return dev;
    dev = nullptr;
    if (rt->deviceCreate(rt->logH, nullptr, &dev) == aq::kSuccess && dev) return dev;
    return nullptr;
}

// Creates context inside a shared multi-context group (REGISTER_MULTI_CONTEXTS) on one shared device handle.
// Group registration lets QNN share one spill-fill buffer of maxSpillFillBuffer bytes and place contexts that
// overflow the first ~3.75GB PD address space into additional process domains (pdId 1/2/3).
bool openHtpContextGrouped(RuntimeApi* rt, aq::BackendHandle backend, aq::DeviceHandle sharedDev,
                           const void* binAddr, uint64_t binSize, bool weightSharing,
                           uint64_t maxSpillFill, aq::ContextHandle firstGroupCtx,
                           ContextOpenOut& out, std::string& err) {
    HtpLogLevelGuard logGuard(rt, aq::kLogLevelVerbose);
    struct Cand { const char* label; bool usePrio; bool useIoEst; bool useWs; };
    const Cand cands[] = {
        {"groupBasic", false, false, false},
        {"groupIoEst", false, true, false},
        {"groupBasic+ws", false, false, true},
        {"groupPrio+ioEst", true, true, false},
        {"groupPrio+ws", true, false, true},
    };
    std::string brief;
    std::string lastLogs;
    for (const auto& c : cands) {
        htpLogClear();
        aq::HtpContextCustomConfig reg{};
        reg.option = aq::kHtpContextMultiContextGroup;
        reg.opaque[0] = reinterpret_cast<uint64_t>(firstGroupCtx);
        reg.opaque[1] = maxSpillFill;
        aq::ContextConfig regWrap{};
        regWrap.option = 0;  // QNN_CONTEXT_CONFIG_OPTION_CUSTOM
        regWrap.customConfig = &reg;

        aq::HtpContextCustomConfig ioEst{};
        ioEst.option = aq::kHtpContextIoMemEstimation;
        ioEst.weightSharingEnabled = 1;  // union offset 0 = bool ioMemEstimation
        aq::ContextConfig ioWrap{};
        ioWrap.option = 0;
        ioWrap.customConfig = &ioEst;

        aq::ContextConfig prio{}; prio.option = aq::kContextOptionPriority; prio.priority = aq::kPriorityHigh;
        aq::HtpContextCustomConfig ws{}; ws.option = aq::kHtpContextWeightSharing;
        ws.weightSharingEnabled = (weightSharing || c.useWs) ? 1 : 0;
        aq::ContextConfig wsWrap{}; wsWrap.option = 0; wsWrap.customConfig = &ws;

        const void* cfgArr[5] = {nullptr, nullptr, nullptr, nullptr, nullptr};
        int nCfg = 0;
        if (c.usePrio) cfgArr[nCfg++] = &prio;
        cfgArr[nCfg++] = &regWrap;
        if (c.useIoEst) cfgArr[nCfg++] = &ioWrap;
        if (weightSharing || c.useWs) cfgArr[nCfg++] = &wsWrap;
        cfgArr[nCfg] = nullptr;

        aq::ContextHandle ctx = nullptr;
        aq::ErrorHandle ce = rt->contextCreateFromBinary(backend, sharedDev, cfgArr, binAddr,
                                                         (aq::ContextBinarySize)binSize, &ctx, nullptr);
        std::string lt = htpLogTail(60);
        if (ce == aq::kSuccess && ctx) {
            out.context = ctx;
            out.device = nullptr;  // shared device owned by caller
            out.usedMode = std::string("sharedDev+") + c.label;
            out.attemptsJson = "[]";
            AQ_LOGI("QNN group contextCreateFromBinary ok via %s", out.usedMode.c_str());
            return true;
        }
        if (ctx && rt->contextFree) rt->contextFree(ctx, nullptr);
        std::string msg = qnnErrText(rt, ce);
        if (!brief.empty()) brief += "\n";
        brief += std::string(c.label) + ": " + msg;
        lastLogs = lt;
    }
    err = brief + "\n最后尝试的 HTP 日志:\n" + lastLogs;
    return false;
}

struct GraphRunner : EngineBase {
    std::shared_ptr<RuntimeApi> rt;
    aq::BackendHandle backend = nullptr;
    aq::ContextHandle context = nullptr;
    aq::DeviceHandle deviceH = nullptr;
    aq::SignalHandle signalH = nullptr;
    MappedFile binFile;
    MappedFile embedFile;
    std::vector<std::unique_ptr<GraphInst>> graphs;
    int prefillIdx = -1, decodeIdx = -1;

    // Per-graph working buffers (inputs & outputs), and shared state keyed by canonical name.
    struct WorkGraph {
        GraphInst* g = nullptr;
        std::vector<std::vector<uint8_t>> inBuf, outBuf;
        std::vector<aq::Tensor> inT, outT;
    };
    std::vector<std::unique_ptr<WorkGraph>> works;
    std::unordered_map<std::string, std::vector<uint8_t>> stateStore;
    std::vector<float> samplerScratch;
    std::deque<int> recentTokens;
    std::mt19937 rng{42};

    // options
    std::string cfgTokenInput, cfgEmbedInput, cfgLogitsOutput, cfgPrefillGraph, cfgDecodeGraph, cfgEmbedFile, cfgEmbedDtype;
    std::map<std::string, std::string> cfgStatePairs;
    std::vector<int> stopIds{248044, 248046};
    int padToken = 248046;
    bool maskAdditive = true;
    float maskNegFp16 = -65504.0f, maskNegFp32 = -1e9f;
    float ropeTheta = 10000000.0f;
    bool ropeHalfPacked = true;
    long long lastExecUs = 0;

    ~GraphRunner() override { shutdown(); }

    void destroySignal() {
        if (signalH && rt && rt->signalFree) { rt->signalFree(signalH); signalH = nullptr; }
    }

    void createSignal() {
        destroySignal();
        if (!backend || !rt->signalCreate) return;
        aq::SignalConfig sc{}; sc.option = aq::kSignalOptionAbort;
        const void* cfgArr[2] = {&sc, nullptr};
        rt->signalCreate(backend, cfgArr, &signalH);
    }

    void releaseResources() override {
        if (context && rt && rt->contextFree) { rt->contextFree(context, nullptr); context = nullptr; }
        if (deviceH && rt && rt->deviceFree) { rt->deviceFree(deviceH); deviceH = nullptr; }
        destroySignal();
        if (backend && rt && rt->backendFree) { rt->backendFree(backend); backend = nullptr; }
        binFile.closeAll();
        embedFile.closeAll();
        for (auto& w : works) if (w->g) w->g->handle = nullptr;
    }

    void interruptImpl() override {
        if (signalH && rt && rt->signalTrigger) rt->signalTrigger(signalH);
    }

    static std::string canonicalName(const std::string& n) {
        std::vector<std::string> words;
        std::string cur;
        for (unsigned char c : n) {
            if (isalnum(c)) cur.push_back((char)tolower(c));
            else if (!cur.empty()) { words.push_back(cur); cur.clear(); }
        }
        if (!cur.empty()) words.push_back(cur);
        static const std::set<std::string> drop = {"past", "present", "prev", "next", "input", "output"};
        std::string out;
        for (const auto& w : words) if (drop.find(w) == drop.end()) out += w + "_";
        return out;
    }

    static int seqAxisOf(const TensorMeta& m) {
        if (m.dims.size() < 2) return m.dims.empty() ? 0 : (int)m.dims.size() - 1;
        return 1;
    }

    static size_t axisStride(const TensorMeta& m, int axis) {
        size_t s = 1;
        for (size_t i = (size_t)axis + 1; i < m.dims.size(); ++i) s *= m.dims[i];
        return s;
    }

    void buildWorks() {
        works.clear();
        for (auto& gp : graphs) {
            auto w = std::make_unique<WorkGraph>();
            w->g = gp.get();
            for (size_t i = 0; i < w->g->ins.size(); ++i) {
                w->inBuf.emplace_back(w->g->ins[i].bytes(), 0);
                w->inT.push_back(aq::Tensor{});
            }
            for (size_t i = 0; i < w->g->outs.size(); ++i) {
                w->outBuf.emplace_back(w->g->outs[i].bytes(), 0);
                w->outT.push_back(aq::Tensor{});
            }
            works.push_back(std::move(w));
        }
    }

    void prepareTensors(WorkGraph& w) {
        for (size_t i = 0; i < w.g->ins.size(); ++i) {
            const auto& m = w.g->ins[i];
            aq::Tensor& t = w.inT[i];
            memset(&t, 0, sizeof(t));
            t.version = aq::kTensorVersion1;
            t.v1.id = m.id; t.v1.name = m.name.c_str(); t.v1.type = m.type;
            t.v1.dataFormat = m.dataFormat; t.v1.dataType = m.dataType;
            t.v1.quantizeParams.encodingDefinition = m.encDef;
            t.v1.quantizeParams.quantizationEncoding = m.quantEnc;
            t.v1.quantizeParams.scaleOffsetEncoding.scale = m.scale;
            t.v1.quantizeParams.scaleOffsetEncoding.offset = m.offset;
            t.v1.rank = (uint32_t)m.dims.size();
            t.v1.dimensions = m.dims.empty() ? nullptr : m.dims.data();
            t.v1.memType = aq::kMemTypeRaw;
            t.v1.clientBuf.data = w.inBuf[i].empty() ? nullptr : w.inBuf[i].data();
            t.v1.clientBuf.dataSize = (uint32_t)w.inBuf[i].size();
        }
        for (size_t i = 0; i < w.g->outs.size(); ++i) {
            const auto& m = w.g->outs[i];
            aq::Tensor& t = w.outT[i];
            memset(&t, 0, sizeof(t));
            t.version = aq::kTensorVersion1;
            t.v1.id = m.id; t.v1.name = m.name.c_str(); t.v1.type = m.type;
            t.v1.dataFormat = m.dataFormat; t.v1.dataType = m.dataType;
            t.v1.quantizeParams.encodingDefinition = m.encDef;
            t.v1.quantizeParams.quantizationEncoding = m.quantEnc;
            t.v1.quantizeParams.scaleOffsetEncoding.scale = m.scale;
            t.v1.quantizeParams.scaleOffsetEncoding.offset = m.offset;
            t.v1.rank = (uint32_t)m.dims.size();
            t.v1.dimensions = m.dims.empty() ? nullptr : m.dims.data();
            t.v1.memType = aq::kMemTypeRaw;
            t.v1.clientBuf.data = w.outBuf[i].empty() ? nullptr : w.outBuf[i].data();
            t.v1.clientBuf.dataSize = (uint32_t)w.outBuf[i].size();
        }
    }

    bool open(const std::shared_ptr<RuntimeApi>& rtIn, const std::string& binPath,
              const std::string& cfgJson, const std::string& embedPathOverride, std::string& err) {
        rt = rtIn;
        Json cfg = JsonParser(cfgJson).parse(0);
        cfgTokenInput = cfg["tokenInput"].str();
        cfgEmbedInput = cfg["embedsInput"].str(cfg["embedInput"].str());
        cfgLogitsOutput = cfg["logitsOutput"].str();
        cfgPrefillGraph = cfg["prefillGraphName"].str();
        cfgDecodeGraph = cfg["decodeGraphName"].str();
        cfgEmbedFile = embedPathOverride.empty() ? cfg["embeddingFile"].str() : embedPathOverride;
        cfgEmbedDtype = cfg["embeddingDtype"].str("fp16");
        maskAdditive = cfg["maskAdditive"].boolean(true);
        maskNegFp16 = (float)cfg["maskNegFp16Value"].number(cfg["maskNegValue"].number(-65504.0));
        maskNegFp32 = (float)cfg["maskNegFp32Value"].number(cfg["maskNegValue"].number(-10000.0));
        padToken = cfg["padToken"].integer(248046);
        ropeTheta = (float)cfg["ropeTheta"].number(10000000.0);
        ropeHalfPacked = cfg["ropeHalfPacked"].boolean(true);
        if (cfg["stopIds"].type == Json::ARR) {
            stopIds.clear();
            for (const auto& x : cfg["stopIds"].arr) if (x.type == Json::NUM) stopIds.push_back((int)x.num);
        }
        if (cfg["statePairs"].type == Json::OBJ)
            for (const auto& kv : cfg["statePairs"].obj) cfgStatePairs[kv.first] = kv.second.str();

        if (!binFile.map(binPath, err)) return false;
        std::vector<RawGraphInfo> infos;
        if (!readBinaryMetadata(rt.get(), binFile, infos, err)) return false;
        if (infos.empty()) { err = "context binary 中没有图"; return false; }

        // Context config: high priority (+ optional weight sharing)
        htpLogClear();
        aq::ErrorHandle be = rt->backendCreate(rt->logH, nullptr, &backend);
        if (be != aq::kSuccess || !backend) {
            err = "QnnBackend_create 失败: " + qnnErrText(rt.get(), be) + "\nHTP 日志:\n" + htpLogTail(8) +
                  "\nADSP_LIBRARY_PATH=" + (getenv("ADSP_LIBRARY_PATH") ? getenv("ADSP_LIBRARY_PATH") : "");
            return false;
        }

        ContextOpenOut co;
        std::string openErr;
        if (!openHtpContextAuto(rt.get(), backend, binFile.addr, (uint64_t)binFile.size,
                                cfg["weightSharing"].boolean(false), co, openErr)) {
            err = "contextCreateFromBinary 失败:\n" + openErr;
            releaseResources();
            return false;
        }
        context = co.context;
        deviceH = co.device;

        for (const auto& rg : infos) {
            auto gi = std::make_unique<GraphInst>();
            gi->name = rg.name;
            aq::ErrorHandle ge = rt->graphRetrieve(context, rg.name.c_str(), &gi->handle);
            if (ge != aq::kSuccess || !gi->handle) {
                err = "graphRetrieve(" + rg.name + ") 失败: " + qnnErrText(rt.get(), ge);
                releaseResources();
                return false;
            }
            gi->ins = rg.ins; gi->outs = rg.outs;
            // identify token / embed / logits
            for (size_t i = 0; i < gi->ins.size(); ++i) {
                const auto& m = gi->ins[i];
                std::string ln = m.name; for (auto& c : ln) c = (char)tolower(c);
                if (!cfgTokenInput.empty() && m.name == cfgTokenInput) { gi->tokenIdx = (int)i; continue; }
                if (!cfgEmbedInput.empty() && m.name == cfgEmbedInput) { gi->embedIdx = (int)i; continue; }
                if ((ln.find("input_ids") != std::string::npos || ln.find("token_ids") != std::string::npos ||
                     ln == "tokens" || ln == "token") && isIntDtype(m.dataType)) gi->tokenIdx = (int)i;
                if (ln.find("inputs_embeds") != std::string::npos || ln.find("input_embeds") != std::string::npos)
                    gi->embedIdx = (int)i;
            }
            if (gi->tokenIdx < 0 && gi->embedIdx < 0) {
                for (size_t i = 0; i < gi->ins.size(); ++i) {
                    if (isIntDtype(gi->ins[i].dataType) && gi->ins[i].dims.size() == 2) { gi->tokenIdx = (int)i; break; }
                }
            }
            for (size_t i = 0; i < gi->outs.size(); ++i) {
                const auto& m = gi->outs[i];
                std::string ln = m.name; for (auto& c : ln) c = (char)tolower(c);
                if (!cfgLogitsOutput.empty() && m.name == cfgLogitsOutput) { gi->logitsIdx = (int)i; continue; }
                if (ln.find("logits") != std::string::npos) gi->logitsIdx = (int)i;
            }
            if (gi->logitsIdx < 0 && !gi->outs.empty()) {
                size_t best = 0;
                for (size_t i = 0; i < gi->outs.size(); ++i) {
                    uint32_t last = gi->outs[i].dims.empty() ? 0 : gi->outs[i].dims.back();
                    if (last > best) { best = last; gi->logitsIdx = (int)i; }
                }
            }
            int tokLike = gi->tokenIdx >= 0 ? gi->tokenIdx : gi->embedIdx;
            if (tokLike >= 0 && gi->ins[tokLike].dims.size() >= 2) gi->blockLen = (int)gi->ins[tokLike].dims[1];
            if (gi->logitsIdx >= 0 && !gi->outs[gi->logitsIdx].dims.empty())
                gi->vocabSize = (int)gi->outs[gi->logitsIdx].dims.back();
            graphs.push_back(std::move(gi));
        }

        prefillIdx = 0; decodeIdx = 0;
        for (size_t i = 0; i < graphs.size(); ++i) {
            if (!cfgPrefillGraph.empty() && graphs[i]->name == cfgPrefillGraph) prefillIdx = (int)i;
            if (!cfgDecodeGraph.empty() && graphs[i]->name == cfgDecodeGraph) decodeIdx = (int)i;
        }
        if (cfgPrefillGraph.empty()) {
            for (size_t i = 0; i < graphs.size(); ++i)
                if (graphs[i]->blockLen > graphs[prefillIdx]->blockLen) prefillIdx = (int)i;
        }
        if (cfgDecodeGraph.empty()) {
            for (size_t i = 0; i < graphs.size(); ++i)
                if (graphs[i]->blockLen < graphs[decodeIdx]->blockLen) decodeIdx = (int)i;
        }
        if (prefillIdx < 0) prefillIdx = 0;
        if (decodeIdx < 0) decodeIdx = prefillIdx;

        contextMax = 4096;
        buildWorks();

        // Embedding table mmap (if needed by embed input)
        if (graphs[decodeIdx]->embedIdx >= 0 || graphs[prefillIdx]->embedIdx >= 0) {
            std::string ep = cfgEmbedFile;
            if (!ep.empty()) {
                if (ep[0] != '/') {
                    std::string dir = binPath.substr(0, binPath.find_last_of('/'));
                    ep = dir + "/" + ep;
                }
                if (!embedFile.map(ep, err)) return false;
            }
        }
        createSignal();
        return true;
    }

    void resetState() {
        stateStore.clear();
        for (auto& w : works) {
            for (auto& b : w->inBuf) std::fill(b.begin(), b.end(), 0);
            for (auto& b : w->outBuf) std::fill(b.begin(), b.end(), 0);
        }
        contextUsed = 0; totalGen = 0;
    }

    void writeIntAt(uint8_t* base, uint32_t dtype, size_t elemIdx, int64_t val) {
        if (dtype == aq::kDataTypeInt64 || dtype == aq::kDataTypeUint64) { int64_t v = val; memcpy(base + elemIdx * 8, &v, 8); }
        else if (dtype == aq::kDataTypeInt16 || dtype == aq::kDataTypeUint16) { int16_t v = (int16_t)val; memcpy(base + elemIdx * 2, &v, 2); }
        else if (dtype == aq::kDataTypeInt8 || dtype == aq::kDataTypeUint8 || dtype == aq::kDataTypeBool8) { int8_t v = (int8_t)val; memcpy(base + elemIdx, &v, 1); }
        else { int32_t v = (int32_t)val; memcpy(base + elemIdx * 4, &v, 4); }
    }

    void fillInputs(WorkGraph& w, const std::vector<int32_t>& toks, int startPos, int validCount) {
        GraphInst* g = w.g;
        int tokLike = g->tokenIdx >= 0 ? g->tokenIdx : g->embedIdx;
        for (size_t i = 0; i < g->ins.size(); ++i) {
            const auto& m = g->ins[i];
            std::string ln = m.name; for (auto& c : ln) c = (char)tolower(c);
            bool isToken = ((int)i == tokLike);
            bool isMask = ln.find("mask") != std::string::npos;
            bool isPos = ln.find("position") != std::string::npos || ln.find("pos_id") != std::string::npos;
            bool isCos = ln.find("cos") != std::string::npos;
            bool isSin = ln.find("sin") != std::string::npos && (isPos || ln.find("rope") != std::string::npos);
            if (isCos) isPos = false;
            if (isSin) isPos = false;

            if (isToken && g->embedIdx == (int)i && g->tokenIdx < 0) {
                // inputs_embeds from mmap'd embedding table
                if (!embedFile.addr || m.dims.size() < 2) continue;
                size_t axis = seqAxisOf(m);
                size_t seqDim = m.dims[axis];
                size_t stride = axisStride(m, (int)axis);
                size_t hidden = (m.dims.size() >= 2) ? m.dims.back() : m.dims[0];
                size_t embRowBytes = hidden * (cfgEmbedDtype == "fp32" ? 4 : 2);
                size_t vocabRows = embRowBytes ? embedFile.size / embRowBytes : 0;
                for (size_t flat = 0; flat * stride < (size_t)m.bytes(); ++flat) {
                    size_t coord = (flat / std::max((size_t)1, stride)) % std::max((size_t)1, seqDim);
                    size_t inner = flat % std::max((size_t)1, stride);
                    if (inner != 0) continue;
                    int tok = (int)coord < validCount && (int)coord < (int)toks.size() ? toks[coord] : padToken;
                    if (tok < 0 || (size_t)tok >= vocabRows) tok = 0;
                    const uint8_t* src = (const uint8_t*)embedFile.addr + (size_t)tok * embRowBytes;
                    uint8_t* dstRow = w.inBuf[i].data() + coord * stride * elemByteSize(m.dataType);
                    for (size_t h = 0; h < hidden; ++h) {
                        float fv;
                        if (cfgEmbedDtype == "fp32") { float t2; memcpy(&t2, src + h * 4, 4); fv = t2; }
                        else { uint16_t hh; memcpy(&hh, src + h * 2, 2); fv = halfToFloat(hh); }
                        writeFloatAsElem(dstRow + h * elemByteSize(m.dataType), m.dataType, fv);
                    }
                }
                continue;
            }
            if (isToken) {
                size_t axis = seqAxisOf(m);
                size_t seqDim = m.dims.size() > axis ? m.dims[axis] : 1;
                size_t stride = axisStride(m, (int)axis);
                size_t total = m.bytes() / elemByteSize(m.dataType);
                for (size_t idx = 0; idx < total; ++idx) {
                    size_t coord = seqDim ? (idx / std::max((size_t)1, stride)) % seqDim : 0;
                    int64_t val = ((int)coord < validCount && (int)coord < (int)toks.size()) ? toks[coord] : padToken;
                    writeIntAt(w.inBuf[i].data(), m.dataType, idx, val);
                }
                continue;
            }
            if (isMask) {
                size_t nd = m.dims.size();
                size_t dQ = nd >= 4 ? m.dims[nd - 2] : (nd >= 1 ? m.dims.back() : 1);
                size_t dK = nd >= 1 ? m.dims.back() : 1;
                size_t rowElems = m.dims.empty() ? 1 : m.dims.back();
                size_t total = m.bytes() / elemByteSize(m.dataType);
                bool addMask = maskAdditive && isFloatDtype(m.dataType);
                float negV = m.dataType == aq::kDataTypeFloat16 ? maskNegFp16 : maskNegFp32;
                for (size_t idx = 0; idx < total; ++idx) {
                    size_t qIdx = (dQ > 0) ? (idx / std::max((size_t)1, rowElems)) % std::max((size_t)1, dQ) : 0;
                    size_t kIdx = rowElems ? idx % rowElems : 0;
                    long long qAbs = startPos + (long long)qIdx;
                    bool validQ = (long long)qIdx < validCount;
                    bool validK = kIdx < (size_t)std::min((long long)std::max(dK, (size_t)1), (long long)(startPos + std::max(validCount, 1)));
                    bool ok = validQ && (kIdx <= (size_t)std::max(0LL, qAbs)) && validK;
                    if (nd <= 2) {
                        // 2D padding mask: first validCount tokens valid, rest masked
                        size_t col = dK ? (idx % dK) : 0;
                        ok = col < (size_t)validCount || col < (size_t)startPos;
                    }
                    uint8_t* p = w.inBuf[i].data() + idx * elemByteSize(m.dataType);
                    if (addMask) writeFloatAsElem(p, m.dataType, ok ? 0.0f : negV);
                    else writeIntAt(w.inBuf[i].data(), m.dataType, idx, ok ? 1 : 0);
                }
                continue;
            }
            if (isPos || isCos || isSin) {
                size_t widthCols = m.dims.empty() ? 1 : m.dims.back();
                size_t slotDim = (isCos || isSin) && m.dims.size() >= 2 ? m.dims[m.dims.size() - 2] : widthCols;
                if (slotDim == 0) slotDim = 1;
                size_t total = m.bytes() / elemByteSize(m.dataType);
                for (size_t idx = 0; idx < total; ++idx) {
                    size_t slot = (isCos || isSin) ? ((idx / std::max((size_t)1, widthCols)) % slotDim) : (idx % slotDim);
                    int pos = startPos + (int)slot;
                    float v;
                    if (isPos) v = (float)pos;
                    else {
                        // ropeHalfPacked=true 时最后一维即 inv_freq 数量（如 Qwen3.5 的 32 列对应 64 全旋转维度），逐列算独立频率
                        size_t baseCols = ropeHalfPacked ? std::max((size_t)1, widthCols) : std::max((size_t)1, widthCols / 2);
                        size_t channel = (idx % std::max((size_t)1, widthCols)) % baseCols;
                        double freq = pow(ropeTheta, -(2.0 * (double)channel) / (double)(2 * baseCols));
                        v = isCos ? (float)cos(pos * freq) : (float)sin(pos * freq);
                    }
                    if (isFloatDtype(m.dataType)) writeFloatAsElem(w.inBuf[i].data() + idx * elemByteSize(m.dataType), m.dataType, v);
                    else writeIntAt(w.inBuf[i].data(), m.dataType, idx, (int64_t)v);
                }
                continue;
            }
            if (ln.find("cache_index") != std::string::npos || ln.find("write_index") != std::string::npos) {
                size_t total = m.bytes() / elemByteSize(m.dataType);
                for (size_t idx = 0; idx < total; ++idx) writeIntAt(w.inBuf[i].data(), m.dataType, idx, startPos);
                continue;
            }
            // Persistent state input: try shared store by canonical name
            auto it = stateStore.find(canonicalName(m.name));
            if (it != stateStore.end() && it->second.size() == w.inBuf[i].size()) {
                memcpy(w.inBuf[i].data(), it->second.data(), it->second.size());
            }
        }
    }

    void collectOutputs(WorkGraph& w) {
        GraphInst* g = w.g;
        for (size_t o = 0; o < g->outs.size(); ++o) {
            if ((int)o == g->logitsIdx) continue;
            stateStore[canonicalName(g->outs[o].name)] = w.outBuf[o];
        }
        // Also explicit statePairs: key = outputName -> target input name
        for (const auto& kv : cfgStatePairs) {
            for (size_t o = 0; o < g->outs.size(); ++o) {
                if (g->outs[o].name != kv.first) continue;
                std::string targetKey = canonicalName(kv.second);
                for (size_t i = 0; i < g->ins.size(); ++i) {
                    if (canonicalName(g->ins[i].name) == targetKey) {
                        size_t n = std::min(w.inBuf[i].size(), w.outBuf[o].size());
                        if (w.inBuf[i].size() == w.outBuf[o].size()) {
                            memcpy(w.inBuf[i].data(), w.outBuf[o].data(), n);
                        } else if (w.inBuf[i].size() > n) {
                            // ring/scatter cache: copy rows into position slot handled on next fill via stateStore
                        }
                        stateStore[targetKey] = std::vector<uint8_t>(w.outBuf[o].begin(), w.outBuf[o].begin() + n);
                    }
                }
            }
        }
    }

    bool runGraphOnce(WorkGraph& w, const std::vector<int32_t>& toks, int startPos, int validCount,
                      int& outToken, std::string& err) {
        fillInputs(w, toks, startPos, validCount);
        prepareTensors(w);
        long long t0 = nowMs();
        aq::ErrorHandle e = rt->graphExecute(w.g->handle,
                                             w.inT.empty() ? nullptr : w.inT.data(), (uint32_t)w.inT.size(),
                                             w.outT.empty() ? nullptr : w.outT.data(), (uint32_t)w.outT.size(),
                                             nullptr, signalH);
        lastExecUs = (nowMs() - t0) * 1000;
        if (e != aq::kSuccess) {
            if (abortFlag.load() || e == aq::kGraphErrorAborted) { err.clear(); return false; }
            err = "graphExecute(" + w.g->name + ") 失败: " + qnnErrText(rt.get(), e);
            return false;
        }
        collectOutputs(w);
        outToken = sampleLogits(w);
        contextUsed = std::max(contextUsed, startPos + validCount);
        return true;
    }

    int sampleLogits(WorkGraph& w) {
        GraphInst* g = w.g;
        if (g->logitsIdx < 0 || w.outBuf[g->logitsIdx].empty()) return stopIds.empty() ? 248046 : stopIds[0];
        const auto& m = g->outs[g->logitsIdx];
        size_t vocab = m.dims.empty() ? 1 : m.dims.back();
        if (vocab == 0) vocab = 1;
        size_t es = elemByteSize(m.dataType);
        size_t totalBytes = w.outBuf[g->logitsIdx].size();
        size_t rows = totalBytes / (vocab * es);
        if (rows == 0) rows = 1;
        size_t row = lastValidRow;  // set by caller before sample
        if (row >= rows) row = rows - 1;
        const uint8_t* base = w.outBuf[g->logitsIdx].data() + row * vocab * es;

        bool hasQ = (m.encDef == aq::kDefinitionDefined && m.quantEnc == aq::kQuantEncodingScaleOffset && m.scale > 0);
        samplerScratch.resize(vocab);
        for (size_t i = 0; i < vocab; ++i)
            samplerScratch[i] = readElemAsFloat(base + i * es, m.dataType, m.scale, m.offset, hasQ);

        // Repetition penalty over recent 64 tokens
        if (lastRepeatPenalty != 1.0f && !recentTokens.empty()) {
            std::set<int> seen;
            for (int t : recentTokens) if (t >= 0 && (size_t)t < vocab) seen.insert(t);
            for (int t : seen) {
                float& v = samplerScratch[t];
                v = v > 0 ? v / lastRepeatPenalty : v * lastRepeatPenalty;
            }
        }
        if (lastTemp <= 0.001f) {
            int best = 0; float bv = samplerScratch[0];
            for (size_t i = 1; i < vocab; ++i) if (samplerScratch[i] > bv) { bv = samplerScratch[i]; best = (int)i; }
            return best;
        }
        return sampleProbs(samplerScratch, lastTemp, lastTopK, lastTopP);
    }

    size_t lastValidRow = 0;
    float lastTemp = 0.6f, lastTopP = 0.95f, lastRepeatPenalty = 1.05f;
    int lastTopK = 20;

    int sampleProbs(std::vector<float>& logits, float temp, int topK, float topP) {
        size_t n = logits.size();
        std::vector<int> idx(n);
        std::iota(idx.begin(), idx.end(), 0);
        size_t k = topK > 0 ? std::min((size_t)topK, n) : std::min((size_t)256, n);
        if (k == 0) return 0;
        std::partial_sort(idx.begin(), idx.begin() + k, idx.end(), [&](int a, int b) { return logits[a] > logits[b]; });
        float maxL = logits[idx[0]];
        std::vector<float> probs(k);
        double sum = 0.0;
        for (size_t i = 0; i < k; ++i) {
            float l = (logits[idx[i]] - maxL) / std::max(0.05f, temp);
            probs[i] = expf(std::max(-60.0f, l));
            sum += probs[i];
        }
        if (sum <= 0.0) return idx[0];
        for (size_t i = 0; i < k; ++i) probs[i] = (float)(probs[i] / sum);
        std::vector<double> cdf(k, 0.0);
        double c = 0.0;
        size_t cutoff = k;
        for (size_t i = 0; i < k; ++i) { c += probs[i]; cdf[i] = c; if (c >= (double)topP) { cutoff = i + 1; break; } }
        double subSum = cdf[cutoff - 1];
        double r = std::uniform_real_distribution<double>(0.0, subSum)(rng);
        double acc = 0.0;
        for (size_t i = 0; i < cutoff; ++i) { acc += probs[i]; if (acc >= r) return idx[i]; }
        return idx[cutoff - 1];
    }

    bool isStopToken(int tok) {
        return std::find(stopIds.begin(), stopIds.end(), tok) != stopIds.end();
    }

    bool startGeneration(const std::vector<int32_t>& tokens, int maxTokens,
                         float temp, int topK, float topP, float repeatPenalty,
                         std::string& err) override {
        std::lock_guard<std::mutex> lk(opM);
        if (graphs.empty()) { err = "graph 未初始化"; return false; }
        if (worker.joinable()) worker.join();
        {
            std::lock_guard<std::mutex> slk(stateM);
            queue.clear(); done = false; errMsg.clear(); lastStatus = 0;
            startMs = nowMs(); firstTokMs = 0; lastTokMs = startMs;
            promptTokens = (int)tokens.size(); genTokens = 0;
        }
        abortFlag.store(false);
        recentTokens.clear();
        lastTemp = temp; lastTopK = topK; lastTopP = topP; lastRepeatPenalty = repeatPenalty;
        int mt = std::max(1, maxTokens);
        worker = std::thread([this, tokens, mt]() {
            std::string runErr;
            int pi = prefillIdx, di = decodeIdx;
            int pos = 0;
            int nextTok = -1;
            // Prefill prompt in chunks of prefill block size (or full prompt on decode graph if only one small graph)
            if (!tokens.empty()) {
                while (pos < (int)tokens.size() && !abortFlag.load()) {
                    int B = std::max(1, works[pi]->g->blockLen);
                    int n = std::min(B, (int)tokens.size() - pos);
                    std::vector<int32_t> chunk(tokens.begin() + pos, tokens.begin() + pos + n);
                    lastValidRow = (size_t)std::max(0, n - 1);
                    if (!runGraphOnce(*works[pi], chunk, pos, n, nextTok, runErr)) {
                        if (abortFlag.load()) { finishWith(1, ""); return; }
                        finishWith(-10, runErr.empty() ? "prefill 失败" : runErr); return;
                    }
                    for (int t : chunk) { recentTokens.push_back(t); if (recentTokens.size() > 64) recentTokens.pop_front(); }
                    pos += n;
                }
            } else {
                // Empty prompt: feed single pad/eot token so logits are produced
                std::vector<int32_t> dummy{(int32_t)padToken};
                lastValidRow = 0;
                if (!runGraphOnce(*works[di], dummy, 0, 1, nextTok, runErr)) {
                    finishWith(abortFlag.load() ? 1 : -10, runErr); return;
                }
                pos = 1;
            }
            // Emit first sampled token if not a stop token
            int emitted = 0;
            if (nextTok >= 0 && !isStopToken(nextTok) && !abortFlag.load()) {
                int32_t t = nextTok;
                pushTokens(&t, 1);
                ++emitted;
            } else if (isStopToken(nextTok)) {
                finishWith(0, ""); return;
            }
            // Decode steps on decode graph
            int dBlock = std::max(1, works[di]->g->blockLen);
            while (emitted < mt && !abortFlag.load()) {
                std::vector<int32_t> stepInput((size_t)dBlock, padToken);
                // Place current token at front of block
                for (int j = 0; j < dBlock; ++j) stepInput[j] = (j == 0) ? nextTok : padToken;
                lastValidRow = 0;
                int sampled = -1;
                if (!runGraphOnce(*works[di], stepInput, pos, 1, sampled, runErr)) {
                    if (abortFlag.load()) { finishWith(1, ""); return; }
                    finishWith(-11, runErr.empty() ? "decode 失败" : runErr); return;
                }
                pos += 1;
                nextTok = sampled;
                if (isStopToken(nextTok)) break;
                int32_t t = nextTok;
                pushTokens(&t, 1);
                ++emitted;
                recentTokens.push_back(nextTok); if (recentTokens.size() > 64) recentTokens.pop_front();
            }
            finishWith(abortFlag.load() ? 1 : 0, "");
        });
        return true;
    }
};


// ---------------------------------------------------------------------------
// Multi-context pipeline runner: separate context binaries per model part
// (embed_gather -> seg0_w8 -> seg1_w8 ... -> lm_head), optional roles via config.
// ---------------------------------------------------------------------------
struct PWorkGraph {
    GraphInst* g = nullptr;
    std::vector<std::vector<uint8_t>> inBuf, outBuf;
    std::vector<aq::Tensor> inT, outT;
    std::vector<int> stateMap;  // input idx -> output idx for persistent non-KV state feedback (-1 = n/a)
    bool loggedStateMismatch = false;
};

struct PStage {
    std::string binName;
    std::string role = "seg";  // embed | seg | head
    std::string loadMode;
    aq::ContextHandle context = nullptr;
    aq::DeviceHandle deviceH = nullptr;
    bool ownsDevice = true;
    std::vector<std::unique_ptr<GraphInst>> graphs;
    std::vector<std::unique_ptr<PWorkGraph>> works;
    int prefillIdx = 0, decodeIdx = 0;
    std::unordered_map<std::string, std::vector<uint8_t>> states;
    // Concat fixed-window KV cache store: holds up to storeCap tokens per state key (token 0 = oldest retained).
    std::unordered_map<std::string, std::vector<uint8_t>> kvHist;
    std::unordered_map<std::string, int> kvHistTokens;
    int kvCount = 0;  // total tokens currently represented by KV cache cursors
    std::unique_ptr<MappedFile> mapped;
};

struct BatchSlotInfo {
    aq::ContextHandle context = nullptr;
    std::vector<std::pair<std::string, aq::GraphHandle>> graphs;
    uint64_t errStatus = 0;
};
struct BatchSharedNotify {
    std::mutex mu;
    std::vector<BatchSlotInfo>* slots = nullptr;
    std::vector<aq::ContextHandle>* createdContexts = nullptr;
};
struct BatchNotifyParam { BatchSharedNotify* shared = nullptr; size_t idx = 0; };

void pipelineBatchNotify(aq::ContextHandle context, aq::GraphHandle graph, const char* graphName,
                         int32_t notifyType, void* notifyParam, aq::ErrorHandle status) {
    auto* p = static_cast<BatchNotifyParam*>(notifyParam);
    if (!p || !p->shared || !p->shared->slots || p->idx >= p->shared->slots->size()) return;
    std::lock_guard<std::mutex> lk(p->shared->mu);
    BatchSlotInfo& s = (*p->shared->slots)[p->idx];
    if (status != aq::kSuccess && s.errStatus == aq::kSuccess) s.errStatus = (uint64_t)status;
    if (notifyType == (int32_t)aq::kContextNotifyTypeContextInit) {
        if (context) {
            if (p->shared->createdContexts) p->shared->createdContexts->push_back(context);
            if (status == aq::kSuccess) s.context = context;
        }
    } else if (notifyType == (int32_t)aq::kContextNotifyTypeGraphInit) {
        if (graph) s.graphs.emplace_back(graphName ? graphName : std::string(), graph);
    }
}

struct PipelineRunner : EngineBase {
    std::shared_ptr<RuntimeApi> rt;
    aq::BackendHandle backend = nullptr;
    aq::SignalHandle signalH = nullptr;
    std::vector<std::unique_ptr<PStage>> stages;

    std::string cfgTokenInput, cfgEmbedInput, cfgHiddenInput, cfgHiddenOutput, cfgLogitsOutput;
    std::map<std::string, std::string> cfgStatePairs;
    std::map<std::string, std::string> cfgRoles;
    std::map<std::string, std::map<std::string, std::string>> cfgOutAliases;
    aq::DeviceHandle sharedDevice = nullptr;
    bool hasRecurrentState = false;
    std::vector<int> stopIds{248044, 248046};
    int padToken = 248044;
    bool maskAdditive = true;
    float maskNegFp16 = -65504.0f, maskNegFp32 = -10000.0f;
    int maskActiveInt = 1, maskInactiveInt = 0;
    float ropeTheta = 10000000.0f;
    int ropeDim = 64;
    bool ropeHalfPacked = true;
    int hiddenSize = 0;
    std::vector<float> samplerScratch;
    std::deque<int> recentTokens;
    std::mt19937 rng{42};
    size_t lastValidRow = 0;
    float lastTemp = 0.6f, lastTopP = 0.95f, lastRepeatPenalty = 1.05f;
    int lastTopK = 20;

    // HTP DCVS performance vote state (PerfInfrastructure via deviceGetInfrastructure)
    aq::HtpPerfInfra perfInfra{};
    bool hasPerfInfra = false;
    std::vector<uint32_t> powerIds;
    uint32_t powerCornerUsed = 0;
    std::string perfStatus = "not-run";
    std::string loadSummary;

    // Diagnostic telemetry exposed via nativeStatsJson
    struct Telem {
        double prefillMs = 0.0;
        double decodeMsTotal = 0.0, lastDecodeMs = 0.0;
        int decodeSteps = 0;
        double lastEmbMs = 0.0, lastSegMs = 0.0, lastHeadMs = 0.0;
        double lastFillMs = 0.0, lastExecMs = 0.0, lastCollectMs = 0.0;
        double prefillEmbMs = 0.0, prefillSegMs = 0.0, prefillHeadMs = 0.0;
        double hiddenMaxAbs = 0.0;
        int hiddenTotal = 0, hiddenNonZero = 0, hiddenNan = 0;
        float logitsMax = 0.0f, logitsMin = 0.0f;
        std::vector<int> logitsTop5;
        int stateHits = 0, stateMisses = 0, kvAppends = 0, lastKvCount = 0;
        double lmInMean = 0.0, lmInStd = 0.0, lmInMaxAbs = 0.0, logitsStd = 0.0;
        int logitsRowUsed = 0;
        std::vector<double> segOutMaxAbs;
        std::string prefillNote;
    } telem;
    mutable std::mutex telemM;
    int stateHitsAcc = 0, stateMissesAcc = 0, kvAppendsAcc = 0;
    int aliasMappedGraphs = 0, totalGraphs = 0;
    aq::SignalHandle signalTimeoutH = nullptr;
    bool timeoutSignalSupported = true;
    bool lastExecTimedOut = false;
    std::string prefillStrategy = "auto";
    int pass2StatePairs = 0;
    std::vector<std::string> pass2Samples;
    std::string stagesMetaJson = "[]";

    ~PipelineRunner() override { shutdown(); }

    static std::string baseNameOf(const std::string& p) {
        auto pos = p.find_last_of('/');
        return pos == std::string::npos ? p : p.substr(pos + 1);
    }

    static std::string lowerStr(std::string s) {
        for (auto& c : s) c = (char)tolower((unsigned char)c);
        return s;
    }

    static int seqDimOf(const TensorMeta& m) {
        if (m.dims.empty()) return 1;
        if (m.dims.size() >= 2) return (int)(m.dims[0] == 1 ? m.dims[1] : m.dims[0]);
        return (int)m.dims[0];
    }

    static size_t lastDimOf(const TensorMeta& m) {
        return m.dims.empty() ? 1 : m.dims.back();
    }

    static std::string stateKey(const std::string& n) {
        std::vector<std::string> words;
        std::string cur;
        for (unsigned char c : n) {
            if (isalnum(c)) cur.push_back((char)tolower(c));
            else if (!cur.empty()) { words.push_back(cur); cur.clear(); }
        }
        if (!cur.empty()) words.push_back(cur);
        static const std::set<std::string> drop = {
            "past", "present", "prev", "next", "input", "output", "in", "out", "new", "cur", "old"
        };
        std::string out = "c:";
        for (const auto& w : words) if (drop.find(w) == drop.end()) out += w + "_";
        return out;
    }

    void destroySignal() {
        if (signalH && rt && rt->signalFree) { rt->signalFree(signalH); signalH = nullptr; }
        if (signalTimeoutH && rt && rt->signalFree) { rt->signalFree(signalTimeoutH); signalTimeoutH = nullptr; }
    }

    void releaseResources() override {
        destroySignal();
        for (auto& s : stages) {
            if (!s) continue;
            for (auto& g : s->graphs) g->handle = nullptr;
            if (s->context && rt && rt->contextFree) rt->contextFree(s->context, nullptr);
            s->context = nullptr;
            if (s->deviceH && s->ownsDevice && rt && rt->deviceFree) { rt->deviceFree(s->deviceH); }
            s->deviceH = nullptr;
            s->mapped.reset();
        }
        stages.clear();
        if (sharedDevice && rt && rt->deviceFree) { rt->deviceFree(sharedDevice); sharedDevice = nullptr; }
        if (!powerIds.empty() && perfInfra.destroyPowerConfigId) {
            for (uint32_t id : powerIds) perfInfra.destroyPowerConfigId(id);
            powerIds.clear();
        }
        if (backend && rt && rt->backendFree) { rt->backendFree(backend); backend = nullptr; }
    }

    void interruptImpl() override {
        if (signalH && rt && rt->signalTrigger) rt->signalTrigger(signalH);
    }

    void makeWorkGraphs(PStage& st) {
        st.works.clear();
        for (auto& gp : st.graphs) {
            auto w = std::make_unique<PWorkGraph>();
            w->g = gp.get();
            for (size_t i = 0; i < gp->ins.size(); ++i) w->inBuf.emplace_back(gp->ins[i].bytes(), 0);
            for (size_t i = 0; i < gp->outs.size(); ++i) w->outBuf.emplace_back(gp->outs[i].bytes(), 0);
            w->inT.resize(gp->ins.size());
            w->outT.resize(gp->outs.size());
            st.works.push_back(std::move(w));
        }
    }

    void prepareTensors(PWorkGraph& w) {
        auto fill = [](const TensorMeta& m, std::vector<uint8_t>& buf, aq::Tensor& t) {
            memset(&t, 0, sizeof(t));
            t.version = aq::kTensorVersion1;
            t.v1.id = m.id; t.v1.name = m.name.c_str(); t.v1.type = m.type;
            t.v1.dataFormat = m.dataFormat; t.v1.dataType = m.dataType;
            t.v1.quantizeParams.encodingDefinition = m.encDef;
            t.v1.quantizeParams.quantizationEncoding = m.quantEnc;
            t.v1.quantizeParams.scaleOffsetEncoding.scale = m.scale;
            t.v1.quantizeParams.scaleOffsetEncoding.offset = m.offset;
            t.v1.rank = (uint32_t)m.dims.size();
            t.v1.dimensions = m.dims.empty() ? nullptr : m.dims.data();
            t.v1.memType = aq::kMemTypeRaw;
            t.v1.clientBuf.data = buf.empty() ? nullptr : buf.data();
            t.v1.clientBuf.dataSize = (uint32_t)buf.size();
        };
        for (size_t i = 0; i < w.g->ins.size(); ++i) fill(w.g->ins[i], w.inBuf[i], w.inT[i]);
        for (size_t i = 0; i < w.g->outs.size(); ++i) fill(w.g->outs[i], w.outBuf[i], w.outT[i]);
    }

    int findHiddenInput(const GraphInst* g, int hs) const {
        if (!cfgHiddenInput.empty()) {
            for (size_t i = 0; i < g->ins.size(); ++i) if (g->ins[i].name == cfgHiddenInput) return (int)i;
        }
        for (size_t i = 0; i < g->ins.size(); ++i) {
            const std::string ln = lowerStr(g->ins[i].name);
            if (ln.find("input_embeds") != std::string::npos || ln.find("inputs_embeds") != std::string::npos ||
                ln.find("hidden") != std::string::npos || ln == "seg_input" || ln == "seg_in") {
                if (ln.find("mask") == std::string::npos) return (int)i;
            }
        }
        if (g->embedIdx >= 0) return g->embedIdx;
        for (size_t i = 0; i < g->ins.size(); ++i) {
            const auto& m = g->ins[i];
            std::string ln = lowerStr(m.name);
            if (ln.find("mask") != std::string::npos || ln.find("pos") != std::string::npos ||
                ln.find("key") != std::string::npos || ln.find("cache") != std::string::npos ||
                ln.find("state") != std::string::npos || isIntDtype(m.dataType)) continue;
            if (hs <= 0 || (int)lastDimOf(m) == hs) return (int)i;
        }
        return -1;
    }

    int findHiddenOutput(const GraphInst* g, int hs, int refInIdx) const {
        if (!cfgHiddenOutput.empty()) {
            for (size_t i = 0; i < g->outs.size(); ++i) if (g->outName(i) == cfgHiddenOutput || g->outs[i].name == cfgHiddenOutput) return (int)i;
        }
        // Prefer exact shape match with hidden input (residual stream)
        if (refInIdx >= 0) {
            const auto& inM = g->ins[refInIdx];
            for (size_t o = 0; o < g->outs.size(); ++o) {
                if (g->outs[o].dims == inM.dims && !inM.dims.empty()) return (int)o;
            }
        }
        for (size_t o = 0; o < g->outs.size(); ++o) {
            const std::string ln = lowerStr(g->outName(o));
            if (ln.find("hidden") != std::string::npos && ln.find("past") == std::string::npos &&
                ln.find("cache") == std::string::npos) return (int)o;
        }
        if (hs > 0) {
            for (size_t o = 0; o < g->outs.size(); ++o)
                if ((int)lastDimOf(g->outs[o]) == hs) return (int)o;
        }
        return -1;
    }

    int pickEmbedOutput(const GraphInst* g) const {
        for (size_t o = 0; o < g->outs.size(); ++o) {
            const std::string ln = lowerStr(g->outName(o));
            if (ln.find("embed") != std::string::npos || ln.find("hidden") != std::string::npos) return (int)o;
        }
        if (hiddenSize > 0) {
            for (size_t o = 0; o < g->outs.size(); ++o)
                if ((int)lastDimOf(g->outs[o]) == hiddenSize) return (int)o;
        }
        size_t best = 0; int idx = 0;
        for (size_t o = 0; o < g->outs.size(); ++o) {
            if (g->outs[o].bytes() > best) { best = g->outs[o].bytes(); idx = (int)o; }
        }
        return idx;
    }

    void applyHtpPerfVote() {
        if (!rt || !rt->deviceGetInfrastructure) { perfStatus = "no deviceGetInfrastructure fn"; return; }
        void* infraP = nullptr;
        aq::ErrorHandle e = rt->deviceGetInfrastructure(&infraP);
        if (e != aq::kSuccess || !infraP) {
            perfStatus = "deviceGetInfrastructure err=" + std::to_string(e);
            AQ_LOGW("QNN %s", perfStatus.c_str());
            return;
        }
        auto* hi = reinterpret_cast<aq::HtpDeviceInfra*>(infraP);
        if (hi->infraType != 0 || !hi->perfInfra.setPowerConfig) {
            perfStatus = "bad perf infra type=" + std::to_string(hi->infraType);
            AQ_LOGW("QNN %s", perfStatus.c_str());
            return;
        }
        perfInfra = hi->perfInfra;
        hasPerfInfra = true;
        if (perfInfra.createPowerConfigId) {
            uint32_t id = 0;
            if (perfInfra.createPowerConfigId(0, 0, &id) == aq::kSuccess && id != 0) powerIds.push_back(id);
        }
        if (powerIds.empty()) powerIds.push_back(0);  // official: 0 = NULL power client id
        auto applyCorner = [&](uint32_t corner) -> aq::ErrorHandle {
            aq::PowerConfig pc;
            memset(&pc, 0, sizeof(pc));
            pc.option = aq::kPowerConfigOptionDcvsV3;
            pc.dcvsV3.contextId = powerIds.front();
            pc.dcvsV3.setDcvsEnable = 1; pc.dcvsV3.dcvsEnable = 0;
            pc.dcvsV3.powerMode = aq::kPowerModePerformance;
            pc.dcvsV3.setSleepLatency = 1; pc.dcvsV3.sleepLatency = 1000;
            pc.dcvsV3.setSleepDisable = 0; pc.dcvsV3.sleepDisable = 0;
            pc.dcvsV3.setBusParams = 1;
            pc.dcvsV3.busVoltageCornerMin = corner;
            pc.dcvsV3.busVoltageCornerTarget = corner;
            pc.dcvsV3.busVoltageCornerMax = corner;
            pc.dcvsV3.setCoreParams = 1;
            pc.dcvsV3.coreVoltageCornerMin = corner;
            pc.dcvsV3.coreVoltageCornerTarget = corner;
            pc.dcvsV3.coreVoltageCornerMax = corner;
            const void* arr[2] = {&pc, nullptr};
            return perfInfra.setPowerConfig(powerIds.front(), arr);
        };
        const uint32_t corners[3] = {aq::kCornerTurboPlus, aq::kCornerTurbo, aq::kCornerNomPlus};
        aq::ErrorHandle lastE = 0;
        for (uint32_t c : corners) {
            lastE = applyCorner(c);
            if (lastE == aq::kSuccess) { powerCornerUsed = c; break; }
        }
        std::ostringstream os;
        os << "dcvs ids=" << powerIds.size() << " corner=0x" << std::hex << powerCornerUsed << std::dec;
        if (powerCornerUsed) os << " ok";
        else os << " fail err=" << lastE;
        perfStatus = os.str();
        AQ_LOGI("QNN HTP perf vote: %s", perfStatus.c_str());
    }

    // Try official multi-context batch API with SHARE_RESOURCES (VA reuse across sequentially
    // executed contexts inside a single PD, without opening pdId=1/2/3 sessions that fail on
    // many retail phones). Returns pre-mapped stages with valid contexts on success; on failure
    // frees every partially created context before returning false.
    bool tryBatchSharedOpen(const std::vector<std::string>& binPaths, uint64_t groupMaxSf,
                            std::vector<std::unique_ptr<PStage>>& outStages,
                            std::string& usedMode, std::string& traceErr) {
        if (!rt || !rt->contextCreateFromBinaryListAsync || binPaths.size() < 2) return false;
        struct Cand { const char* label; bool share; bool vaOpt; bool ioEst; };
        const Cand cands[3] = {
            {"batchShareVa+ioEst", true, true, true},
            {"batchShareVa", true, true, false},
            {"batchShareOnly", true, false, false},
        };
        for (const auto& cand : cands) {
            std::vector<std::unique_ptr<PStage>> tmpStages;
            bool mapOk = true;
            std::string mapErr;
            for (size_t i = 0; i < binPaths.size(); ++i) {
                auto st = std::make_unique<PStage>();
                st->mapped = std::make_unique<MappedFile>();
                if (!st->mapped->map(binPaths[i], mapErr)) { mapOk = false; break; }
                tmpStages.push_back(std::move(st));
            }
            if (!mapOk) { traceErr += std::string("\n[批量预映射失败] ") + mapErr; return false; }

            std::vector<std::vector<aq::ContextConfig>> perVecs(binPaths.size(),
                std::vector<aq::ContextConfig>());
            aq::ContextConfig prioCfg; memset(&prioCfg, 0, sizeof(prioCfg));
            prioCfg.option = aq::kContextOptionPriority; prioCfg.priority = aq::kPriorityHigh;

            aq::HtpContextCustomConfig shareC; memset(&shareC, 0, sizeof(shareC));
            shareC.option = aq::kHtpContextShareResources; shareC.opaque[0] = cand.share ? 1 : 0;
            aq::HtpContextCustomConfig vaOptC; memset(&vaOptC, 0, sizeof(vaOptC));
            vaOptC.option = aq::kHtpContextShareResOptType; vaOptC.opaque[0] = 0;  // SEQUENTIAL_WITH_VA_OPTIMIZATION
            aq::HtpContextCustomConfig ioEstC; memset(&ioEstC, 0, sizeof(ioEstC));
            ioEstC.option = aq::kHtpContextIoMemEstimation; ioEstC.opaque[0] = cand.ioEst ? 1 : 0;

            aq::ContextConfig shareW; memset(&shareW, 0, sizeof(shareW));
            shareW.option = 0; shareW.customConfig = &shareC;
            aq::ContextConfig vaOptW; memset(&vaOptW, 0, sizeof(vaOptW));
            vaOptW.option = 0; vaOptW.customConfig = &vaOptC;
            aq::ContextConfig ioEstW; memset(&ioEstW, 0, sizeof(ioEstW));
            ioEstW.option = 0; ioEstW.customConfig = &ioEstC;

            std::vector<const void*> listVec;
            if (cand.share) listVec.push_back(&shareW);
            if (cand.vaOpt) listVec.push_back(&vaOptW);
            if (cand.ioEst) listVec.push_back(&ioEstW);
            listVec.push_back(nullptr);

            std::vector<std::vector<const void*>> perCfgVecs(binPaths.size());
            std::vector<aq::ContextParams> params(binPaths.size());
            std::vector<BatchSlotInfo> slots(binPaths.size());
            std::vector<aq::ContextHandle> created;
            std::vector<BatchNotifyParam> nparams(binPaths.size());
            std::vector<BatchSharedNotify> sharedHolder(1);
            BatchSharedNotify& shared = sharedHolder[0];
            shared.slots = &slots; shared.createdContexts = &created;

            for (size_t i = 0; i < binPaths.size(); ++i) {
                auto& pv = perCfgVecs[i];
                pv.push_back(&prioCfg);
                if (cand.share) pv.push_back(&shareW);
                if (cand.vaOpt) pv.push_back(&vaOptW);
                if (cand.ioEst) pv.push_back(&ioEstW);
                pv.push_back(nullptr);
                memset(&params[i], 0, sizeof(aq::ContextParams));
                params[i].version = aq::kContextParamsVersion1;
                params[i].v1.config = pv.data();
                params[i].v1.binaryBuffer = tmpStages[i]->mapped->addr;
                params[i].v1.binaryBufferSize = (uint64_t)tmpStages[i]->mapped->size;
                params[i].v1.profile = nullptr;
                params[i].v1.notifyFunc = pipelineBatchNotify;
                nparams[i].shared = &shared; nparams[i].idx = i;
                params[i].v1.notifyParam = &nparams[i];
            }
            std::vector<const aq::ContextParams*> paramsArr(binPaths.size() + 1, nullptr);
            for (size_t i = 0; i < binPaths.size(); ++i) paramsArr[i] = &params[i];

            aq::ErrorHandle e = aq::kSuccess;
            std::string htpTailStr;
            {
                HtpLogLevelGuard lg(rt.get(), aq::kLogLevelInfo);
                htpLogClear();
                long long tStart = nowMs();
                e = rt->contextCreateFromBinaryListAsync(backend, sharedDevice,
                        paramsArr.data(), listVec.data(), nullptr);
                long long tCost = nowMs() - tStart;
                htpTailStr = htpLogTail(14);
                AQ_LOGI("QNN %s createFromBinaryListAsync ret=%llu cost=%lldms",
                        cand.label, (unsigned long long)e, tCost);
            }

            int okCtx = 0;
            uint64_t cbErr = 0;
            for (const auto& s : slots) {
                if (s.context) ++okCtx;
                if (s.errStatus != aq::kSuccess && cbErr == 0) cbErr = s.errStatus;
            }
            bool allOk = (e == aq::kSuccess) && (okCtx == (int)binPaths.size());
            if (allOk) {
                for (size_t i = 0; i < binPaths.size(); ++i) {
                    tmpStages[i]->context = slots[i].context;
                    tmpStages[i]->deviceH = sharedDevice;
                    tmpStages[i]->ownsDevice = false;
                    tmpStages[i]->loadMode = cand.label;
                }
                outStages = std::move(tmpStages);
                usedMode = cand.label;
                return true;
            }

            // Clean up every context handle delivered via callbacks (deduped)
            std::set<aq::ContextHandle> uniq(created.begin(), created.end());
            for (const auto& s : slots) if (s.context) uniq.insert(s.context);
            size_t freed = 0;
            if (rt->contextFree) {
                for (aq::ContextHandle h : uniq) {
                    if (h) { rt->contextFree(h, nullptr); ++freed; }
                }
            }
            std::ostringstream os;
            os << "\n[批量 " << cand.label << " 失败] listAsync ret=" << e
               << " okContexts=" << okCtx << "/" << binPaths.size()
               << " cbFirstErr=" << cbErr << " 已回收context数=" << freed
               << "\n最后HTP日志:\n" << htpTailStr;
            traceErr += os.str();
            AQ_LOGW("QNN batch candidate %s failed: ret=%llu okCtx=%d freed=%zu",
                    cand.label, (unsigned long long)e, okCtx, freed);
        }
        (void)groupMaxSf;
        return false;
    }

    bool open(const std::shared_ptr<RuntimeApi>& rtIn, const std::vector<std::string>& binPaths,
              const std::string& cfgJson, const std::string& embedPathOverride, std::string& err) {
        rt = rtIn;
        Json cfg = JsonParser(cfgJson).parse(0);
        cfgTokenInput = cfg["tokenInput"].str();
        cfgEmbedInput = cfg["embedsInput"].str(cfg["embedInput"].str());
        cfgHiddenInput = cfg["hiddenInput"].str();
        cfgHiddenOutput = cfg["hiddenOutput"].str();
        cfgLogitsOutput = cfg["logitsOutput"].str();
        maskAdditive = cfg["maskAdditive"].boolean(true);
        maskNegFp16 = (float)cfg["maskNegFp16Value"].number(cfg["maskNegValue"].number(-65504.0));
        maskNegFp32 = (float)cfg["maskNegFp32Value"].number(cfg["maskNegValue"].number(-10000.0));
        padToken = cfg["padToken"].integer(248044);
        ropeTheta = (float)cfg["ropeTheta"].number(10000000.0);
        ropeDim = cfg["ropeDim"].integer(64);
        ropeHalfPacked = cfg["ropeHalfPacked"].boolean(true);
        prefillStrategy = lowerStr(cfg["prefillStrategy"].str());
        if (prefillStrategy.empty()) prefillStrategy = "auto";
        hiddenSize = cfg["hiddenSize"].integer(0);
        contextMax = cfg["contextMax"].integer(cfg["contextLength"].integer(4096));
        if (cfg["stopIds"].type == Json::ARR) {
            stopIds.clear();
            for (const auto& x : cfg["stopIds"].arr) if (x.type == Json::NUM) stopIds.push_back((int)x.num);
        }
        if (cfg["statePairs"].type == Json::OBJ)
            for (const auto& kv : cfg["statePairs"].obj) cfgStatePairs[kv.first] = kv.second.str();
        if (cfg["roles"].type == Json::OBJ)
            for (const auto& kv : cfg["roles"].obj) cfgRoles[kv.first] = lowerStr(kv.second.str());
        if (cfg["outputAliasesByGraph"].type == Json::OBJ) {
            for (const auto& gkv : cfg["outputAliasesByGraph"].obj) {
                if (gkv.second.type != Json::OBJ) continue;
                std::map<std::string, std::string> m;
                for (const auto& okv : gkv.second.obj) m[okv.first] = okv.second.str();
                cfgOutAliases[gkv.first] = std::move(m);
            }
        }
        std::vector<std::string> cfgBinNames;
        if (cfg["binNames"].type == Json::ARR) {
            for (const auto& x : cfg["binNames"].arr) if (x.type == Json::STR) cfgBinNames.push_back(x.s);
        }

        htpLogClear();
        aq::ErrorHandle be = rt->backendCreate(rt->logH, nullptr, &backend);
        if (be != aq::kSuccess || !backend) {
            err = "QnnBackend_create 失败: " + qnnErrText(rt.get(), be) + "\nHTP 日志:\n" + htpLogTail(8) +
                  "\nADSP_LIBRARY_PATH=" + (getenv("ADSP_LIBRARY_PATH") ? getenv("ADSP_LIBRARY_PATH") : "");
            return false;
        }
        applyHtpPerfVote();

        bool useGroup = cfg["groupMultiContexts"].boolean(true) && binPaths.size() > 1;
        uint64_t groupMaxSf = 0;
        if (useGroup) {
            for (const auto& bp : binPaths) {
                MappedFile tmpMf;
                std::string tmpErr;
                if (tmpMf.map(bp, tmpErr)) {
                    uint64_t sf = readBinaryMaxSpillFill(rt.get(), tmpMf);
                    if (sf > groupMaxSf) groupMaxSf = sf;
                }
            }
            if (groupMaxSf == 0) {
                // Newer GraphBlobInfo V2 omits spillFillBufferSize; group is still valuable for PD placement.
                groupMaxSf = 64ULL * 1024 * 1024;
                AQ_LOGW("QNN binary metadata has no V1 spillFillBufferSize; using fallback group maxSpillFill=64MiB");
            }
            sharedDevice = createGroupSharedDevice(rt.get());
            AQ_LOGI("QNN pipeline multi-context group enabled: maxSpillFill=%llu sharedDev=%p",
                    (unsigned long long)groupMaxSf, (void*)sharedDevice);
        }
        aq::ContextHandle groupFirstCtx = nullptr;
        bool groupBroken = false;
        std::string firstGroupFailErr;
        std::vector<std::string> stageTrace;

        // First try official batch context creation with SHARE_RESOURCES (VA sharing across
        // sequential contexts inside one PD) before sequential per-context opens occupy PD0.
        std::vector<std::unique_ptr<PStage>> preStages;
        std::string batchModeLabel;
        std::string batchTraceErr;
        if (binPaths.size() > 1 && cfg["batchShareResources"].boolean(true)) {
            if (tryBatchSharedOpen(binPaths, groupMaxSf, preStages, batchModeLabel, batchTraceErr)) {
                AQ_LOGI("QNN pipeline batch load succeeded via %s (%zu contexts)", batchModeLabel.c_str(), preStages.size());
            } else {
                AQ_LOGW("QNN batch shared context load failed; falling back to sequential group/per-context load");
            }
        }

        for (size_t binIdx = 0; binIdx < binPaths.size(); ++binIdx) {
            const std::string& binPath = binPaths[binIdx];
            auto st = std::make_unique<PStage>();
            if (binIdx < preStages.size()) st = std::move(preStages[binIdx]);
            bool openedViaBatch = (st->context != nullptr);
            // 当 binPath 是 /proc/self/fd/N 时 baseName 只是 fd 号，必须用逻辑文件名判定 embed/seg/lm_head 角色
            st->binName = (binIdx < cfgBinNames.size() && !cfgBinNames[binIdx].empty())
                          ? cfgBinNames[binIdx] : baseNameOf(binPath);
            const std::string lb = lowerStr(st->binName);
            if (cfgRoles.count(st->binName)) st->role = cfgRoles[st->binName];
            else if (lb.find("lm_head") != std::string::npos || lb.find("lmhead") != std::string::npos) st->role = "head";
            else if (lb.find("embed") != std::string::npos) st->role = "embed";
            else st->role = "seg";

            if (!st->mapped) st->mapped = std::make_unique<MappedFile>();
            if (!st->mapped->addr && !st->mapped->map(binPath, err)) { releaseResources(); return false; }
            std::vector<RawGraphInfo> infos;
            if (!readBinaryMetadata(rt.get(), *st->mapped, infos, err)) { releaseResources(); return false; }
            if (infos.empty()) { err = st->binName + " 中没有图"; releaseResources(); return false; }

            ContextOpenOut co;
            std::string fbErr;
            std::string grpErr;
            bool opened = false;
            bool openedViaGroup = false;
            if (useGroup && !groupBroken && !openedViaBatch) {
                aq::ContextHandle fg = groupFirstCtx;
                std::string gTmp;
                if (openHtpContextGrouped(rt.get(), backend, sharedDevice, st->mapped->addr, (uint64_t)st->mapped->size,
                                          cfg["weightSharing"].boolean(false), groupMaxSf, fg, co, gTmp)) {
                    opened = true;
                    openedViaGroup = true;
                } else {
                    grpErr = gTmp;
                    AQ_LOGW("QNN group open failed for %s: %s", st->binName.c_str(), gTmp.c_str());
                    if (!groupFirstCtx) {
                        groupBroken = true;  // first stage failed -> keep group consistent
                        firstGroupFailErr = gTmp;
                    }
                }
            }
            if (!opened && !openedViaBatch) {
                if (!openHtpContextAuto(rt.get(), backend, st->mapped->addr, (uint64_t)st->mapped->size,
                                        cfg["weightSharing"].boolean(false), co, fbErr)) {
                    auto tailOf = [](const std::string& v, size_t maxLen) {
                        return v.size() > maxLen ? v.substr(0, 1600) + "\n...(中段略)...\n" + v.substr(v.size() - (maxLen - 1600)) : v;
                    };
                    std::string msg = st->binName + " contextCreateFromBinary 失败:\n";
                    if (!grpErr.empty()) {
                        msg += "[分组尝试失败原因]\n" + tailOf(grpErr, 4500) + "\n[普通回退失败原因]\n";
                    } else if (!firstGroupFailErr.empty()) {
                        msg += "[分组已在首个分片失败并停用，首个分片分组失败原因]\n" +
                               tailOf(firstGroupFailErr, 2500) + "\n[本分片普通回退失败原因]\n";
                    }
                    msg += fbErr;
                    if (!stageTrace.empty()) {
                        msg += "\n--- 此前已加载成功的分片 ---\n";
                        for (const auto& t : stageTrace) msg += t + "\n";
                    }
                    if (!batchTraceErr.empty()) {
                        std::string bt = batchTraceErr.size() > 6000
                            ? batchTraceErr.substr(0, 3000) + "\n...(中段略)...\n" + batchTraceErr.substr(batchTraceErr.size() - 3000)
                            : batchTraceErr;
                        msg += "\n--- 批量共享模式尝试失败记录 ---\n" + bt + "\n";
                    }
                    err = msg;
                    releaseResources();
                    return false;
                }
            }
            if (!openedViaBatch) {
                st->context = co.context;
                stageTrace.push_back(st->binName + " -> " + co.usedMode);
            } else {
                co.usedMode = st->loadMode;
                stageTrace.push_back(st->binName + " -> " + st->loadMode);
            }
            if (openedViaBatch) {
                st->deviceH = sharedDevice;
                st->ownsDevice = false;
            } else if (openedViaGroup) {
                st->deviceH = sharedDevice;
                st->ownsDevice = false;
                if (!groupFirstCtx) {
                    groupFirstCtx = st->context;
                    if (rt->contextGetProperty) {
                        uint64_t sfSize = 0;
                        struct { uint32_t option; uint32_t pad; uint64_t val; } htpProp{2, 0, 0};
                        struct { uint32_t option; uint32_t pad; void* custom; } ctxProp{0, 0, &htpProp};
                        void* propsArr[2] = {&ctxProp, nullptr};
                        if (rt->contextGetProperty(st->context, propsArr) == aq::kSuccess && htpProp.val > 0) {
                            sfSize = htpProp.val;
                            AQ_LOGI("QNN contextGetProperty first group context spillfillBufferSize=%llu",
                                    (unsigned long long)sfSize);
                        }
                    }
                }
            } else {
                st->deviceH = co.device;
                st->ownsDevice = true;
            }
            st->loadMode = co.usedMode;
            AQ_LOGI("QNN stage %s loaded via %s", st->binName.c_str(), co.usedMode.c_str());

            for (const auto& rg : infos) {
                auto gi = std::make_unique<GraphInst>();
                gi->name = rg.name;
                aq::ErrorHandle ge = rt->graphRetrieve(st->context, rg.name.c_str(), &gi->handle);
                if (ge != aq::kSuccess || !gi->handle) {
                    err = st->binName + " graphRetrieve(" + rg.name + ") 失败: " + qnnErrText(rt.get(), ge);
                    stages.push_back(std::move(st));
                    releaseResources();
                    return false;
                }
                gi->ins = rg.ins; gi->outs = rg.outs;
                gi->outLogical.resize(gi->outs.size());
                for (size_t i = 0; i < gi->outs.size(); ++i) gi->outLogical[i] = gi->outs[i].name;
                const std::map<std::string, std::string>* chosenAlias = nullptr;
                auto aliasIt = cfgOutAliases.find(rg.name);
                if (aliasIt != cfgOutAliases.end()) chosenAlias = &aliasIt->second;
                if (!chosenAlias && !cfgOutAliases.empty()) {
                    // Fallback: match alias table entry by native output names (robust to internal binary graph naming)
                    size_t bestHits = 0;
                    for (const auto& cand : cfgOutAliases) {
                        size_t hits = 0;
                        for (const auto& om : gi->outs) {
                            if (cand.second.find(om.name) != cand.second.end()) ++hits;
                        }
                        if (hits > bestHits) { bestHits = hits; chosenAlias = &cand.second; }
                    }
                    if (bestHits == 0) chosenAlias = nullptr;
                }
                int mappedCnt = 0;
                if (chosenAlias) {
                    for (size_t i = 0; i < gi->outs.size(); ++i) {
                        auto mIt = chosenAlias->find(gi->outs[i].name);
                        if (mIt != chosenAlias->end() && !mIt->second.empty()) {
                            gi->outLogical[i] = mIt->second;
                            if (gi->outLogical[i] != gi->outs[i].name) ++mappedCnt;
                        }
                    }
                }
                totalGraphs++;
                if (mappedCnt > 0) aliasMappedGraphs++;
                if (totalGraphs <= 16) {
                    AQ_LOGI("QNN graph %s (bin %s): outputs=%zu logicalAliasMapped=%d firstOut=%s",
                            rg.name.c_str(), st->binName.c_str(), gi->outs.size(), mappedCnt,
                            gi->outs.empty() ? "-" : gi->outName(0).c_str());
                }
                for (size_t i = 0; i < gi->ins.size(); ++i) {
                    const auto& m = gi->ins[i];
                    std::string ln = lowerStr(m.name);
                    if (ln.find("recurrent_state") != std::string::npos) hasRecurrentState = true;
                    if (!cfgTokenInput.empty() && m.name == cfgTokenInput) { gi->tokenIdx = (int)i; continue; }
                    if (!cfgEmbedInput.empty() && m.name == cfgEmbedInput) { gi->embedIdx = (int)i; continue; }
                    if ((ln.find("input_ids") != std::string::npos || ln.find("token_ids") != std::string::npos ||
                         ln == "tokens" || ln == "token" || ln.find("input_ids_") != std::string::npos) && isIntDtype(m.dataType))
                        gi->tokenIdx = (int)i;
                    if (ln.find("inputs_embeds") != std::string::npos || ln.find("input_embeds") != std::string::npos)
                        gi->embedIdx = (int)i;
                }
                if (gi->tokenIdx < 0) {
                    for (size_t i = 0; i < gi->ins.size(); ++i) {
                        if (isIntDtype(gi->ins[i].dataType) && gi->ins[i].dims.size() <= 2) { gi->tokenIdx = (int)i; break; }
                    }
                }
                for (size_t i = 0; i < gi->outs.size(); ++i) {
                    const auto& m = gi->outs[i];
                    std::string ln = lowerStr(m.name);
                    std::string llog = lowerStr(gi->outName(i));
                    if (!cfgLogitsOutput.empty() && (m.name == cfgLogitsOutput || gi->outName(i) == cfgLogitsOutput)) { gi->logitsIdx = (int)i; continue; }
                    if (ln.find("logits") != std::string::npos || llog.find("logits") != std::string::npos) gi->logitsIdx = (int)i;
                }
                if (gi->logitsIdx < 0 && st->role == "head" && !gi->outs.empty()) {
                    size_t best = 0;
                    for (size_t i = 0; i < gi->outs.size(); ++i) {
                        size_t ld = lastDimOf(gi->outs[i]);
                        if (ld > best) { best = ld; gi->logitsIdx = (int)i; }
                    }
                }
                int seqRef = gi->tokenIdx >= 0 ? gi->tokenIdx : gi->embedIdx;
                if (seqRef >= 0) gi->blockLen = std::max(1, seqDimOf(gi->ins[seqRef]));
                else if (!gi->ins.empty()) gi->blockLen = std::max(1, seqDimOf(gi->ins[0]));
                if (gi->logitsIdx >= 0) gi->vocabSize = (int)lastDimOf(gi->outs[gi->logitsIdx]);
                st->graphs.push_back(std::move(gi));
            }

            st->prefillIdx = 0; st->decodeIdx = 0;
            for (size_t i = 0; i < st->graphs.size(); ++i) {
                if (st->graphs[i]->blockLen > st->graphs[st->prefillIdx]->blockLen) st->prefillIdx = (int)i;
                if (st->graphs[i]->blockLen < st->graphs[st->decodeIdx]->blockLen) st->decodeIdx = (int)i;
            }
            makeWorkGraphs(*st);
            stages.push_back(std::move(st));
        }

        // Stable order: embed stages -> seg stages (input order preserved) -> head stages.
        // Never std::move out of stages in place: moved-from unique_ptrs are nullptr and a later role pass dereferences them.
        auto roleRank = [](const std::string& r) {
            if (r == "embed") return 0;
            if (r == "seg") return 1;
            if (r == "head") return 2;
            return 3;
        };
        std::stable_sort(stages.begin(), stages.end(),
                         [&](const std::unique_ptr<PStage>& a, const std::unique_ptr<PStage>& b) {
                             if (!a) return false;
                             if (!b) return true;
                             return roleRank(a->role) < roleRank(b->role);
                         });
        stages.erase(std::remove_if(stages.begin(), stages.end(),
                                    [](const std::unique_ptr<PStage>& s) { return !s; }), stages.end());

        if (hiddenSize <= 0) {
            for (const auto& s : stages) {
                if (s->role != "seg" || s->graphs.empty()) continue;
                int hi = findHiddenInput(s->graphs[s->prefillIdx].get(), 0);
                if (hi >= 0) { hiddenSize = (int)lastDimOf(s->graphs[s->prefillIdx]->ins[hi]); break; }
            }
        }
        size_t maskWindow = 0;
        for (const auto& stRef : stages) {
            for (const auto& g : stRef->graphs) {
                for (const auto& m : g->ins) {
                    if (lowerStr(m.name).find("mask") != std::string::npos && !m.dims.empty())
                        maskWindow = std::max(maskWindow, (size_t)m.dims.back());
                }
            }
        }
        if (contextMax <= 0) contextMax = maskWindow > 0 ? (int)maskWindow : 4096;
        else if (maskWindow > 0 && (size_t)contextMax < maskWindow) contextMax = (int)maskWindow;
        if (stages.empty()) { err = "没有可加载的 QNN context binary"; return false; }

        pass2StatePairs = 0; pass2Samples.clear();
        for (auto& s : stages) computeStateMaps(*s);
        {
            std::ostringstream sm;
            sm << "[";
            for (size_t si = 0; si < stages.size(); ++si) {
                const auto& stp = stages[si];
                if (si) sm << ",";
                int pi = stp->prefillIdx, di = stp->decodeIdx;
                GraphInst* pg = (pi >= 0 && pi < (int)stp->graphs.size()) ? stp->graphs[pi].get() : nullptr;
                GraphInst* dg = (di >= 0 && di < (int)stp->graphs.size()) ? stp->graphs[di].get() : nullptr;
                int hi = pg ? findHiddenInput(pg, hiddenSize) : -1;
                int ho = pg ? findHiddenOutput(pg, hiddenSize, hi) : -1;
                sm << "{\"bin\":" << jesc(stp->binName)
                   << ",\"role\":" << jesc(stp->role)
                   << ",\"pi\":" << pi << ",\"di\":" << di
                   << ",\"pg\":" << jesc(pg ? pg->name : "")
                   << ",\"dg\":" << jesc(dg ? dg->name : "")
                   << ",\"bl\":" << (pg ? pg->blockLen : 0)
                   << ",\"hi\":" << hi << ",\"ho\":" << ho
                   << ",\"inDims\":\"" ;
                if (pg && hi >= 0) sm << dimsJson(pg->ins[hi].dims); else sm << "none";
                sm << "\",\"outDims\":\"";
                if (pg && ho >= 0) sm << dimsJson(pg->outs[ho].dims); else sm << "none";
                sm << "\",\"outDtype\":" << (pg && ho >= 0 ? pg->outs[ho].dataType : 0)
                   << ",\"nIns\":" << (pg ? (int)pg->ins.size() : 0)
                   << ",\"nOuts\":" << (pg ? (int)pg->outs.size() : 0) << "}";
            }
            sm << "]";
            stagesMetaJson = sm.str();
        }
        {
            std::set<std::string> modes;
            for (const auto& s : stages) modes.insert(s->loadMode.empty() ? "unknown" : s->loadMode);
            std::string ms;
            for (const auto& m : modes) { if (!ms.empty()) ms += "+"; ms += m; }
            loadSummary = "aliasGraphs:" + std::to_string(aliasMappedGraphs) + "/" + std::to_string(totalGraphs) + " modes:" + ms;
        }
        AQ_LOGI("QNN pipeline load summary: %s", loadSummary.c_str());
        // Never pass an ABORT signal handle into graphExecute (GenieX/MNN pass nullptr).
        // Create a TIMEOUT signal instead to bound any stuck DSP execution to 25s.
        signalH = nullptr;
        if (rt->signalCreate) {
            aq::SignalConfig tc{}; memset(&tc, 0, sizeof(tc));
            tc.option = 2;  // QNN_SIGNAL_CONFIG_OPTION_TIMEOUT
            tc.timeoutDurationUs = 25000000ULL;
            const void* tcArr[2] = {&tc, nullptr};
            aq::ErrorHandle se = rt->signalCreate(backend, tcArr, &signalTimeoutH);
            if (se != aq::kSuccess) {
                AQ_LOGW("QNN TIMEOUT signalCreate failed: %llu", (unsigned long long)se);
                signalTimeoutH = nullptr;
            }
        }
        return true;
    }

    // Mirrors every non-state branch of fillCommonInputs so stateMap covers exactly the inputs
    // that consult st.states for persistent feedback (conv_state / recurrent_state / full KV).
    bool isPersistentStateInput(const GraphInst* g, size_t i) const {
        if (!g || i >= g->ins.size()) return false;
        const auto& m = g->ins[i];
        const std::string ln = lowerStr(m.name);
        if (ln.find("cache_index") != std::string::npos || ln.find("write_index") != std::string::npos ||
            ln.find("cache_pos") != std::string::npos) return false;
        if (ln.find("mask") != std::string::npos) return false;
        if (ln.find("cos") != std::string::npos || ln.find("sin") != std::string::npos) return false;
        if (ln.find("position") != std::string::npos || ln.find("pos_id") != std::string::npos ||
            ln.find("posids") != std::string::npos) return false;
        if ((int)i == g->tokenIdx || (int)i == g->embedIdx) return false;
        if (i == (size_t)findHiddenInput(g, hiddenSize)) return false;
        int kvOutIdx = -1;
        if (ln.find("past_key") != std::string::npos || ln.find("past_value") != std::string::npos) {
            if (isIncrementalKv(g, i, kvOutIdx)) return false;
        }
        return true;
    }

    void computeStateMaps(PStage& st) {
        for (auto& wp : st.works) {
            PWorkGraph& w = *wp;
            GraphInst* g = w.g;
            size_t ni = g->ins.size(), no = g->outs.size();
            w.stateMap.assign(ni, -1);
            std::vector<bool> usedOut(no, false), kvIncOut(no, false);
            std::vector<size_t> pendingIn;
            for (size_t i = 0; i < ni; ++i) {
                int kvOutIdx = -1;
                if (isIncrementalKv(g, i, kvOutIdx) && kvOutIdx >= 0 && (size_t)kvOutIdx < no) {
                    kvIncOut[kvOutIdx] = true;
                    continue;
                }
                if (isPersistentStateInput(g, i)) pendingIn.push_back(i);
            }
            // Pass 1: canonical stateKey name match + identical byte size / dtype
            for (size_t i : pendingIn) {
                const auto& inM = g->ins[i];
                std::string want = stateKey(inM.name);
                for (size_t o = 0; o < no; ++o) {
                    if (usedOut[o] || kvIncOut[o]) continue;
                    if (g->outs[o].bytes() != inM.bytes() || g->outs[o].dataType != inM.dataType) continue;
                    if (stateKey(g->outName(o)) == want || stateKey(g->outs[o].name) == want) {
                        w.stateMap[i] = (int)o; usedOut[o] = true; break;
                    }
                }
            }
            int hi = findHiddenInput(g, hiddenSize);
            int ho = findHiddenOutput(g, hiddenSize, hi);
            // Pass 2: deterministic positional fallback among unmatched state inputs and unused non-KV outputs of same size
            for (size_t i : pendingIn) {
                if (w.stateMap[i] >= 0) continue;
                const auto& inM = g->ins[i];
                for (size_t o = 0; o < no; ++o) {
                    if (usedOut[o] || kvIncOut[o]) continue;
                    if ((int)o == ho || (int)o == g->logitsIdx) continue;
                    if (g->outs[o].bytes() != inM.bytes() || g->outs[o].dataType != inM.dataType) continue;
                    w.stateMap[i] = (int)o; usedOut[o] = true;
                    ++pass2StatePairs;
                    if (pass2Samples.size() < 8) pass2Samples.push_back(st.binName + ":" + inM.name + "->" + g->outName(o));
                    break;
                }
            }
        }
    }

    std::string statsJson() override {
        std::string base = EngineBase::statsJson();
        std::lock_guard<std::mutex> lk(telemM);
        if (!base.empty() && base.back() == '}') base.pop_back();
        std::ostringstream os;
        double decAvg = telem.decodeSteps > 0 ? telem.decodeMsTotal / telem.decodeSteps : 0.0;
        os << ",\"prefillMs\":" << telem.prefillMs
           << ",\"prefillBreakdownMs\":[" << telem.prefillEmbMs << "," << telem.prefillSegMs << "," << telem.prefillHeadMs << "]"
           << ",\"decodeSteps\":" << telem.decodeSteps
           << ",\"decodeAvgMs\":" << decAvg << ",\"lastDecodeMs\":" << telem.lastDecodeMs
           << ",\"decodeBreakdownMs\":[" << telem.lastEmbMs << "," << telem.lastSegMs << "," << telem.lastHeadMs << "]"
           << ",\"segFillExecCollectMs\":[" << telem.lastFillMs << "," << telem.lastExecMs << "," << telem.lastCollectMs << "]"
           << ",\"hiddenStats\":{" << "\"maxAbs\":" << telem.hiddenMaxAbs
           << ",\"nonZero\":" << telem.hiddenNonZero << ",\"total\":" << telem.hiddenTotal
           << ",\"nan\":" << telem.hiddenNan << "}"
           << ",\"logitsMax\":" << telem.logitsMax << ",\"logitsMin\":" << telem.logitsMin << ",\"logitsTop5\":[";
        for (size_t i = 0; i < telem.logitsTop5.size(); ++i) { if (i) os << ","; os << telem.logitsTop5[i]; }
        os << "],\"stateFeedback\":[" << telem.stateHits << "," << telem.stateMisses << "]"
           << ",\"kvAppends\":" << telem.kvAppends << ",\"kvCount\":" << telem.lastKvCount
           << ",\"aliasGraphs\":[" << aliasMappedGraphs << "," << totalGraphs << "]"
           << ",\"perf\":\"" << perfStatus << "\""
           << ",\"loadPath\":\"" << loadSummary << "\""
           << ",\"prefillNote\":" << jesc(telem.prefillNote)
           << ",\"pass2StatePairs\":" << pass2StatePairs
           << ",\"pass2Samples\":[";
        for (size_t i = 0; i < pass2Samples.size(); ++i) { if (i) os << ","; os << jesc(pass2Samples[i]); }
        int unmappedPersistent = 0;
        for (const auto& stp : stages) {
            for (const auto& wp : stp->works) {
                for (size_t i = 0; i < wp->g->ins.size() && i < wp->stateMap.size(); ++i) {
                    if (isPersistentStateInput(wp->g, i) && wp->stateMap[i] < 0) ++unmappedPersistent;
                }
            }
        }
        os << "],\"unmappedPersistent\":" << unmappedPersistent
           << ",\"lmInStats\":[" << telem.lmInMean << "," << telem.lmInStd << "," << telem.lmInMaxAbs << "]"
           << ",\"logitsStd\":" << telem.logitsStd << ",\"logitsRowUsed\":" << telem.logitsRowUsed
           << ",\"segOutMaxAbs\":[";
        for (size_t i = 0; i < telem.segOutMaxAbs.size(); ++i) { if (i) os << ","; os << telem.segOutMaxAbs[i]; }
        os << "],\"stageMeta\":" << stagesMetaJson;
        return base + os.str() + "}";
    }

    void writeIntVal(uint8_t* dst, uint32_t dtype, int64_t val) {
        switch (dtype) {
            case aq::kDataTypeInt64: case aq::kDataTypeUint64: { int64_t v = val; memcpy(dst, &v, 8); break; }
            case aq::kDataTypeInt16: case aq::kDataTypeUint16: { int16_t v = (int16_t)val; memcpy(dst, &v, 2); break; }
            case aq::kDataTypeInt8: case aq::kDataTypeUint8: case aq::kDataTypeBool8: { int8_t v = (int8_t)val; memcpy(dst, &v, 1); break; }
            default: { int32_t v = (int32_t)val; memcpy(dst, &v, 4); break; }
        }
    }

    static bool isPastKvInputName(const std::string& ln) {
        return ln.find("past_key") != std::string::npos || ln.find("past_value") != std::string::npos;
    }

    static size_t kvSeqAxisOf(const TensorMeta& m, bool isKey) {
        if (m.dims.size() < 3) return 0;
        return isKey ? (m.dims.size() - 1) : (m.dims.size() - 2);
    }

    static size_t kvSeqCap(const TensorMeta& m, bool isKey) {
        if (m.dims.empty()) return 1;
        return std::max<size_t>(1, m.dims[kvSeqAxisOf(m, isKey)]);
    }

    static std::vector<uint32_t> kvStoreDims(const TensorMeta& inM, bool isKey, size_t storeCapToks) {
        std::vector<uint32_t> d = inM.dims;
        size_t a = kvSeqAxisOf(inM, isKey);
        if (a < d.size()) d[a] = (uint32_t)std::max<size_t>(1, storeCapToks);
        return d;
    }

    size_t kvStoreCapTokens(const TensorMeta& inM, bool isKey) const {
        (void)inM; (void)isKey;
        // Must NOT depend on the graph's kv_in width: prefill (CL - 64) and decode (CL - 1) differ,
        // and a changing storeCap would resize/wipe kvHist on every prefill<->decode transition.
        return (size_t)std::max(contextMax > 0 ? contextMax : 4096, 1024) + 512;
    }

    int findKvOutForIn(const GraphInst* g, size_t inIdx) const {
        if (!g || inIdx >= g->ins.size()) return -1;
        const auto& inM = g->ins[inIdx];
        std::string ln = lowerStr(inM.name);
        if (!isPastKvInputName(ln)) return -1;
        bool isKey = ln.find("key") != std::string::npos;
        size_t inAxis = kvSeqAxisOf(inM, isKey);
        std::string wantCk = stateKey(inM.name);
        for (size_t o = 0; o < g->outs.size(); ++o) {
            if (g->outs[o].dims.size() < 3 || g->outs[o].dataType != inM.dataType) continue;
            if (stateKey(g->outName(o)) == wantCk) return (int)o;
        }
        for (size_t o = 0; o < g->outs.size(); ++o) {
            const auto& om = g->outs[o];
            if (om.dims.size() != inM.dims.size() || om.dataType != inM.dataType) continue;
            size_t oAxis = isKey ? (om.dims.size() - 1) : (om.dims.size() - 2);
            bool same = true;
            for (size_t d = 0; d < om.dims.size(); ++d) {
                if (d == inAxis || d == oAxis) continue;
                if (om.dims[d] != inM.dims[d]) { same = false; break; }
            }
            if (same) return (int)o;
        }
        return -1;
    }

    bool isIncrementalKv(const GraphInst* g, size_t inIdx, int& outIdx) const {
        outIdx = -1;
        if (!g || inIdx >= g->ins.size()) return false;
        const auto& inM = g->ins[inIdx];
        std::string ln = lowerStr(inM.name);
        if (!isPastKvInputName(ln)) return false;
        int o = findKvOutForIn(g, inIdx);
        if (o < 0) return false;
        bool isKey = ln.find("key") != std::string::npos;
        if (kvSeqCap(g->outs[o], isKey) >= kvSeqCap(inM, isKey)) return false;
        outIdx = o;
        return true;
    }

    // Row-major token copy where each token occupies contiguous innerBytes within each outer block.
    static size_t copyKvTokens(uint8_t* dst, const std::vector<uint32_t>& dstDims, uint32_t dstType, size_t dstTokOff,
                               const uint8_t* src, const std::vector<uint32_t>& srcDims, uint32_t srcType, size_t srcTokOff,
                               size_t nTok, bool isKey) {
        if (!dst || !src || nTok == 0 || dstDims.size() != srcDims.size() || dstDims.size() < 3 || dstType != srcType) return 0;
        size_t a = isKey ? (dstDims.size() - 1) : (dstDims.size() - 2);
        size_t innerBytes = elemByteSize(dstType);
        for (size_t d = a + 1; d < dstDims.size(); ++d) innerBytes *= dstDims[d];
        size_t dstLen = dstDims[a], srcLen = srcDims[a];
        size_t outer = 1;
        for (size_t d = 0; d < a; ++d) outer *= dstDims[d];
        if (dstTokOff + nTok > dstLen || srcTokOff + nTok > srcLen) return 0;
        for (size_t b = 0; b < outer; ++b) {
            memcpy(dst + b * dstLen * innerBytes + dstTokOff * innerBytes,
                   src + b * srcLen * innerBytes + srcTokOff * innerBytes,
                   nTok * innerBytes);
        }
        return nTok;
    }

    static void shiftKvStoreLeft(std::vector<uint8_t>& hist, const std::vector<uint32_t>& sd, uint32_t type,
                                 size_t shiftTok, bool isKey) {
        if (shiftTok == 0 || hist.empty() || sd.size() < 3) return;
        size_t a = isKey ? (sd.size() - 1) : (sd.size() - 2);
        size_t innerBytes = elemByteSize(type);
        for (size_t d = a + 1; d < sd.size(); ++d) innerBytes *= sd[d];
        size_t outer = 1;
        for (size_t d = 0; d < a; ++d) outer *= sd[d];
        size_t dstLen = sd[a];
        if (shiftTok >= dstLen) { std::fill(hist.begin(), hist.end(), 0); return; }
        for (size_t b = 0; b < outer; ++b) {
            uint8_t* baseP = hist.data() + b * dstLen * innerBytes;
            memmove(baseP, baseP + shiftTok * innerBytes, (dstLen - shiftTok) * innerBytes);
        }
    }

    void fillCommonInputs(PStage& st, PWorkGraph& w, const std::vector<int32_t>& toks, int startPos, int validCount, bool skipTokenAndHidden) {
        for (auto& b : w.inBuf) std::fill(b.begin(), b.end(), 0);
        GraphInst* g = w.g;
        int pastVisibleForMask = 0;
        bool hasConcatKv = false;
        for (size_t i = 0; i < g->ins.size(); ++i) {
            int kvOutIdx = -1;
            if (isIncrementalKv(g, i, kvOutIdx)) {
                hasConcatKv = true;
                bool isKey = lowerStr(g->ins[i].name).find("key") != std::string::npos;
                int loadCnt = std::min((int)kvSeqCap(g->ins[i], isKey),
                                       (int)std::min((size_t)std::max(0, st.kvCount), (size_t)std::max(0, startPos)));
                if (loadCnt > pastVisibleForMask) pastVisibleForMask = loadCnt;
            }
        }
        for (size_t i = 0; i < g->ins.size(); ++i) {
            const auto& m = g->ins[i];
            std::string ln = lowerStr(m.name);
            size_t es = elemByteSize(m.dataType);
            size_t total = es ? w.inBuf[i].size() / es : 0;
            uint8_t* base = w.inBuf[i].data();

            if (ln.find("cache_index") != std::string::npos || ln.find("write_index") != std::string::npos ||
                ln.find("cache_pos") != std::string::npos) {
                for (size_t k = 0; k < total; ++k) writeIntVal(base + k * es, m.dataType, startPos);
                continue;
            }
            if (ln.find("mask") != std::string::npos) {
                size_t dK = m.dims.empty() ? 1 : m.dims.back();
                if (dK == 0) dK = 1;
                bool addMask = maskAdditive && isFloatDtype(m.dataType);
                float negV = m.dataType == aq::kDataTypeFloat16 ? maskNegFp16 : maskNegFp32;
                for (size_t k = 0; k < total; ++k) {
                    size_t qIdx = (k / dK);
                    size_t kIdx = k % dK;
                    bool ok;
                    if (hasConcatKv && m.dims.size() >= 4) {
                        size_t qDim = m.dims[m.dims.size() - 2];
                        size_t qq = qIdx % std::max<size_t>(1, qDim);
                        size_t seqBlk = (size_t)std::max(1, g->blockLen);
                        size_t newBase = dK > seqBlk ? dK - seqBlk : 0;
                        size_t pv = (size_t)std::max(0, pastVisibleForMask);
                        ok = (qq < (size_t)std::max(validCount, 0)) &&
                             (kIdx < pv || (kIdx >= newBase && kIdx <= newBase + qq));
                    } else if (m.dims.size() >= 4 || (m.dims.size() == 3) || (m.dims.size() == 2 && m.dims[0] != 1)) {
                        size_t qDim = (m.dims.size() >= 2) ? m.dims[m.dims.size() - 2] : 1;
                        size_t qq = qIdx % std::max<size_t>(1, qDim);
                        ok = (qq < (size_t)std::max(validCount, 0)) &&
                             (kIdx <= (size_t)std::max(0, startPos + (int)qq)) &&
                             (kIdx < (size_t)std::max(1, contextMax));
                    } else {
                        ok = kIdx < (size_t)std::max(0, startPos + validCount);
                    }
                    uint8_t* p = base + k * es;
                    if (isFloatDtype(m.dataType)) writeFloatAsElem(p, m.dataType, addMask ? (ok ? 0.0f : negV) : (ok ? 1.0f : 0.0f));
                    else writeIntVal(p, m.dataType, ok ? maskActiveInt : maskInactiveInt);
                }
                continue;
            }
            if (ln.find("cos") != std::string::npos || ln.find("sin") != std::string::npos) {
                bool isCos = ln.find("cos") != std::string::npos;
                size_t dCols = m.dims.size() >= 1 ? m.dims.back() : (size_t)ropeDim;
                if (dCols == 0) dCols = (size_t)ropeDim;
                size_t slotDim = (m.dims.size() >= 2) ? m.dims[m.dims.size() - 2] : dCols;
                if (slotDim == 0) slotDim = 1;
                size_t baseCols = ropeHalfPacked ? dCols : std::max<size_t>(1, dCols / 2);
                for (size_t k = 0; k < total; ++k) {
                    size_t slot = (k / dCols) % slotDim;
                    size_t channel = (k % dCols) % baseCols;
                    double freq = pow(ropeTheta, -(2.0 * (double)channel) / (double)(2 * baseCols));
                    float v = isCos ? (float)cos((startPos + (long long)slot) * freq) : (float)sin((startPos + (long long)slot) * freq);
                    writeQuantElem(base + k * es, m, v);
                }
                continue;
            }
            if (ln.find("position") != std::string::npos || ln.find("pos_id") != std::string::npos || ln.find("posids") != std::string::npos) {
                size_t slotMod = m.dims.size() >= 2 ? m.dims.back() : (size_t)std::max(1, seqDimOf(m));
                if (slotMod == 0) slotMod = 1;
                for (size_t k = 0; k < total; ++k) {
                    size_t slot = k % slotMod;
                    long long pv = startPos + (long long)std::min(slot, (size_t)std::max(validCount, 1) - 1);
                    writeIntVal(base + k * es, m.dataType, pv);
                }
                continue;
            }
            if (!skipTokenAndHidden && (int)i == g->tokenIdx) {
                size_t seqDim = (size_t)std::max(1, seqDimOf(m));
                size_t inner = m.dims.size() >= 2 ? m.dims.size() - 1 : 0;
                size_t stride = 1;
                for (size_t d = inner + 1; d < m.dims.size(); ++d) stride *= m.dims[d];
                for (size_t k = 0; k < total; ++k) {
                    size_t coord = seqDim ? (k / std::max<size_t>(1, stride)) % seqDim : 0;
                    int64_t val = ((int)coord < validCount && (size_t)coord < toks.size()) ? toks[coord] : padToken;
                    writeIntVal(base + k * es, m.dataType, val);
                }
                continue;
            }
            // Incremental concat KV window: past_key_in / past_value_in hold the left-aligned past tokens.
            if (ln.find("past_key") != std::string::npos || ln.find("past_value") != std::string::npos) {
                int kvOutIdx = -1;
                if (isIncrementalKv(g, i, kvOutIdx)) {
                    bool isKey = ln.find("key") != std::string::npos;
                    std::string kvCk = stateKey(m.name);
                    size_t kvInSeq = kvSeqCap(m, isKey);
                    size_t pastLoad = std::min(kvInSeq, std::min((size_t)std::max(0, st.kvCount), (size_t)std::max(0, startPos)));
                    auto hIt = st.kvHist.find(kvCk);
                    if (hIt != st.kvHist.end() && pastLoad > 0) {
                        auto tkIt = st.kvHistTokens.find(kvCk);
                        size_t stored = tkIt != st.kvHistTokens.end() ? (size_t)std::max(0, tkIt->second) : 0;
                        if (stored >= pastLoad) {
                            size_t storeCap = kvStoreCapTokens(m, isKey);
                            std::vector<uint32_t> sd = kvStoreDims(m, isKey, storeCap);
                            copyKvTokens(base, m.dims, m.dataType, 0,
                                         hIt->second.data(), sd, m.dataType, stored - pastLoad, pastLoad, isKey);
                        }
                    }
                    continue;  // already zero-filled remainder; never treat concat KV as full-buffer state
                }
            }
            // Persistent state input (recurrent / conv state / full-size KV), scoped to this stage
            if (i == (size_t)findHiddenInput(g, hiddenSize) || (int)i == g->embedIdx || (int)i == g->tokenIdx) continue;
            std::string ck = stateKey(m.name);
            auto it = st.states.find(ck);
            if (it != st.states.end() && it->second.size() == w.inBuf[i].size()) {
                memcpy(base, it->second.data(), w.inBuf[i].size());
                ++stateHitsAcc;
            } else {
                ++stateMissesAcc;
                if (!w.loggedStateMismatch) {
                    bool stateLike = ln.find("past") != std::string::npos || ln.find("state") != std::string::npos ||
                                     ln.find("cache") != std::string::npos;
                    if (stateLike) {
                        w.loggedStateMismatch = true;
                        AQ_LOGW("QNN state feedback skipped for %s (%zu bytes): %s", m.name.c_str(), w.inBuf[i].size(),
                                it == st.states.end() ? "no matching output state key yet" : "output state size differs (sliding/chunked KV not wired)");
                    }
                }
            }
        }
    }

    void collectOutputs(PStage& st, PWorkGraph& w, int validCount = 0) {
        for (size_t o = 0; o < w.g->outs.size(); ++o) {
            st.states[stateKey(w.g->outName(o))] = w.outBuf[o];
        }
        for (size_t i = 0; i < w.g->ins.size() && i < w.stateMap.size(); ++i) {
            int o = w.stateMap[i];
            if (o >= 0 && (size_t)o < w.outBuf.size()) {
                st.states[stateKey(w.g->ins[i].name)] = w.outBuf[o];
            }
        }
        for (const auto& kv : cfgStatePairs) {
            for (size_t o = 0; o < w.g->outs.size(); ++o) {
                if (w.g->outName(o) == kv.first || w.g->outs[o].name == kv.first)
                    st.states[stateKey(kv.second)] = w.outBuf[o];
            }
        }
        // Concat KV append: write only the validCount real new tokens from KV output slices into canonical KV store.
        int newTotal = 0;
        for (size_t i = 0; i < w.g->ins.size(); ++i) {
            int kvOutIdx = -1;
            if (!isIncrementalKv(w.g, i, kvOutIdx)) continue;
            const auto& inM = w.g->ins[i];
            bool isKey = lowerStr(inM.name).find("key") != std::string::npos;
            size_t outSeq = kvSeqCap(w.g->outs[kvOutIdx], isKey);
            size_t nCopy = std::min((size_t)std::max(0, validCount), outSeq);
            if (nCopy == 0) continue;
            std::string kvCk = stateKey(inM.name);
            size_t storeCap = kvStoreCapTokens(inM, isKey);
            std::vector<uint32_t> sd = kvStoreDims(inM, isKey, storeCap);
            auto& hist = st.kvHist[kvCk];
            size_t totalBytes = (inM.bytes() / kvSeqCap(inM, isKey)) * storeCap;
            if (hist.size() != totalBytes) { hist.assign(totalBytes, 0); st.kvHistTokens[kvCk] = 0; }
            size_t hCount = (size_t)std::max(0, st.kvHistTokens[kvCk]);
            if (hCount + nCopy > storeCap) {
                size_t shift = hCount + nCopy - storeCap;
                shiftKvStoreLeft(hist, sd, inM.dataType, shift, isKey);
                hCount -= shift;
            }
            size_t copied = copyKvTokens(hist.data(), sd, inM.dataType, hCount,
                                         w.outBuf[kvOutIdx].data(), w.g->outs[kvOutIdx].dims, w.g->outs[kvOutIdx].dataType, 0,
                                         nCopy, isKey);
            if (copied > 0) {
                hCount += nCopy;
                ++kvAppendsAcc;
                st.kvHistTokens[kvCk] = (int)hCount;
                if ((int)hCount > newTotal) newTotal = (int)hCount;
            }
        }
        if (newTotal > st.kvCount) st.kvCount = newTotal;
    }

    bool execOne(PWorkGraph& w, std::string& err) {
        prepareTensors(w);
        lastExecTimedOut = false;
        bool useTo = timeoutSignalSupported && signalTimeoutH != nullptr;
        auto runGraph = [&](aq::SignalHandle sh) {
            return rt->graphExecute(w.g->handle,
                                    w.inT.empty() ? nullptr : w.inT.data(), (uint32_t)w.inT.size(),
                                    w.outT.empty() ? nullptr : w.outT.data(), (uint32_t)w.outT.size(),
                                    nullptr, sh);
        };
        aq::ErrorHandle e = runGraph(useTo ? signalTimeoutH : nullptr);
        if (e != aq::kSuccess && useTo) {
            uint32_t code = (uint32_t)((uint64_t)e & 0xFFFFFFFFULL);
            uint32_t low16 = code & 0xFFFFu;
            // Signal unsupported / incompatible on graphExecute -> permanently fall back to nullptr signal.
            if (code == 1000u || low16 == 1000u || code == 9005u || low16 == 9005u || code == 9001u || low16 == 9001u) {
                timeoutSignalSupported = false;
                useTo = false;
                AQ_LOGW("QNN TIMEOUT signal rejected on graphExecute (code=%u); using nullptr signal", code);
                e = runGraph(nullptr);
            }
        }
        if (e != aq::kSuccess) {
            uint32_t code = (uint32_t)((uint64_t)e & 0xFFFFFFFFULL);
            bool isTo = (code == 9004u || (code & 0xFFFFu) == 9004u);
            if (isTo) lastExecTimedOut = true;
            if (abortFlag.load() || e == aq::kGraphErrorAborted) { err.clear(); return false; }
            err = std::string("graphExecute(") + w.g->name + (isTo ? ") 执行超时(25s): " : ") 失败: ") + qnnErrText(rt.get(), e);
            return false;
        }
        return true;
    }

    void writeHiddenToInput(uint8_t* dst, const TensorMeta& inMeta, const std::vector<float>& hidden,
                            int curRows, int hDim, bool lastRowBroadcast) {
        size_t outLD = lastDimOf(inMeta);
        if (outLD == 0) return;
        size_t seqMod = (inMeta.dims.size() >= 2) ? inMeta.dims[inMeta.dims.size() - 2] : (inMeta.dims.empty() ? 1 : inMeta.dims[0]);
        if (seqMod == 0) seqMod = 1;
        size_t total = outLD ? (inMeta.bytes() / elemByteSize(inMeta.dataType)) : 0;
        size_t srcLD = (size_t)std::max(1, hDim);
        for (size_t k = 0; k < total; ++k) {
            size_t r = (k / outLD) % seqMod;
            size_t c = k % outLD;
            long long srcRow = 0;
            if (!curRows || hidden.empty()) {
                writeQuantElem(dst + k * elemByteSize(inMeta.dataType), inMeta, 0.0f);
                continue;
            }
            size_t availRows = hidden.size() / srcLD;
            if (availRows == 0) { writeQuantElem(dst + k * elemByteSize(inMeta.dataType), inMeta, 0.0f); continue; }
            if (lastRowBroadcast || seqMod == 1) {
                // seqMod==1 (s1 lm_head input) must receive the LAST valid hidden row, never row 0 of a prefill block.
                srcRow = std::min<size_t>((size_t)(curRows - 1), availRows - 1);
            } else {
                if ((int)r >= curRows) { writeQuantElem(dst + k * elemByteSize(inMeta.dataType), inMeta, 0.0f); continue; }
                srcRow = std::min<size_t>(r, availRows - 1);
            }
            float v = 0.0f;
            size_t flat = srcRow * srcLD + std::min(c, srcLD - 1);
            if (c < srcLD && flat < hidden.size()) v = hidden[flat];
            writeQuantElem(dst + k * elemByteSize(inMeta.dataType), inMeta, v);
        }
    }

    void readOutAsFloat(const PWorkGraph& w, int outIdx, std::vector<float>& outVec) {
        const auto& m = w.g->outs[outIdx];
        size_t es = elemByteSize(m.dataType);
        size_t n = es ? w.outBuf[outIdx].size() / es : 0;
        outVec.resize(n);
        const uint8_t* p = w.outBuf[outIdx].data();
        for (size_t i = 0; i < n; ++i) outVec[i] = readTensorElem(p + i * es, m);
    }

    int runPipeline(const std::vector<int32_t>& toks, int startPos, int validCount,
                    bool isPrefill, bool needLogits, std::string& err) {
        long long tRunStart = nowMs();
        int maxKvCur = 0;
        double embMs = 0, segMs = 0, headMs = 0, fillMs = 0, execMs = 0, collectMs = 0;
        stateHitsAcc = 0; stateMissesAcc = 0; kvAppendsAcc = 0;
        std::vector<float> curHidden;
        int curRows = 0;
        int curHDim = hiddenSize > 0 ? hiddenSize : 0;
        double hMaxAbs = 0; int hTotal = 0, hNonZero = 0, hNan = 0;
        float lgMax = 0, lgMin = 0; std::vector<int> lgTop5;
        double lmInMean = 0.0, lmInStd = 0.0, lmInMaxAbs = 0.0, lgStd = 0.0;
        int lgRowUsed = 0;
        std::vector<double> segMaxVec;
        segMaxVec.clear();

        ScopeExitGuard telemGuard; telemGuard.fn = [&]() {
            long long dt = nowMs() - tRunStart;
            std::lock_guard<std::mutex> lk(telemM);
            if (isPrefill) {
                telem.prefillMs += (double)dt;
                telem.prefillEmbMs += embMs; telem.prefillSegMs += segMs; telem.prefillHeadMs += headMs;
            } else {
                telem.decodeMsTotal += (double)dt; telem.decodeSteps++; telem.lastDecodeMs = (double)dt;
                telem.lastEmbMs = embMs; telem.lastSegMs = segMs; telem.lastHeadMs = headMs;
                telem.lastFillMs = fillMs; telem.lastExecMs = execMs; telem.lastCollectMs = collectMs;
                telem.hiddenMaxAbs = hMaxAbs; telem.hiddenTotal = hTotal;
                telem.hiddenNonZero = hNonZero; telem.hiddenNan = hNan;
                telem.logitsMax = lgMax; telem.logitsMin = lgMin; telem.logitsTop5 = lgTop5;
                telem.lmInMean = lmInMean; telem.lmInStd = lmInStd; telem.lmInMaxAbs = lmInMaxAbs;
                telem.logitsStd = lgStd; telem.logitsRowUsed = lgRowUsed;
                telem.segOutMaxAbs = segMaxVec;
            }
            telem.stateHits += stateHitsAcc; telem.stateMisses += stateMissesAcc;
            telem.kvAppends += kvAppendsAcc;
            telem.lastKvCount = maxKvCur;
        };

        // 1. Embedding stages
        for (auto& stp : stages) {
            if (stp->role != "embed") continue;
            long long te0 = nowMs();
            int gi = isPrefill ? stp->prefillIdx : stp->decodeIdx;
            PWorkGraph& w = *stp->works[gi];
            int Bemb = std::max(1, w.g->blockLen);
            int outIdx = pickEmbedOutput(w.g);
            const auto& om = w.g->outs[outIdx];
            int hDim = (int)lastDimOf(om);
            if (curHDim <= 0) curHDim = hDim;
            curHidden.clear(); curRows = 0;
            int got = 0;
            int totalWant = std::max(validCount, 1);
            while (got < totalWant && !abortFlag.load()) {
                int n = std::min(Bemb, totalWant - got);
                std::vector<int32_t> sub((size_t)std::max(1, Bemb), padToken);
                for (int j = 0; j < n; ++j) sub[j] = toks[std::min(toks.size() - 1, (size_t)(got + j))];
                fillCommonInputs(*stp, w, sub, startPos + got, n, false);
                if (!execOne(w, err)) {
                    if (!abortFlag.load() && err.empty()) err = stp->binName + " embed 执行失败";
                    return -1;
                }
                collectOutputs(*stp, w);
                std::vector<float> all;
                readOutAsFloat(w, outIdx, all);
                size_t srcLD = (size_t)std::max(1, hDim);
                size_t availRows = all.size() / srcLD;
                size_t takeRows = std::min((size_t)n, availRows);
                for (size_t r = 0; r < takeRows; ++r) {
                    curHidden.insert(curHidden.end(), all.begin() + r * srcLD, all.begin() + (r + 1) * srcLD);
                }
                curRows += (int)takeRows;
                got += (int)takeRows;
                if (takeRows == 0) { err = stp->binName + " embed 输出为空"; return -1; }
            }
            embMs += (double)(nowMs() - te0);
            break;
        }

        // 2. Decoder segments in order
        for (auto& stp : stages) {
            if (stp->role != "seg") continue;
            long long ts0 = nowMs();
            int gi = isPrefill ? stp->prefillIdx : stp->decodeIdx;
            PWorkGraph& w = *stp->works[gi];
            int hi = findHiddenInput(w.g, curHDim);
            fillCommonInputs(*stp, w, toks, startPos, validCount, hi >= 0);
            if (hi >= 0 && !curHidden.empty()) {
                writeHiddenToInput(w.inBuf[hi].data(), w.g->ins[hi], curHidden, curRows, curHDim, false);
            }
            long long ts1 = nowMs();
            fillMs += (double)(ts1 - ts0);
            if (!execOne(w, err)) {
                if (!abortFlag.load()) err = stp->binName + ": " + (err.empty() ? "segment 执行失败" : err);
                return -1;
            }
            long long ts2 = nowMs();
            execMs += (double)(ts2 - ts1);
            collectOutputs(*stp, w, validCount);
            segMs += (double)(nowMs() - ts0);
            int ho = findHiddenOutput(w.g, curHDim, hi);
            if (ho >= 0) {
                std::vector<float> nextHidden;
                readOutAsFloat(w, ho, nextHidden);
                float sMaxAbs = 0.0f;
                for (float v : nextHidden) { float av = std::fabs(v); if (!std::isnan(av) && av > sMaxAbs) sMaxAbs = av; }
                segMaxVec.push_back((double)sMaxAbs);
                size_t hDim2 = lastDimOf(w.g->outs[ho]);
                if (hDim2 > 0 && !nextHidden.empty()) {
                    curHDim = (int)hDim2;
                    curRows = std::min((int)(nextHidden.size() / hDim2), std::max(1, validCount));
                    curHidden.swap(nextHidden);
                }
            } else if (hi >= 0) {
                // fallback: reuse input hidden buffer if no distinct hidden output matched
            }
        }

        collectMs = (double)(nowMs() - tRunStart) - embMs - fillMs - execMs;
        if (collectMs < 0) collectMs = 0;
        hTotal = (int)curHidden.size(); hNonZero = 0; hNan = 0; hMaxAbs = 0;
        for (float v : curHidden) {
            if (std::isnan(v) || std::isinf(v)) { ++hNan; continue; }
            float a = std::fabs(v);
            if (a > 1e-12f) ++hNonZero;
            if (a > hMaxAbs) hMaxAbs = a;
        }
        for (const auto& s : stages) if (s->kvCount > maxKvCur) maxKvCur = s->kvCount;
        contextUsed = std::max(contextUsed, startPos + validCount);
        if (!needLogits) return -2;  // distinct from error -1: chunk executed fine, caller did not request logits

        // 3. LM head stage
        for (auto& stp : stages) {
            if (stp->role != "head") continue;
            int gi = isPrefill ? stp->prefillIdx : stp->decodeIdx;
            // For lm_head prefer decode (seq=1) graph when available
            if (stp->decodeIdx >= 0) gi = stp->decodeIdx;
            PWorkGraph& w = *stp->works[gi];
            int hi = findHiddenInput(w.g, curHDim);
            fillCommonInputs(*stp, w, toks, startPos, validCount, hi >= 0);
            if (hi >= 0 && !curHidden.empty()) {
                writeHiddenToInput(w.inBuf[hi].data(), w.g->ins[hi], curHidden, curRows, curHDim, false);
            }
            long long th0 = nowMs();
            if (!execOne(w, err)) {
                if (!abortFlag.load()) err = stp->binName + ": " + (err.empty() ? "lm_head 执行失败" : err);
                return -1;
            }
            collectOutputs(*stp, w, validCount);
            headMs += (double)(nowMs() - th0);
            int li = w.g->logitsIdx;
            if (li < 0) {
                size_t best = 0;
                for (size_t o = 0; o < w.g->outs.size(); ++o)
                    if (w.g->outs[o].bytes() > best) { best = w.g->outs[o].bytes(); li = (int)o; }
            }
            if (li < 0) { err = stp->binName + " 找不到 logits 输出"; return -1; }
            const auto& m = w.g->outs[li];
            size_t vocab = lastDimOf(m);
            if (vocab == 0) vocab = 1;
            size_t es = elemByteSize(m.dataType);
            const uint8_t* base = w.outBuf[li].data();
            size_t totalElems = es ? w.outBuf[li].size() / es : 0;
            size_t outRows = (vocab > 0 && totalElems >= vocab) ? (totalElems / vocab) : 1;
            size_t rowIdx = std::min<size_t>((curRows > 0 ? (size_t)(curRows - 1) : 0), outRows - 1);
            size_t rowBase = rowIdx * vocab;
            if (rowBase + vocab > totalElems) { rowBase = 0; rowIdx = 0; }
            lgRowUsed = (int)rowIdx;
            // Measure the exact input row fed to lm_head (stride curHDim).
            if (curHDim > 0 && !curHidden.empty()) {
                size_t availRows = curHidden.size() / (size_t)curHDim;
                size_t inRow = (curRows > 0) ? std::min<size_t>((size_t)(curRows - 1), availRows ? availRows - 1 : 0) : 0;
                double sum = 0.0, sq = 0.0, mx = 0.0;
                for (int c = 0; c < curHDim; ++c) {
                    float v = curHidden[inRow * (size_t)curHDim + (size_t)c];
                    double dv = (double)v; sum += dv; sq += dv * dv; if (std::fabs(dv) > mx) mx = std::fabs(dv);
                }
                lmInMean = sum / curHDim;
                double var = sq / curHDim - lmInMean * lmInMean;
                lmInStd = sqrt(var > 0.0 ? var : 0.0);
                lmInMaxAbs = mx;
            }
            samplerScratch.resize(vocab);
            for (size_t i = 0; i < vocab; ++i) samplerScratch[i] = readTensorElem(base + (rowBase + i) * es, m);
            if (vocab > 0) {
                double lsum = 0.0, lsq = 0.0;
                for (size_t i = 0; i < vocab; ++i) { double v = (double)samplerScratch[i]; lsum += v; lsq += v * v; }
                double lmean = lsum / vocab; double lvar = lsq / vocab - lmean * lmean;
                lgStd = sqrt(lvar > 0.0 ? lvar : 0.0);
                lgMax = lgMin = samplerScratch[0];
                std::vector<int> idxAll(vocab);
                std::iota(idxAll.begin(), idxAll.end(), 0);
                size_t tk = std::min((size_t)5, vocab);
                std::partial_sort(idxAll.begin(), idxAll.begin() + tk, idxAll.end(),
                                  [&](int a, int b) { return samplerScratch[a] > samplerScratch[b]; });
                lgTop5.assign(idxAll.begin(), idxAll.begin() + tk);
                for (size_t i = 1; i < vocab; ++i) {
                    if (samplerScratch[i] > lgMax) lgMax = samplerScratch[i];
                    if (samplerScratch[i] < lgMin) lgMin = samplerScratch[i];
                }
            }

            if (lastRepeatPenalty != 1.0f && !recentTokens.empty()) {
                std::set<int> seen;
                for (int t : recentTokens) if (t >= 0 && (size_t)t < vocab) seen.insert(t);
                for (int t : seen) {
                    float& v = samplerScratch[t];
                    v = v > 0 ? v / lastRepeatPenalty : v * lastRepeatPenalty;
                }
            }
            if (lastTemp <= 0.001f) {
                int best = 0; float bv = samplerScratch[0];
                for (size_t i = 1; i < vocab; ++i) if (samplerScratch[i] > bv) { bv = samplerScratch[i]; best = (int)i; }
                return best;
            }
            return sampleProbs(samplerScratch, lastTemp, lastTopK, lastTopP);
        }
        // No separate head stage: check logits on seg stages
        for (auto& stp : stages) {
            if (stp->role != "seg" || stp->graphs.empty()) continue;
            PWorkGraph& w = *stp->works[stp->prefillIdx];
            if (w.g->logitsIdx >= 0) return sampleFromWork(w, w.g->logitsIdx);
        }
        err = "模型包中没有 lm_head 阶段或 logits 输出";
        return -1;
    }

    int sampleFromWork(PWorkGraph& w, int li) {
        const auto& m = w.g->outs[li];
        size_t vocab = std::max<size_t>(1, lastDimOf(m));
        size_t es = elemByteSize(m.dataType);
        const uint8_t* base = w.outBuf[li].data();
        samplerScratch.resize(vocab);
        for (size_t i = 0; i < vocab; ++i) samplerScratch[i] = readTensorElem(base + i * es, m);
        if (lastTemp <= 0.001f) {
            int best = 0; float bv = samplerScratch[0];
            for (size_t i = 1; i < vocab; ++i) if (samplerScratch[i] > bv) { bv = samplerScratch[i]; best = (int)i; }
            return best;
        }
        return sampleProbs(samplerScratch, lastTemp, lastTopK, lastTopP);
    }

    int sampleProbs(std::vector<float>& logits, float temp, int topK, float topP) {
        size_t n = logits.size();
        std::vector<int> idx(n);
        std::iota(idx.begin(), idx.end(), 0);
        size_t k = topK > 0 ? std::min((size_t)topK, n) : std::min((size_t)256, n);
        if (k == 0) return 0;
        std::partial_sort(idx.begin(), idx.begin() + k, idx.end(), [&](int a, int b) { return logits[a] > logits[b]; });
        float maxL = logits[idx[0]];
        std::vector<float> probs(k);
        double sum = 0.0;
        for (size_t i = 0; i < k; ++i) {
            float l = (logits[idx[i]] - maxL) / std::max(0.05f, temp);
            probs[i] = expf(std::max(-60.0f, l));
            sum += probs[i];
        }
        if (sum <= 0.0) return idx[0];
        for (size_t i = 0; i < k; ++i) probs[i] = (float)(probs[i] / sum);
        std::vector<double> cdf(k, 0.0);
        double c = 0.0, cutoff = k;
        for (size_t i = 0; i < k; ++i) { c += probs[i]; cdf[i] = c; if (c >= (double)topP) { cutoff = i + 1; break; } }
        double subSum = cdf[cutoff - 1];
        double r = std::uniform_real_distribution<double>(0.0, subSum)(rng);
        double acc = 0.0;
        for (size_t i = 0; i < cutoff; ++i) { acc += probs[i]; if (acc >= r) return idx[i]; }
        return idx[cutoff - 1];
    }

    bool isStopToken(int tok) {
        return std::find(stopIds.begin(), stopIds.end(), tok) != stopIds.end();
    }

    void resetState() {
        for (auto& st : stages) {
            st->states.clear();
            st->kvHist.clear();
            st->kvHistTokens.clear();
            st->kvCount = 0;
            for (auto& w : st->works) {
                for (auto& b : w->inBuf) std::fill(b.begin(), b.end(), 0);
                for (auto& b : w->outBuf) std::fill(b.begin(), b.end(), 0);
            }
        }
        contextUsed = 0; totalGen = 0;
        recentTokens.clear();
    }

    bool startGeneration(const std::vector<int32_t>& tokens, int maxTokens,
                         float temp, int topK, float topP, float repeatPenalty,
                         std::string& err) override {
        std::lock_guard<std::mutex> lk(opM);
        if (stages.empty()) { err = "pipeline 未初始化"; return false; }
        if (leakedWorker.load()) { err = "上一会话推理线程超时未退出已被隔离，请重新加载模型"; return false; }
        stopWorker();
        {
            std::lock_guard<std::mutex> slk(stateM);
            queue.clear(); done = false; errMsg.clear(); lastStatus = 0;
            startMs = nowMs(); firstTokMs = 0; lastTokMs = startMs;
            promptTokens = (int)tokens.size(); genTokens = 0;
        }
        abortFlag.store(false);
        recentTokens.clear();
        lastTemp = temp; lastTopK = topK; lastTopP = topP; lastRepeatPenalty = repeatPenalty;
        int mt = std::max(1, maxTokens);
        int prefillB = 1;
        for (const auto& s : stages) {
            if (s->role == "seg" && !s->graphs.empty()) { prefillB = std::max(1, s->graphs[s->prefillIdx]->blockLen); break; }
        }
        const std::string pStrategy = prefillStrategy;
        worker = std::thread([this, tokens, mt, prefillB, pStrategy]() {
            std::string runErr;
            {
                std::lock_guard<std::mutex> lk(telemM);
                telem.prefillMs = 0; telem.decodeMsTotal = 0; telem.lastDecodeMs = 0; telem.decodeSteps = 0;
                telem.prefillEmbMs = telem.prefillSegMs = telem.prefillHeadMs = 0;
                telem.stateHits = telem.stateMisses = telem.kvAppends = 0;
            }
            long long prefillStartMs = nowMs();
            int pos = 0, nextTok = -1;
            bool blockPrefillBroken = (pStrategy == "step" || pStrategy == "s1");
            if (blockPrefillBroken) {
                std::lock_guard<std::mutex> tlk(telemM);
                telem.prefillNote = "prefillStrategy=" + pStrategy + " (s1 prefill)";
            }
            if (!tokens.empty()) {
                while (pos < (int)tokens.size() && !abortFlag.load()) {
                    int n = std::min(prefillB, (int)tokens.size() - pos);
                    if (contextMax > 0 && pos + n > contextMax) n = contextMax - pos;
                    if (n <= 0) break;
                    std::vector<int32_t> chunk(tokens.begin() + pos, tokens.begin() + pos + n);
                    bool lastChunk = (pos + n >= (int)tokens.size());
                    // Author contract: use s1 decode graphs only when fewer than prefillB context slots remain.
                    // Normal partial prefill chunks must run ONE s64 pass (GenieX does the same; stepByOne per-token
                    // passes multiply KV-window transfers by 64 and destroy both prefill latency and throughput).
                    bool tightWindow = (contextMax > 0 && (contextMax - pos) < prefillB);
                    bool stepByOne = tightWindow || blockPrefillBroken;
                    if (stepByOne) {
                        for (int k = 0; k < n && !abortFlag.load(); ++k) {
                            bool lastOne = (pos + k == (int)tokens.size() - 1);
                            std::vector<int32_t> single{chunk[k]};
                            runErr.clear();
                            int r = runPipeline(single, pos + k, 1, false, lastOne, runErr);
                            bool stepOk = lastOne ? (r >= 0) : (r == -2);
                            if (!stepOk) {
                                if (abortFlag.load()) { finishWith(1, ""); return; }
                                finishWith(-10, runErr.empty() ? "prefill decode-step 失败 (code=" + std::to_string(r) + ")" : runErr); return;
                            }
                            if (lastOne) nextTok = r;
                        }
                    } else {
                        runErr.clear();
                        int r = runPipeline(chunk, pos, n, true, lastChunk, runErr);
                        bool chunkOk = lastChunk ? (r >= 0) : (r == -2);
                        if (!chunkOk) {
                            if (abortFlag.load()) { finishWith(1, ""); return; }
                            if (pStrategy == "auto" && !blockPrefillBroken) {
                                // Block prefill (e.g. s64) failed/timed out -> rebuild states from 0 with s1 decode graphs.
                                blockPrefillBroken = true;
                                {
                                    std::lock_guard<std::mutex> tlk(telemM);
                                    telem.prefillNote = "block prefill fallback to s1: " + runErr;
                                }
                                AQ_LOGW("QNN block prefill failed (%s); rebuilding prefill via s1 steps", runErr.c_str());
                                resetState();
                                pos = 0;
                                runErr.clear();
                                continue;
                            }
                            finishWith(-10, runErr.empty() ? "prefill 失败 (code=" + std::to_string(r) + ")" : runErr); return;
                        }
                        if (lastChunk) nextTok = r;
                    }
                    for (int t : chunk) { recentTokens.push_back(t); if (recentTokens.size() > 64) recentTokens.pop_front(); }
                    pos += n;
                }
            } else {
                std::vector<int32_t> dummy{(int32_t)padToken};
                int r = runPipeline(dummy, 0, 1, false, true, runErr);
                if (r < 0) { finishWith(abortFlag.load() ? 1 : -10, runErr); return; }
                nextTok = r; pos = 1;
            }
            {
                std::lock_guard<std::mutex> lk(telemM);
                telem.prefillMs = (double)(nowMs() - prefillStartMs);
            }
            int emitted = 0;
            if (nextTok >= 0 && !isStopToken(nextTok) && !abortFlag.load()) {
                int32_t t = nextTok;
                pushTokens(&t, 1); ++emitted;
            } else if (isStopToken(nextTok)) {
                finishWith(0, ""); return;
            }
            while (emitted < mt && !abortFlag.load()) {
                if (contextMax > 0 && pos >= contextMax) { finishWith(4, ""); return; }
                std::vector<int32_t> stepInput{nextTok};
                int sampled = runPipeline(stepInput, pos, 1, false, true, runErr);
                if (sampled < 0) {
                    if (abortFlag.load()) { finishWith(1, ""); return; }
                    finishWith(-11, runErr.empty() ? "decode 失败" : runErr); return;
                }
                pos += 1;
                nextTok = sampled;
                if (isStopToken(nextTok)) break;
                int32_t t = nextTok;
                pushTokens(&t, 1);
                ++emitted;
                recentTokens.push_back(nextTok);
                if (recentTokens.size() > 64) recentTokens.pop_front();
            }
            finishWith(abortFlag.load() ? 1 : 0, "");
        });
        return true;
    }
};

std::mutex g_regMutex;
std::map<int64_t, std::shared_ptr<EngineBase>> g_registry;
int64_t g_nextHandle = 1;

jstring jstr(JNIEnv* env, const std::string& s) { return env->NewStringUTF(s.c_str()); }

std::string jstrToStd(JNIEnv* env, jstring js) {
    if (!js) return "";
    const char* c = env->GetStringUTFChars(js, nullptr);
    std::string s = c ? c : "";
    if (c) env->ReleaseStringUTFChars(js, c);
    return s;
}

std::vector<std::string> jarrayToVec(JNIEnv* env, jobjectArray arr) {
    std::vector<std::string> out;
    if (!arr) return out;
    jsize n = env->GetArrayLength(arr);
    for (jsize i = 0; i < n; ++i) {
        auto s = (jstring)env->GetObjectArrayElement(arr, i);
        out.push_back(jstrToStd(env, s));
        if (s) env->DeleteLocalRef(s);
    }
    return out;
}

std::string graphMetaSummaryJson(const std::vector<RawGraphInfo>& rg) {
    std::ostringstream os;
    os << "[";
    for (size_t i = 0; i < rg.size(); ++i) {
        if (i) os << ",";
        os << "{\"name\":" << jesc(rg[i].name) << ",\"inputs\":[";
        for (size_t j = 0; j < rg[i].ins.size(); ++j) { if (j) os << ","; os << tensorMetaJson(rg[i].ins[j]); }
        os << "],\"outputs\":[";
        for (size_t j = 0; j < rg[i].outs.size(); ++j) { if (j) os << ","; os << tensorMetaJson(rg[i].outs[j]); }
        os << "]}";
    }
    return os.str() + "]";
}

}  // namespace

// ---------------------------------------------------------------------------
// JNI exports: com.aibox.domain.inference.qnn.QnnNativeBridge
// ---------------------------------------------------------------------------
extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_aibox_domain_inference_qnn_QnnNativeBridge_nativeAvailable(JNIEnv*, jobject) {
#if defined(__aarch64__)
    return JNI_TRUE;
#else
    return JNI_FALSE;
#endif
}

JNIEXPORT jstring JNICALL
Java_com_aibox_domain_inference_qnn_QnnNativeBridge_nativeInspect(
        JNIEnv* env, jobject, jstring jRuntimeDir, jobjectArray jBinPaths) {
    try {
        std::string runtimeDir = jstrToStd(env, jRuntimeDir);
        auto bins = jarrayToVec(env, jBinPaths);
        if (bins.empty()) return jstr(env, "{\"ok\":false,\"error\":\"没有可检查的 .bin 文件\"}");
        std::string err;
        auto rt = ensureRuntime(runtimeDir, runtimeDir, 75, false, false, err);
        if (!rt) return jstr(env, "{\"ok\":false,\"error\":" + jesc(err) + "}");
        std::vector<RawGraphInfo> merged;
        for (const auto& b : bins) {
            MappedFile mf;
            if (!mf.map(b, err)) return jstr(env, "{\"ok\":false,\"error\":" + jesc(err) + "}");
            std::vector<RawGraphInfo> part;
            if (!readBinaryMetadata(rt.get(), mf, part, err)) {
                return jstr(env, "{\"ok\":false,\"error\":" + jesc(b + ": " + err) + "}");
            }
            for (auto& g : part) {
                auto it = std::find_if(merged.begin(), merged.end(), [&](const RawGraphInfo& x) { return x.name == g.name; });
                if (it == merged.end()) merged.push_back(std::move(g));
            }
        }
        return jstr(env, "{\"ok\":true,\"graphs\":" + graphMetaSummaryJson(merged) + "}");
    } catch (const std::exception& e) {
        return jstr(env, std::string("{\"ok\":false,\"error\":") + jesc(e.what()) + "}");
    }
}

JNIEXPORT jstring JNICALL
Java_com_aibox_domain_inference_qnn_QnnNativeBridge_nativeHtpProbe(
        JNIEnv* env, jobject, jstring jRuntimeDir, jstring jSkelDir, jint jArchVer, jobjectArray jBinPaths) {
    std::shared_ptr<RuntimeApi> rt;
    aq::BackendHandle backend = nullptr;
    try {
        std::string runtimeDir = jstrToStd(env, jRuntimeDir);
        std::string skelDir = jstrToStd(env, jSkelDir);
        int archVer = jArchVer > 0 ? jArchVer : 75;
        auto bins = jarrayToVec(env, jBinPaths);
        if (bins.empty()) return jstr(env, "{\"ok\":false,\"error\":\"没有可测试的 .bin 文件\"}");
        std::string err;
        auto rtPtr = ensureRuntime(runtimeDir, skelDir, archVer, false, true, err);
        rt = rtPtr;
        if (!rt) return jstr(env, "{\"ok\":false,\"stage\":\"ensureRuntime\",\"error\":" + jesc(err) + "}");
        if (!rt->backendCreate || !rt->backendFree || !rt->contextCreateFromBinary ||
            !rt->contextFree || !rt->graphRetrieve) {
            return jstr(env, "{\"ok\":false,\"stage\":\"interface\",\"error\":\"HTP 接口函数指针不完整（ensureRuntime 未完成 HTP 初始化）\"}");
        }

        htpLogClear();
        aq::ErrorHandle be = rt->backendCreate(rt->logH, nullptr, &backend);
        if (be != aq::kSuccess || !backend) {
            std::string msg = qnnErrText(rt.get(), be);
            std::string adsp = getenv("ADSP_LIBRARY_PATH") ? getenv("ADSP_LIBRARY_PATH") : "";
            return jstr(env, "{\"ok\":false,\"stage\":\"backendCreate\",\"error\":" + jesc(msg) +
                             ",\"htpLogs\":" + jesc(htpLogTail(16)) +
                             ",\"adspPath\":" + jesc(adsp) + "}");
        }

        std::string out = "{\"ok\":true,\"arch\":" + std::to_string(archVer) +
                          ",\"adspPath\":" + jesc(getenv("ADSP_LIBRARY_PATH") ? getenv("ADSP_LIBRARY_PATH") : "") +
                          ",\"loggerAttached\":" + (rt->logH ? "true" : "false") + ",\"bins\":[";
        for (size_t bi = 0; bi < bins.size(); ++bi) {
            if (bi) out += ",";
            const std::string& path = bins[bi];
            out += "{\"path\":" + jesc(path) + ",";
            MappedFile mf;
            std::string merr;
            if (!mf.map(path, merr)) {
                out += "\"ok\":false,\"stage\":\"mmap\",\"error\":" + jesc(merr) + "}";
                continue;
            }
            auto t0 = std::chrono::steady_clock::now();
            ContextOpenOut co;
            std::string oErr;
            bool ok = openHtpContextAuto(rt.get(), backend, mf.addr, (uint64_t)mf.size, false, co, oErr);
            auto t1 = std::chrono::steady_clock::now();
            long long loadMs = std::chrono::duration_cast<std::chrono::milliseconds>(t1 - t0).count();
            std::string attempts = co.attemptsJson.empty() ? "[]" : co.attemptsJson;
            if (!ok) {
                out += "\"ok\":false,\"stage\":\"contextCreateFromBinary\",\"loadMs\":" + std::to_string(loadMs) +
                       ",\"error\":" + jesc(oErr) + ",\"attempts\":" + attempts + "}";
                continue;
            }

            std::vector<RawGraphInfo> infos;
            std::string mdErr;
            bool mdOk = readBinaryMetadata(rt.get(), mf, infos, mdErr);
            out += "\"ok\":true,\"usedMode\":" + jesc(co.usedMode) + ",\"attempts\":" + attempts +
                   ",\"sizeMb\":" + std::to_string((long long)(mf.size / (1024 * 1024))) +
                   ",\"loadMs\":" + std::to_string(loadMs) + ",\"graphs\":[";

            size_t retrievedOk = 0;
            for (size_t gi = 0; gi < infos.size(); ++gi) {
                if (gi) out += ",";
                aq::GraphHandle gh = nullptr;
                aq::ErrorHandle ge = rt->graphRetrieve(co.context, infos[gi].name.c_str(), &gh);
                bool gOk = (ge == aq::kSuccess && gh != nullptr);
                if (gOk) retrievedOk++;
                out += "{\"name\":" + jesc(infos[gi].name) +
                       ",\"inputs\":" + std::to_string(infos[gi].ins.size()) +
                       ",\"outputs\":" + std::to_string(infos[gi].outs.size()) +
                       ",\"retrieveOk\":" + (gOk ? "true" : "false");
                if (!gOk) out += ",\"retrieveError\":" + jesc(qnnErrText(rt.get(), ge));
                out += "}";
            }
            out += std::string("],\"allGraphsRetrieved\":") + ((mdOk && !infos.empty() && retrievedOk == infos.size()) ? "true" : "false");

            auto tf0 = std::chrono::steady_clock::now();
            rt->contextFree(co.context, nullptr);
            bool devFreed = true;
            if (co.device) {
                if (rt->deviceFree) devFreed = (rt->deviceFree(co.device) == aq::kSuccess);
                else devFreed = false;
            }
            auto tf1 = std::chrono::steady_clock::now();
            long long freeMs = std::chrono::duration_cast<std::chrono::milliseconds>(tf1 - tf0).count();
            out += ",\"contextFreeMs\":" + std::to_string(freeMs) +
                   ",\"deviceFreed\":" + (devFreed ? "true" : "false") + "}";
        }
        out += "]";
        rt->backendFree(backend);
        backend = nullptr;
        if (!rt->loadNotes.empty()) {
            out = out.substr(0, out.size() - 1) + ",\"loadNotes\":" + jesc(rt->loadNotes) + "}";
        } else {
            out += "}";
        }
        return jstr(env, out);
    } catch (const std::exception& e) {
        if (rt && backend) rt->backendFree(backend);
        return jstr(env, std::string("{\"ok\":false,\"error\":") + jesc(e.what()) + "}");
    }
}

JNIEXPORT jlong JNICALL
Java_com_aibox_domain_inference_qnn_QnnNativeBridge_nativeLoad(
        JNIEnv* env, jobject, jstring jMode, jstring jRuntimeDir, jstring jSkelDir, jint jArchVer,
        jstring jBinPathsJson, jstring jGenieJson, jstring jGraphCfgJson, jstring jEmbedPath) {
    std::string err;
    try {
        std::string mode = jstrToStd(env, jMode);
        std::string runtimeDir = jstrToStd(env, jRuntimeDir);
        std::string skelDir = jstrToStd(env, jSkelDir);
        int archVer = jArchVer > 0 ? jArchVer : 75;
        std::string binJson = jstrToStd(env, jBinPathsJson);
        Json bj = JsonParser(binJson).parse(0);
        std::vector<std::string> bins;
        for (const auto& x : bj.arr) if (x.type == Json::STR) bins.push_back(x.s);
        if (bins.empty()) { setLastError("没有 context binary (.bin) 路径"); return 0; }

        if (mode == "genie") {
            AQ_LOGI("nativeLoad: mode=genie arch=%d bins=%zu pipeline=0", archVer, bins.size());
            for (const auto& b : bins) AQ_LOGI("nativeLoad bin: %s", b.c_str());
            auto rt = ensureRuntime(runtimeDir, skelDir, archVer, true, true, err);
            if (!rt) { setLastError(err); return 0; }
            auto eng = std::make_shared<GenieRunner>();
            if (!eng->open(rt, jstrToStd(env, jGenieJson), err)) { setLastError(err); return 0; }
            std::lock_guard<std::mutex> lk(g_regMutex);
            int64_t h = g_nextHandle++;
            g_registry[h] = eng;
            setLastError("");
            return h;
        } else {
            auto rt = ensureRuntime(runtimeDir, skelDir, archVer, false, true, err);
            if (!rt) { setLastError(err); return 0; }
            std::string graphCfg = jstrToStd(env, jGraphCfgJson);
            std::string embedPath = jstrToStd(env, jEmbedPath);
            bool isPipe = bins.size() > 1;
            Json cfgProbe = JsonParser(graphCfg).parse(0);
            if (cfgProbe["pipeline"].boolean(false)) isPipe = true;
            for (const auto& b : bins) {
                std::string lb = b;
                for (auto& c : lb) c = (char)tolower((unsigned char)c);
                if (lb.find("embed_gather") != std::string::npos || lb.find("lm_head") != std::string::npos) isPipe = true;
            }
            std::shared_ptr<EngineBase> engBase;
            AQ_LOGI("nativeLoad: mode=%s arch=%d bins=%zu pipeline=%d", mode.c_str(), archVer, bins.size(), isPipe ? 1 : 0);
            for (const auto& b : bins) AQ_LOGI("nativeLoad bin: %s", b.c_str());
            if (isPipe) {
                auto eng = std::make_shared<PipelineRunner>();
                if (!eng->open(rt, bins, graphCfg, embedPath, err)) { setLastError(err); return 0; }
                engBase = eng;
            } else {
                auto eng = std::make_shared<GraphRunner>();
                if (!eng->open(rt, bins[0], graphCfg, embedPath, err)) { setLastError(err); return 0; }
                engBase = eng;
            }
            std::shared_ptr<EngineBase> engShared = engBase;
            std::lock_guard<std::mutex> lk(g_regMutex);
            int64_t h = g_nextHandle++;
            g_registry[h] = engShared;
            setLastError("");
            return h;
        }
    } catch (const std::exception& e) {
        setLastError(std::string("nativeLoad 异常: ") + e.what());
        return 0;
    }
}

JNIEXPORT jstring JNICALL
Java_com_aibox_domain_inference_qnn_QnnNativeBridge_nativeLastError(JNIEnv* env, jobject) {
    return jstr(env, getLastError());
}

JNIEXPORT jboolean JNICALL
Java_com_aibox_domain_inference_qnn_QnnNativeBridge_nativeStartGeneration(
        JNIEnv* env, jobject, jlong handle, jintArray jTokens, jint jMaxTokens,
        jfloat jTemp, jint jTopK, jfloat jTopP, jfloat jRepeatPenalty) {
    std::shared_ptr<EngineBase> eng;
    { std::lock_guard<std::mutex> lk(g_regMutex); auto it = g_registry.find(handle); if (it != g_registry.end()) eng = it->second; }
    if (!eng) { setLastError("会话句柄无效"); return JNI_FALSE; }
    std::vector<int32_t> tokens;
    if (jTokens) {
        jsize n = env->GetArrayLength(jTokens);
        tokens.resize(n);
        if (n > 0) {
            jint* p = env->GetIntArrayElements(jTokens, nullptr);
            for (jsize i = 0; i < n; ++i) tokens[i] = (int32_t)p[i];
            env->ReleaseIntArrayElements(jTokens, p, JNI_ABORT);
        }
    }
    std::string err;
    bool ok = eng->startGeneration(tokens, jMaxTokens, jTemp, jTopK, jTopP, jRepeatPenalty, err);
    if (!ok) setLastError(err);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jintArray JNICALL
Java_com_aibox_domain_inference_qnn_QnnNativeBridge_nativePollTokens(
        JNIEnv* env, jobject, jlong handle, jint jTimeoutMs) {
    std::shared_ptr<EngineBase> eng;
    { std::lock_guard<std::mutex> lk(g_regMutex); auto it = g_registry.find(handle); if (it != g_registry.end()) eng = it->second; }
    if (!eng) return env->NewIntArray(0);
    std::vector<int32_t> batch;
    {
        std::unique_lock<std::mutex> lk(eng->stateM);
        if (eng->queue.empty() && !eng->done && jTimeoutMs > 0) {
            eng->cv.wait_for(lk, std::chrono::milliseconds(jTimeoutMs), [&]() { return !eng->queue.empty() || eng->done; });
        }
        while (!eng->queue.empty()) { batch.push_back(eng->queue.front()); eng->queue.pop_front(); }
    }
    jintArray arr = env->NewIntArray((jsize)batch.size());
    if (arr && !batch.empty()) env->SetIntArrayRegion(arr, 0, (jsize)batch.size(), (const jint*)batch.data());
    return arr;
}

JNIEXPORT jboolean JNICALL
Java_com_aibox_domain_inference_qnn_QnnNativeBridge_nativeIsDone(JNIEnv*, jobject, jlong handle) {
    std::shared_ptr<EngineBase> eng;
    { std::lock_guard<std::mutex> lk(g_regMutex); auto it = g_registry.find(handle); if (it != g_registry.end()) eng = it->second; }
    if (!eng) return JNI_TRUE;
    std::lock_guard<std::mutex> lk(eng->stateM);
    return eng->done ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_aibox_domain_inference_qnn_QnnNativeBridge_nativeInterrupt(JNIEnv*, jobject, jlong handle) {
    std::shared_ptr<EngineBase> eng;
    { std::lock_guard<std::mutex> lk(g_regMutex); auto it = g_registry.find(handle); if (it != g_registry.end()) eng = it->second; }
    if (!eng) return;
    eng->abortFlag.store(true);
    eng->interruptImpl();
}

JNIEXPORT jboolean JNICALL
Java_com_aibox_domain_inference_qnn_QnnNativeBridge_nativeReset(JNIEnv*, jobject, jlong handle) {
    std::shared_ptr<EngineBase> eng;
    { std::lock_guard<std::mutex> lk(g_regMutex); auto it = g_registry.find(handle); if (it != g_registry.end()) eng = it->second; }
    if (!eng) return JNI_FALSE;
    eng->stopWorker();
    if (auto gr = std::dynamic_pointer_cast<GenieRunner>(eng)) return gr->resetDialog() ? JNI_TRUE : JNI_FALSE;
    if (auto qr = std::dynamic_pointer_cast<GraphRunner>(eng)) { qr->resetState(); return JNI_TRUE; }
    if (auto pr = std::dynamic_pointer_cast<PipelineRunner>(eng)) { pr->resetState(); return JNI_TRUE; }
    return JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_com_aibox_domain_inference_qnn_QnnNativeBridge_nativeStatsJson(JNIEnv* env, jobject, jlong handle) {
    std::shared_ptr<EngineBase> eng;
    { std::lock_guard<std::mutex> lk(g_regMutex); auto it = g_registry.find(handle); if (it != g_registry.end()) eng = it->second; }
    if (!eng) return jstr(env, "{}");
    return jstr(env, eng->statsJson());
}

JNIEXPORT void JNICALL
Java_com_aibox_domain_inference_qnn_QnnNativeBridge_nativeClose(JNIEnv*, jobject, jlong handle) {
    std::shared_ptr<EngineBase> eng;
    {
        std::lock_guard<std::mutex> lk(g_regMutex);
        auto it = g_registry.find(handle);
        if (it == g_registry.end()) return;
        eng = it->second;
        g_registry.erase(it);
    }
    eng->shutdown();
}

}  // extern "C"
