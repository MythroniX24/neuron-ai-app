// Neuron-AI native inference bridge.
//
// The ONLY native surface Kotlin touches. Loads GGUF weights through
// llama.cpp's model-loading path (mmap) and runs greedy-decoded streaming
// text generation. No code from model files is ever executed — weights are
// data, loaded only as tensors.
//
// Built two ways (CMakeLists.txt):
//   NEURON_HAVE_LLAMA=1   full bridge against llama.cpp
//   NEURON_HAVE_LLAMA=0   stub: reports "engine unavailable" instead of
//                         breaking builds where llama.cpp could not be fetched
//   NEURON_HAVE_VULKAN    (1|0) — Vulkan GPU backend compiled in (milestone 5)

#include <jni.h>
#include <algorithm>
#include <atomic>
#include <cctype>
#include <cerrno>
#include <csignal>
#include <cstdint>
#include <cstring>
#include <deque>
#include <dirent.h>
#include <dlfcn.h>
#include <exception>
#include <fcntl.h>
#include <map>
#include <mutex>
#include <string>
#include <unistd.h>
#include <vector>

#ifdef __ANDROID__
#include <unwind.h>
#endif

#ifdef __ANDROID__
#include <android/log.h>
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "NeuronLlama", __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "NeuronLlama", __VA_ARGS__)
#else
#define LOGE(...) ((void)0)
#define LOGI(...) ((void)0)
#endif

// ---------------------------------------------------------------------------
// CRASH CAPTURE (native)
//
// A native crash kills the process before ANY Kotlin catch block can run: a
// driver segfault, a GGML_ASSERT, or a C++ exception escaping the JNI
// boundary (the runtime calls std::terminate, which aborts). The user's only
// symptom was "the app just closes when I load a model" — nothing to read,
// nothing to report.
//
// So the signal handler below writes ONE report file at the moment of the
// crash: the signal, the fault address, a raw backtrace, and the tail of
// llama.cpp's own log (which names the real cause). Kotlin reads that file on
// the next launch and shows it full-screen (see CrashRecorder).
//
// Everything here is async-signal-safe on purpose: open/write/close only, no
// locks, no allocation, and a log snapshot kept in a plain buffer.
// ---------------------------------------------------------------------------
namespace {

// Tail of the engine log, kept in a flat buffer so the handler can write it
// without taking a mutex that the crashing thread might still hold.
const size_t CRASH_SNAPSHOT_BYTES = 12000;
char g_crashSnapshot[CRASH_SNAPSHOT_BYTES];
volatile size_t g_crashSnapshotUsed = 0;

// Report path, filled by nativeInstallCrashHandler. The file is NOT held open:
// open() is async-signal-safe, so it happens inside the handler.
char g_crashPath[512] = {0};
bool g_crashHandlersInstalled = false;

// Last message from a C++ exception caught at a JNI boundary (see
// NEURON_JNI_TRY). Kotlin surfaces it through nativeLastError().
std::mutex g_errorMutex;
std::string g_lastNativeError;

void recordNativeError(const char *message) {
    std::lock_guard<std::mutex> lock(g_errorMutex);
    g_lastNativeError = message != nullptr ? message : "unknown native error";
}

// Appends one engine log line to the crash snapshot, keeping the newest half
// when the buffer fills — a crash report only needs the tail.
void crashSnapshotAppend(const std::string &line) {
    std::string text = line;
    text += '\n';
    size_t used = g_crashSnapshotUsed;
    if (used >= CRASH_SNAPSHOT_BYTES) {
        used = 0;
    }
    if (text.size() >= CRASH_SNAPSHOT_BYTES) {
        text = text.substr(text.size() - (CRASH_SNAPSHOT_BYTES / 2));
    }
    if (used + text.size() >= CRASH_SNAPSHOT_BYTES) {
        const size_t keep = CRASH_SNAPSHOT_BYTES / 2;
        if (used > keep) {
            std::memmove(g_crashSnapshot, g_crashSnapshot + (used - keep), keep);
            used = keep;
        } else {
            used = 0;
        }
    }
    if (used + text.size() < CRASH_SNAPSHOT_BYTES) {
        std::memcpy(g_crashSnapshot + used, text.data(), text.size());
        used += text.size();
        g_crashSnapshot[used] = '\0';
        g_crashSnapshotUsed = used;
    }
}

void crashWriteAll(int fd, const char *text) {
    if (fd < 0 || text == nullptr) {
        return;
    }
    size_t remaining = std::strlen(text);
    while (remaining > 0) {
        const ssize_t written = write(fd, text, remaining);
        if (written <= 0) {
            return;
        }
        text += written;
        remaining -= static_cast<size_t>(written);
    }
}

void crashWriteHex(int fd, unsigned long value) {
    static const char digits[] = "0123456789abcdef";
    char buf[2 + 16 + 1];
    int i = static_cast<int>(sizeof(buf)) - 1;
    buf[i] = '\0';
    if (value == 0) {
        buf[--i] = '0';
    }
    while (value != 0) {
        buf[--i] = digits[value & 0xf];
        value >>= 4;
    }
    buf[--i] = 'x';
    buf[--i] = '0';
    crashWriteAll(fd, &buf[i]);
}

const char *crashSignalName(int sig) {
    switch (sig) {
        case SIGSEGV: return "SIGSEGV - invalid memory access";
        case SIGABRT: return "SIGABRT - abort (a failed assertion, or an uncaught "
                            "native exception)";
        case SIGBUS:  return "SIGBUS - bad memory access (often a truncated mmap)";
        case SIGILL:  return "SIGILL - illegal instruction";
        case SIGFPE:  return "SIGFPE - arithmetic error";
        default:      return "unknown signal";
    }
}

#ifdef __ANDROID__
// Signature must be exactly _Unwind_Trace_Fn, i.e. _Unwind_Reason_Code
// returned, or the NDK's <unwind.h> has no matching _Unwind_Backtrace.
_Unwind_Reason_Code crashTraceStep(struct _Unwind_Context *ctx, void *arg) {
    const int fd = static_cast<int>(reinterpret_cast<intptr_t>(arg));
    const uintptr_t ip = _Unwind_GetIP(ctx);
    if (ip != 0) {
        crashWriteAll(fd, "  #");
        crashWriteHex(fd, static_cast<unsigned long>(ip));
        crashWriteAll(fd, "\n");
    }
    return _URC_NO_REASON; // keep unwinding
}

void crashWriteBacktrace(int fd) {
    crashWriteAll(fd, "native backtrace (raw addresses):\n");
    _Unwind_Backtrace(crashTraceStep, reinterpret_cast<void *>(static_cast<intptr_t>(fd)));
}
#else
void crashWriteBacktrace(int) {}
#endif

// The signals worth explaining, and the dispositions they had BEFORE us.
const int CRASH_SIGNALS[] = { SIGSEGV, SIGABRT, SIGBUS, SIGILL, SIGFPE };
const size_t CRASH_SIGNAL_COUNT = sizeof(CRASH_SIGNALS) / sizeof(CRASH_SIGNALS[0]);
struct sigaction g_previousAction[CRASH_SIGNAL_COUNT];

void crashSignalHandler(int sig, siginfo_t *info, void *ucontext) {
    int fd = -1;
    if (g_crashPath[0] != '\0') {
        fd = open(g_crashPath, O_WRONLY | O_CREAT | O_TRUNC, 0600);
    }
    if (fd >= 0) {
        crashWriteAll(fd, "=== NEURON CRASH REPORT ===\n");
        crashWriteAll(fd, "kind: native\n");
        crashWriteAll(fd, "signal: ");
        crashWriteAll(fd, crashSignalName(sig));
        crashWriteAll(fd, "\naddress: ");
        crashWriteHex(fd, info != nullptr
            ? static_cast<unsigned long>(reinterpret_cast<uintptr_t>(info->si_addr))
            : 0);
        crashWriteAll(fd, "\n\n");
        crashWriteBacktrace(fd);
        crashWriteAll(fd, "\nlast engine log lines before the crash:\n");
        crashWriteAll(fd, g_crashSnapshot);
        crashWriteAll(fd, "\n");
        close(fd);
    }

    // Never STEAL the signal: hand it to whoever had it before this handler.
    // ART uses SIGSEGV itself to turn an implicit null-check fault into a
    // NullPointerException, so swallowing it here would turn every Java NPE
    // into a process kill.
    const struct sigaction *previous = nullptr;
    for (size_t i = 0; i < CRASH_SIGNAL_COUNT; ++i) {
        if (CRASH_SIGNALS[i] == sig) {
            previous = &g_previousAction[i];
            break;
        }
    }
    if (previous != nullptr && (previous->sa_flags & SA_SIGINFO) != 0 &&
        previous->sa_sigaction != nullptr) {
        previous->sa_sigaction(sig, info, ucontext);
    } else if (previous != nullptr && previous->sa_handler != nullptr &&
               previous->sa_handler != SIG_DFL && previous->sa_handler != SIG_IGN) {
        previous->sa_handler(sig);
    } else {
        // Nothing (or the default) had it: die the normal way, so the platform
        // still records a real crash (tombstone, Play Console).
        signal(sig, SIG_DFL);
        raise(sig);
    }

    // ART uses SIGSEGV itself to turn an implicit null-check fault into a
    // NullPointerException. If it was a null-check fault (< 4096) and the handler
    // returned, it was resolved and not a crash, so the report can be cleaned up.
    // For non-null SIGSEGV or other fatal signals (SIGABRT, etc.), NEVER unlink.
    if (sig == SIGSEGV && info != nullptr && reinterpret_cast<uintptr_t>(info->si_addr) < 4096) {
        if (g_crashPath[0] != '\0') {
            unlink(g_crashPath);
        }
    } else {
        // Fatal native signal did not terminate in previous handler; die with default action.
        signal(sig, SIG_DFL);
        raise(sig);
    }
}

void installCrashHandlers() {
    if (g_crashHandlersInstalled) {
        return;
    }
    g_crashHandlersInstalled = true;
    struct sigaction action;
    std::memset(&action, 0, sizeof(action));
    action.sa_sigaction = crashSignalHandler;
    // SA_NODEFER so chaining/re-raising to the previous handler runs it
    // immediately instead of being held back until this one returns.
    action.sa_flags = SA_SIGINFO | SA_NODEFER;
    sigemptyset(&action.sa_mask);
    for (size_t i = 0; i < CRASH_SIGNAL_COUNT; ++i) {
        sigaction(CRASH_SIGNALS[i], &action, &g_previousAction[i]);
    }
}

// ---------------------------------------------------------------------------
// JNI exception guard.
//
// llama.cpp THROWS for several perfectly recoverable situations ("Unsupported
// device" from ggml-vulkan, a context it refuses to build, a bad_alloc). An
// exception that escapes a JNI function does not become a Java exception — the
// runtime calls std::terminate and the process aborts, which is exactly the
// "app closes while loading" crash. NEURON_JNI_TRY turns each of those into a
// normal failure the UI can show.
// ---------------------------------------------------------------------------
#define NEURON_JNI_TRY try {
#define NEURON_JNI_CATCH_RETURN(fallback) \
    } catch (const std::exception &e) { \
        recordNativeError(e.what()); \
        LOGE("native call threw: %s", e.what()); \
        return (fallback); \
    } catch (...) { \
        recordNativeError("unknown native error"); \
        LOGE("native call threw an unknown error"); \
        return (fallback); \
    }
#define NEURON_JNI_CATCH_VOID \
    } catch (const std::exception &e) { \
        recordNativeError(e.what()); \
        LOGE("native call threw: %s", e.what()); \
        return; \
    } catch (...) { \
        recordNativeError("unknown native error"); \
        LOGE("native call threw an unknown error"); \
        return; \
    }

}  // namespace

#if NEURON_HAVE_LLAMA
#include "llama.h"
#if NEURON_HAVE_MTMD
#include "mtmd.h"
#include "mtmd-helper.h"
#endif

namespace {

// Process-wide single-active-model state. The Kotlin loader enforces the
// same constraint; mirroring it natively means a leaked handle can never
// leave two large models resident.
std::mutex g_mutex;
bool g_backendsInitialized = false;
// Set by Kotlin when the user taps Stop. Checked once per generated token so
// a blocking native decode loop actually returns instead of running to
// maxTokens while the UI has already moved on.
std::atomic<bool> g_cancelGeneration{false};

// --- llama.cpp log capture ------------------------------------------------
//
// llama.cpp explains exactly WHY a load failed ("failed to allocate",
// "vkCreateBuffer: out of memory", "unknown model architecture") on its
// logger — and then returns nullptr. Throwing that explanation away is why
// the app could only ever say "Model file could not be loaded (corrupt or
// unsupported GGUF)" for every distinct cause. We keep the last lines in a
// ring buffer so the failure message (and the Settings debug console) can
// show the real reason.
#if NEURON_HAVE_LLAMA
std::mutex g_logMutex;
std::deque<std::string> g_logLines;
const size_t LOG_RING_CAPACITY = 400;
const size_t LOG_LINE_CAP = 400;

static std::string truncateValidUtf8(const std::string &s, size_t maxBytes) {
    std::string clipped = s;
    if (clipped.size() > maxBytes) {
        size_t end = maxBytes;
        while (end > 0 && (static_cast<unsigned char>(clipped[end]) & 0xC0) == 0x80) {
            --end;
        }
        clipped.resize(end);
    }
    // Strip invalid UTF-8 sequences so JNI NewStringUTF never aborts under CheckJNI.
    std::string out;
    out.reserve(clipped.size());
    size_t i = 0;
    while (i < clipped.size()) {
        unsigned char c = static_cast<unsigned char>(clipped[i]);
        if (c < 0x80) {
            if (c != 0) out.push_back(static_cast<char>(c));
            ++i;
        } else if ((c & 0xE0) == 0xC0 && i + 1 < clipped.size() &&
                   (static_cast<unsigned char>(clipped[i + 1]) & 0xC0) == 0x80 && c >= 0xC2) {
            out.append(clipped, i, 2);
            i += 2;
        } else if ((c & 0xF0) == 0xE0 && i + 2 < clipped.size() &&
                   (static_cast<unsigned char>(clipped[i + 1]) & 0xC0) == 0x80 &&
                   (static_cast<unsigned char>(clipped[i + 2]) & 0xC0) == 0x80) {
            out.append(clipped, i, 3);
            i += 3;
        } else if ((c & 0xF8) == 0xF0 && i + 3 < clipped.size() &&
                   (static_cast<unsigned char>(clipped[i + 1]) & 0xC0) == 0x80 &&
                   (static_cast<unsigned char>(clipped[i + 2]) & 0xC0) == 0x80 &&
                   (static_cast<unsigned char>(clipped[i + 3]) & 0xC0) == 0x80 && c <= 0xF4) {
            out.append(clipped, i, 4);
            i += 4;
        } else {
            out.push_back('?');
            ++i;
        }
    }
    return out;
}

void appendLogLine(const std::string &line) {
    std::lock_guard<std::mutex> lock(g_logMutex);
    if (g_logLines.size() >= LOG_RING_CAPACITY) {
        g_logLines.pop_front();
    }
    g_logLines.push_back(truncateValidUtf8(line, LOG_LINE_CAP));
}

// ggml levels: 0 none, 1 debug, 2 info, 3 warn, 4 error, 5 continuation.
void logCollector(enum ggml_log_level level, const char *text, void * /*user_data*/) {
    if (text == nullptr || *text == '\0') {
        return;
    }
    if (level == 0) {
        return; // GGML_LOG_LEVEL_NONE
    }
    std::string prefix;
    if (level >= 4) {
        prefix = "E ";
    } else if (level == 3) {
        prefix = "W ";
    }
    std::string line = prefix + text;
    // Strip the trailing newline llama.cpp appends.
    while (!line.empty() && (line.back() == '\n' || line.back() == '\r')) {
        line.pop_back();
    }
    appendLogLine(line);
    crashSnapshotAppend(line);
    // Keep logcat working exactly as before.
    if (level >= 4) {
        LOGE("%s", line.c_str());
    } else {
        LOGI("%s", line.c_str());
    }
}

// Installed at every entry point: llama_backend_free() resets the global
// logger, so a call_once guard would silently stop capturing after the first
// unload. Setting it again is a single store.
void installLogCollector() {
    llama_log_set(logCollector, nullptr);
}

void clearLogLines() {
    std::lock_guard<std::mutex> lock(g_logMutex);
    g_logLines.clear();
}

std::string logTail(size_t maxLines) {
    std::lock_guard<std::mutex> lock(g_logMutex);
    std::string out;
    size_t start = g_logLines.size() > maxLines ? g_logLines.size() - maxLines : 0;
    for (size_t i = start; i < g_logLines.size(); ++i) {
        out += g_logLines[i];
        out += "\n";
    }
    return out;
}

// The most useful lines for a user-facing error: the last few ERROR/WARN
// entries, which is where llama.cpp names the real cause.
std::string logErrors(size_t maxLines) {
    std::vector<std::string> picked;
    {
        std::lock_guard<std::mutex> lock(g_logMutex);
        for (auto it = g_logLines.rbegin(); it != g_logLines.rend() && picked.size() < maxLines; ++it) {
            if (it->size() >= 2 && it->compare(0, 2, "E ") == 0) {
                picked.push_back(*it);
            }
        }
    }
    std::string out;
    for (auto it = picked.rbegin(); it != picked.rend(); ++it) {
        out += *it;
        out += "\n";
    }
    return out;
}

// Bounded size for any message that crosses JNI into the UI.
const size_t MAX_ERROR_MESSAGE = 600;

std::string firstLine(const std::string &text) {
    size_t end = text.find('\n');
    std::string line = end == std::string::npos ? text : text.substr(0, end);
    while (!line.empty() && (line.back() == '\r' || line.back() == ' ')) {
        line.pop_back();
    }
    if (line.size() > 220) {
        line.resize(220);
    }
    // Drop our own "E " prefix — it is noise in a user-facing sentence.
    if (line.size() > 2 && line.compare(0, 2, "E ") == 0) {
        line = line.substr(2);
    }
    return line;
}

bool logLooksLikeMemoryPressure(const std::string &tail) {
    static const char *markers[] = {
        "out of memory", "failed to allocate", "cannot allocate", "failed to reserve",
        "vkCreateBuffer", "vkAllocateMemory", "vkMapMemory", "GGML_ASSERT",
        "insufficient memory", "bad_alloc", "Cannot find a backend", "no device supports"
    };
    std::string lower = tail;
    std::transform(lower.begin(), lower.end(), lower.begin(), [](unsigned char c) {
        return static_cast<char>(std::tolower(c));
    });
    for (const char *marker : markers) {
        if (lower.find(marker) != std::string::npos) {
            return true;
        }
    }
    return false;
}
#endif  // NEURON_HAVE_LLAMA
llama_model *g_model = nullptr;
llama_context *g_ctx = nullptr;
std::string g_loadedChatTemplate;
int g_loadedFtype = -1;
// Configured context window of the ACTIVE context (n_ctx).
uint32_t g_ctxSize = 0;
// Milestone 8: shadow copy of the tokens currently held in sequence 0 of the
// KV cache (prompt tokens + everything generated since). This is what makes
// prompt-prefix reuse possible: the next turn re-renders the same
// conversation, so most of it is already computed and only the new tail needs
// decoding. Verified against the real token list before reuse — Kotlin may
// only ever LOWER the reuse length, never invent it.
std::vector<llama_token> g_cachedTokens;
int g_cachedPos = 0;
#if NEURON_HAVE_MTMD
// Milestone 9: vision projector (mmproj). Only created when the user imported
// an mmproj file NEXT TO the model — a text-only GGUF never gets one, so the
// router can refuse images honestly instead of failing deep inside a decode.
mtmd_context *g_mctx = nullptr;
#endif

#if defined(__ANDROID__) && NEURON_HAVE_VULKAN
// Vulkan driver/loader presence — probed once, result cached. We dlopen
// WITHOUT loading any bundled copy: the NDK's libvulkan.so is a build-time
// stub and is never packaged, so the linker resolves the platform loader in
// /system, whose platform allocator the GPU drivers expect (bundling a
// loader copy instead can install a mismatched host allocator and crash —
// CWE-789; the official llama.cpp Android binding hit this on Android 15).
bool vulkanDriverPresent() {
    static const bool present = [] {
#if !defined(__x86_64__)
        void *handle = dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
        if (handle == nullptr) {
            LOGI("Vulkan: no platform loader (%s)", dlerror());
            return false;
        }
        // Deliberately NOT dlclose'd: the loader must stay resident for the
        // backend's device enumeration later in the process lifetime.
        return true;
#else
        return false; // emulator images: CPU-only
#endif
    }();
    return present;
}
#else
bool vulkanDriverPresent() { return false; }
#endif // __ANDROID__ && NEURON_HAVE_VULKAN

// Greedy (temperature 0) decode of the next token from the last logits.
llama_token sampleGreedy(llama_context *ctx, const llama_vocab *vocab) {
    const float *logits = llama_get_logits_ith(ctx, -1);
    const int vocabSize = llama_vocab_n_tokens(vocab);
    if (logits == nullptr || vocabSize <= 0) {
        return 0;
    }
    int best = 0;
    float bestVal = logits[0];
    for (int i = 1; i < vocabSize; ++i) {
        if (logits[i] > bestVal) {
            bestVal = logits[i];
            best = i;
        }
    }
    return static_cast<llama_token>(best);
}

void unloadLocked() {
#if NEURON_HAVE_MTMD
    // The projector borrows the text model's vocab/weights — it MUST go
    // before the model itself is freed.
    if (g_mctx != nullptr) {
        mtmd_free(g_mctx);
        g_mctx = nullptr;
    }
#endif
    if (g_ctx != nullptr) {
        llama_free(g_ctx);
        g_ctx = nullptr;
    }
    if (g_model != nullptr) {
        llama_model_free(g_model);
        g_model = nullptr;
    }
    g_loadedChatTemplate.clear();
    g_loadedFtype = -1;
    g_ctxSize = 0;
    g_cachedTokens.clear();
    g_cachedPos = 0;
}

// Decodes [tokens[from..n)) at absolute positions [from..n) in sequence 0.
// Returns llama_decode's code, or 1 when the batch can't be built.
int decodeRange(llama_context *ctx, const std::vector<llama_token> &tokens, int from) {
    const int n = static_cast<int>(tokens.size());
    const int count = n - from;
    if (count <= 0) {
        return 0;
    }
    llama_batch batch = llama_batch_init(count, 0, 1);
    if (batch.token == nullptr) {
        return 1;
    }
    // llama_batch_init() initialises n_tokens to 0, NOT to the allocation
    // size. Leaving it unset makes llama_decode reject every batch with
    // "invalid input batch" (-1) even though the token arrays are correct.
    batch.n_tokens = count;
    for (int i = 0; i < count; ++i) {
        batch.token[i] = tokens[from + i];
        batch.pos[i] = from + i;
        // n_seq_id/seq_id are PER-TOKEN arrays; the position itself lives in
        // batch.pos, so there is no separate per-sequence position to set.
        batch.n_seq_id[i] = 1;
        batch.seq_id[i][0] = 0;
        // Only the final position needs logits (greedy decode samples from it);
        // every entry is written because llama_batch_init leaves them unset.
        batch.logits[i] = (i == count - 1);
    }
    const int rc = llama_decode(ctx, batch);
    llama_batch_free(batch);
    return rc;
}

// Decodes a single token at an absolute position (the generation step).
int decodeToken(llama_context *ctx, llama_token token, int pos) {
    llama_batch batch = llama_batch_init(1, 0, 1);
    if (batch.token == nullptr) {
        return 1;
    }
    // Same trap as decodeRange(): llama_batch_init() leaves n_tokens at 0.
    batch.n_tokens = 1;
    batch.token[0] = token;
    batch.pos[0] = pos;
    batch.n_seq_id[0] = 1;
    batch.seq_id[0][0] = 0;
    batch.logits[0] = true;
    const int rc = llama_decode(ctx, batch);
    llama_batch_free(batch);
    return rc;
}

// Greedy generation from the logits already present in [ctx] at position
// Converts a valid UTF-8 byte sequence to a Java String using UTF-16 (NewString)
// so 4-byte emoji/CJK never abort CheckJNI's Modified-UTF-8 NewStringUTF.
static jstring utf8BytesToJString(JNIEnv *env, const char *bytes, size_t len) {
    std::vector<jchar> utf16;
    utf16.reserve(len);
    size_t i = 0;
    while (i < len) {
        const uint8_t b0 = static_cast<uint8_t>(bytes[i]);
        uint32_t cp = 0xFFFD;
        if (b0 < 0x80) {
            cp = b0;
            i += 1;
        } else if ((b0 & 0xE0) == 0xC0 && i + 1 < len) {
            const uint8_t b1 = static_cast<uint8_t>(bytes[i + 1]);
            if ((b1 & 0xC0) == 0x80) {
                cp = ((b0 & 0x1F) << 6) | (b1 & 0x3F);
                i += 2;
            } else {
                i += 1;
            }
        } else if ((b0 & 0xF0) == 0xE0 && i + 2 < len) {
            const uint8_t b1 = static_cast<uint8_t>(bytes[i + 1]);
            const uint8_t b2 = static_cast<uint8_t>(bytes[i + 2]);
            if ((b1 & 0xC0) == 0x80 && (b2 & 0xC0) == 0x80) {
                cp = ((b0 & 0x0F) << 12) | ((b1 & 0x3F) << 6) | (b2 & 0x3F);
                i += 3;
            } else {
                i += 1;
            }
        } else if ((b0 & 0xF8) == 0xF0 && i + 3 < len) {
            const uint8_t b1 = static_cast<uint8_t>(bytes[i + 1]);
            const uint8_t b2 = static_cast<uint8_t>(bytes[i + 2]);
            const uint8_t b3 = static_cast<uint8_t>(bytes[i + 3]);
            if ((b1 & 0xC0) == 0x80 && (b2 & 0xC0) == 0x80 && (b3 & 0xC0) == 0x80) {
                cp = ((b0 & 0x07) << 18) | ((b1 & 0x3F) << 12) |
                     ((b2 & 0x3F) << 6) | (b3 & 0x3F);
                i += 4;
            } else {
                i += 1;
            }
        } else {
            i += 1;
        }
        if (cp <= 0xFFFF) {
            utf16.push_back(static_cast<jchar>(cp));
        } else if (cp <= 0x10FFFF) {
            cp -= 0x10000;
            utf16.push_back(static_cast<jchar>(0xD800 + (cp >> 10)));
            utf16.push_back(static_cast<jchar>(0xDC00 + (cp & 0x3FF)));
        } else {
            utf16.push_back(0xFFFD);
        }
    }
    return env->NewString(utf16.data(), static_cast<jsize>(utf16.size()));
}

// Returns number of complete UTF-8 bytes at the prefix of [s] so split multi-byte
// BPE pieces wait for their continuation bytes before emission.
static size_t completeUtf8PrefixLen(const std::string &s) {
    if (s.empty()) return 0;
    size_t len = s.size();
    // Walk backward at most 3 bytes to see if we end inside a multi-byte sequence.
    size_t tail = 0;
    while (tail < len && tail < 3 &&
           (static_cast<uint8_t>(s[len - 1 - tail]) & 0xC0) == 0x80) {
        ++tail;
    }
    if (len - 1 - tail < len) {
        const size_t leadIdx = len - 1 - tail;
        const uint8_t lead = static_cast<uint8_t>(s[leadIdx]);
        size_t expected = 1;
        if ((lead & 0x80) == 0) expected = 1;
        else if ((lead & 0xE0) == 0xC0) expected = 2;
        else if ((lead & 0xF0) == 0xE0) expected = 3;
        else if ((lead & 0xF8) == 0xF0) expected = 4;
        if (tail + 1 < expected) {
            return leadIdx;
        }
    }
    return len;
}

// [startPos]. Shared by the text path and the vision path so both stream
// identically. Emits every piece through [onText]; returns tokens generated.
int generateLoop(JNIEnv *env, jobject jCallback, jmethodID onText, llama_context *ctx,
                 const llama_vocab *vocab, int startPos, int maxTokens) {
    const int nCtx = static_cast<int>(g_ctxSize);
    char pieceBuf[256];
    std::string pendingUtf8;
    int generated = 0;
    int pos = startPos;
    llama_token next = sampleGreedy(ctx, vocab);
    while (generated < maxTokens) {
        // Stop is cooperative: the UI sets this flag and the NEXT token ends
        // the loop. The generated text already streamed stays with the caller.
        if (g_cancelGeneration.load(std::memory_order_relaxed)) break;
        if (llama_vocab_is_eog(vocab, next)) break;

        int n = llama_token_to_piece(vocab, next, pieceBuf, sizeof(pieceBuf), 0, true);
        if (n < 0) {
            std::vector<char> bigBuf(static_cast<size_t>(-n));
            n = llama_token_to_piece(vocab, next, bigBuf.data(), static_cast<int>(bigBuf.size()), 0, true);
            if (n > 0) pendingUtf8.append(bigBuf.data(), static_cast<size_t>(n));
        } else if (n > 0) {
            pendingUtf8.append(pieceBuf, static_cast<size_t>(n));
        }
        if (!pendingUtf8.empty()) {
            const size_t emitLen = completeUtf8PrefixLen(pendingUtf8);
            if (emitLen > 0) {
                jstring piece = utf8BytesToJString(env, pendingUtf8.data(), emitLen);
                pendingUtf8.erase(0, emitLen);
                if (piece != nullptr) {
                    env->CallVoidMethod(jCallback, onText, piece);
                    env->DeleteLocalRef(piece);
                    if (env->ExceptionCheck()) {
                        env->ExceptionClear();
                        break;
                    }
                }
            }
        }
        ++generated;

        if (nCtx > 0 && pos >= nCtx) break; // context full — stop cleanly
        if (decodeToken(ctx, next, pos) != 0) break;
        // The generated token joins the shadow copy so the NEXT turn can
        // reuse it instead of recomputing the answer.
        g_cachedTokens.push_back(next);
        ++pos;
        next = sampleGreedy(ctx, vocab);
    }
    if (!pendingUtf8.empty()) {
        jstring tail = utf8BytesToJString(env, pendingUtf8.data(), pendingUtf8.size());
        if (tail != nullptr) {
            env->CallVoidMethod(jCallback, onText, tail);
            env->DeleteLocalRef(tail);
            if (env->ExceptionCheck()) env->ExceptionClear();
        }
    }
    g_cachedPos = pos;
    return generated;
}

// Resolves the streaming callback's method id; nullptr when unavailable.
jmethodID resolveTextCallback(JNIEnv *env, jobject jCallback) {
    if (jCallback == nullptr) return nullptr;
    jclass cbClass = env->GetObjectClass(jCallback);
    if (cbClass == nullptr) return nullptr;
    jmethodID method = env->GetMethodID(cbClass, "text", "(Ljava/lang/String;)V");
    env->DeleteLocalRef(cbClass);
    return method;
}

// A C++ exception escaping llama.cpp / ggml / ggml-vulkan is a FAILED LOAD,
// not a reason to abort the process. Reports through the same errOut channel
// every other failure uses and leaves the engine unloaded.
int loadThrew(JNIEnv *env, jobjectArray jErrOut, const char *why) {
    recordNativeError(why);
    std::string message = std::string("The inference engine could not load this model: ") +
                          (why != nullptr ? why : "unknown native error");
    if (message.size() > MAX_ERROR_MESSAGE) {
        message.resize(MAX_ERROR_MESSAGE);
    }
    if (jErrOut != nullptr && env != nullptr && env->GetArrayLength(jErrOut) > 0) {
        env->SetObjectArrayElement(jErrOut, 0, env->NewStringUTF(message.c_str()));
    }
    LOGE("load threw: %s", why != nullptr ? why : "?");
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        unloadLocked();
        llama_backend_free();
    }
    return -20;
}

} // namespace
#endif // NEURON_HAVE_LLAMA

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_neuron_ai_data_local_LocalEngineLoader_nativeIsAvailable(JNIEnv *, jobject) {
#if NEURON_HAVE_LLAMA
    return JNI_TRUE;
#else
    return JNI_FALSE;
#endif
}

// GPU acceleration usable in THIS build AND on THIS device (backend compiled
// in + a Vulkan loader/driver actually present).
JNIEXPORT jboolean JNICALL
Java_com_neuron_ai_data_local_LocalEngineLoader_nativeGpuAvailable(JNIEnv *, jobject) {
#if NEURON_HAVE_LLAMA && NEURON_HAVE_VULKAN
    return vulkanDriverPresent() ? JNI_TRUE : JNI_FALSE;
#else
    return JNI_FALSE;
#endif
}

JNIEXPORT jstring JNICALL
Java_com_neuron_ai_data_local_LocalEngineLoader_nativeVersion(JNIEnv *env, jobject) {
#if NEURON_HAVE_LLAMA
#if NEURON_HAVE_VULKAN
    return env->NewStringUTF("llama.cpp (bundled, Vulkan GPU enabled)");
#else
    return env->NewStringUTF("llama.cpp (bundled, CPU)");
#endif
#else
    return env->NewStringUTF("unavailable");
#endif
}

// Last lines llama.cpp logged (newest last). Backs the Settings debug
// console: when a load fails, THIS is where the actual reason is — the
// JNI failure code alone cannot tell "corrupt file" from "out of memory".
JNIEXPORT jstring JNICALL
Java_com_neuron_ai_data_local_LocalEngineLoader_nativeLogTail(JNIEnv *env, jobject, jint maxLines) {
#if NEURON_HAVE_LLAMA
    size_t lines = maxLines > 0 ? static_cast<size_t>(maxLines) : 200;
    if (lines > LOG_RING_CAPACITY) {
        lines = LOG_RING_CAPACITY;
    }
    return env->NewStringUTF(logTail(lines).c_str());
#else
    (void) maxLines;
    return env->NewStringUTF("llama.cpp is not compiled into this build.");
#endif
}

// Clears the captured log — the console's "Clear" button.
JNIEXPORT void JNICALL
Java_com_neuron_ai_data_local_LocalEngineLoader_nativeClearLog(JNIEnv *, jobject) {
#if NEURON_HAVE_LLAMA
    clearLogLines();
#endif
}

// One-time discovery of runtime backends (ggml's GGML_BACKEND_DL model):
// dlopen every libggml-{cpu,vulkan}-*.so found in [dir], scoring CPU variants
// and keeping only the best match. No-op once a backend is actually registered.
//
// "Actually" matters: ggml_backend_load_all_from_path() returns void and is
// perfectly happy to find NOTHING (wrong/missing directory, libs still inside
// the APK because they were never extracted). Marking the attempt as done
// anyway would leave ggml_backend_reg_count() == 0 for the rest of the
// process, and every later load would fail with the useless
// "no backends are loaded" hint. So success is measured by the registry.
size_t loadBackendsWithDiagnostics(const std::string &dir);
void probeGpuDevices();
void logGpuDeviceVerdicts();

JNIEXPORT void JNICALL
Java_com_neuron_ai_data_local_LocalEngineLoader_nativeInitBackends(
        JNIEnv *env, jobject, jstring jDir) {
#if NEURON_HAVE_LLAMA
    NEURON_JNI_TRY
    installLogCollector();
    const char *dir = env->GetStringUTFChars(jDir, nullptr);
    if (dir != nullptr) {
        const std::string path = dir;
        std::lock_guard<std::mutex> lock(g_mutex);
        if (!g_backendsInitialized) {
            // First ask ggml to do it the way llama.cpp intends...
            ggml_backend_load_all_from_path(dir);
            size_t regs = ggml_backend_reg_count();
            // ...then, if that found nothing, do it ourselves with the whole
            // story written to the console's log. ggml's loader is silent in
            // release builds (NDEBUG), so without this the only symptom a
            // user ever saw was the bare word "NONE".
            if (regs == 0) {
                regs = loadBackendsWithDiagnostics(path);
            }
            LOGI("Backends: %zu registry/registries loaded from %s (%zu devices)",
                 regs, path.c_str(), ggml_backend_dev_count());
            if (regs > 0) {
                g_backendsInitialized = true;
                // GPU devices are deliberately NOT probed here. Probing builds
                // a vk_device through the driver, and a driver that segfaults
                // while doing it used to take the whole app down even on a
                // CPU-only load. The verdict is collected the moment a load
                // actually asks for the GPU (see nativeLoad).
            } else {
                appendLogLine("no compute backend could be loaded from " + path +
                              " - inference is impossible on this install. The "
                              "native libraries must be extracted to disk at "
                              "install time (android:extractNativeLibs=true).");
            }
        }
        env->ReleaseStringUTFChars(jDir, dir);
    }
    NEURON_JNI_CATCH_VOID
#endif
}

// Human-readable list of the backends ggml actually registered, for the
// Settings debug console. This is the single most useful line when a load
// fails: it separates "no backends on disk" from "backends present but this
// model does not fit".
JNIEXPORT jstring JNICALL
Java_com_neuron_ai_data_local_LocalEngineLoader_nativeBackendSummary(JNIEnv *env, jobject) {
#if NEURON_HAVE_LLAMA
    std::lock_guard<std::mutex> lock(g_mutex);
    std::string out;
    const size_t regs = ggml_backend_reg_count();
    for (size_t i = 0; i < regs; ++i) {
        ggml_backend_reg_t reg = ggml_backend_reg_get(i);
        if (reg == nullptr) {
            continue;
        }
        if (!out.empty()) {
            out += "\n";
        }
        out += ggml_backend_reg_name(reg) != nullptr ? ggml_backend_reg_name(reg) : "?";
        out += ": ";
        const size_t devs = ggml_backend_reg_dev_count(reg);
        for (size_t d = 0; d < devs; ++d) {
            ggml_backend_dev_t dev = ggml_backend_reg_dev_get(reg, d);
            if (dev == nullptr) {
                continue;
            }
            if (d > 0) {
                out += " | ";
            }
            out += ggml_backend_dev_name(dev) != nullptr ? ggml_backend_dev_name(dev) : "?";
        }
    }
    if (out.empty()) {
        return env->NewStringUTF("NONE — no ggml backend was loaded (this is why loading fails)");
    }
    return env->NewStringUTF(out.c_str());
#else
    return env->NewStringUTF("unavailable");
#endif
}

// Loads (mmap) a GGUF model, replacing any previously loaded one — the
// single-active constraint lives HERE too, not only in Kotlin.
// Returns 0 on success, negative on failure with errOut[0] set to a
// human-readable reason.
// Loads ggml backend libraries from [dir] ourselves, accounting for every step.
//
// ggml's own loader (ggml_backend_load_best) is fine in a debug build and
// useless in a release one: NDEBUG makes it silent, and its "search path does
// not exist" / "failed to load" lines are DEBUG or gated on !silent. This
// reproduces its algorithm - one winner per backend family, the highest
// ggml_backend_score - and writes what happened into the log ring the debug
// console reads. Returns the number of backends registered.
size_t loadBackendsWithDiagnostics(const std::string &dir) {
    std::vector<std::string> candidates;
    DIR *handle = opendir(dir.c_str());
    if (handle == nullptr) {
        appendLogLine("backend scan: cannot open " + dir + ": " + std::strerror(errno));
        return 0;
    }
    while (struct dirent *entry = readdir(handle)) {
        const std::string name(entry->d_name);
        const std::string prefix = "libggml-";
        if (name.size() > prefix.size() + 3 &&
            name.compare(0, prefix.size(), prefix) == 0 &&
            name.compare(name.size() - 3, 3, ".so") == 0) {
            candidates.push_back(name);
        }
    }
    closedir(handle);
    std::sort(candidates.begin(), candidates.end());
    appendLogLine("backend scan: " + std::to_string(candidates.size()) +
                  " ggml backend .so file(s) in " + dir);

    // One winner per family: "libggml-cpu-android_armv8.6_1.so" is family
    // "cpu", "libggml-vulkan.so" is family "vulkan". Without this the CPU
    // variants would compete with Vulkan and only one of them would load.
    std::map<std::string, std::pair<int, std::string>> best;
    for (const std::string &name : candidates) {
        const std::string full = dir + "/" + name;
        void *lib = dlopen(full.c_str(), RTLD_NOW | RTLD_LOCAL);
        if (lib == nullptr) {
            const char *why = dlerror();
            appendLogLine("  " + name + " -> dlopen FAILED: " +
                          std::string(why != nullptr ? why : "unknown error"));
            continue;
        }
        using score_fn_t = int (*)();
        auto scoreFn = (score_fn_t) dlsym(lib, "ggml_backend_score");
        const int score = scoreFn != nullptr ? scoreFn() : 1;
        dlclose(lib);
        if (scoreFn != nullptr && score == 0) {
            appendLogLine("  " + name + " -> reports score 0, not usable here");
            continue;
        }
        // "libggml-" is 8 chars; extract family up to the next '-' or '.'
        std::string family = "unknown";
        if (name.size() > 8) {
            const size_t sep = name.find_first_of("-.", 8);
            family = (sep != std::string::npos) ? name.substr(8, sep - 8) : name.substr(8);
        }
        auto it = best.find(family);
        if (it == best.end() || score > it->second.first) {
            best[family] = {score, full};
        }
        appendLogLine("  " + name + " -> loaded, family=" + family +
                      ", score=" + std::to_string(score));
    }

    size_t registered = 0;
    for (const auto &entry : best) {
        void *lib = dlopen(entry.second.second.c_str(), RTLD_NOW | RTLD_LOCAL);
        if (lib == nullptr) continue;
        using init_fn_t = void *(*)();
        auto initFn = (init_fn_t) dlsym(lib, "ggml_backend_init");
        if (initFn == nullptr) {
            appendLogLine("  " + entry.second.second +
                          " -> FAILED: no ggml_backend_init symbol");
            continue;
        }
        initFn();
        registered++;
        appendLogLine("  registered backend '" + entry.first + "' from " +
                      entry.second.second);
    }
    if (registered == 0 && !candidates.empty()) {
        appendLogLine("backend scan: found the .so files but registered none - "
                      "the libraries are present but unloadable");
    }
    return registered;
}

// --- GPU device probing ----------------------------------------------------
//
// A device that ggml enumerates is NOT a device llama.cpp can use. The Vulkan
// backend answers ggml_backend_vk_reg_get_device() straight from
// vkGetPhysicalDeviceProperties - name, description, free memory - without ever
// building a vk_device (vk.cpp: ggml_backend_vk_reg_get_device). The first call
// that actually needs one is two steps later, inside tensor loading:
// llama_model_base::load_tensors() -> make_cpu_buft_list() ->
// ggml_backend_dev_buffer_type() -> ggml_backend_vk_buffer_type() ->
// ggml_vk_get_device() (src/llama-model.cpp:1543, vk.cpp:13051).
//
// Drivers without VK_KHR_16bit_storage throw std::runtime_error("Unsupported
// device") from inside ggml_vk_get_device() (vk.cpp:4641) - PowerVR BXM is one
// of them - and llama_model_load() catches it and reports
// "error loading model: Unsupported device", which reads exactly like a
// corrupt GGUF. Worse, ggml_vk_get_device() stores the vk_device it is building
// in vk_instance.devices[idx] BEFORE the feature checks, so a device that threw
// is left behind half-built and the next caller would get it back without an
// exception at all.
//
// So: build every GPU device once, here, inside a try/catch, and remember the
// verdict. Never probe a rejected device again - see the cache comment below.
// gpuDeviceKey() -> (usable, why), where why is the driver's own words.
std::map<std::string, std::pair<bool, std::string>> g_gpuDeviceVerdict;
bool g_gpuDevicesProbed = false;

// Stable identity for a device across calls. ggml hands out the same
// ggml_backend_dev_t for a device for the lifetime of the process, but the
// name alone would collide across backends, so pair it with the description.
std::string gpuDeviceKey(ggml_backend_dev_t dev) {
    const char *name = ggml_backend_dev_name(dev);
    const char *desc = ggml_backend_dev_description(dev);
    return std::string(name != nullptr ? name : "?") + " (" +
           (desc != nullptr ? desc : "?") + ")";
}

bool isGpuDevice(ggml_backend_dev_t dev) {
    const enum ggml_backend_dev_type type = ggml_backend_dev_type(dev);
    return type == GGML_BACKEND_DEVICE_TYPE_GPU || type == GGML_BACKEND_DEVICE_TYPE_IGPU;
}

// Caller must hold g_mutex. Deliberately one-shot: the second probe of a
// device that already threw would return ggml-vulkan's half-built vk_device
// instead of throwing, which is how a clean error becomes a segfault.
void probeGpuDevices() {
    if (g_gpuDevicesProbed) {
        return;
    }
    g_gpuDevicesProbed = true;
    const size_t count = ggml_backend_dev_count();
    for (size_t i = 0; i < count; ++i) {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        if (dev == nullptr || !isGpuDevice(dev)) {
            continue;
        }
        const std::string key = gpuDeviceKey(dev);
        bool usable = false;
        std::string why;
        try {
            ggml_backend_t probe = ggml_backend_dev_init(dev, nullptr);
            usable = probe != nullptr;
            if (probe != nullptr) {
                // llama.cpp will build its own backend later; holding ours
                // would double the device-side memory for nothing.
                ggml_backend_free(probe);
                why = "ready";
            } else {
                why = "the backend reported no device";
            }
        } catch (const std::exception &e) {
            why = e.what();
        } catch (...) {
            why = "unknown driver error";
        }
        g_gpuDeviceVerdict[key] = {usable, why};
    }
    logGpuDeviceVerdicts();
}

// The verdict is re-printed every call on purpose: nativeLoad clears the log
// ring before it starts, and "this GPU is being skipped" is exactly what
// someone reading the debug console after a failed load needs to see.
void logGpuDeviceVerdicts() {
    for (const auto &entry : g_gpuDeviceVerdict) {
        appendLogLine("gpu device " + entry.first + ": " +
                      (entry.second.first
                          ? "ready"
                          : "UNUSABLE (" + entry.second.second +
                            ") - excluded, llama.cpp cannot load any model with it"));
    }
}

// The device list handed to llama_model_load_from_file. CPU devices are
// deliberately absent: llama.cpp always resolves the CPU backend itself
// (ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU)).
bool usableGpuDevices(std::vector<ggml_backend_dev_t> & out) {
    out.clear();
    const size_t count = ggml_backend_dev_count();
    for (size_t i = 0; i < count; ++i) {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        if (dev == nullptr || !isGpuDevice(dev)) {
            continue;
        }
        auto it = g_gpuDeviceVerdict.find(gpuDeviceKey(dev));
        if (it != g_gpuDeviceVerdict.end() && it->second.first) {
            out.push_back(dev);
        }
    }
    return !out.empty();
}

// llama.cpp reads mparams.devices during the load, so the array has to
// outlive llama_model_load_from_file(). Same lifetime discipline as the
// single-active model it is built for.
std::vector<ggml_backend_dev_t> g_selectedDevices;

// true when llama.cpp's own ERROR lines blame the GPU device rather than the
// model file. Deliberately fed logErrors(), not logTail(): our probe verdict
// lines mention the driver too, and matching those would mislabel an
// unrelated failure on a device we already decided to run on the CPU.
bool logLooksLikeGpuDeviceFailure(const std::string &errors) {
    return errors.find("Unsupported device") != std::string::npos ||
           errors.find("unsupported device") != std::string::npos ||
           errors.find("does not support 16-bit storage") != std::string::npos;
}

JNIEXPORT jint JNICALL
Java_com_neuron_ai_data_local_LocalEngineLoader_nativeLoad(
        JNIEnv *env, jobject, jstring jPath, jint contextTokens,
        jint threads, jboolean useGpu, jstring jMmprojPath, jobjectArray jErrOut) {
#if NEURON_HAVE_LLAMA
    NEURON_JNI_TRY
    std::lock_guard<std::mutex> lock(g_mutex);
    // Fail loudly and specifically when ggml has no backend at all. Left
    // unhandled, llama_model_load_from_file() reports the same
    // "no backends are loaded" line for every model, which reads like a
    // corrupt GGUF and sends people hunting in the wrong place.
    if (ggml_backend_reg_count() == 0) {
        // Quote the backend scan. "NONE" on its own sent people looking at
        // the model file, which is never the cause when no backend exists.
        const std::string why = logTail(4);
        std::string message =
            "No compute backend is loaded - an installation problem, not a "
            "model problem.";
        if (!why.empty()) message += "\n" + why;
        if (jErrOut != nullptr && env->GetArrayLength(jErrOut) > 0) {
            env->SetObjectArrayElement(jErrOut, 0, env->NewStringUTF(message.c_str()));
        }
        return -8;
    }
    if (!g_backendsInitialized) {
        if (jErrOut != nullptr && env->GetArrayLength(jErrOut) > 0) {
            env->SetObjectArrayElement(jErrOut, 0,
                env->NewStringUTF("Backends were not initialized"));
        }
        return -7;
    }
    const char *path = env->GetStringUTFChars(jPath, nullptr);
    std::string modelPath = path != nullptr ? path : "";
    if (path != nullptr) env->ReleaseStringUTFChars(jPath, path);
    std::string mmprojPath;
    if (jMmprojPath != nullptr) {
        const char *mm = env->GetStringUTFChars(jMmprojPath, nullptr);
        mmprojPath = mm != nullptr ? mm : "";
        if (mm != nullptr) env->ReleaseStringUTFChars(jMmprojPath, mm);
    }


    auto fail = [&](jint code, const char *message) {
        if (jErrOut != nullptr && env->GetArrayLength(jErrOut) > 0) {
            env->SetObjectArrayElement(jErrOut, 0, env->NewStringUTF(message));
        }
        LOGE("load failed (%d): %s", (int) code, message);
        unloadLocked();
        llama_backend_free();
        return code;
    };

    if (g_model != nullptr) {
        return 0; // already loaded; Kotlin calls unload first to switch
    }

    installLogCollector();
    clearLogLines();
    llama_backend_init();

    bool gpu = useGpu == JNI_TRUE;
    if (gpu) {
        // Probing a GPU device builds a vk_device THROUGH THE DRIVER, and a
        // driver that segfaults while doing it takes the whole process down —
        // which is why this used to crash even loads that never wanted the
        // GPU. Gated on the request now: a CPU load never touches the driver,
        // and the verdict is still printed before the attempt that needs it.
        probeGpuDevices();
        logGpuDeviceVerdicts();
    }
    if (gpu && !vulkanDriverPresent()) {
        return fail(-6, "No Vulkan GPU driver is available on this device");
    }
    std::vector<ggml_backend_dev_t> gpuDevices;
    if (gpu && !usableGpuDevices(gpuDevices)) {
        // Better a working CPU model than an error the user cannot act on.
        appendLogLine("GPU offload was requested but every GPU device was "
                      "rejected during probing - loading this model on the CPU");
        gpu = false;
    }
    // Always explicit, never null. With mparams.devices == null llama.cpp
    // scans the entire backend registry (llama_prepare_model_devices) and
    // builds a buffer type for EVERY device it finds - including with
    // n_gpu_layers == 0, because load_tensors() runs make_cpu_buft_list() over
    // the device list before it ever looks at n_gpu_layers. So an unusable
    // GPU device stays in the load even on the CPU-only path, and takes the
    // whole model down with it. An empty (NULL-terminated) list is how
    // "CPU only" is expressed; llama.cpp always resolves the CPU backend
    // itself.
    g_selectedDevices = gpuDevices;
    g_selectedDevices.push_back(nullptr);

    llama_model_params mparams = llama_model_default_params();
    mparams.devices = g_selectedDevices.data();
    // 999 = offload every layer that fits; llama.cpp falls back to CPU for
    // whatever the GPU cannot hold, so partial offload just works.
    mparams.n_gpu_layers = gpu ? 999 : 0;
    // AUTO (the llama.cpp default) is deliberate: it probes whether the
    // device really supports mmap and falls back to a plain read on devices
    // that do not. Forcing MMAP makes those devices fail the load outright.
    // mlock stays off so the OS can reclaim under memory pressure.
    mparams.load_mode = LLAMA_LOAD_MODE_AUTO;

    llama_model *model = llama_model_load_from_file(modelPath.c_str(), mparams);
    if (model == nullptr) {
        // llama.cpp logged the real cause; quote it instead of guessing.
        std::string why = logErrors(6);
        std::string tail = logTail(12);
        std::string message = "Model file could not be loaded (corrupt or unsupported GGUF)";
        if (logLooksLikeGpuDeviceFailure(why)) {
            // The Vulkan device answered llama.cpp with an exception during
            // tensor loading. Say so instead of blaming the file, quote the
            // driver line that caused it, and say the fix: this exact model
            // runs on the CPU.
            message = "The GPU driver refused this load - the model file is fine."
                      " Turn GPU off in Settings to run it on the CPU.";
            const std::string reason = firstLine(why);
            if (!reason.empty()) message += "\n" + reason;
        } else if (logLooksLikeMemoryPressure(tail)) {
            message += " — not enough memory for this model"
                        " (try a smaller quantization, or turn GPU off in Settings)";
        } else if (!why.empty()) {
            message += " — " + firstLine(why);
        }
        // Keep the whole thing bounded: this string travels through JNI into
        // a UI state field and gets copy-pasted into bug reports.
        if (message.size() > MAX_ERROR_MESSAGE) {
            message.resize(MAX_ERROR_MESSAGE);
        }
        return fail(-1, message.c_str());
    }

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = static_cast<uint32_t>(contextTokens > 0 ? contextTokens : 2048);
    cparams.n_threads = threads > 0 ? threads : 4;
    cparams.n_threads_batch = cparams.n_threads;
    // Milestone 8: quantized KV cache (Q8_0) on EVERY path, not just GPU.
    // Halves KV memory traffic for ~0.1 bit of quality difference, which
    // means more layers stay resident on the GPU and a longer chat fits.
    cparams.type_k = GGML_TYPE_Q8_0;
    cparams.type_v = GGML_TYPE_Q8_0;
    // A QUANTIZED V cache REQUIRES flash attention: llama-context.cpp aborts
    // the context creation outright when type_v is quantized while FA is off,
    // so leaving this DISABLED on the CPU path made every CPU-only load of a
    // Q8_0-KV model fail with a bare nullptr and no useful message. FA also
    // halves KV memory traffic, so it is the right choice on both devices.
    cparams.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_ENABLED;
    // 512 matches llama.cpp's own Android binding (examples/llama.android).
    // The library default of 2048 sizes the compute buffers for a 2048-token
    // prompt, which is several MB of VRAM/RAM a phone cannot spare.
    // The prompt can be up to n_ctx tokens after the trimmer cut it; the decode
    // batch must be able to hold the whole prompt rather than being clipped to the
    // old 512 which is what produced the stalled "exceeded the context window"
    // behavior on TinyLlama.  n_batch = n_ctx lets the engine reserve for the full
    // KV cache window, and n_ubatch = n_ctx keeps the attention path a single batch
    // with no sub-batch splitting, matching the official llama.cpp Android binding.
    // On this 512-kernel device the difference is between a prompt that stalls and
    // one that runs.
    cparams.n_batch = static_cast<uint32_t>(cparams.n_ctx);
    cparams.n_ubatch = static_cast<uint32_t>(cparams.n_ctx);

    llama_context *ctx = llama_init_from_model(model, cparams);
    if (ctx == nullptr) {
        // llama.cpp logged the real reason; quote it instead of guessing.
        const std::string why = firstLine(logErrors(6));
        std::string message = gpu
            ? "Not enough memory to run this model (GPU offload was requested)"
            : "Not enough memory to run this model on this device";
        if (!why.empty()) message += " — " + why;
        llama_model_free(model);
        return fail(-2, message.c_str());
    }

    g_model = model;
    g_ctx = ctx;
    // llama_n_ctx(), NOT cparams.n_ctx: llama.cpp is free to adjust the
    // requested window while building the context, and every later decision
    // (the trim budget, the "prompt too long" check) has to agree with what
    // the engine ACTUALLY holds or a full prompt is decoded into a smaller
    // cache and fails with a misleading "context window" error.
    g_ctxSize = llama_n_ctx(ctx);
    g_cachedTokens.clear();
    g_cachedPos = 0;

#if NEURON_HAVE_MTMD
    // Milestone 9: attach the vision projector when the caller found one
    // beside the model. A failure here is reported instead of silently
    // degrading to a text-only context.
    if (!mmprojPath.empty()) {
        mtmd_context_params mparams_mtmd = mtmd_context_params_default();
        mparams_mtmd.use_gpu = gpu;
        mparams_mtmd.n_threads = cparams.n_threads;
        mparams_mtmd.print_timings = false;
        mparams_mtmd.warmup = false;
        mparams_mtmd.flash_attn_type = cparams.flash_attn_type;
        // Must match LocalEngineLoader.MEDIA_MARKER on the Kotlin side. mtmd
        // defaults to "<__media__>"; if the prompt we build does not contain
        // the exact marker mtmd expects, mtmd_tokenize() counts zero media
        // markers against one bitmap and rejects every image as a mismatch.
        mparams_mtmd.media_marker = "<|image|>";
        g_mctx = mtmd_init_from_file(mmprojPath.c_str(), model, mparams_mtmd);
        if (g_mctx == nullptr) {
            return fail(-9, "Vision projector (mmproj) could not be loaded for this model");
        }
        if (!mtmd_support_vision(g_mctx)) {
            mtmd_free(g_mctx);
            g_mctx = nullptr;
            return fail(-9, "That projector file does not support image input");
        }
        LOGI("vision projector attached: %s", mmprojPath.c_str());
    }
#endif
    const char *tmpl = llama_model_chat_template(model, nullptr);
    g_loadedChatTemplate = tmpl != nullptr ? std::string(tmpl) : std::string();
    g_loadedFtype = llama_model_ftype(model);
    LOGI("loaded '%s' (gpu=%d, ctx=%d, threads=%d)",
         modelPath.c_str(), gpu ? 1 : 0, (int) cparams.n_ctx, (int) cparams.n_threads);
    return 0;
    } catch (const std::exception &e) {
        return loadThrew(env, jErrOut, e.what());
    } catch (...) {
        return loadThrew(env, jErrOut, "unknown native error");
    }
#else
    (void)jPath; (void)contextTokens; (void)threads; (void)useGpu; (void)jMmprojPath;
    if (jErrOut != nullptr && env->GetArrayLength(jErrOut) > 0) {
        env->SetObjectArrayElement(jErrOut, 0,
            env->NewStringUTF("Native inference engine was not built into this APK"));
    }
    return -100;
#endif
}

JNIEXPORT jboolean JNICALL
Java_com_neuron_ai_data_local_LocalEngineLoader_nativeUnload(JNIEnv *, jobject) {
#if NEURON_HAVE_LLAMA
    NEURON_JNI_TRY
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_ctx != nullptr || g_model != nullptr) {
        unloadLocked();
        llama_backend_free();
    }
    return JNI_TRUE;
    NEURON_JNI_CATCH_RETURN(JNI_TRUE)
#else
    return JNI_TRUE;
#endif
}

// Chat template embedded in the loaded model's GGUF metadata ("" when none).
JNIEXPORT jstring JNICALL
Java_com_neuron_ai_data_local_LocalEngineLoader_nativeChatTemplate(JNIEnv *env, jobject) {
#if NEURON_HAVE_LLAMA
    NEURON_JNI_TRY
    std::lock_guard<std::mutex> lock(g_mutex);
    return env->NewStringUTF(g_loadedChatTemplate.c_str());
    NEURON_JNI_CATCH_RETURN(nullptr)
#else
    return env->NewStringUTF("");
#endif
}

// Renders [roles]/[contents] through the MODEL'S OWN Jinja chat template
// (llama.cpp's llama_chat_apply_template) instead of a hard-coded one.
//
// This is the difference between a working assistant and a babbling one:
// a Llama-3 / Mistral / Qwen GGUF was fine-tuned on its own control tokens
// and produces garbage when fed ChatML it was never trained on.
//
// Returns null — never an error string — when there is no model, the GGUF
// carries no template, or the template is one llama.cpp's built-in renderer
// does not recognize (it returns -1). The Kotlin side then falls back to its
// own ChatML renderer, which is what llama.cpp's common_chat_templates does
// too. Roles must already be one of "system"/"user"/"assistant".
JNIEXPORT jstring JNICALL
Java_com_neuron_ai_data_local_LocalEngineLoader_nativeApplyChatTemplate(
        JNIEnv *env, jobject, jobjectArray jRoles, jobjectArray jContents,
        jboolean jAddAssistant) {
#if NEURON_HAVE_LLAMA
    NEURON_JNI_TRY
    if (jRoles == nullptr || jContents == nullptr) return nullptr;
    const jsize n = env->GetArrayLength(jRoles);
    if (n <= 0 || env->GetArrayLength(jContents) != n) return nullptr;

    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_model == nullptr || g_loadedChatTemplate.empty()) return nullptr;

    std::vector<std::string> roles;
    std::vector<std::string> contents;
    roles.reserve(static_cast<size_t>(n));
    contents.reserve(static_cast<size_t>(n));
    size_t totalChars = 0;
    for (jsize i = 0; i < n; ++i) {
        jstring jr = (jstring) env->GetObjectArrayElement(jRoles, i);
        jstring jc = (jstring) env->GetObjectArrayElement(jContents, i);
        if (jr == nullptr || jc == nullptr) {
            env->DeleteLocalRef(jr);
            env->DeleteLocalRef(jc);
            return nullptr;
        }
        const char *rChars = env->GetStringUTFChars(jr, nullptr);
        const char *cChars = env->GetStringUTFChars(jc, nullptr);
        roles.emplace_back(rChars != nullptr ? rChars : "");
        contents.emplace_back(cChars != nullptr ? cChars : "");
        totalChars += roles.back().size() + contents.back().size();
        if (rChars != nullptr) env->ReleaseStringUTFChars(jr, rChars);
        if (cChars != nullptr) env->ReleaseStringUTFChars(jc, cChars);
        env->DeleteLocalRef(jr);
        env->DeleteLocalRef(jc);
    }

    std::vector<llama_chat_message> chat;
    chat.reserve(static_cast<size_t>(n));
    for (size_t i = 0; i < roles.size(); ++i) {
        chat.push_back(llama_chat_message{roles[i].c_str(), contents[i].c_str()});
    }

    // The renderer may need more room than the recommended 2x estimate (Jinja
    // defaults, date injection, repeated system prompts), so grow and retry.
    size_t capacity = 2 * totalChars + 1024;
    std::string out;
    for (int attempt = 0; attempt < 4; ++attempt) {
        std::vector<char> buf(capacity + 1, '\0');
        int32_t written = -1;
        try {
            written = llama_chat_apply_template(
                g_loadedChatTemplate.c_str(), chat.data(), chat.size(),
                jAddAssistant == JNI_TRUE, buf.data(),
                static_cast<int32_t>(buf.size()));
        } catch (const std::exception &e) {
            LOGE("chat template failed: %s", e.what());
            return nullptr;
        }
        if (written < 0) {
            LOGE("chat template unrecognized (code %d); falling back", (int) written);
            return nullptr;
        }
        out.assign(buf.data(), strnlen(buf.data(), buf.size()));
        if (static_cast<size_t>(written) < capacity) return env->NewStringUTF(out.c_str());
        capacity *= 2;
    }
    return env->NewStringUTF(out.c_str());
    NEURON_JNI_CATCH_RETURN(nullptr)
#else
    (void)jRoles; (void)jContents; (void)jAddAssistant;
    return nullptr;
#endif
}

// Tokenizes a chat-template-rendered prompt into ids. The Kotlin side owns
// the prefix bookkeeping (pure, unit-tested), so tokenization happens ONCE
// here and the ids go straight back for the prefix comparison.
JNIEXPORT jintArray JNICALL
Java_com_neuron_ai_data_local_LocalEngineLoader_nativeTokenize(
        JNIEnv *env, jobject, jstring jPrompt) {
#if NEURON_HAVE_LLAMA
    NEURON_JNI_TRY
    if (jPrompt == nullptr) return env->NewIntArray(0);
    const char *promptChars = env->GetStringUTFChars(jPrompt, nullptr);
    std::string prompt = promptChars != nullptr ? promptChars : "";
    if (promptChars != nullptr) env->ReleaseStringUTFChars(jPrompt, promptChars);

    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_model == nullptr) return env->NewIntArray(0);
    const llama_vocab *vocab = llama_model_get_vocab(g_model);

    // First call with a null buffer returns the required size (negative).
    const int needed = llama_tokenize(vocab, prompt.c_str(),
                                      static_cast<int32_t>(prompt.size()),
                                      nullptr, 0, /* add_special */ true,
                                      /* parse_special */ true);
    if (needed >= 0) return env->NewIntArray(0);

    std::vector<llama_token> tokens(static_cast<size_t>(-needed));
    const int n_tokens = llama_tokenize(vocab, prompt.c_str(),
                                        static_cast<int32_t>(prompt.size()),
                                        tokens.data(), static_cast<int32_t>(tokens.size()),
                                        true, true);
    if (n_tokens <= 0) return env->NewIntArray(0);

    jintArray out = env->NewIntArray(n_tokens);
    if (out == nullptr) return nullptr;
    std::vector<jint> asInt(static_cast<size_t>(n_tokens));
    for (int i = 0; i < n_tokens; ++i) {
        asInt[static_cast<size_t>(i)] = static_cast<jint>(tokens[static_cast<size_t>(i)]);
    }
    env->SetIntArrayRegion(out, 0, n_tokens, asInt.data());
    return out;
    NEURON_JNI_CATCH_RETURN(env->NewIntArray(0))
#else
    (void)jPrompt;
    return env->NewIntArray(0);
#endif
}

// Tokens currently held in the KV cache (sequence 0): the prompt of the last
// turn plus everything generated since. Kotlin compares its freshly
// tokenized prompt against this to decide how much can be skipped.
JNIEXPORT jintArray JNICALL
Java_com_neuron_ai_data_local_LocalEngineLoader_nativeCachedTokens(
        JNIEnv *env, jobject) {
#if NEURON_HAVE_LLAMA
    NEURON_JNI_TRY
    std::lock_guard<std::mutex> lock(g_mutex);
    const int n = static_cast<int>(g_cachedTokens.size());
    jintArray out = env->NewIntArray(n);
    if (out == nullptr || n == 0) return out;
    std::vector<jint> asInt(static_cast<size_t>(n));
    for (int i = 0; i < n; ++i) {
        asInt[static_cast<size_t>(i)] = static_cast<jint>(g_cachedTokens[static_cast<size_t>(i)]);
    }
    env->SetIntArrayRegion(out, 0, n, asInt.data());
    return out;
    NEURON_JNI_CATCH_RETURN(env->NewIntArray(0))
#else
    return env->NewIntArray(0);
#endif
}

// Streams generation from ALREADY TOKENIZED ids; each decoded piece is
// delivered via Callback.text. [reusePrefix] is how many leading tokens the
// caller believes are already in the KV cache (0 = decode everything).
//
// Milestone 8: the reuse length is VERIFIED against the shadow copy here —
// the caller can only ever lower it, never make the cache claim tokens it
// doesn't hold. Re-processing the whole conversation every turn was by far
// the biggest source of perceived slowness on a phone CPU.
//
// Returns tokens generated, or a negative error code:
//   -3 model not loaded  -4 tokenization failed  -5 prompt exceeded context
JNIEXPORT jint JNICALL
Java_com_neuron_ai_data_local_LocalEngineLoader_nativeGenerateTokens(
        JNIEnv *env, jobject, jintArray jTokens, jint maxTokens, jint reusePrefix,
        jobject jCallback) {
#if NEURON_HAVE_LLAMA
    NEURON_JNI_TRY
    if (jTokens == nullptr || jCallback == nullptr) return -1;

    const int n_tokens = env->GetArrayLength(jTokens);
    if (n_tokens <= 0) return -4;
    std::vector<llama_token> tokens(static_cast<size_t>(n_tokens));
    {
        std::vector<jint> asInt(static_cast<size_t>(n_tokens));
        env->GetIntArrayRegion(jTokens, 0, n_tokens, asInt.data());
        for (int i = 0; i < n_tokens; ++i) {
            tokens[static_cast<size_t>(i)] = static_cast<llama_token>(asInt[static_cast<size_t>(i)]);
        }
    }

    jmethodID onText = resolveTextCallback(env, jCallback);
    if (onText == nullptr) return -2;

    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_model == nullptr || g_ctx == nullptr) return -3;
    // New generation: clear a Stop request left over from the previous turn.
    // This runs under g_mutex, so the CALLER cannot start until the cancelled
    // native loop has released the lock and actually returned.
    g_cancelGeneration.store(false, std::memory_order_relaxed);

    const int nCtx = static_cast<int>(g_ctxSize);
    if (nCtx > 0 && n_tokens > nCtx) {
        // Say the NUMBERS. "Exceeded the context window" without them gives
        // the user nothing to act on, and nothing to report.
        recordNativeError(("The prompt is " + std::to_string(n_tokens) +
                           " tokens but this model's context window is only " +
                           std::to_string(nCtx) + " tokens. The conversation was "
                           "trimmed as far as it can go - load a model with a "
                           "larger context, or start a new chat.").c_str());
        return -5;
    }

    // Verified common prefix: the longest run of identical ids at the start of
    // both the shadow cache and this prompt, capped by what the caller asked.
    // Always re-decode at least the last prompt token so logits[-1] are valid.
    int keep = 0;
    if (reusePrefix > 0 && n_tokens > 0) {
        size_t common = 0;
        while (common < g_cachedTokens.size() && common < tokens.size() &&
               g_cachedTokens[common] == tokens[common]) {
            ++common;
        }
        const size_t maxKeep = static_cast<size_t>(std::max(0, n_tokens - 1));
        keep = static_cast<int>(std::min({common, static_cast<size_t>(reusePrefix), maxKeep}));
        if (keep > 0 && !llama_memory_seq_rm(llama_get_memory(g_ctx), 0, keep, -1)) {
            // Partial sequence removal refused: fall back to a full decode.
            keep = 0;
        }
    }
    if (keep == 0) {
        llama_memory_seq_rm(llama_get_memory(g_ctx), 0, 0, -1);
    }

    const int decodeCode = decodeRange(g_ctx, tokens, keep);
    if (decodeCode != 0) {
        // Reset shadow cache so the next turn does not reuse invalid KV state.
        g_cachedTokens.clear();
        g_cachedPos = 0;
        llama_memory_seq_rm(llama_get_memory(g_ctx), 0, 0, -1);
        recordNativeError(("The engine could not process this prompt (" +
                           std::to_string(n_tokens) + " tokens into a " +
                           std::to_string(nCtx) + "-token context, " +
                           std::to_string(keep) + " reused from cache; decoder code " +
                           std::to_string(decodeCode) + "). Open Settings -> Debug "
                           "console for the engine log.").c_str());
        return -5;
    }
    g_cachedTokens = tokens;
    g_cachedPos = n_tokens;

    const llama_vocab *vocab = llama_model_get_vocab(g_model);
    const int generated = generateLoop(env, jCallback, onText, g_ctx, vocab, n_tokens, maxTokens);
    return generated;
    NEURON_JNI_CATCH_RETURN(-20)
#else
    (void)jTokens; (void)maxTokens; (void)reusePrefix; (void)jCallback;
    return -100;
#endif
}

// Asks the ACTIVE native generate loop to stop after the token it is on.
// Safe from any thread; the loop checks the flag between tokens.
JNIEXPORT void JNICALL
Java_com_neuron_ai_data_local_LocalEngineLoader_nativeCancelGeneration(
        JNIEnv *, jobject) {
#if NEURON_HAVE_LLAMA
    g_cancelGeneration.store(true, std::memory_order_relaxed);
#endif
}

// Real context window of the ACTIVE context (what llama.cpp built, not what
// was requested), 0 when nothing is loaded. The Kotlin side budgets the prompt
// against THIS value so prompt size and engine capacity can never disagree.
JNIEXPORT jint JNICALL
Java_com_neuron_ai_data_local_LocalEngineLoader_nativeContextSize(JNIEnv *, jobject) {
#if NEURON_HAVE_LLAMA
    NEURON_JNI_TRY
    std::lock_guard<std::mutex> lock(g_mutex);
    return static_cast<jint>(g_ctxSize);
    NEURON_JNI_CATCH_RETURN(0)
#else
    return 0;
#endif
}

// TRUE when a vision projector is attached to the ACTIVE model — the only
// honest signal the router has for "this model can actually read a picture".
JNIEXPORT jboolean JNICALL
Java_com_neuron_ai_data_local_LocalEngineLoader_nativeVisionAvailable(
        JNIEnv *, jobject) {
#if NEURON_HAVE_LLAMA && NEURON_HAVE_MTMD
    NEURON_JNI_TRY
    std::lock_guard<std::mutex> lock(g_mutex);
    return (g_mctx != nullptr) ? JNI_TRUE : JNI_FALSE;
    NEURON_JNI_CATCH_RETURN(JNI_FALSE)
#else
    return JNI_FALSE;
#endif
}

// Milestone 9: image + prompt → answer. [jPrompt] must contain the model's
// media marker ("<|image|>" for most chat templates — the caller gets it from
// the chat template), [jImage] the raw encoded file bytes; mtmd decodes and
// embeds the picture itself.
//
// Prefix reuse is deliberately NOT attempted here: the cache now holds image
// EMBEDDINGS interleaved with text, which no token comparison can match. The
// shadow cache is cleared so the next text turn recomputes cleanly instead of
// trusting a stale prefix.
//
// Returns tokens generated, or a negative error code:
//  -3 no model  -6 no projector loaded  -9 projector/image/prompt failure
JNIEXPORT jint JNICALL
Java_com_neuron_ai_data_local_LocalEngineLoader_nativeGenerateMultimodal(
        JNIEnv *env, jobject, jstring jPrompt, jbyteArray jImage,
        jint maxTokens, jobject jCallback) {
#if NEURON_HAVE_LLAMA && NEURON_HAVE_MTMD
    NEURON_JNI_TRY
    if (jPrompt == nullptr || jImage == nullptr || jCallback == nullptr) return -1;

    jmethodID onText = resolveTextCallback(env, jCallback);
    if (onText == nullptr) return -2;

    const char *promptChars = env->GetStringUTFChars(jPrompt, nullptr);
    std::string prompt = promptChars != nullptr ? promptChars : "";
    if (promptChars != nullptr) env->ReleaseStringUTFChars(jPrompt, promptChars);

    const jsize imageLen = env->GetArrayLength(jImage);
    if (imageLen <= 0) return -9;
    std::vector<unsigned char> image(static_cast<size_t>(imageLen));
    env->GetByteArrayRegion(jImage, 0, imageLen, reinterpret_cast<jbyte *>(image.data()));

    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_model == nullptr || g_ctx == nullptr) return -3;
    if (g_mctx == nullptr) return -6;
    g_cancelGeneration.store(false, std::memory_order_relaxed);

    mtmd_helper_bitmap_wrapper wrapper = mtmd_helper_bitmap_init_from_buf(
        g_mctx, image.data(), image.size(), /*placeholder*/ false,
        mtmd_helper_init_opt_default());
    if (wrapper.bitmap == nullptr) {
        return -9; // unsupported/corrupt image bytes
    }

    int generated = 0;
    {
        mtmd_input_chunks *chunks = mtmd_input_chunks_init();
        if (chunks == nullptr) {
            mtmd_bitmap_free(wrapper.bitmap);
            return -9;
        }
        mtmd_input_text text;
        text.text = prompt.c_str();
        text.text_len = prompt.size();
        text.add_special = true;
        text.parse_special = true;
        const mtmd_bitmap *bitmaps[1] = { wrapper.bitmap };
        // Returns 1 when the number of bitmaps doesn't match the number of
        // media markers in the prompt — a template mismatch the user must fix.
        const int32_t rc = mtmd_tokenize(g_mctx, chunks, &text, bitmaps, 1);
        if (rc != 0) {
            mtmd_input_chunks_free(chunks);
            mtmd_bitmap_free(wrapper.bitmap);
            return -9;
        }
        llama_memory_seq_rm(llama_get_memory(g_ctx), 0, 0, -1);
        g_cachedTokens.clear();
        g_cachedPos = 0;
        llama_pos n_past = 0;
        // Handles non-causal masking and M-RoPE internally; needs the raw
        // llama_context, so it must run under the lock.
        const int32_t evalRc = mtmd_helper_eval_chunks(
            g_mctx, g_ctx, chunks, /*n_past*/ 0, /*seq_id*/ 0,
            /*n_batch*/ 512, /*logits_last*/ true, &n_past);
        mtmd_input_chunks_free(chunks);
        mtmd_bitmap_free(wrapper.bitmap);
        if (evalRc != 0) return -9;

        // The cache now holds embeddings: forget the token shadow so the next
        // turn starts from a clean slate instead of a bogus prefix match.
        g_cachedTokens.clear();
        generated = generateLoop(env, jCallback, onText, g_ctx,
                                 llama_model_get_vocab(g_model),
                                 static_cast<int>(n_past), maxTokens);
        g_cachedTokens.clear();
    }
    return generated;
    NEURON_JNI_CATCH_RETURN(-20)
#else
    (void)jPrompt; (void)jImage; (void)maxTokens; (void)jCallback;
    return -6; // this build has no mtmd / no projector
#endif
}

// Arms the native crash handler and points it at [jPath] — the SAME file
// CrashRecorder reads on the next launch. Safe to call from any thread; a
// no-op stub build still installs the handlers (there is simply no engine log
// to attach yet).
JNIEXPORT void JNICALL
Java_com_neuron_ai_data_local_LocalEngineLoader_nativeInstallCrashHandler(
        JNIEnv *env, jobject, jstring jPath) {
    if (env == nullptr || jPath == nullptr) return;
    const char *path = env->GetStringUTFChars(jPath, nullptr);
    if (path != nullptr) {
        std::strncpy(g_crashPath, path, sizeof(g_crashPath) - 1);
        g_crashPath[sizeof(g_crashPath) - 1] = '\0';
        env->ReleaseStringUTFChars(jPath, path);
    }
    installCrashHandlers();
}

// Message from the last C++ exception caught at a JNI boundary. Kotlin shows
// it when a call returns its "native error" code, so the reason reaches the UI
// instead of dying with the process.
JNIEXPORT jstring JNICALL
Java_com_neuron_ai_data_local_LocalEngineLoader_nativeLastError(JNIEnv *env, jobject) {
    // Deliberately empty when nothing was recorded: the Kotlin side falls back
    // to its own wording instead of showing a placeholder.
    std::lock_guard<std::mutex> lock(g_errorMutex);
    return env->NewStringUTF(g_lastNativeError.c_str());
}

} // extern "C"
