package com.example

import com.example.security.NativeEnforcementStatus
import com.example.security.NativeGateStatus
import com.example.security.NativeIntegrityStatus
import com.example.security.NativeKeyEval
import com.example.security.NativeKeyStatus
import com.example.security.NativeProtectedConfigEval
import com.example.security.SecurityCoreOps
import java.security.MessageDigest

/**
 * JVM unit-test-only fake for [SecurityCoreOps] because `libjrs_core.so` is compiled
 * for Android ABIs only. Never placed in `src/main/`.
 */
internal class TestSecurityCoreOps : SecurityCoreOps {
    private var activeToken: String? = null
    private var activeIssuedMs: Long = 0L
    private var activeExpiryMs: Long? = null
    private var configValidated = false
    private var configBanned = false
    private var requireReauth = true
    private var integrityStatus: NativeIntegrityStatus = NativeIntegrityStatus.VERIFIED
    private var signaturePinned = false

    fun simulateIntegrityFailure(status: NativeIntegrityStatus) {
        integrityStatus = status
        clearSession()
    }

    override fun buildEndpoint(baseUrl: String, kind: Int): String {
        val base = baseUrl.trimEnd('/')
        return when (kind) {
            0 -> "$base/config"
            1 -> "$base/api/index"
            else -> base
        }
    }

    override fun buildVerifyPayload(keyCode: String, deviceHash: String): String {
        return """{"action":"verify_key","key":"$keyCode","code":"$keyCode","device_hash":"$deviceHash","deviceId":"$deviceHash","device_id":"$deviceHash"}"""
    }

    override fun buildPublicConfigPayload(deviceHash: String): String {
        return """{"action":"get_public_config","device_hash":"$deviceHash","deviceId":"$deviceHash","device_id":"$deviceHash"}"""
    }

    override fun buildHeaders(deviceId: String, requiresAuth: Boolean, nowMillis: Long): Map<String, String>? {
        val out = LinkedHashMap<String, String>()
        if (deviceId.isNotBlank()) out["X-Device-Id"] = deviceId
        if (requiresAuth) {
            val token = getActiveToken(nowMillis) ?: return null
            out["Authorization"] = "Bearer $token"
            out["X-Auth-Token"] = token
        }
        return out
    }

    override fun evaluateKeyResponse(
        httpCode: Int,
        rawBody: String,
        fallbackCredential: String,
        deviceHash: String,
        nowMillis: Long
    ): NativeKeyEval {
        if (httpCode >= 500 || httpCode <= 0) {
            return NativeKeyEval(NativeKeyStatus.NETWORK_ERROR)
        }
        val lower = rawBody.lowercase()
        return when {
            lower.contains("\"banned\":true") || lower.contains("device banned") ->
                NativeKeyEval(NativeKeyStatus.BANNED)
            lower.contains("\"expired\":true") || lower.contains("key expired") ->
                NativeKeyEval(NativeKeyStatus.EXPIRED)
            lower.contains("\"devicemismatch\":true") || lower.contains("another device") ->
                NativeKeyEval(NativeKeyStatus.DEVICE_LOCKED)
            httpCode in 200..299 && lower.contains("\"ok\":true") && lower.contains("\"valid\":true") -> {
                val tokMatch = Regex("\"token\"\\s*:\\s*\"([^\"]+)\"").find(rawBody)
                val durMatch = Regex("\"durationHours\"\\s*:\\s*(\\d+)").find(rawBody)
                val maxMatch = Regex("\"maxDevices\"\\s*:\\s*(\\d+)").find(rawBody)
                val dur = durMatch?.groupValues?.get(1)?.toIntOrNull()
                val expiry = dur?.let { nowMillis + it * 3_600_000L }
                NativeKeyEval(
                    status = NativeKeyStatus.APPROVED,
                    token = tokMatch?.groupValues?.get(1).orEmpty(),
                    expiresAtMillis = expiry,
                    durationHours = dur,
                    maxDevices = maxMatch?.groupValues?.get(1)?.toIntOrNull(),
                    deviceHash = deviceHash
                )
            }
            else -> NativeKeyEval(NativeKeyStatus.INVALID)
        }
    }

    override fun evaluateProtectedConfig(httpCode: Int, rawBody: String): NativeProtectedConfigEval {
        if (httpCode >= 500 || httpCode <= 0) {
            return NativeProtectedConfigEval(approved = false, banned = false, networkError = true)
        }
        val lower = rawBody.lowercase()
        if (lower.contains("\"banned\":true")) {
            return NativeProtectedConfigEval(approved = false, banned = true, networkError = false)
        }
        return if (httpCode in 200..299 && lower.contains("\"ok\":true")) {
            NativeProtectedConfigEval(approved = true, banned = false, networkError = false, durationHours = 24, maxDevices = 1, totalSteps = 6)
        } else {
            NativeProtectedConfigEval(approved = false, banned = false, networkError = false)
        }
    }

    override fun evaluateEnforcement(httpCode: Int, rawBody: String): NativeEnforcementStatus {
        val lower = rawBody.lowercase()
        return when {
            lower.contains("\"banned\":true") -> NativeEnforcementStatus.BANNED
            lower.contains("\"expired\":true") || httpCode == 401 -> NativeEnforcementStatus.EXPIRED
            httpCode == 403 -> NativeEnforcementStatus.INVALID
            else -> NativeEnforcementStatus.OK
        }
    }

    override fun commitSession(
        token: String,
        credentialCode: String,
        deviceId: String,
        issuedAtMs: Long,
        expiresAtMs: Long?,
        durationHours: Int?,
        maxDevices: Int?,
        configValidated: Boolean,
        configBanned: Boolean
    ): Boolean {
        if (!integrityStatus.isOk || token.isBlank() || credentialCode.isBlank() || !configValidated) {
            clearSession()
            return false
        }
        activeToken = token
        activeIssuedMs = issuedAtMs
        activeExpiryMs = expiresAtMs
        this.configValidated = configValidated
        this.configBanned = configBanned
        requireReauth = configBanned
        return !configBanned
    }

    override fun updateConfigState(validated: Boolean, banned: Boolean) {
        configValidated = validated
        configBanned = banned
        if (!validated || banned) requireReauth = true
    }

    override fun clearSession() {
        activeToken = null
        activeIssuedMs = 0L
        activeExpiryMs = null
        configValidated = false
        configBanned = false
        requireReauth = true
    }

    override fun lockForReauth() {
        clearSession()
    }

    override fun isReauthRequired(): Boolean {
        return requireReauth || activeToken.isNullOrBlank() || !integrityStatus.isOk
    }

    override fun verifyAppIdentity(context: Any?, allowDebuggable: Boolean): NativeIntegrityStatus {
        return integrityStatus
    }

    override fun getIntegrityStatus(): NativeIntegrityStatus = integrityStatus

    override fun isSignaturePinned(): Boolean = signaturePinned

    override fun isAuthorized(nowMillis: Long): Boolean {
        return checkAccessGate(nowMillis) == NativeGateStatus.GRANTED
    }

    override fun checkAccessGate(nowMillis: Long): NativeGateStatus {
        if (!integrityStatus.isOk) return NativeGateStatus.TAMPERED
        if (!activeToken.isNullOrBlank() && configBanned) return NativeGateStatus.BANNED
        if (requireReauth || activeToken.isNullOrBlank() || !configValidated) return NativeGateStatus.UNAUTHENTICATED
        if (activeIssuedMs > 0L && nowMillis + 60_000L < activeIssuedMs) return NativeGateStatus.EXPIRED
        val exp = activeExpiryMs
        if (exp != null && nowMillis >= exp) return NativeGateStatus.EXPIRED
        return NativeGateStatus.GRANTED
    }

    override fun getActiveToken(nowMillis: Long): String? {
        return if (isAuthorized(nowMillis)) activeToken else null
    }

    override fun computeDeviceHash(
        board: String?,
        brand: String?,
        device: String?,
        hardware: String?,
        model: String?,
        manufacturer: String?,
        androidId: String?
    ): String {
        val raw = listOf(board, brand, device, hardware, model, manufacturer, androidId)
            .joinToString("|") { it.orEmpty().trim().lowercase() }
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
