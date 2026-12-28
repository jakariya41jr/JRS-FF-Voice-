#include <jni.h>
#include <dirent.h>
#include <sys/resource.h>
#include <algorithm>
#include <array>
#include <atomic>
#include <cctype>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#ifndef JRS_STRICT_ANTITAMPER
#define JRS_STRICT_ANTITAMPER 0
#endif

namespace {

// ---------------------------------------------------------------------------
// Secure memory wipe (prevents optimizer from dropping zeroization)
// ---------------------------------------------------------------------------
void secureWipe(std::string& s) {
    if (!s.empty()) {
        volatile char* p = &s[0];
        for (std::size_t i = 0; i < s.size(); ++i) {
            p[i] = 0;
        }
    }
    s.clear();
}

// ---------------------------------------------------------------------------
// Compile-time multi-layer string encryption (non-linear XOR + rolling salt)
// Ensures endpoints, server URL, headers, JSON fields, JNI names, and hook
// signatures are NOT stored as plaintext in .rodata.
// ---------------------------------------------------------------------------
constexpr uint8_t jrsMixMask(std::size_t i, uint8_t k) {
    return static_cast<uint8_t>((k + i * 31U) ^ ((static_cast<uint32_t>(k) * 7U + i * 13U) & 0xFFU));
}

template <std::size_t N, uint8_t K>
struct ObfStr {
    std::array<uint8_t, N> data{};

    constexpr explicit ObfStr(const char (&str)[N]) {
        for (std::size_t i = 0; i < N; ++i) {
            const uint8_t b = static_cast<uint8_t>(str[i]);
            const uint8_t m = jrsMixMask(i, K);
            const uint8_t add = static_cast<uint8_t>((i * 17U + (K >> 1)) & 0xFFU);
            data[i] = static_cast<uint8_t>((b ^ m) + add);
        }
    }

    std::string decode() const {
        std::string out;
        out.resize(N > 0 ? N - 1 : 0);
        for (std::size_t i = 0; i + 1 < N; ++i) {
            const uint8_t m = jrsMixMask(i, K);
            const uint8_t add = static_cast<uint8_t>((i * 17U + (K >> 1)) & 0xFFU);
            const uint8_t v = static_cast<uint8_t>(data[i] - add);
            out[i] = static_cast<char>(v ^ m);
        }
        return out;
    }
};

#define JRS_OBF(literal, key) ([]() -> std::string { \
    constexpr ObfStr<sizeof(literal), static_cast<uint8_t>(key)> _s(literal); \
    return _s.decode(); \
}())

// ---------------------------------------------------------------------------
// String utilities
// ---------------------------------------------------------------------------
std::string trimAscii(const std::string& in) {
    std::size_t start = 0;
    while (start < in.size() && std::isspace(static_cast<unsigned char>(in[start]))) {
        ++start;
    }
    std::size_t end = in.size();
    while (end > start && std::isspace(static_cast<unsigned char>(in[end - 1]))) {
        --end;
    }
    return in.substr(start, end - start);
}

std::string toLowerAscii(std::string s) {
    for (char& ch : s) {
        unsigned char c = static_cast<unsigned char>(ch);
        if (c >= 'A' && c <= 'Z') {
            ch = static_cast<char>(c + ('a' - 'A'));
        }
    }
    return s;
}

bool containsStr(const std::string& haystack, const std::string& needle) {
    return !needle.empty() && haystack.find(needle) != std::string::npos;
}

// ---------------------------------------------------------------------------
// Encrypted Server Base URL (supports optional build-time hex override)
// ---------------------------------------------------------------------------
#ifdef JRS_CUSTOM_URL_HEX
int hexNibble(char c) {
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'a' && c <= 'f') return c - 'a' + 10;
    if (c >= 'A' && c <= 'F') return c - 'A' + 10;
    return -1;
}

std::string decodeHexXor(const char* hex, uint8_t key) {
    if (hex == nullptr) return "";
    const std::size_t len = std::strlen(hex);
    std::string out;
    out.reserve(len / 2);
    for (std::size_t i = 0; i + 1 < len; i += 2) {
        const int hi = hexNibble(hex[i]);
        const int lo = hexNibble(hex[i + 1]);
        if (hi < 0 || lo < 0) return "";
        const uint8_t enc = static_cast<uint8_t>((hi << 4) | lo);
        const uint8_t mask = static_cast<uint8_t>((key + (i / 2) * 29U) & 0xFFU);
        out.push_back(static_cast<char>(enc ^ mask));
    }
    return out;
}
#endif

std::string resolveEncryptedBaseUrl() {
#if defined(JRS_CUSTOM_URL_HEX) && defined(JRS_CUSTOM_URL_KEY)
    std::string custom = trimAscii(decodeHexXor(JRS_CUSTOM_URL_HEX, static_cast<uint8_t>(JRS_CUSTOM_URL_KEY)));
    if (!custom.empty()) {
        while (!custom.empty() && custom.back() == '/') custom.pop_back();
        return custom;
    }
#endif
    std::string base = JRS_OBF("https://jrs-ff-voice-server.vercel.app", 0xA7);
    while (!base.empty() && base.back() == '/') {
        base.pop_back();
    }
    return base;
}

// ---------------------------------------------------------------------------
// Root-friendly Runtime Anti-Tamper Checks
// Checks ONLY active debuggers (TracerPid) and in-process hooking frameworks
// (Frida / Xposed / LSPosed / Substrate / SandHook / Whale / Pine).
// NEVER flags normal root binaries (Magisk / KernelSU / APatch / su).
// ---------------------------------------------------------------------------
bool detectTracerPid() {
    const std::string statusPath = JRS_OBF("/proc/self/status", 0x33);
    FILE* f = std::fopen(statusPath.c_str(), "r");
    if (f == nullptr) return false;

    const std::string tracerKey = JRS_OBF("TracerPid:", 0x61);
    char line[256];
    bool traced = false;
    while (std::fgets(line, sizeof(line), f) != nullptr) {
        if (std::strncmp(line, tracerKey.c_str(), tracerKey.size()) == 0) {
            const char* p = line + tracerKey.size();
            while (*p == ' ' || *p == '\t') ++p;
            const long pid = std::strtol(p, nullptr, 10);
            if (pid > 0) {
                traced = true;
            }
            break;
        }
    }
    std::fclose(f);
    return traced;
}

bool detectInjectedHooksInMaps() {
    static const std::string mapsPath = JRS_OBF("/proc/self/maps", 0x4B);
    static const std::vector<std::string> signatures = {
        JRS_OBF("frida-agent", 0x15),
        JRS_OBF("frida-gadget", 0x26),
        JRS_OBF("frida-server", 0x37),
        JRS_OBF("libfrida", 0x48),
        JRS_OBF("linjector", 0x59),
        JRS_OBF("gum-js-loop", 0x6A),
        JRS_OBF("xposedbridge", 0x7B),
        JRS_OBF("libxposed", 0x8C),
        JRS_OBF("lsposed", 0x9D),
        JRS_OBF("liblspd", 0xAE),
        JRS_OBF("edxposed", 0xBF),
        JRS_OBF("libwhale", 0xC1),
        JRS_OBF("libsandhook", 0xD2),
        JRS_OBF("sandhook", 0xE3),
        JRS_OBF("libsubstrate", 0xF4),
        JRS_OBF("libpine", 0x1E)
    };

    FILE* f = std::fopen(mapsPath.c_str(), "r");
    if (f == nullptr) return false;

    char line[512];
    bool detected = false;
    while (std::fgets(line, sizeof(line), f) != nullptr) {
        for (char* p = line; *p != '\0'; ++p) {
            if (*p >= 'A' && *p <= 'Z') {
                *p = static_cast<char>(*p + ('a' - 'A'));
            }
        }
        for (const auto& sig : signatures) {
            if (std::strstr(line, sig.c_str()) != nullptr) {
                detected = true;
                break;
            }
        }
        if (detected) break;
    }
    std::fclose(f);
    return detected;
}

bool detectSuspiciousThreads() {
    static const std::string taskDir = JRS_OBF("/proc/self/task", 0x52);
    static const std::string commSuffix = JRS_OBF("/comm", 0x71);
    static const std::vector<std::string> threadSigs = {
        JRS_OBF("gum-js-loop", 0x6A),
        JRS_OBF("pool-frida", 0x29),
        JRS_OBF("frida-agent", 0x15),
        JRS_OBF("frida-gadget", 0x26),
        JRS_OBF("linjector", 0x59)
    };

    DIR* dir = opendir(taskDir.c_str());
    if (dir == nullptr) return false;

    char commPath[128];
    char buf[64];
    bool detected = false;
    struct dirent* entry;
    while ((entry = readdir(dir)) != nullptr) {
        if (entry->d_name[0] == '.') continue;
        std::snprintf(commPath, sizeof(commPath), "%s/%s%s", taskDir.c_str(), entry->d_name, commSuffix.c_str());
        FILE* f = std::fopen(commPath, "r");
        if (f == nullptr) continue;
        if (std::fgets(buf, sizeof(buf), f) != nullptr) {
            for (char* p = buf; *p != '\0'; ++p) {
                if (*p >= 'A' && *p <= 'Z') {
                    *p = static_cast<char>(*p + ('a' - 'A'));
                }
            }
            for (const auto& sig : threadSigs) {
                if (std::strstr(buf, sig.c_str()) != nullptr) {
                    detected = true;
                    break;
                }
            }
        }
        std::fclose(f);
        if (detected) break;
    }
    closedir(dir);
    return detected;
}

bool runActiveTamperProbe() {
#if JRS_STRICT_ANTITAMPER == 1
    if (detectTracerPid()) return true;
    if (detectInjectedHooksInMaps()) return true;
    if (detectSuspiciousThreads()) return true;
#endif
    return false;
}

// ---------------------------------------------------------------------------
// Self-contained FIPS 180-4 SHA-256 (for persistent device hash)
// ---------------------------------------------------------------------------
static inline uint32_t rotr(uint32_t x, uint32_t n) {
    return (x >> n) | (x << (32U - n));
}

std::string sha256BytesHex(const uint8_t* data, std::size_t len) {
    static constexpr uint32_t k[64] = {
        0x428a2f98u,0x71374491u,0xb5c0fbcfu,0xe9b5dba5u,0x3956c25bu,0x59f111f1u,0x923f82a4u,0xab1c5ed5u,
        0xd807aa98u,0x12835b01u,0x243185beu,0x550c7dc3u,0x72be5d74u,0x80deb1feu,0x9bdc06a7u,0xc19bf174u,
        0xe49b69c1u,0xefbe4786u,0x0fc19dc6u,0x240ca1ccu,0x2de92c6fu,0x4a7484aau,0x5cb0a9dcu,0x76f988dau,
        0x983e5152u,0xa831c66du,0xb00327c8u,0xbf597fc7u,0xc6e00bf3u,0xd5a79147u,0x06ca6351u,0x14292967u,
        0x27b70a85u,0x2e1b2138u,0x4d2c6dfcu,0x53380d13u,0x650a7354u,0x766a0abbu,0x81c2c92eu,0x92722c85u,
        0xa2bfe8a1u,0xa81a664bu,0xc24b8b70u,0xc76c51a3u,0xd192e819u,0xd6990624u,0xf40e3585u,0x106aa070u,
        0x19a4c116u,0x1e376c08u,0x2748774cu,0x34b0bcb5u,0x391c0cb3u,0x4ed8aa4au,0x5b9cca4fu,0x682e6ff3u,
        0x748f82eeu,0x78a5636fu,0x84c87814u,0x8cc70208u,0x90befffau,0xa4506cebu,0xbef9a3f7u,0xc67178f2u
    };

    uint32_t h[8] = {
        0x6a09e667u, 0xbb67ae85u, 0x3c6ef372u, 0xa54ff53au,
        0x510e527fu, 0x9b05688cu, 0x1f83d9abu, 0x5be0cd19u
    };

    std::vector<uint8_t> msg;
    msg.reserve(len + 72U);
    if (data != nullptr && len > 0) {
        msg.insert(msg.end(), data, data + len);
    }
    const uint64_t bitLen = static_cast<uint64_t>(len) * 8ULL;
    msg.push_back(0x80u);
    while ((msg.size() % 64U) != 56U) {
        msg.push_back(0x00u);
    }
    for (int i = 7; i >= 0; --i) {
        msg.push_back(static_cast<uint8_t>((bitLen >> (i * 8)) & 0xFFu));
    }

    uint32_t w[64];
    for (std::size_t chunk = 0; chunk < msg.size(); chunk += 64U) {
        for (int i = 0; i < 16; ++i) {
            const std::size_t off = chunk + static_cast<std::size_t>(i * 4);
            w[i] = (static_cast<uint32_t>(msg[off]) << 24) |
                   (static_cast<uint32_t>(msg[off + 1]) << 16) |
                   (static_cast<uint32_t>(msg[off + 2]) << 8) |
                   (static_cast<uint32_t>(msg[off + 3]));
        }
        for (int i = 16; i < 64; ++i) {
            const uint32_t s0 = rotr(w[i - 15], 7) ^ rotr(w[i - 15], 18) ^ (w[i - 15] >> 3);
            const uint32_t s1 = rotr(w[i - 2], 17) ^ rotr(w[i - 2], 19) ^ (w[i - 2] >> 10);
            w[i] = w[i - 16] + s0 + w[i - 7] + s1;
        }
        uint32_t a = h[0], b = h[1], c = h[2], d = h[3];
        uint32_t e = h[4], f = h[5], g = h[6], hh = h[7];
        for (int i = 0; i < 64; ++i) {
            const uint32_t S1 = rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25);
            const uint32_t ch = (e & f) ^ ((~e) & g);
            const uint32_t temp1 = hh + S1 + ch + k[i] + w[i];
            const uint32_t S0 = rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22);
            const uint32_t maj = (a & b) ^ (a & c) ^ (b & c);
            const uint32_t temp2 = S0 + maj;
            hh = g; g = f; f = e; e = d + temp1;
            d = c; c = b; b = a; a = temp1 + temp2;
        }
        h[0] += a; h[1] += b; h[2] += c; h[3] += d;
        h[4] += e; h[5] += f; h[6] += g; h[7] += hh;
    }

    char hex[65];
    for (int i = 0; i < 8; ++i) {
        std::snprintf(hex + i * 8, 9, "%08x", h[i]);
    }
    hex[64] = '\0';
    return std::string(hex, 64);
}

std::string sha256Hex(const std::string& input) {
    return sha256BytesHex(reinterpret_cast<const uint8_t*>(input.data()), input.size());
}

// ---------------------------------------------------------------------------
// In-memory session state & runtime integrity guard
// ---------------------------------------------------------------------------
struct NativeSessionState {
    bool committed = false;
    bool configValidated = false;
    bool configBanned = false;
    std::string token;
    std::string credentialCode;
    std::string deviceId;
    int64_t issuedAtMs = 0;
    int64_t expiresAtMs = 0;
    int32_t durationHours = 0;
    int32_t maxDevices = 0;

    void wipe() {
        committed = false;
        configValidated = false;
        configBanned = false;
        secureWipe(token);
        secureWipe(credentialCode);
        secureWipe(deviceId);
        issuedAtMs = 0;
        expiresAtMs = 0;
        durationHours = 0;
        maxDevices = 0;
    }
};

std::mutex g_mutex;
NativeSessionState g_session;
bool g_requireReauth = true;
std::atomic<bool> g_integrityCompromised{false};
std::atomic<bool> g_audioStreamActive{false};
std::atomic<int32_t> g_fastGateState{1};
std::atomic<int64_t> g_fastExpiresAtMs{0};
std::atomic<bool> g_fastReauthRequired{true};
std::once_flag g_watchdogOnce;

void syncFastGateAtomicsLocked() {
    if (g_integrityCompromised.load(std::memory_order_acquire)) {
        g_fastGateState.store(4, std::memory_order_release);
        g_fastExpiresAtMs.store(0, std::memory_order_release);
        g_fastReauthRequired.store(true, std::memory_order_release);
        return;
    }
    const bool reauth = g_requireReauth || !g_session.committed;
    g_fastReauthRequired.store(reauth, std::memory_order_release);
    if (g_session.committed && g_session.configBanned) {
        g_fastGateState.store(3, std::memory_order_release);
        g_fastExpiresAtMs.store(0, std::memory_order_release);
    } else if (reauth || !g_session.configValidated || g_session.token.empty() || g_session.credentialCode.empty()) {
        g_fastGateState.store(1, std::memory_order_release);
        g_fastExpiresAtMs.store(0, std::memory_order_release);
    } else {
        g_fastExpiresAtMs.store(g_session.expiresAtMs, std::memory_order_release);
        g_fastGateState.store(0, std::memory_order_release);
    }
}

void tripIntegrityLock() {
    g_integrityCompromised.store(true, std::memory_order_release);
    std::lock_guard<std::mutex> lock(g_mutex);
    g_requireReauth = true;
    g_session.wipe();
    syncFastGateAtomicsLocked();
}

// Non-blocking O(1) check for hot paths (safe to call from audio pump threads).
bool isIntegrityCleanFast() {
    return !g_integrityCompromised.load(std::memory_order_acquire);
}

int32_t evaluateFastGateLockFree(int64_t nowMs) {
    if (!isIntegrityCleanFast()) {
        return 4;
    }
    const int32_t state = g_fastGateState.load(std::memory_order_acquire);
    if (state != 0) {
        return state;
    }
    const int64_t expiresAt = g_fastExpiresAtMs.load(std::memory_order_acquire);
    if (expiresAt > 0 && nowMs >= expiresAt) {
        return 2;
    }
    return 0;
}

// Active /proc scan performed ONLY outside g_mutex (at load, login, and idle watchdog).
bool runIntegrityCheckNow() {
    if (!isIntegrityCleanFast()) {
        return false;
    }
    if (runActiveTamperProbe()) {
        tripIntegrityLock();
        return false;
    }
    return true;
}

void startIntegrityWatchdogOnce() {
#if JRS_STRICT_ANTITAMPER == 1
    std::call_once(g_watchdogOnce, []() {
        std::thread([]() {
            // Lowest CPU priority so audio pump threads (THREAD_PRIORITY_AUDIO) never stall.
            setpriority(PRIO_PROCESS, 0, 19);
            while (isIntegrityCleanFast()) {
                std::this_thread::sleep_for(std::chrono::seconds(15));
                if (!isIntegrityCleanFast()) break;
                // Avoid /proc/self/maps (mmap_read_lock) and /proc/self/task storms while live audio streams.
                const bool streaming = g_audioStreamActive.load(std::memory_order_acquire);
                const bool compromised = streaming ? detectTracerPid() : runActiveTamperProbe();
                if (compromised) {
                    tripIntegrityLock();
                    break;
                }
            }
        }).detach();
    });
#endif
}

bool isTokenTimeValidLocked(const NativeSessionState& s, int64_t nowMs) {
    if (!s.committed || s.token.empty() || s.credentialCode.empty()) {
        return false;
    }
    if (s.expiresAtMs > 0 && nowMs >= s.expiresAtMs) {
        return false;
    }
    return true;
}

int32_t evaluateGateLocked(int64_t nowMs) {
    // 0 = GRANTED, 1 = UNAUTHENTICATED, 2 = EXPIRED, 3 = BANNED, 4 = TAMPERED
    // Strictly O(1) in-memory check — zero /proc I/O on the real-time audio path.
    if (!isIntegrityCleanFast()) {
        return 4;
    }
    if (g_session.committed && g_session.configBanned) {
        return 3;
    }
    if (g_requireReauth || !g_session.committed || !g_session.configValidated) {
        return 1;
    }
    if (!isTokenTimeValidLocked(g_session, nowMs)) {
        return 2;
    }
    return 0;
}

// ---------------------------------------------------------------------------
// JSON utilities
// ---------------------------------------------------------------------------
std::string escapeJson(const std::string& in) {
    std::string out;
    out.reserve(in.size() + 8);
    for (unsigned char c : in) {
        switch (c) {
            case '"':  out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\b': out += "\\b"; break;
            case '\f': out += "\\f"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (c < 0x20u) {
                    char u[7];
                    std::snprintf(u, sizeof(u), "\\u%04x", c);
                    out += u;
                } else {
                    out.push_back(static_cast<char>(c));
                }
                break;
        }
    }
    return out;
}

std::string unescapeJson(const std::string& in) {
    std::string out;
    out.reserve(in.size());
    for (std::size_t i = 0; i < in.size(); ++i) {
        if (in[i] == '\\' && i + 1 < in.size()) {
            char next = in[++i];
            switch (next) {
                case '"':  out.push_back('"'); break;
                case '\\': out.push_back('\\'); break;
                case '/':  out.push_back('/'); break;
                case 'b':  out.push_back('\b'); break;
                case 'f':  out.push_back('\f'); break;
                case 'n':  out.push_back('\n'); break;
                case 'r':  out.push_back('\r'); break;
                case 't':  out.push_back('\t'); break;
                case 'u':
                    if (i + 4 < in.size()) {
                        char hexBuf[5] = {in[i + 1], in[i + 2], in[i + 3], in[i + 4], '\0'};
                        char* endPtr = nullptr;
                        unsigned long cp = std::strtoul(hexBuf, &endPtr, 16);
                        if (endPtr == hexBuf + 4) {
                            if (cp < 0x80UL) {
                                out.push_back(static_cast<char>(cp));
                            } else if (cp < 0x800UL) {
                                out.push_back(static_cast<char>(0xC0UL | (cp >> 6)));
                                out.push_back(static_cast<char>(0x80UL | (cp & 0x3FUL)));
                            } else {
                                out.push_back(static_cast<char>(0xE0UL | (cp >> 12)));
                                out.push_back(static_cast<char>(0x80UL | ((cp >> 6) & 0x3FUL)));
                                out.push_back(static_cast<char>(0x80UL | (cp & 0x3FUL)));
                            }
                            i += 4;
                        } else {
                            out += "\\u";
                        }
                    } else {
                        out += "\\u";
                    }
                    break;
                default:
                    out.push_back(next);
                    break;
            }
        } else {
            out.push_back(in[i]);
        }
    }
    return out;
}

bool findJsonKeyValuePos(const std::string& json, const std::string& key, std::size_t& outPos) {
    const std::string needle = "\"" + key + "\"";
    std::size_t searchFrom = 0;
    while (searchFrom < json.size()) {
        std::size_t idx = json.find(needle, searchFrom);
        if (idx == std::string::npos) return false;
        std::size_t after = idx + needle.size();
        while (after < json.size() && std::isspace(static_cast<unsigned char>(json[after]))) {
            ++after;
        }
        if (after < json.size() && json[after] == ':') {
            ++after;
            while (after < json.size() && std::isspace(static_cast<unsigned char>(json[after]))) {
                ++after;
            }
            outPos = after;
            return true;
        }
        searchFrom = after;
    }
    return false;
}

bool extractJsonString(const std::string& json, const std::string& key, std::string& outVal) {
    std::size_t pos = 0;
    if (!findJsonKeyValuePos(json, key, pos) || pos >= json.size()) return false;
    if (json[pos] != '"') return false;
    ++pos;
    std::string raw;
    while (pos < json.size()) {
        char c = json[pos++];
        if (c == '\\' && pos < json.size()) {
            raw.push_back(c);
            raw.push_back(json[pos++]);
            continue;
        }
        if (c == '"') {
            outVal = unescapeJson(raw);
            return !trimAscii(outVal).empty();
        }
        raw.push_back(c);
    }
    return false;
}

int extractJsonBool(const std::string& json, const std::string& key) {
    std::size_t pos = 0;
    if (!findJsonKeyValuePos(json, key, pos) || pos >= json.size()) return -1;
    if (json.compare(pos, 4, "true") == 0) return 1;
    if (json.compare(pos, 5, "false") == 0) return 0;
    if (json.compare(pos, 4, "null") == 0) return -1;
    if (json[pos] == '"') {
        std::string s;
        if (extractJsonString(json, key, s)) {
            std::string lo = toLowerAscii(trimAscii(s));
            if (lo == "true" || lo == "1" || lo == "yes") return 1;
            if (lo == "false" || lo == "0" || lo == "no") return 0;
        }
        return -1;
    }
    if (std::isdigit(static_cast<unsigned char>(json[pos])) || json[pos] == '-') {
        char* endPtr = nullptr;
        long v = std::strtol(json.c_str() + pos, &endPtr, 10);
        if (endPtr != json.c_str() + pos) return v != 0 ? 1 : 0;
    }
    return -1;
}

bool extractJsonLong(const std::string& json, const std::string& key, int64_t& outVal) {
    std::size_t pos = 0;
    if (!findJsonKeyValuePos(json, key, pos) || pos >= json.size()) return false;
    if (json[pos] == '"') {
        std::string s;
        if (!extractJsonString(json, key, s)) return false;
        std::string t = trimAscii(s);
        char* endPtr = nullptr;
        long long v = std::strtoll(t.c_str(), &endPtr, 10);
        if (endPtr != t.c_str() && *endPtr == '\0') {
            outVal = static_cast<int64_t>(v);
            return true;
        }
        return false;
    }
    if (std::isdigit(static_cast<unsigned char>(json[pos])) || json[pos] == '-') {
        char* endPtr = nullptr;
        long long v = std::strtoll(json.c_str() + pos, &endPtr, 10);
        if (endPtr != json.c_str() + pos) {
            outVal = static_cast<int64_t>(v);
            return true;
        }
    }
    return false;
}

std::string extractJsonObjectSlice(const std::string& json, const std::string& key) {
    std::size_t pos = 0;
    if (!findJsonKeyValuePos(json, key, pos) || pos >= json.size() || json[pos] != '{') {
        return "";
    }
    int depth = 0;
    bool inStr = false;
    for (std::size_t i = pos; i < json.size(); ++i) {
        char c = json[i];
        if (inStr) {
            if (c == '\\' && i + 1 < json.size()) {
                ++i;
            } else if (c == '"') {
                inStr = false;
            }
            continue;
        }
        if (c == '"') {
            inStr = true;
        } else if (c == '{') {
            ++depth;
        } else if (c == '}') {
            --depth;
            if (depth == 0) {
                return json.substr(pos, i - pos + 1);
            }
        }
    }
    return "";
}

std::string jstrToStd(JNIEnv* env, jstring jstr) {
    if (jstr == nullptr) return "";
    const char* chars = env->GetStringUTFChars(jstr, nullptr);
    if (chars == nullptr) return "";
    std::string out(chars);
    env->ReleaseStringUTFChars(jstr, chars);
    return out;
}

jobjectArray toJStringArray(JNIEnv* env, const std::vector<std::string>& items) {
    jclass strCls = env->FindClass(JRS_OBF("java/lang/String", 0x44).c_str());
    jobjectArray arr = env->NewObjectArray(static_cast<jsize>(items.size()), strCls, nullptr);
    for (std::size_t i = 0; i < items.size(); ++i) {
        jstring s = env->NewStringUTF(items[i].c_str());
        env->SetObjectArrayElement(arr, static_cast<jsize>(i), s);
        env->DeleteLocalRef(s);
    }
    env->DeleteLocalRef(strCls);
    return arr;
}

std::string normalizeSegment(const std::string& raw, const std::string& label) {
    std::string cleaned = toLowerAscii(trimAscii(raw));
    if (cleaned.empty() || cleaned == JRS_OBF("unknown", 0x6D)) {
        return JRS_OBF("unknown_", 0x2A) + label;
    }
    return cleaned;
}

// ---------------------------------------------------------------------------
// Internal JNI implementation functions (bound dynamically via RegisterNatives;
// zero exported Java_com_example_* symbol names in the compiled .so binary)
// ---------------------------------------------------------------------------
static jstring implBuildEndpoint(JNIEnv* env, jclass /*cls*/, jstring jBaseUrl, jint kind) {
    if (!isIntegrityCleanFast()) {
        return env->NewStringUTF("");
    }

    std::string base = trimAscii(jstrToStd(env, jBaseUrl));
    if (base.empty()) {
        base = resolveEncryptedBaseUrl();
    }
    while (!base.empty() && base.back() == '/') {
        base.pop_back();
    }

    std::string result;
    switch (kind) {
        case 0:
            result = base + JRS_OBF("/config", 0x3A);
            break;
        case 1:
            result = base + JRS_OBF("/api/index", 0x51);
            break;
        case 2:
        default:
            result = base;
            break;
    }
    jstring out = env->NewStringUTF(result.c_str());
    secureWipe(base);
    secureWipe(result);
    return out;
}

static jstring implBuildVerifyPayload(JNIEnv* env, jclass /*cls*/, jstring jKeyCode, jstring jDeviceHash) {
    std::string key = jstrToStd(env, jKeyCode);
    std::string dev = jstrToStd(env, jDeviceHash);
    std::string json;
    json.reserve(key.size() + dev.size() + 96);
    json += "{\"" + JRS_OBF("action", 0x22) + "\":\"" + JRS_OBF("verify_key", 0x47) + "\",";
    json += "\"" + JRS_OBF("key", 0x19) + "\":\"" + escapeJson(key) + "\",";
    json += "\"" + JRS_OBF("code", 0x63) + "\":\"" + escapeJson(key) + "\",";
    json += "\"" + JRS_OBF("device_hash", 0x71) + "\":\"" + escapeJson(dev) + "\",";
    json += "\"" + JRS_OBF("deviceId", 0x2D) + "\":\"" + escapeJson(dev) + "\"}";
    jstring out = env->NewStringUTF(json.c_str());
    secureWipe(key);
    secureWipe(dev);
    secureWipe(json);
    return out;
}

static jstring implBuildPublicConfigPayload(JNIEnv* env, jclass /*cls*/, jstring jDeviceHash) {
    std::string dev = jstrToStd(env, jDeviceHash);
    std::string json;
    json.reserve(dev.size() + 96);
    json += "{\"" + JRS_OBF("action", 0x22) + "\":\"" + JRS_OBF("get_public_config", 0x5C) + "\",";
    json += "\"" + JRS_OBF("device_hash", 0x71) + "\":\"" + escapeJson(dev) + "\",";
    json += "\"" + JRS_OBF("deviceId", 0x2D) + "\":\"" + escapeJson(dev) + "\"}";
    jstring out = env->NewStringUTF(json.c_str());
    secureWipe(dev);
    secureWipe(json);
    return out;
}

static jobjectArray implBuildHeaders(
    JNIEnv* env,
    jclass /*cls*/,
    jstring jDeviceId,
    jboolean requiresAuth,
    jlong nowMillis
) {
    const std::string dev = trimAscii(jstrToStd(env, jDeviceId));
    std::vector<std::string> kv;
    kv.reserve(12);

    kv.push_back(JRS_OBF("Accept", 0x14));
    kv.push_back(JRS_OBF("application/json", 0x33));
    kv.push_back(JRS_OBF("Cache-Control", 0x45));
    kv.push_back(JRS_OBF("no-cache, no-store, must-revalidate", 0x61));
    kv.push_back(JRS_OBF("Pragma", 0x2B));
    kv.push_back(JRS_OBF("no-cache", 0x52));

    if (!dev.empty()) {
        kv.push_back(JRS_OBF("X-Device-Id", 0x78));
        kv.push_back(dev);
    }

    std::lock_guard<std::mutex> lock(g_mutex);
    const int32_t gate = evaluateGateLocked(static_cast<int64_t>(nowMillis));
    if (gate == 0) {
        kv.push_back(JRS_OBF("Authorization", 0x1F));
        kv.push_back(JRS_OBF("Bearer ", 0x4C) + g_session.token);
        kv.push_back(JRS_OBF("X-Auth-Token", 0x29));
        kv.push_back(g_session.token);
    } else if (requiresAuth == JNI_TRUE) {
        g_session.wipe();
        syncFastGateAtomicsLocked();
        return nullptr;
    } else if (gate == 4) {
        return nullptr;
    }

    return toJStringArray(env, kv);
}

static jobjectArray implEvaluateKeyResponse(
    JNIEnv* env,
    jclass /*cls*/,
    jint httpCode,
    jstring jRawBody,
    jstring jFallbackCredential,
    jstring jDeviceHash,
    jlong nowMillis
) {
    if (!runIntegrityCheckNow()) {
        return toJStringArray(env, {"4", "", "0", "0", "0", ""});
    }

    const std::string body = trimAscii(jstrToStd(env, jRawBody));
    const std::string fallbackCred = jstrToStd(env, jFallbackCredential);
    const std::string devHash = jstrToStd(env, jDeviceHash);
    const int64_t nowMs = static_cast<int64_t>(nowMillis);

    int okFlag = -1;
    int validFlag = -1;
    int bannedFlag = -1;
    int expiredFlag = -1;
    int lockedFlag = -1;
    int mismatchFlag = -1;
    std::string message;
    std::string token;
    int64_t durationHours = 0;
    int64_t maxDevices = 0;
    int64_t expiresAtMs = 0;

    if (!body.empty() && body.front() == '{') {
        okFlag = extractJsonBool(body, JRS_OBF("ok", 0x11));
        if (okFlag == -1) okFlag = extractJsonBool(body, JRS_OBF("success", 0x27));
        validFlag = extractJsonBool(body, JRS_OBF("valid", 0x39));
        bannedFlag = extractJsonBool(body, JRS_OBF("banned", 0x41));
        expiredFlag = extractJsonBool(body, JRS_OBF("expired", 0x55));
        lockedFlag = extractJsonBool(body, JRS_OBF("locked", 0x62));
        mismatchFlag = extractJsonBool(body, JRS_OBF("device_mismatch", 0x74));
        if (mismatchFlag == -1) mismatchFlag = extractJsonBool(body, JRS_OBF("deviceMismatch", 0x18));

        if (!extractJsonString(body, JRS_OBF("message", 0x2C), message)) {
            if (!extractJsonString(body, JRS_OBF("msg", 0x31), message)) {
                if (!extractJsonString(body, JRS_OBF("reason", 0x48), message)) {
                    extractJsonString(body, JRS_OBF("error", 0x5E), message);
                }
            }
        }

        if (!extractJsonString(body, JRS_OBF("token", 0x66), token)) {
            if (!extractJsonString(body, JRS_OBF("sessionToken", 0x72), token)) {
                extractJsonString(body, JRS_OBF("accessToken", 0x13), token);
            }
        }

        extractJsonLong(body, JRS_OBF("durationHours", 0x25), durationHours);
        extractJsonLong(body, JRS_OBF("maxDevices", 0x3B), maxDevices);
        extractJsonLong(body, JRS_OBF("expiresAt", 0x4F), expiresAtMs);
    } else if (!body.empty()) {
        message = body.substr(0, std::min<std::size_t>(240, body.size()));
    }

    const std::string rawMsg = toLowerAscii(trimAscii(message));

    if (bannedFlag == 1 ||
        containsStr(rawMsg, JRS_OBF("banned", 0x41)) ||
        containsStr(rawMsg, JRS_OBF("block", 0x2F)) ||
        containsStr(rawMsg, "\xe0\xa6\xac\xe0\xa7\x8d\xe0\xa6\xb2\xe0\xa6\x95")) {
        return toJStringArray(env, {"4", "", "0", "0", "0", devHash});
    }

    if (expiredFlag == 1 ||
        containsStr(rawMsg, JRS_OBF("expired", 0x55)) ||
        containsStr(rawMsg, JRS_OBF("expire", 0x36)) ||
        containsStr(rawMsg, "\xe0\xa6\xae\xe0\xa7\x87\xe0\xa7\x9f\xe0\xa6\xbe\xe0\xa6\xa6") ||
        containsStr(rawMsg, "\xe0\xa6\xae\xe0\xa7\x87\xe0\xa6\xaf\xe0\xa6\xbc\xe0\xa6\xbe\xe0\xa6\xa6")) {
        return toJStringArray(env, {"2", "", "0", "0", "0", devHash});
    }

    if (mismatchFlag == 1 || lockedFlag == 1 ||
        containsStr(rawMsg, JRS_OBF("limit", 0x1A)) ||
        containsStr(rawMsg, JRS_OBF("max device", 0x29)) ||
        containsStr(rawMsg, JRS_OBF("maxdevice", 0x34)) ||
        containsStr(rawMsg, JRS_OBF("another device", 0x42)) ||
        containsStr(rawMsg, JRS_OBF("different device", 0x50)) ||
        containsStr(rawMsg, JRS_OBF("other device", 0x67)) ||
        containsStr(rawMsg, JRS_OBF("wrong device", 0x73)) ||
        containsStr(rawMsg, JRS_OBF("device mismatch", 0x1E)) ||
        containsStr(rawMsg, JRS_OBF("mismatch", 0x21)) ||
        containsStr(rawMsg, JRS_OBF("already bound", 0x37)) ||
        containsStr(rawMsg, JRS_OBF("used on", 0x49)) ||
        containsStr(rawMsg, JRS_OBF("device lock", 0x5A)) ||
        containsStr(rawMsg, "\xe0\xa6\x85\xe0\xa6\xa8\xe0\xa7\x8d\xe0\xa6\xaf \xe0\xa6\xa1\xe0\xa6\xbf\xe0\xa6\xad\xe0\xa6\xbe\xe0\xa6\x87\xe0\xa6\xb8")) {
        return toJStringArray(env, {"3", "", "0", "0", "0", devHash});
    }

    const bool approved = (httpCode >= 200 && httpCode <= 299) &&
                          okFlag != 0 &&
                          validFlag != 0 &&
                          lockedFlag != 1 &&
                          mismatchFlag != 1 &&
                          (okFlag == 1 || validFlag == 1);

    if (approved) {
        const std::string resolvedToken = !trimAscii(token).empty() ? token : fallbackCred;
        int64_t resolvedExpiry = expiresAtMs;
        if (resolvedExpiry <= 0 && durationHours > 0) {
            resolvedExpiry = nowMs + durationHours * 3600000LL;
        }
        return toJStringArray(env, {
            "0",
            resolvedToken,
            std::to_string(resolvedExpiry),
            std::to_string(durationHours),
            std::to_string(maxDevices),
            devHash
        });
    }

    if (httpCode == 400 || httpCode == 401 || httpCode == 403 || httpCode == 409 || httpCode == 423 ||
        okFlag == 0 || validFlag == 0) {
        return toJStringArray(env, {"1", "", "0", "0", "0", devHash});
    }

    return toJStringArray(env, {"5", "", "0", "0", "0", devHash});
}

static jobjectArray implEvaluateProtectedConfig(
    JNIEnv* env,
    jclass /*cls*/,
    jint httpCode,
    jstring jRawBody
) {
    if (!isIntegrityCleanFast()) {
        return toJStringArray(env, {"REJECTED", "1", "0", "0", "0", ""});
    }

    if (httpCode < 200 || httpCode > 299) {
        if (httpCode == 401 || httpCode == 403) {
            return toJStringArray(env, {"REJECTED", "0", "0", "0", "0", ""});
        }
        return toJStringArray(env, {"ERROR", "0", "0", "0", "0", ""});
    }

    const std::string body = trimAscii(jstrToStd(env, jRawBody));
    if (body.empty() || body.front() != '{') {
        return toJStringArray(env, {"ERROR", "0", "0", "0", "0", ""});
    }

    const int okFlag = extractJsonBool(body, JRS_OBF("ok", 0x11));
    const int bannedFlag = extractJsonBool(body, JRS_OBF("banned", 0x41));
    if (okFlag != 1 || bannedFlag == 1) {
        return toJStringArray(env, {"REJECTED", bannedFlag == 1 ? "1" : "0", "0", "0", "0", ""});
    }

    const std::string autoCfg = extractJsonObjectSlice(body, JRS_OBF("autoKeyConfig", 0x6D));
    int64_t durationHours = 0;
    int64_t maxDevices = 0;
    int64_t totalSteps = 0;
    std::string prefix;
    if (!autoCfg.empty()) {
        extractJsonLong(autoCfg, JRS_OBF("durationHours", 0x25), durationHours);
        extractJsonLong(autoCfg, JRS_OBF("maxDevices", 0x3B), maxDevices);
        extractJsonLong(autoCfg, JRS_OBF("totalSteps", 0x44), totalSteps);
        extractJsonString(autoCfg, JRS_OBF("prefix", 0x57), prefix);
    }
    return toJStringArray(env, {
        "OK",
        "0",
        std::to_string(durationHours),
        std::to_string(maxDevices),
        std::to_string(totalSteps),
        prefix
    });
}

static jint implEvaluateEnforcement(JNIEnv* env, jclass /*cls*/, jint httpCode, jstring jRawBody) {
    if (!isIntegrityCleanFast()) {
        return 3;
    }

    const std::string body = trimAscii(jstrToStd(env, jRawBody));
    const int okFlag = extractJsonBool(body, JRS_OBF("ok", 0x11));
    const int successFlag = extractJsonBool(body, JRS_OBF("success", 0x27));
    const int validFlag = extractJsonBool(body, JRS_OBF("valid", 0x39));
    const int expiredFlag = extractJsonBool(body, JRS_OBF("expired", 0x55));
    const int bannedFlag = extractJsonBool(body, JRS_OBF("banned", 0x41));
    const std::string lowerBody = toLowerAscii(body);

    const bool unauthorizedStatus = (httpCode == 401 || httpCode == 403);
    const bool rejectedPayload = (okFlag == 0 || successFlag == 0 || validFlag == 0 ||
                                  expiredFlag == 1 || bannedFlag == 1);

    if (!unauthorizedStatus && !rejectedPayload) {
        return 0;
    }

    if (bannedFlag == 1 ||
        containsStr(lowerBody, JRS_OBF("banned", 0x41)) ||
        containsStr(lowerBody, JRS_OBF("blocked", 0x6B))) {
        return 3;
    }
    if (expiredFlag == 1 || containsStr(lowerBody, JRS_OBF("expired", 0x55))) {
        return 2;
    }
    return 1;
}

static jboolean implCommitSession(
    JNIEnv* env,
    jclass /*cls*/,
    jstring jToken,
    jstring jCredentialCode,
    jstring jDeviceId,
    jlong issuedAtMs,
    jlong expiresAtMs,
    jint durationHours,
    jint maxDevices,
    jboolean configValidated,
    jboolean configBanned
) {
    if (!runIntegrityCheckNow()) {
        std::lock_guard<std::mutex> lock(g_mutex);
        g_session.wipe();
        syncFastGateAtomicsLocked();
        return JNI_FALSE;
    }

    std::lock_guard<std::mutex> lock(g_mutex);
    g_session.wipe();

    std::string token = jstrToStd(env, jToken);
    std::string cred = jstrToStd(env, jCredentialCode);
    const bool validated = (configValidated == JNI_TRUE);
    if (token.empty() || cred.empty() || !validated) {
        secureWipe(token);
        secureWipe(cred);
        g_requireReauth = true;
        syncFastGateAtomicsLocked();
        return JNI_FALSE;
    }

    g_session.token = std::move(token);
    g_session.credentialCode = std::move(cred);
    g_session.deviceId = jstrToStd(env, jDeviceId);
    g_session.issuedAtMs = static_cast<int64_t>(issuedAtMs);
    g_session.expiresAtMs = static_cast<int64_t>(expiresAtMs);
    g_session.durationHours = static_cast<int32_t>(durationHours);
    g_session.maxDevices = static_cast<int32_t>(maxDevices);
    g_session.configValidated = validated;
    g_session.configBanned = (configBanned == JNI_TRUE);
    g_session.committed = true;

    g_requireReauth = g_session.configBanned;
    syncFastGateAtomicsLocked();
    return g_session.configBanned ? JNI_FALSE : JNI_TRUE;
}

static void implUpdateConfigState(JNIEnv* /*env*/, jclass /*cls*/, jboolean validated, jboolean banned) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!isIntegrityCleanFast()) return;
    if (!g_session.committed) return;
    g_session.configValidated = (validated == JNI_TRUE);
    g_session.configBanned = (banned == JNI_TRUE);
    if (!g_session.configValidated || g_session.configBanned) {
        g_requireReauth = true;
    }
    syncFastGateAtomicsLocked();
}

static void implClearSession(JNIEnv* /*env*/, jclass /*cls*/) {
    std::lock_guard<std::mutex> lock(g_mutex);
    g_requireReauth = true;
    g_session.wipe();
    syncFastGateAtomicsLocked();
}

static void implLockForReauth(JNIEnv* /*env*/, jclass /*cls*/) {
    std::lock_guard<std::mutex> lock(g_mutex);
    g_requireReauth = true;
    g_session.wipe();
    syncFastGateAtomicsLocked();
}

static void implSetAudioStreamActive(JNIEnv* /*env*/, jclass /*cls*/, jboolean active) {
    g_audioStreamActive.store(active == JNI_TRUE, std::memory_order_release);
}

static jboolean implIsReauthRequired(JNIEnv* /*env*/, jclass /*cls*/) {
    if (!isIntegrityCleanFast()) return JNI_TRUE;
    return g_fastReauthRequired.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

static jboolean implIsAuthorized(JNIEnv* /*env*/, jclass /*cls*/, jlong nowMillis) {
    return evaluateFastGateLockFree(static_cast<int64_t>(nowMillis)) == 0 ? JNI_TRUE : JNI_FALSE;
}

static jint implCheckAccessGate(JNIEnv* /*env*/, jclass /*cls*/, jlong nowMillis) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return evaluateGateLocked(static_cast<int64_t>(nowMillis));
}

static jstring implGetActiveToken(JNIEnv* env, jclass /*cls*/, jlong nowMillis) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (evaluateGateLocked(static_cast<int64_t>(nowMillis)) != 0) {
        return nullptr;
    }
    return env->NewStringUTF(g_session.token.c_str());
}

static jstring implComputeDeviceHash(
    JNIEnv* env,
    jclass /*cls*/,
    jstring jBoard,
    jstring jBrand,
    jstring jDevice,
    jstring jHardware,
    jstring jModel,
    jstring jManufacturer,
    jstring jAndroidId
) {
    std::string raw;
    raw.reserve(192);
    raw += normalizeSegment(jstrToStd(env, jBoard), JRS_OBF("board", 0x12));
    raw.push_back('|');
    raw += normalizeSegment(jstrToStd(env, jBrand), JRS_OBF("brand", 0x24));
    raw.push_back('|');
    raw += normalizeSegment(jstrToStd(env, jDevice), JRS_OBF("device", 0x36));
    raw.push_back('|');
    raw += normalizeSegment(jstrToStd(env, jHardware), JRS_OBF("hardware", 0x48));
    raw.push_back('|');
    raw += normalizeSegment(jstrToStd(env, jModel), JRS_OBF("model", 0x5A));
    raw.push_back('|');
    raw += normalizeSegment(jstrToStd(env, jManufacturer), JRS_OBF("manufacturer", 0x6C));
    raw.push_back('|');
    raw += normalizeSegment(jstrToStd(env, jAndroidId), JRS_OBF("android_id", 0x7E));

    const std::string digest = sha256Hex(raw);
    secureWipe(raw);
    return env->NewStringUTF(digest.c_str());
}

} // namespace

// ---------------------------------------------------------------------------
// Dynamic JNI registration (only exported symbol in libjrs_core.so)
// ---------------------------------------------------------------------------
extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* /*reserved*/) {
    JNIEnv* env = nullptr;
    if (vm == nullptr || vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK || env == nullptr) {
        return JNI_ERR;
    }

    const std::string clsName = JRS_OBF("com/example/security/NativeSecurityBridge", 0x5D);
    jclass bridgeClass = env->FindClass(clsName.c_str());
    if (bridgeClass == nullptr) {
        return JNI_ERR;
    }

    // Store decoded method names/signatures in locals for duration of RegisterNatives.
    const std::string n0  = JRS_OBF("nativeBuildEndpoint", 0x11);
    const std::string s0  = JRS_OBF("(Ljava/lang/String;I)Ljava/lang/String;", 0x12);
    const std::string n1  = JRS_OBF("nativeBuildVerifyPayload", 0x13);
    const std::string s1  = JRS_OBF("(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;", 0x14);
    const std::string n2  = JRS_OBF("nativeBuildPublicConfigPayload", 0x15);
    const std::string s2  = JRS_OBF("(Ljava/lang/String;)Ljava/lang/String;", 0x16);
    const std::string n3  = JRS_OBF("nativeBuildHeaders", 0x17);
    const std::string s3  = JRS_OBF("(Ljava/lang/String;ZJ)[Ljava/lang/String;", 0x18);
    const std::string n4  = JRS_OBF("nativeEvaluateKeyResponse", 0x19);
    const std::string s4  = JRS_OBF("(ILjava/lang/String;Ljava/lang/String;Ljava/lang/String;J)[Ljava/lang/String;", 0x1A);
    const std::string n5  = JRS_OBF("nativeEvaluateProtectedConfig", 0x1B);
    const std::string s5  = JRS_OBF("(ILjava/lang/String;)[Ljava/lang/String;", 0x1C);
    const std::string n6  = JRS_OBF("nativeEvaluateEnforcement", 0x1D);
    const std::string s6  = JRS_OBF("(ILjava/lang/String;)I", 0x1E);
    const std::string n7  = JRS_OBF("nativeCommitSession", 0x1F);
    const std::string s7  = JRS_OBF("(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;JJIIZZ)Z", 0x20);
    const std::string n8  = JRS_OBF("nativeUpdateConfigState", 0x21);
    const std::string s8  = JRS_OBF("(ZZ)V", 0x22);
    const std::string n9  = JRS_OBF("nativeClearSession", 0x23);
    const std::string s9  = JRS_OBF("()V", 0x24);
    const std::string n10 = JRS_OBF("nativeLockForReauth", 0x25);
    const std::string s10 = JRS_OBF("()V", 0x26);
    const std::string n11 = JRS_OBF("nativeIsReauthRequired", 0x27);
    const std::string s11 = JRS_OBF("()Z", 0x28);
    const std::string n12 = JRS_OBF("nativeIsAuthorized", 0x29);
    const std::string s12 = JRS_OBF("(J)Z", 0x2A);
    const std::string n13 = JRS_OBF("nativeCheckAccessGate", 0x2B);
    const std::string s13 = JRS_OBF("(J)I", 0x2C);
    const std::string n14 = JRS_OBF("nativeGetActiveToken", 0x2D);
    const std::string s14 = JRS_OBF("(J)Ljava/lang/String;", 0x2E);
    const std::string n15 = JRS_OBF("nativeComputeDeviceHash", 0x2F);
    const std::string s15 = JRS_OBF("(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;", 0x30);
    const std::string n16 = JRS_OBF("nativeSetAudioStreamActive", 0x31);
    const std::string s16 = JRS_OBF("(Z)V", 0x32);

    const JNINativeMethod methods[] = {
        {n0.c_str(),  s0.c_str(),  reinterpret_cast<void*>(implBuildEndpoint)},
        {n1.c_str(),  s1.c_str(),  reinterpret_cast<void*>(implBuildVerifyPayload)},
        {n2.c_str(),  s2.c_str(),  reinterpret_cast<void*>(implBuildPublicConfigPayload)},
        {n3.c_str(),  s3.c_str(),  reinterpret_cast<void*>(implBuildHeaders)},
        {n4.c_str(),  s4.c_str(),  reinterpret_cast<void*>(implEvaluateKeyResponse)},
        {n5.c_str(),  s5.c_str(),  reinterpret_cast<void*>(implEvaluateProtectedConfig)},
        {n6.c_str(),  s6.c_str(),  reinterpret_cast<void*>(implEvaluateEnforcement)},
        {n7.c_str(),  s7.c_str(),  reinterpret_cast<void*>(implCommitSession)},
        {n8.c_str(),  s8.c_str(),  reinterpret_cast<void*>(implUpdateConfigState)},
        {n9.c_str(),  s9.c_str(),  reinterpret_cast<void*>(implClearSession)},
        {n10.c_str(), s10.c_str(), reinterpret_cast<void*>(implLockForReauth)},
        {n11.c_str(), s11.c_str(), reinterpret_cast<void*>(implIsReauthRequired)},
        {n12.c_str(), s12.c_str(), reinterpret_cast<void*>(implIsAuthorized)},
        {n13.c_str(), s13.c_str(), reinterpret_cast<void*>(implCheckAccessGate)},
        {n14.c_str(), s14.c_str(), reinterpret_cast<void*>(implGetActiveToken)},
        {n15.c_str(), s15.c_str(), reinterpret_cast<void*>(implComputeDeviceHash)},
        {n16.c_str(), s16.c_str(), reinterpret_cast<void*>(implSetAudioStreamActive)},
    };

    const jint rc = env->RegisterNatives(
        bridgeClass,
        methods,
        static_cast<jint>(sizeof(methods) / sizeof(methods[0]))
    );
    env->DeleteLocalRef(bridgeClass);
    if (rc != JNI_OK) {
        return JNI_ERR;
    }

    // Run initial root-friendly integrity check at load, then monitor off the audio path.
    runIntegrityCheckNow();
    startIntegrityWatchdogOnce();

    return JNI_VERSION_1_6;
}
