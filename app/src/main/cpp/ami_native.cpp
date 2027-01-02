// Ami native hook bridge.
//
// libxposed's NativeAPIEntries gives us `hook_func(target, replacement, &backup)` —
// a function-address replace. The catch: each hook needs a UNIQUE replacement
// function address. So we pre-reserve 64 hook slots, each a static C function
// with the same prototype (`void* s0(void*, void*, void*, void*)`), and map a
// slot to (target lib, target symbol) at runtime.
//
// When a slot fires: it captures (r0..r3 on arm, rdi..rdx+r8 on x86) as `void*`,
// calls the user-provided backup to get the real result, then posts a JSON hit
// to Java via a cached global `CallStaticVoidMethod` into AmiNativeBridge.
//
// Limitations in v1:
//   - 4 arg slots only (sufficient for fopen, open, connect, write, ...).
//   - No arg-type inference; args logged as hex pointers.
//   - Slot replacement returns backup()'s result; no spoof yet.
//   - 64 concurrent hooks max (expand if we need it).
//
// A future iteration can add spoof/modify-args and wider arg slots.

#include <jni.h>
#include <android/log.h>

#include <array>
#include <atomic>
#include <cstdint>
#include <cstdio>
#include <algorithm>
#include <cstring>
#include <dlfcn.h>
#include <pthread.h>
#include <string>
#include <vector>

#define TAG "AmiNative"
#define ALOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define ALOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

// ------------------------------------------------------------------------- API entries

typedef int (*HookFunType)(void *func, void *replace, void **backup);
typedef int (*UnhookFunType)(void *func);
typedef void (*NativeOnModuleLoaded)(const char *name, void *handle);

typedef struct {
    uint32_t version;
    HookFunType hook_func;
    UnhookFunType unhook_func;
} NativeAPIEntries;

typedef NativeOnModuleLoaded (*NativeInit)(const NativeAPIEntries *entries);

static HookFunType g_hook_func = nullptr;
static UnhookFunType g_unhook_func = nullptr;

// ------------------------------------------------------------------------- Slot table

struct HookSlot {
    std::atomic<bool> in_use{false};
    std::string lib;     // e.g. "libnative.so"
    std::string symbol;  // e.g. "fopen"
    void *target = nullptr;
    void *backup = nullptr;
    std::string hook_id;
    bool log_args = true;
};

static constexpr int kMaxSlots = 64;
static std::array<HookSlot, kMaxSlots> g_slots;
static pthread_mutex_t g_slots_mu = PTHREAD_MUTEX_INITIALIZER;

// ------------------------------------------------------------------------- JNI side

static JavaVM *g_vm = nullptr;
static jclass  g_bridge_cls = nullptr;    // AmiNativeBridge
static jmethodID g_on_hit  = nullptr;     // onHit(int slot, long a, long b, long c, long d, long r)

static void post_hit(int slot, void *a, void *b, void *c, void *d, void *ret) {
    if (!g_vm || !g_bridge_cls || !g_on_hit) return;
    JNIEnv *env = nullptr;
    bool detach = false;
    if (g_vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK) {
        if (g_vm->AttachCurrentThread(&env, nullptr) != JNI_OK) return;
        detach = true;
    }
    env->CallStaticVoidMethod(
        g_bridge_cls, g_on_hit,
        static_cast<jint>(slot),
        reinterpret_cast<jlong>(a),
        reinterpret_cast<jlong>(b),
        reinterpret_cast<jlong>(c),
        reinterpret_cast<jlong>(d),
        reinterpret_cast<jlong>(ret));
    if (env->ExceptionCheck()) env->ExceptionClear();
    if (detach) g_vm->DetachCurrentThread();
}

// ------------------------------------------------------------------------- Slot trampolines

// Template trampoline. Each slot_N is a distinct function address so hook_func
// can tell them apart; the body is identical and uses slot_N's template index N
// to identify itself at runtime.

template <int N>
static void *slot_fn(void *a, void *b, void *c, void *d) {
    HookSlot &s = g_slots[N];
    if (!s.in_use.load() || !s.backup) {
        // Shouldn't happen: slot freed mid-call. Return zero to mimic a failed call.
        return nullptr;
    }
    using Fn = void *(*)(void *, void *, void *, void *);
    Fn real = reinterpret_cast<Fn>(s.backup);
    void *r = real(a, b, c, d);
    post_hit(N, a, b, c, d, r);
    return r;
}

#define SLOT(N) reinterpret_cast<void *>(&slot_fn<N>)
static void *g_slot_addrs[kMaxSlots] = {
    SLOT(0),  SLOT(1),  SLOT(2),  SLOT(3),  SLOT(4),  SLOT(5),  SLOT(6),  SLOT(7),
    SLOT(8),  SLOT(9),  SLOT(10), SLOT(11), SLOT(12), SLOT(13), SLOT(14), SLOT(15),
    SLOT(16), SLOT(17), SLOT(18), SLOT(19), SLOT(20), SLOT(21), SLOT(22), SLOT(23),
    SLOT(24), SLOT(25), SLOT(26), SLOT(27), SLOT(28), SLOT(29), SLOT(30), SLOT(31),
    SLOT(32), SLOT(33), SLOT(34), SLOT(35), SLOT(36), SLOT(37), SLOT(38), SLOT(39),
    SLOT(40), SLOT(41), SLOT(42), SLOT(43), SLOT(44), SLOT(45), SLOT(46), SLOT(47),
    SLOT(48), SLOT(49), SLOT(50), SLOT(51), SLOT(52), SLOT(53), SLOT(54), SLOT(55),
    SLOT(56), SLOT(57), SLOT(58), SLOT(59), SLOT(60), SLOT(61), SLOT(62), SLOT(63),
};
#undef SLOT

// ------------------------------------------------------------------------- Library handle cache

struct LibHandle { std::string name; void *handle; };
static std::vector<LibHandle> g_libs;
static pthread_mutex_t g_libs_mu = PTHREAD_MUTEX_INITIALIZER;

static void on_library_loaded(const char *name, void *handle) {
    if (!name || !handle) return;
    std::string sname(name);
    pthread_mutex_lock(&g_libs_mu);
    g_libs.push_back({sname, handle});
    pthread_mutex_unlock(&g_libs_mu);
}

static void *find_symbol(const std::string &libSuffix, const std::string &symbol, std::string &resolvedLib) {
    void *resolved = nullptr;
    pthread_mutex_lock(&g_libs_mu);
    for (const auto &lh : g_libs) {
        if (lh.name.size() >= libSuffix.size()
                && lh.name.compare(lh.name.size() - libSuffix.size(), libSuffix.size(), libSuffix) == 0) {
            void *s = dlsym(lh.handle, symbol.c_str());
            if (s) {
                resolved = s;
                resolvedLib = lh.name;
                break;
            }
        }
    }
    pthread_mutex_unlock(&g_libs_mu);
    if (!resolved) {
        // Fall back to global RTLD_DEFAULT (covers libc, libart loaded before us).
        void *s = dlsym(RTLD_DEFAULT, symbol.c_str());
        if (s) {
            resolved = s;
            resolvedLib = "RTLD_DEFAULT";
        }
    }
    return resolved;
}

// ------------------------------------------------------------------------- JNI entrypoints

// Initialize the cached Java class ref for the hit callback. Called once from
// AmiModule right after System.loadLibrary().
extern "C" JNIEXPORT void JNICALL
Java_io_github_reverserid_ami_module_NativeHookBridge_init(JNIEnv *env, jclass cls) {
    if (!g_bridge_cls) {
        g_bridge_cls = reinterpret_cast<jclass>(env->NewGlobalRef(cls));
        g_on_hit = env->GetStaticMethodID(cls, "onHit", "(IJJJJJ)V");
        if (!g_on_hit) {
            ALOGE("onHit method not found — disabling native hook callbacks");
            env->ExceptionClear();
        }
    }
}

// Install: target_lib (suffix, e.g. "libnative.so" or "libc.so"), symbol, hook_id, log_args.
// Returns slot index on success, -1 on failure (no free slot, symbol not found, hook fn null, already hooked).
extern "C" JNIEXPORT jint JNICALL
Java_io_github_reverserid_ami_module_NativeHookBridge_install(
        JNIEnv *env, jclass,
        jstring jLib, jstring jSymbol, jstring jHookId, jboolean jLogArgs) {
    if (!g_hook_func) { ALOGE("install: no hook_func registered"); return -1; }

    const char *libC = env->GetStringUTFChars(jLib, nullptr);
    const char *symC = env->GetStringUTFChars(jSymbol, nullptr);
    const char *hidC = env->GetStringUTFChars(jHookId, nullptr);
    std::string lib = libC ? libC : "";
    std::string sym = symC ? symC : "";
    std::string hid = hidC ? hidC : "";
    if (libC) env->ReleaseStringUTFChars(jLib, libC);
    if (symC) env->ReleaseStringUTFChars(jSymbol, symC);
    if (hidC) env->ReleaseStringUTFChars(jHookId, hidC);

    std::string resolvedLib;
    void *target = find_symbol(lib, sym, resolvedLib);
    if (!target) {
        ALOGE("install: symbol '%s' not found in lib suffix '%s'", sym.c_str(), lib.c_str());
        return -1;
    }

    pthread_mutex_lock(&g_slots_mu);
    // Skip if already hooked with same id.
    for (int i = 0; i < kMaxSlots; i++) {
        if (g_slots[i].in_use.load() && g_slots[i].hook_id == hid) {
            pthread_mutex_unlock(&g_slots_mu);
            return i;
        }
    }
    int slot = -1;
    for (int i = 0; i < kMaxSlots; i++) {
        bool exp = false;
        if (g_slots[i].in_use.compare_exchange_strong(exp, true)) {
            slot = i;
            break;
        }
    }
    pthread_mutex_unlock(&g_slots_mu);
    if (slot < 0) { ALOGE("install: no free slot"); return -1; }

    g_slots[slot].lib = resolvedLib;
    g_slots[slot].symbol = sym;
    g_slots[slot].target = target;
    g_slots[slot].hook_id = hid;
    g_slots[slot].log_args = (jLogArgs == JNI_TRUE);

    int rc = g_hook_func(target, g_slot_addrs[slot], &g_slots[slot].backup);
    if (rc != 0 || !g_slots[slot].backup) {
        ALOGE("install: hook_func failed rc=%d", rc);
        g_slots[slot].in_use.store(false);
        return -1;
    }

    ALOGI("install: slot %d -> %s!%s (%p)", slot, resolvedLib.c_str(), sym.c_str(), target);
    return slot;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_reverserid_ami_module_NativeHookBridge_uninstall(
        JNIEnv *env, jclass, jint slot) {
    if (slot < 0 || slot >= kMaxSlots) return JNI_FALSE;
    if (!g_slots[slot].in_use.load()) return JNI_FALSE;
    if (!g_unhook_func || !g_slots[slot].target) return JNI_FALSE;

    int rc = g_unhook_func(g_slots[slot].target);
    g_slots[slot].in_use.store(false);
    g_slots[slot].lib.clear();
    g_slots[slot].symbol.clear();
    g_slots[slot].target = nullptr;
    g_slots[slot].backup = nullptr;
    g_slots[slot].hook_id.clear();
    return rc == 0 ? JNI_TRUE : JNI_FALSE;
}

// Return JSON describing every active slot.
extern "C" JNIEXPORT jstring JNICALL
Java_io_github_reverserid_ami_module_NativeHookBridge_list(
        JNIEnv *env, jclass) {
    std::string out = "[";
    bool first = true;
    for (int i = 0; i < kMaxSlots; i++) {
        if (!g_slots[i].in_use.load()) continue;
        if (!first) out += ",";
        first = false;
        out += "{\"slot\":";
        out += std::to_string(i);
        out += ",\"lib\":\"";
        out += g_slots[i].lib;
        out += "\",\"symbol\":\"";
        out += g_slots[i].symbol;
        out += "\",\"hook_id\":\"";
        out += g_slots[i].hook_id;
        out += "\"}";
    }
    out += "]";
    return env->NewStringUTF(out.c_str());
}

// ------------------------------------------------------------------------- LSPosed entrypoint

extern "C" [[gnu::visibility("default")]] [[gnu::used]]
jint JNI_OnLoad(JavaVM *vm, void *) {
    g_vm = vm;
    return JNI_VERSION_1_6;
}

extern "C" [[gnu::visibility("default")]] [[gnu::used]]
NativeOnModuleLoaded native_init(const NativeAPIEntries *entries) {
    if (!entries) return nullptr;
    g_hook_func = entries->hook_func;
    g_unhook_func = entries->unhook_func;
    ALOGI("native_init: hook_func=%p unhook_func=%p", (void *)g_hook_func, (void *)g_unhook_func);
    return on_library_loaded;
}


// ------------------------------------------------------------------------- ELF symbol inspection

#include <elf.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#if __SIZEOF_POINTER__ == 8
  typedef Elf64_Ehdr Elf_Ehdr;
  typedef Elf64_Shdr Elf_Shdr;
  typedef Elf64_Sym  Elf_Sym;
  #define AMI_ELF_ST_TYPE ELF64_ST_TYPE
#else
  typedef Elf32_Ehdr Elf_Ehdr;
  typedef Elf32_Shdr Elf_Shdr;
  typedef Elf32_Sym  Elf_Sym;
  #define AMI_ELF_ST_TYPE ELF32_ST_TYPE
#endif

// Walk /proc/self/maps and extract every unique `.so` mapping.
// Returns JSON array of {path, start, end, perms}.
static std::string enum_loaded_libs() {
    FILE *fp = fopen("/proc/self/maps", "r");
    if (!fp) return "[]";
    std::string out = "[";
    bool first = true;
    std::vector<std::string> seen;
    char line[1024];
    while (fgets(line, sizeof(line), fp)) {
        // format: start-end perms offset dev inode [path]
        uintptr_t start = 0, end = 0;
        char perms[8] = {0};
        char path[512] = {0};
        int n = sscanf(line, "%zx-%zx %7s %*x %*x:%*x %*d %511[^\n]", &start, &end, perms, path);
        if (n < 4) continue;
        if (!path[0]) continue;
        std::string p(path);
        // Trim leading spaces
        size_t sp = p.find_first_not_of(' ');
        if (sp != std::string::npos) p = p.substr(sp);
        if (p.empty()) continue;
        if (p.size() < 4 || p.substr(p.size() - 3) != ".so") continue;
        if (std::find(seen.begin(), seen.end(), p) != seen.end()) continue;
        seen.push_back(p);
        if (!first) out += ",";
        first = false;
        out += "{\"path\":\"";
        out += p;
        out += "\",\"start\":\"0x";
        char tmp[32];
        snprintf(tmp, sizeof(tmp), "%zx", start);
        out += tmp;
        out += "\",\"end\":\"0x";
        snprintf(tmp, sizeof(tmp), "%zx", end);
        out += tmp;
        out += "\",\"perms\":\"";
        out += perms;
        out += "\"}";
    }
    fclose(fp);
    out += "]";
    return out;
}

// Parse a .so on disk, walk its .dynsym, return up to `limit` exported FUNC symbols
// whose name contains `needle` (case-sensitive; ELF is case-sensitive anyway).
// If needle is empty, returns everything up to limit.
static std::string enum_symbols(const std::string &path, const std::string &needle, int limit) {
    int fd = open(path.c_str(), O_RDONLY);
    if (fd < 0) {
        std::string err = "{\"error\":\"cannot open ";
        err += path;
        err += "\"}";
        return err;
    }
    struct stat st{};
    if (fstat(fd, &st) != 0) { close(fd); return "{\"error\":\"fstat failed\"}"; }
    size_t size = static_cast<size_t>(st.st_size);
    if (size < sizeof(Elf_Ehdr)) { close(fd); return "{\"error\":\"file too small\"}"; }

    void *map = mmap(nullptr, size, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (map == MAP_FAILED) { return "{\"error\":\"mmap failed\"}"; }

    std::string out = "{";
    auto cleanup = [&](const char *err) -> std::string {
        munmap(map, size);
        std::string e = "{\"error\":\"";
        e += err;
        e += "\"}";
        return e;
    };

    auto *ehdr = static_cast<Elf_Ehdr *>(map);
    if (memcmp(ehdr->e_ident, ELFMAG, SELFMAG) != 0) return cleanup("not an ELF");

    auto *shdrs = reinterpret_cast<Elf_Shdr *>(static_cast<char *>(map) + ehdr->e_shoff);
    if (ehdr->e_shstrndx >= ehdr->e_shnum) return cleanup("bad shstrndx");
    const char *shstrtab = static_cast<const char *>(map) + shdrs[ehdr->e_shstrndx].sh_offset;

    Elf_Shdr *dynsym = nullptr, *dynstr = nullptr;
    for (int i = 0; i < ehdr->e_shnum; i++) {
        const char *name = shstrtab + shdrs[i].sh_name;
        if (strcmp(name, ".dynsym") == 0) dynsym = &shdrs[i];
        else if (strcmp(name, ".dynstr") == 0) dynstr = &shdrs[i];
    }
    if (!dynsym || !dynstr) return cleanup("no .dynsym / .dynstr");

    auto *syms = reinterpret_cast<Elf_Sym *>(static_cast<char *>(map) + dynsym->sh_offset);
    const char *strtab = static_cast<const char *>(map) + dynstr->sh_offset;
    size_t nsyms = dynsym->sh_size / sizeof(Elf_Sym);

    std::string symsJson = "[";
    bool first = true;
    int emitted = 0, scanned = 0;
    std::string searchLower = needle;
    for (size_t i = 0; i < nsyms && emitted < limit; i++) {
        const Elf_Sym &sym = syms[i];
        if (AMI_ELF_ST_TYPE(sym.st_info) != STT_FUNC) continue;
        if (sym.st_name == 0) continue;
        const char *name = strtab + sym.st_name;
        if (!name || !*name) continue;
        scanned++;
        if (!needle.empty() && !strstr(name, needle.c_str())) continue;
        if (!first) symsJson += ",";
        first = false;
        symsJson += "{\"name\":\"";
        symsJson += name;
        symsJson += "\",\"addr\":\"0x";
        char tmp[32];
        snprintf(tmp, sizeof(tmp), "%llx", (unsigned long long) sym.st_value);
        symsJson += tmp;
        symsJson += "\",\"size\":";
        symsJson += std::to_string(sym.st_size);
        symsJson += "}";
        emitted++;
    }
    symsJson += "]";

    char scannedBuf[32];
    snprintf(scannedBuf, sizeof(scannedBuf), "%d", scanned);
    char emittedBuf[32];
    snprintf(emittedBuf, sizeof(emittedBuf), "%d", emitted);
    out += "\"path\":\"";
    out += path;
    out += "\",\"symbols_scanned\":";
    out += scannedBuf;
    out += ",\"hits_count\":";
    out += emittedBuf;
    out += ",\"truncated\":";
    out += (emitted >= limit ? "true" : "false");
    out += ",\"symbols\":";
    out += symsJson;
    out += "}";

    munmap(map, size);
    return out;
}

// Read up to `len` bytes at virtual address `addr` inside this process.
// Returns { bytes_hex, asString_utf8_or_null, readable }. On unreadable mem,
// returns { error }.
static std::string read_memory(uintptr_t addr, int len) {
    if (len <= 0 || len > 4096) return "{\"error\":\"len must be in 1..4096\"}";
    if (addr == 0) return "{\"error\":\"addr=0\"}";
    // Validate readability by stepping through /proc/self/maps ranges.
    FILE *fp = fopen("/proc/self/maps", "r");
    bool readable = false;
    if (fp) {
        char line[1024];
        while (fgets(line, sizeof(line), fp)) {
            uintptr_t s = 0, e = 0;
            char perms[8] = {0};
            if (sscanf(line, "%zx-%zx %7s", &s, &e, perms) >= 3) {
                if (addr >= s && addr + static_cast<size_t>(len) <= e && perms[0] == 'r') {
                    readable = true;
                    break;
                }
            }
        }
        fclose(fp);
    }
    if (!readable) return "{\"error\":\"addr not in any readable mapping\"}";

    const uint8_t *src = reinterpret_cast<const uint8_t *>(addr);
    std::string hex;
    hex.reserve(static_cast<size_t>(len) * 2);
    for (int i = 0; i < len; i++) {
        char buf[3];
        snprintf(buf, sizeof(buf), "%02x", src[i]);
        hex.append(buf, 2);
    }
    std::string asUtf8;
    bool asUtf8Ok = true;
    int zeroAt = -1;
    for (int i = 0; i < len; i++) {
        if (src[i] == 0) { zeroAt = i; break; }
    }
    if (zeroAt > 0) {
        asUtf8.assign(reinterpret_cast<const char *>(src), static_cast<size_t>(zeroAt));
        for (char c : asUtf8) {
            if (static_cast<unsigned char>(c) < 0x09) { asUtf8Ok = false; break; }
        }
    } else asUtf8Ok = false;

    std::string out = "{\"addr\":\"0x";
    char tmp[32];
    snprintf(tmp, sizeof(tmp), "%zx", addr);
    out += tmp;
    out += "\",\"len\":";
    out += std::to_string(len);
    out += ",\"hex\":\"";
    out += hex;
    out += "\",\"as_string\":";
    if (asUtf8Ok) {
        out += "\"";
        // Escape backslash and quote inside asUtf8
        for (char c : asUtf8) {
            if (c == '"') out += "\\\"";
            else if (c == '\\') out += "\\\\";
            else if (c == '\n') out += "\\n";
            else if (c == '\r') out += "\\r";
            else if (c == '\t') out += "\\t";
            else out += c;
        }
        out += "\"";
    } else {
        out += "null";
    }
    out += "}";
    return out;
}

// ------------------------------------------------------------------------- JNI: libs / symbols / read

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_reverserid_ami_module_NativeHookBridge_listLibs(
        JNIEnv *env, jclass) {
    std::string j = enum_loaded_libs();
    return env->NewStringUTF(j.c_str());
}

// Resolve libSuffix to the first matching lib path from /proc/self/maps, then
// walk its ELF dynsym and return symbols matching needle (up to limit).
extern "C" JNIEXPORT jstring JNICALL
Java_io_github_reverserid_ami_module_NativeHookBridge_listSymbols(
        JNIEnv *env, jclass, jstring jLibSuffix, jstring jNeedle, jint jLimit) {
    const char *libC = env->GetStringUTFChars(jLibSuffix, nullptr);
    const char *nedC = env->GetStringUTFChars(jNeedle, nullptr);
    std::string suffix = libC ? libC : "";
    std::string needle = nedC ? nedC : "";
    if (libC) env->ReleaseStringUTFChars(jLibSuffix, libC);
    if (nedC) env->ReleaseStringUTFChars(jNeedle, nedC);

    FILE *fp = fopen("/proc/self/maps", "r");
    std::string resolved;
    if (fp) {
        char line[1024];
        std::vector<std::string> seen;
        while (fgets(line, sizeof(line), fp)) {
            char path[512] = {0};
            if (sscanf(line, "%*zx-%*zx %*s %*x %*x:%*x %*d %511[^\n]", path) < 1) continue;
            if (!path[0]) continue;
            std::string p(path);
            size_t sp = p.find_first_not_of(' ');
            if (sp != std::string::npos) p = p.substr(sp);
            if (p.size() < suffix.size()) continue;
            if (p.compare(p.size() - suffix.size(), suffix.size(), suffix) == 0) {
                if (std::find(seen.begin(), seen.end(), p) == seen.end()) { seen.push_back(p); }
                resolved = p;
                break;
            }
        }
        fclose(fp);
    }
    if (resolved.empty()) {
        std::string err = "{\"error\":\"lib not found: ";
        err += suffix;
        err += "\"}";
        return env->NewStringUTF(err.c_str());
    }
    std::string out = enum_symbols(resolved, needle, jLimit > 0 ? jLimit : 1000);
    return env->NewStringUTF(out.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_reverserid_ami_module_NativeHookBridge_readMem(
        JNIEnv *env, jclass, jlong addr, jint len) {
    std::string out = read_memory(static_cast<uintptr_t>(addr), static_cast<int>(len));
    return env->NewStringUTF(out.c_str());
}
