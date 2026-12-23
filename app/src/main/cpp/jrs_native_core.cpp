#include <jni.h>
#include <algorithm>
#include <array>
#include <cctype>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <mutex>
#include <string>
#include <unistd.h>
#include <vector>

namespace {

// ---------------------------------------------------------------------------
// Compile-time XOR string wrapper so sensitive paths, header names, and JSON
// field names do not appear as plaintext literals in the binary .rodata.
// ---------------------------------------------------------------------------
template <std::size_t N, uint8_t K>
struct ObfStr {
    std::array<uint8_t, N> data{};

    constexpr explicit ObfStr(const char (&str)[N]) {
        for (std::size_t i = 0; i < N; ++i) {
            data[i] = static_cast<uint8_t>(str[i]) ^ static_cast<uint8_t>(K + i * 13U);
        }
    }

    std::string decode() const {
        std::string out;
        out.resize(N > 0 ? N - 1 : 0);
        for (std::size_t i = 0; i + 1 < N; ++i) {
            out[i] = static_cast<char>(data[i] ^ static_cast<uint8_t>(K + i * 13U));
        }
        return out;
    }
};

#define JRS_OBF(literal, key) ([]() -> std::string { \
    constexpr ObfStr<sizeof(literal), static_cast<uint8_t>(key)> _s(literal); \
    return _s.decode(); \
}())

// ---------------------------------------------------------------------------
// Self-contained FIPS 180-4 SHA-256 (zero external crypto dependency)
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

bool constantTimeEquals(const std::string& a, const std::string& b) {
    if (a.size() != b.size()) return false;
    uint8_t diff = 0;
    for (std::size_t i = 0; i < a.size(); ++i) {
        diff |= static_cast<uint8_t>(a[i] ^ b[i]);
    }
    return diff == 0;
}

void secureZero(std::string& s) {
    if (!s.empty()) {
        volatile char* p = &s[0];
        for (std::size_t i = 0; i < s.size(); ++i) {
            p[i] = 0;
        }
        s.clear();
        s.shrink_to_fit();
    }
}

#ifndef JRS_EXPECTED_PACKAGE_NAME
#define JRS_EXPECTED_PACKAGE_NAME "com.jrs.ffvoice"
#endif

#ifndef JRS_EXPECTED_CERT_SHA256
#define JRS_EXPECTED_CERT_SHA256 "UNSET_CONFIGURE_RELEASE_CERT_SHA256"
#endif

#ifndef JRS_ENFORCE_SIGNATURE_CHECK
#define JRS_ENFORCE_SIGNATURE_CHECK 0
#endif

// Integrity status codes mirrored in Kotlin NativeIntegrityStatus
enum IntegrityCode : int32_t {
    INTEGRITY_VERIFIED = 0,
    INTEGRITY_PACKAGE_MISMATCH = 1,
    INTEGRITY_SIGNATURE_MISMATCH = 2,
    INTEGRITY_TAMPER_DETECTED = 3,
    INTEGRITY_UNAVAILABLE = 4
};

bool isValidSha256Hex(const std::string& s) {
    if (s.size() != 64U) return false;
    for (char ch : s) {
        const unsigned char c = static_cast<unsigned char>(ch);
        const bool isHex = (c >= '0' && c <= '9') ||
                           (c >= 'a' && c <= 'f') ||
                           (c >= 'A' && c <= 'F');
        if (!isHex) return false;
    }
    return true;
}

std::string toLowerHex(std::string s) {
    for (char& ch : s) {
        if (ch >= 'A' && ch <= 'F') {
            ch = static_cast<char>(ch + ('a' - 'A'));
        }
    }
    return s;
}

// ---------------------------------------------------------------------------
// Runtime ephemeral nonce (generated per process launch from /dev/urandom)
// — zero hardcoded secrets.
// ---------------------------------------------------------------------------
std::mutex g_mutex;
std::string g_runtime_nonce;

void ensureRuntimeNonceLocked() {
    if (!g_runtime_nonce.empty()) return;
    uint8_t buf[32]{};
    int fd = open("/dev/urandom", O_RDONLY);
    if (fd >= 0) {
        (void)read(fd, buf, sizeof(buf));
        close(fd);
    } else {
        auto now = std::chrono::steady_clock::now().time_since_epoch().count();
        std::memcpy(buf, &now, std::min<std::size_t>(sizeof(now), sizeof(buf)));
    }
    char hex[65];
    for (std::size_t i = 0; i < 32; ++i) {
        std::snprintf(hex + i * 2, 3, "%02x", buf[i]);
    }
    hex[64] = '\0';
    g_runtime_nonce.assign(hex, 64);
}

int64_t monotonicMillis() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now().time_since_epoch()
    ).count();
}

int64_t wallEpochMillis() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::system_clock::now().time_since_epoch()
    ).count();
}

// ---------------------------------------------------------------------------
// Native in-memory session state & integrity tag
// ---------------------------------------------------------------------------
struct NativeSessionState {
    bool committed = false;
    bool configValidated = false;
    bool configBanned = false;
    std::string token;
    std::string credentialCode;
    std::string deviceId;
    int64_t issuedAtMs = 0;
    int64_t expiresAtMs = 0;       // 0 = no explicit expiry
    int64_t monotonicExpiryMs = 0; // 0 = no explicit expiry
    int32_t durationHours = 0;
    int32_t maxDevices = 0;
    std::string integrityTag;

    void wipe() {
        committed = false;
        configValidated = false;
        configBanned = false;
        secureZero(token);
        secureZero(credentialCode);
        secureZero(deviceId);
        issuedAtMs = 0;
        expiresAtMs = 0;
        monotonicExpiryMs = 0;
        durationHours = 0;
        maxDevices = 0;
        secureZero(integrityTag);
    }
};

NativeSessionState g_session;
bool g_requireReauth = true;
bool g_identityChecked = false;
bool g_signaturePinned = false;
int32_t g_integrityStatus = INTEGRITY_UNAVAILABLE;

std::string computeIntegrityTagLocked(const NativeSessionState& s) {
    ensureRuntimeNonceLocked();
    std::string material;
    material.reserve(300);
    material += g_runtime_nonce;
    material.push_back('|');
    material += (s.committed ? "1" : "0");
    material += (s.configValidated ? "1" : "0");
    material += (s.configBanned ? "1" : "0");
    material += (g_requireReauth ? "1" : "0");
    material.push_back('|');
    material += std::to_string(g_integrityStatus);
    material.push_back('|');
    material += s.token;
    material.push_back('|');
    material += s.credentialCode;
    material.push_back('|');
    material += s.deviceId;
    material.push_back('|');
    material += std::to_string(s.issuedAtMs);
    material.push_back('|');
    material += std::to_string(s.expiresAtMs);
    material.push_back('|');
    material += std::to_string(s.monotonicExpiryMs);
    return sha256Hex(material);
}

bool isTokenTimeValidLocked(const NativeSessionState& s, int64_t nowMs) {
    if (!s.committed || s.token.empty() || s.credentialCode.empty()) {
        return false;
    }
    // Clock rollback / offline bypass guard: reject wall clock jumped significantly behind issuance
    if (s.issuedAtMs > 0 && nowMs + 60000LL < s.issuedAtMs) {
        return false;
    }
    if (s.expiresAtMs > 0) {
        if (nowMs >= s.expiresAtMs) return false;
        if (s.monotonicExpiryMs > 0 && monotonicMillis() >= s.monotonicExpiryMs) {
            return false;
        }
    }
    return true;
}

int32_t evaluateGateLocked(int64_t nowMs) {
    // 0 = GRANTED, 1 = UNAUTHENTICATED, 2 = EXPIRED, 3 = BANNED, 4 = TAMPERED
    if (g_identityChecked && g_integrityStatus != INTEGRITY_VERIFIED) {
        return 4;
    }
    if (g_session.committed && g_session.configBanned) {
        return 3;
    }
    if (g_requireReauth || !g_session.committed || !g_session.configValidated) {
        return 1;
    }
    if (g_session.integrityTag.empty() ||
        !constantTimeEquals(g_session.integrityTag, computeIntegrityTagLocked(g_session))) {
        g_integrityStatus = INTEGRITY_TAMPER_DETECTED;
        g_identityChecked = true;
        g_requireReauth = true;
        g_session.wipe();
        return 4;
    }
    if (g_session.configBanned) {
        return 3;
    }
    if (!isTokenTimeValidLocked(g_session, nowMs)) {
        return 2;
    }
    return 0;
}

// ---------------------------------------------------------------------------
// Native anti-debug & package/certificate verification helpers
// ---------------------------------------------------------------------------
bool clearJniException(JNIEnv* env) {
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return true;
    }
    return false;
}

bool isTracerAttached() {
    int fd = open(JRS_OBF("/proc/self/status", 0x44).c_str(), O_RDONLY);
    if (fd < 0) return false;
    char buf[1024]{};
    const ssize_t n = read(fd, buf, sizeof(buf) - 1);
    close(fd);
    if (n <= 0) return false;
    const std::string content(buf, static_cast<std::size_t>(n));
    const std::string key = JRS_OBF("TracerPid:", 0x2A);
    const std::size_t pos = content.find(key);
    if (pos == std::string::npos) return false;
    std::size_t p = pos + key.size();
    while (p < content.size() && (content[p] == ' ' || content[p] == '\t')) {
        ++p;
    }
    const long pid = std::strtol(content.c_str() + p, nullptr, 10);
    return pid > 0;
}

jint getAndroidSdkInt(JNIEnv* env) {
    jclass verCls = env->FindClass("android/os/Build$VERSION");
    if (verCls == nullptr || clearJniException(env)) return 0;
    jfieldID sdkField = env->GetStaticFieldID(verCls, "SDK_INT", "I");
    jint sdk = 0;
    if (sdkField != nullptr && !clearJniException(env)) {
        sdk = env->GetStaticIntField(verCls, sdkField);
        if (clearJniException(env)) sdk = 0;
    }
    env->DeleteLocalRef(verCls);
    return sdk;
}

bool verifyPackageNameJni(JNIEnv* env, jobject context, std::string& outPkgName) {
    if (context == nullptr) return false;
    jclass ctxCls = env->GetObjectClass(context);
    if (ctxCls == nullptr || clearJniException(env)) return false;

    jmethodID getPkg = env->GetMethodID(ctxCls, "getPackageName", "()Ljava/lang/String;");
    if (getPkg == nullptr || clearJniException(env)) {
        env->DeleteLocalRef(ctxCls);
        return false;
    }
    jstring jPkg = static_cast<jstring>(env->CallObjectMethod(context, getPkg));
    if (clearJniException(env) || jPkg == nullptr) {
        if (jPkg != nullptr) env->DeleteLocalRef(jPkg);
        env->DeleteLocalRef(ctxCls);
        return false;
    }

    const char* pkgChars = env->GetStringUTFChars(jPkg, nullptr);
    if (pkgChars != nullptr) {
        outPkgName.assign(pkgChars);
        env->ReleaseStringUTFChars(jPkg, pkgChars);
    }
    env->DeleteLocalRef(jPkg);
    env->DeleteLocalRef(ctxCls);

    const std::string expectedPkg = JRS_OBF(JRS_EXPECTED_PACKAGE_NAME, 0x55);
    return constantTimeEquals(outPkgName, expectedPkg);
}

bool verifySignatureDigestArray(JNIEnv* env, jobjectArray signatures, const std::string& expectedShaLower) {
    if (signatures == nullptr) return false;
    const jsize count = env->GetArrayLength(signatures);
    if (count <= 0) return false;

    jclass sigCls = env->FindClass("android/content/pm/Signature");
    if (sigCls == nullptr || clearJniException(env)) return false;
    jmethodID toBytesMid = env->GetMethodID(sigCls, "toByteArray", "()[B");
    if (toBytesMid == nullptr || clearJniException(env)) {
        env->DeleteLocalRef(sigCls);
        return false;
    }

    bool matched = false;
    for (jsize i = 0; i < count; ++i) {
        jobject sigObj = env->GetObjectArrayElement(signatures, i);
        if (sigObj == nullptr || clearJniException(env)) {
            if (sigObj != nullptr) env->DeleteLocalRef(sigObj);
            continue;
        }
        jbyteArray certBytes = static_cast<jbyteArray>(env->CallObjectMethod(sigObj, toBytesMid));
        env->DeleteLocalRef(sigObj);
        if (clearJniException(env) || certBytes == nullptr) {
            if (certBytes != nullptr) env->DeleteLocalRef(certBytes);
            continue;
        }

        const jsize len = env->GetArrayLength(certBytes);
        jbyte* raw = (len > 0) ? env->GetByteArrayElements(certBytes, nullptr) : nullptr;
        if (raw != nullptr && len > 0) {
            const std::string actual = sha256BytesHex(
                reinterpret_cast<const uint8_t*>(raw),
                static_cast<std::size_t>(len)
            );
            env->ReleaseByteArrayElements(certBytes, raw, JNI_ABORT);
            if (constantTimeEquals(actual, expectedShaLower)) {
                matched = true;
            }
        } else if (raw != nullptr) {
            env->ReleaseByteArrayElements(certBytes, raw, JNI_ABORT);
        }
        env->DeleteLocalRef(certBytes);
        if (matched) break;
    }

    env->DeleteLocalRef(sigCls);
    return matched;
}

bool verifySigningCertificateJni(JNIEnv* env, jobject context, const std::string& pkgName, const std::string& expectedShaLower) {
    if (context == nullptr || pkgName.empty()) return false;
    jclass ctxCls = env->GetObjectClass(context);
    if (ctxCls == nullptr || clearJniException(env)) return false;

    jmethodID getPm = env->GetMethodID(ctxCls, "getPackageManager", "()Landroid/content/pm/PackageManager;");
    if (getPm == nullptr || clearJniException(env)) {
        env->DeleteLocalRef(ctxCls);
        return false;
    }
    jobject pm = env->CallObjectMethod(context, getPm);
    env->DeleteLocalRef(ctxCls);
    if (clearJniException(env) || pm == nullptr) {
        if (pm != nullptr) env->DeleteLocalRef(pm);
        return false;
    }

    jclass pmCls = env->GetObjectClass(pm);
    if (pmCls == nullptr || clearJniException(env)) {
        env->DeleteLocalRef(pm);
        return false;
    }
    jmethodID getPkgInfo = env->GetMethodID(
        pmCls,
        "getPackageInfo",
        "(Ljava/lang/String;I)Landroid/content/pm/PackageInfo;"
    );
    env->DeleteLocalRef(pmCls);
    if (getPkgInfo == nullptr || clearJniException(env)) {
        env->DeleteLocalRef(pm);
        return false;
    }

    const jint sdkInt = getAndroidSdkInt(env);
    const jint flag = (sdkInt >= 28) ? 0x08000000 /* GET_SIGNING_CERTIFICATES */ : 0x00000040 /* GET_SIGNATURES */;
    jstring jPkg = env->NewStringUTF(pkgName.c_str());
    jobject pkgInfo = env->CallObjectMethod(pm, getPkgInfo, jPkg, flag);
    env->DeleteLocalRef(jPkg);
    env->DeleteLocalRef(pm);
    if (clearJniException(env) || pkgInfo == nullptr) {
        if (pkgInfo != nullptr) env->DeleteLocalRef(pkgInfo);
        return false;
    }

    bool matched = false;
    jclass pkgInfoCls = env->GetObjectClass(pkgInfo);
    if (pkgInfoCls != nullptr && !clearJniException(env)) {
        if (sdkInt >= 28) {
            jfieldID siField = env->GetFieldID(pkgInfoCls, "signingInfo", "Landroid/content/pm/SigningInfo;");
            if (siField != nullptr && !clearJniException(env)) {
                jobject signingInfo = env->GetObjectField(pkgInfo, siField);
                if (!clearJniException(env) && signingInfo != nullptr) {
                    jclass siCls = env->GetObjectClass(signingInfo);
                    if (siCls != nullptr && !clearJniException(env)) {
                        jmethodID getSigners = env->GetMethodID(siCls, "getApkContentsSigners", "()[Landroid/content/pm/Signature;");
                        if (getSigners != nullptr && !clearJniException(env)) {
                            jobjectArray sigArr = static_cast<jobjectArray>(env->CallObjectMethod(signingInfo, getSigners));
                            if (!clearJniException(env) && sigArr != nullptr) {
                                matched = verifySignatureDigestArray(env, sigArr, expectedShaLower);
                                env->DeleteLocalRef(sigArr);
                            }
                        }
                        if (!matched) {
                            jmethodID getHistory = env->GetMethodID(siCls, "getSigningCertificateHistory", "()[Landroid/content/pm/Signature;");
                            if (getHistory != nullptr && !clearJniException(env)) {
                                jobjectArray histArr = static_cast<jobjectArray>(env->CallObjectMethod(signingInfo, getHistory));
                                if (!clearJniException(env) && histArr != nullptr) {
                                    matched = verifySignatureDigestArray(env, histArr, expectedShaLower);
                                    env->DeleteLocalRef(histArr);
                                }
                            }
                        }
                        env->DeleteLocalRef(siCls);
                    }
                    env->DeleteLocalRef(signingInfo);
                }
            }
        } else {
            jfieldID sigsField = env->GetFieldID(pkgInfoCls, "signatures", "[Landroid/content/pm/Signature;");
            if (sigsField != nullptr && !clearJniException(env)) {
                jobjectArray sigArr = static_cast<jobjectArray>(env->GetObjectField(pkgInfo, sigsField));
                if (!clearJniException(env) && sigArr != nullptr) {
                    matched = verifySignatureDigestArray(env, sigArr, expectedShaLower);
                    env->DeleteLocalRef(sigArr);
                }
            }
        }
        env->DeleteLocalRef(pkgInfoCls);
    }

    env->DeleteLocalRef(pkgInfo);
    return matched;
}

// ---------------------------------------------------------------------------
// String & JSON utilities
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

// Finds the value token position after `"key" : ` inside a JSON object string.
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

// Returns: -1 = missing/null, 0 = false, 1 = true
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
    jclass strCls = env->FindClass("java/lang/String");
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
    if (cleaned.empty() || cleaned == "unknown") {
        return "unknown_" + label;
    }
    return cleaned;
}

} // namespace

// ---------------------------------------------------------------------------
// JNI exports for com.example.security.NativeSecurityBridge
// ---------------------------------------------------------------------------
extern "C" JNIEXPORT jstring JNICALL
Java_com_example_security_NativeSecurityBridge_nativeBuildEndpoint(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring jBaseUrl,
    jint kind
) {
    std::string base = trimAscii(jstrToStd(env, jBaseUrl));
    while (!base.empty() && base.back() == '/') {
        base.pop_back();
    }
    std::string result;
    switch (kind) {
        case 0: // config endpoint
            result = base + JRS_OBF("/config", 0x3A);
            break;
        case 1: // verify & public config endpoint
            result = base + JRS_OBF("/api/index", 0x51);
            break;
        case 2: // key portal url
        default:
            result = base;
            break;
    }
    return env->NewStringUTF(result.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_security_NativeSecurityBridge_nativeBuildVerifyPayload(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring jKeyCode,
    jstring jDeviceHash
) {
    const std::string key = jstrToStd(env, jKeyCode);
    const std::string dev = jstrToStd(env, jDeviceHash);
    std::string json;
    json.reserve(key.size() + dev.size() + 96);
    json += "{\"" + JRS_OBF("action", 0x22) + "\":\"" + JRS_OBF("verify_key", 0x47) + "\",";
    json += "\"" + JRS_OBF("key", 0x19) + "\":\"" + escapeJson(key) + "\",";
    json += "\"" + JRS_OBF("code", 0x63) + "\":\"" + escapeJson(key) + "\",";
    json += "\"" + JRS_OBF("device_hash", 0x71) + "\":\"" + escapeJson(dev) + "\",";
    json += "\"" + JRS_OBF("deviceId", 0x2D) + "\":\"" + escapeJson(dev) + "\"}";
    return env->NewStringUTF(json.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_security_NativeSecurityBridge_nativeBuildPublicConfigPayload(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring jDeviceHash
) {
    const std::string dev = jstrToStd(env, jDeviceHash);
    std::string json;
    json.reserve(dev.size() + 96);
    json += "{\"" + JRS_OBF("action", 0x22) + "\":\"" + JRS_OBF("get_public_config", 0x5C) + "\",";
    json += "\"" + JRS_OBF("device_hash", 0x71) + "\":\"" + escapeJson(dev) + "\",";
    json += "\"" + JRS_OBF("deviceId", 0x2D) + "\":\"" + escapeJson(dev) + "\"}";
    return env->NewStringUTF(json.c_str());
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_example_security_NativeSecurityBridge_nativeBuildHeaders(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring jDeviceId,
    jboolean requiresAuth,
    jlong nowMillis
) {
    const std::string dev = trimAscii(jstrToStd(env, jDeviceId));
    std::vector<std::string> kv;
    kv.reserve(16);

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

    const int64_t ts = nowMillis > 0 ? static_cast<int64_t>(nowMillis) : wallEpochMillis();
    const std::string tsStr = std::to_string(ts);
    kv.push_back(JRS_OBF("X-Client-Ts", 0x3E));
    kv.push_back(tsStr);

    std::lock_guard<std::mutex> lock(g_mutex);
    ensureRuntimeNonceLocked();
    const std::string proof = sha256Hex(g_runtime_nonce + "|" + tsStr + "|" + dev).substr(0, 16);
    kv.push_back(JRS_OBF("X-Client-Integrity", 0x6A));
    kv.push_back(proof);

    if (evaluateGateLocked(ts) == 0) {
        kv.push_back(JRS_OBF("Authorization", 0x1F));
        kv.push_back(JRS_OBF("Bearer ", 0x4C) + g_session.token);
        kv.push_back(JRS_OBF("X-Auth-Token", 0x29));
        kv.push_back(g_session.token);
    } else if (requiresAuth == JNI_TRUE) {
        if (g_integrityStatus == INTEGRITY_VERIFIED || !g_identityChecked) {
            g_session.wipe();
        }
        return nullptr;
    }

    return toJStringArray(env, kv);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_example_security_NativeSecurityBridge_nativeEvaluateKeyResponse(
    JNIEnv* env,
    jobject /*thiz*/,
    jint httpCode,
    jstring jRawBody,
    jstring jFallbackCredential,
    jstring jDeviceHash,
    jlong nowMillis
) {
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

    // Returns: [code, resolvedToken, resolvedExpiryMs, durationHours, maxDevices, deviceHash]
    // code: "0"=OK, "1"=INVALID, "2"=EXPIRED, "3"=DEVICE_LOCKED, "4"=BANNED, "5"=NETWORK_ERROR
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

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_example_security_NativeSecurityBridge_nativeEvaluateProtectedConfig(
    JNIEnv* env,
    jobject /*thiz*/,
    jint httpCode,
    jstring jRawBody
) {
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

extern "C" JNIEXPORT jint JNICALL
Java_com_example_security_NativeSecurityBridge_nativeEvaluateEnforcement(
    JNIEnv* env,
    jobject /*thiz*/,
    jint httpCode,
    jstring jRawBody
) {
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
        return 0; // OK
    }

    if (bannedFlag == 1 ||
        containsStr(lowerBody, JRS_OBF("banned", 0x41)) ||
        containsStr(lowerBody, JRS_OBF("blocked", 0x6B))) {
        return 3; // BANNED
    }
    if (expiredFlag == 1 || containsStr(lowerBody, JRS_OBF("expired", 0x55))) {
        return 2; // EXPIRED
    }
    return 1; // INVALID / SESSION EXPIRED
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_security_NativeSecurityBridge_nativeCommitSession(
    JNIEnv* env,
    jobject /*thiz*/,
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
    std::lock_guard<std::mutex> lock(g_mutex);
    g_session.wipe();

    // Fail closed if identity/integrity verification has already latched a failure.
    if (g_identityChecked && g_integrityStatus != INTEGRITY_VERIFIED) {
        g_requireReauth = true;
        return JNI_FALSE;
    }

    const std::string token = jstrToStd(env, jToken);
    const std::string cred = jstrToStd(env, jCredentialCode);
    const bool validated = (configValidated == JNI_TRUE);
    if (token.empty() || cred.empty() || !validated) {
        g_requireReauth = true;
        return JNI_FALSE;
    }

    g_session.token = token;
    g_session.credentialCode = cred;
    g_session.deviceId = jstrToStd(env, jDeviceId);
    g_session.issuedAtMs = static_cast<int64_t>(issuedAtMs);
    g_session.expiresAtMs = static_cast<int64_t>(expiresAtMs);
    g_session.durationHours = static_cast<int32_t>(durationHours);
    g_session.maxDevices = static_cast<int32_t>(maxDevices);
    g_session.configValidated = validated;
    g_session.configBanned = (configBanned == JNI_TRUE);
    g_session.committed = true;

    if (g_session.expiresAtMs > 0) {
        const int64_t nowMs = wallEpochMillis();
        const int64_t remainingMs = g_session.expiresAtMs - nowMs;
        g_session.monotonicExpiryMs = monotonicMillis() + (remainingMs > 0 ? remainingMs : 0);
    } else {
        g_session.monotonicExpiryMs = 0;
    }

    g_requireReauth = g_session.configBanned;
    g_session.integrityTag = computeIntegrityTagLocked(g_session);
    return g_session.configBanned ? JNI_FALSE : JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_security_NativeSecurityBridge_nativeUpdateConfigState(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jboolean validated,
    jboolean banned
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_session.committed) return;
    g_session.configValidated = (validated == JNI_TRUE);
    g_session.configBanned = (banned == JNI_TRUE);
    if (!g_session.configValidated || g_session.configBanned) {
        g_requireReauth = true;
    }
    g_session.integrityTag = computeIntegrityTagLocked(g_session);
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_security_NativeSecurityBridge_nativeClearSession(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    g_requireReauth = true;
    g_session.wipe();
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_security_NativeSecurityBridge_nativeLockForReauth(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    g_requireReauth = true;
    g_session.wipe();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_security_NativeSecurityBridge_nativeIsReauthRequired(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return (g_requireReauth || !g_session.committed ||
            (g_identityChecked && g_integrityStatus != INTEGRITY_VERIFIED))
        ? JNI_TRUE
        : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_example_security_NativeSecurityBridge_nativeVerifyAppIdentity(
    JNIEnv* env,
    jobject /*thiz*/,
    jobject context,
    jboolean allowDebuggable
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    // Latch: once a failure status is recorded, it can never be flipped back to VERIFIED.
    if (g_identityChecked && g_integrityStatus != INTEGRITY_VERIFIED) {
        g_requireReauth = true;
        g_session.wipe();
        return g_integrityStatus;
    }

    if (context == nullptr) {
        g_identityChecked = true;
        g_integrityStatus = INTEGRITY_UNAVAILABLE;
        g_requireReauth = true;
        g_session.wipe();
        return g_integrityStatus;
    }

    std::string pkgName;
    if (!verifyPackageNameJni(env, context, pkgName)) {
        g_identityChecked = true;
        g_integrityStatus = INTEGRITY_PACKAGE_MISMATCH;
        g_requireReauth = true;
        g_session.wipe();
        return g_integrityStatus;
    }

    const std::string expectedCert = JRS_OBF(JRS_EXPECTED_CERT_SHA256, 0x67);
    const bool hasValidPin = isValidSha256Hex(expectedCert);
    g_signaturePinned = hasValidPin;

#if JRS_ENFORCE_SIGNATURE_CHECK
    if (!hasValidPin) {
        // Explicit enforcement requested without a valid 64-hex pin -> fail closed safely.
        g_identityChecked = true;
        g_integrityStatus = INTEGRITY_SIGNATURE_MISMATCH;
        g_requireReauth = true;
        g_session.wipe();
        return g_integrityStatus;
    }
#endif

    if (hasValidPin) {
        const std::string expectedLower = toLowerHex(expectedCert);
        const bool sigOk = verifySigningCertificateJni(env, context, pkgName, expectedLower);
#if JRS_ENFORCE_SIGNATURE_CHECK
        if (!sigOk) {
            g_identityChecked = true;
            g_integrityStatus = INTEGRITY_SIGNATURE_MISMATCH;
            g_requireReauth = true;
            g_session.wipe();
            return g_integrityStatus;
        }
#else
        (void)sigOk;
#endif
    }

    if (allowDebuggable != JNI_TRUE && isTracerAttached()) {
        g_identityChecked = true;
        g_integrityStatus = INTEGRITY_TAMPER_DETECTED;
        g_requireReauth = true;
        g_session.wipe();
        return g_integrityStatus;
    }

    g_identityChecked = true;
    g_integrityStatus = INTEGRITY_VERIFIED;
    return g_integrityStatus;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_example_security_NativeSecurityBridge_nativeGetIntegrityStatus(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return g_integrityStatus;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_security_NativeSecurityBridge_nativeIsSignaturePinned(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    const std::string expectedCert = JRS_OBF(JRS_EXPECTED_CERT_SHA256, 0x67);
    return (g_signaturePinned || isValidSha256Hex(expectedCert)) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_security_NativeSecurityBridge_nativeIsAuthorized(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong nowMillis
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return evaluateGateLocked(static_cast<int64_t>(nowMillis)) == 0 ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_example_security_NativeSecurityBridge_nativeCheckAccessGate(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong nowMillis
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return evaluateGateLocked(static_cast<int64_t>(nowMillis));
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_security_NativeSecurityBridge_nativeGetActiveToken(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong nowMillis
) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (evaluateGateLocked(static_cast<int64_t>(nowMillis)) != 0) {
        return nullptr;
    }
    return env->NewStringUTF(g_session.token.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_security_NativeSecurityBridge_nativeComputeDeviceHash(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring jBoard,
    jstring jBrand,
    jstring jDevice,
    jstring jHardware,
    jstring jModel,
    jstring jManufacturer,
    jstring jAndroidId
) {
    std::string raw;
    raw.reserve(160);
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
    return env->NewStringUTF(digest.c_str());
}
