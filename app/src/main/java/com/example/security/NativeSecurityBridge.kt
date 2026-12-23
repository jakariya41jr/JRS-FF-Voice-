package com.example.security

/**
 * Outcome codes produced by native C++ evaluation routines.
 */
enum class NativeKeyStatus(val code: Int) {
    APPROVED(0),
    INVALID(1),
    EXPIRED(2),
    DEVICE_LOCKED(3),
    BANNED(4),
    NETWORK_ERROR(5);

    companion object {
        fun fromCode(raw: String?): NativeKeyStatus {
            val id = raw?.toIntOrNull() ?: NETWORK_ERROR.code
            return entries.firstOrNull { it.code == id } ?: NETWORK_ERROR
        }
    }
}

enum class NativeGateStatus(val code: Int) {
    GRANTED(0),
    UNAUTHENTICATED(1),
    EXPIRED(2),
    BANNED(3),
    TAMPERED(4);

    companion object {
        fun fromCode(code: Int): NativeGateStatus {
            return entries.firstOrNull { it.code == code } ?: TAMPERED
        }
    }
}

enum class NativeIntegrityStatus(val code: Int) {
    VERIFIED(0),
    PACKAGE_MISMATCH(1),
    SIGNATURE_MISMATCH(2),
    TAMPER_DETECTED(3),
    UNAVAILABLE(4);

    val isOk: Boolean get() = this == VERIFIED

    companion object {
        fun fromCode(code: Int): NativeIntegrityStatus {
            return entries.firstOrNull { it.code == code } ?: UNAVAILABLE
        }
    }
}

enum class NativeEnforcementStatus(val code: Int) {
    OK(0),
    INVALID(1),
    EXPIRED(2),
    BANNED(3);

    companion object {
        fun fromCode(code: Int): NativeEnforcementStatus {
            return entries.firstOrNull { it.code == code } ?: INVALID
        }
    }
}

data class NativeKeyEval(
    val status: NativeKeyStatus,
    val token: String = "",
    val expiresAtMillis: Long? = null,
    val durationHours: Int? = null,
    val maxDevices: Int? = null,
    val deviceHash: String = ""
)

data class NativeProtectedConfigEval(
    val approved: Boolean,
    val banned: Boolean,
    val networkError: Boolean,
    val durationHours: Int = 0,
    val maxDevices: Int = 0,
    val totalSteps: Int = 0,
    val keyPrefix: String = ""
)

interface SecurityCoreOps {
    fun buildEndpoint(baseUrl: String, kind: Int): String
    fun buildVerifyPayload(keyCode: String, deviceHash: String): String
    fun buildPublicConfigPayload(deviceHash: String): String
    fun buildHeaders(deviceId: String, requiresAuth: Boolean, nowMillis: Long): Map<String, String>?
    fun evaluateKeyResponse(
        httpCode: Int,
        rawBody: String,
        fallbackCredential: String,
        deviceHash: String,
        nowMillis: Long
    ): NativeKeyEval
    fun evaluateProtectedConfig(httpCode: Int, rawBody: String): NativeProtectedConfigEval
    fun evaluateEnforcement(httpCode: Int, rawBody: String): NativeEnforcementStatus
    fun commitSession(
        token: String,
        credentialCode: String,
        deviceId: String,
        issuedAtMs: Long,
        expiresAtMs: Long?,
        durationHours: Int?,
        maxDevices: Int?,
        configValidated: Boolean,
        configBanned: Boolean
    ): Boolean
    fun updateConfigState(validated: Boolean, banned: Boolean)
    fun clearSession()
    fun lockForReauth()
    fun isReauthRequired(): Boolean
    fun verifyAppIdentity(context: Any?, allowDebuggable: Boolean): NativeIntegrityStatus
    fun getIntegrityStatus(): NativeIntegrityStatus
    fun isSignaturePinned(): Boolean
    fun isAuthorized(nowMillis: Long): Boolean
    fun checkAccessGate(nowMillis: Long): NativeGateStatus
    fun getActiveToken(nowMillis: Long): String?
    fun computeDeviceHash(
        board: String?,
        brand: String?,
        device: String?,
        hardware: String?,
        model: String?,
        manufacturer: String?,
        androidId: String?
    ): String
}

/**
 * Thin Kotlin JNI bridge to `libjrs_core.so`.
 * Contains zero endpoint paths, header keys, auth field constants, or validation logic.
 * Fails closed whenever the native library is unavailable.
 */
object NativeSecurityBridge : SecurityCoreOps {
    const val ENDPOINT_CONFIG = 0
    const val ENDPOINT_API_INDEX = 1
    const val ENDPOINT_PORTAL = 2

    val isLoaded: Boolean = try {
        System.loadLibrary("jrs_core")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    } catch (_: SecurityException) {
        false
    }

    override fun buildEndpoint(baseUrl: String, kind: Int): String {
        if (!isLoaded) return baseUrl.trimEnd('/')
        return nativeBuildEndpoint(baseUrl, kind)
    }

    override fun buildVerifyPayload(keyCode: String, deviceHash: String): String {
        if (!isLoaded) return "{}"
        return nativeBuildVerifyPayload(keyCode, deviceHash)
    }

    override fun buildPublicConfigPayload(deviceHash: String): String {
        if (!isLoaded) return "{}"
        return nativeBuildPublicConfigPayload(deviceHash)
    }

    override fun buildHeaders(
        deviceId: String,
        requiresAuth: Boolean,
        nowMillis: Long
    ): Map<String, String>? {
        if (!isLoaded) return if (requiresAuth) null else emptyMap()
        val flat = nativeBuildHeaders(deviceId, requiresAuth, nowMillis) ?: return null
        val map = LinkedHashMap<String, String>(flat.size / 2)
        var i = 0
        while (i + 1 < flat.size) {
            map[flat[i]] = flat[i + 1]
            i += 2
        }
        return map
    }

    override fun evaluateKeyResponse(
        httpCode: Int,
        rawBody: String,
        fallbackCredential: String,
        deviceHash: String,
        nowMillis: Long
    ): NativeKeyEval {
        if (!isLoaded) return NativeKeyEval(status = NativeKeyStatus.NETWORK_ERROR)
        val arr = nativeEvaluateKeyResponse(httpCode, rawBody, fallbackCredential, deviceHash, nowMillis)
        if (arr.size < 6) return NativeKeyEval(status = NativeKeyStatus.NETWORK_ERROR)
        val status = NativeKeyStatus.fromCode(arr[0])
        val expiryLong = arr[2].toLongOrNull()?.takeIf { it > 0L }
        val duration = arr[3].toIntOrNull()?.takeIf { it > 0 }
        val maxDev = arr[4].toIntOrNull()?.takeIf { it > 0 }
        return NativeKeyEval(
            status = status,
            token = arr[1],
            expiresAtMillis = expiryLong,
            durationHours = duration,
            maxDevices = maxDev,
            deviceHash = arr[5]
        )
    }

    override fun evaluateProtectedConfig(httpCode: Int, rawBody: String): NativeProtectedConfigEval {
        if (!isLoaded) return NativeProtectedConfigEval(approved = false, banned = false, networkError = true)
        val arr = nativeEvaluateProtectedConfig(httpCode, rawBody)
        if (arr.size < 6) {
            return NativeProtectedConfigEval(approved = false, banned = false, networkError = true)
        }
        return when (arr[0]) {
            "OK" -> NativeProtectedConfigEval(
                approved = true,
                banned = false,
                networkError = false,
                durationHours = arr[2].toIntOrNull() ?: 0,
                maxDevices = arr[3].toIntOrNull() ?: 0,
                totalSteps = arr[4].toIntOrNull() ?: 0,
                keyPrefix = arr[5]
            )
            "REJECTED" -> NativeProtectedConfigEval(
                approved = false,
                banned = arr[1] == "1",
                networkError = false
            )
            else -> NativeProtectedConfigEval(
                approved = false,
                banned = false,
                networkError = true
            )
        }
    }

    override fun evaluateEnforcement(httpCode: Int, rawBody: String): NativeEnforcementStatus {
        if (!isLoaded) return NativeEnforcementStatus.INVALID
        return NativeEnforcementStatus.fromCode(nativeEvaluateEnforcement(httpCode, rawBody))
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
        if (!isLoaded) return false
        return nativeCommitSession(
            token = token,
            credentialCode = credentialCode,
            deviceId = deviceId,
            issuedAtMs = issuedAtMs,
            expiresAtMs = expiresAtMs ?: 0L,
            durationHours = durationHours ?: 0,
            maxDevices = maxDevices ?: 0,
            configValidated = configValidated,
            configBanned = configBanned
        )
    }

    override fun updateConfigState(validated: Boolean, banned: Boolean) {
        if (!isLoaded) return
        nativeUpdateConfigState(validated, banned)
    }

    override fun clearSession() {
        if (!isLoaded) return
        nativeClearSession()
    }

    override fun lockForReauth() {
        if (!isLoaded) return
        nativeLockForReauth()
    }

    override fun isReauthRequired(): Boolean {
        if (!isLoaded) return true
        return nativeIsReauthRequired()
    }

    override fun verifyAppIdentity(context: Any?, allowDebuggable: Boolean): NativeIntegrityStatus {
        if (!isLoaded) return NativeIntegrityStatus.UNAVAILABLE
        val androidContext = context as? android.content.Context ?: return NativeIntegrityStatus.UNAVAILABLE
        return NativeIntegrityStatus.fromCode(nativeVerifyAppIdentity(androidContext, allowDebuggable))
    }

    override fun getIntegrityStatus(): NativeIntegrityStatus {
        if (!isLoaded) return NativeIntegrityStatus.UNAVAILABLE
        return NativeIntegrityStatus.fromCode(nativeGetIntegrityStatus())
    }

    override fun isSignaturePinned(): Boolean {
        if (!isLoaded) return false
        return nativeIsSignaturePinned()
    }

    override fun isAuthorized(nowMillis: Long): Boolean {
        if (!isLoaded) return false
        return nativeIsAuthorized(nowMillis)
    }

    override fun checkAccessGate(nowMillis: Long): NativeGateStatus {
        if (!isLoaded) return NativeGateStatus.TAMPERED
        return NativeGateStatus.fromCode(nativeCheckAccessGate(nowMillis))
    }

    override fun getActiveToken(nowMillis: Long): String? {
        if (!isLoaded) return null
        return nativeGetActiveToken(nowMillis)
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
        if (!isLoaded) return ""
        return nativeComputeDeviceHash(
            board.orEmpty(),
            brand.orEmpty(),
            device.orEmpty(),
            hardware.orEmpty(),
            model.orEmpty(),
            manufacturer.orEmpty(),
            androidId.orEmpty()
        )
    }

    @JvmStatic
    private external fun nativeBuildEndpoint(baseUrl: String, kind: Int): String

    @JvmStatic
    private external fun nativeBuildVerifyPayload(keyCode: String, deviceHash: String): String

    @JvmStatic
    private external fun nativeBuildPublicConfigPayload(deviceHash: String): String

    @JvmStatic
    private external fun nativeBuildHeaders(
        deviceId: String,
        requiresAuth: Boolean,
        nowMillis: Long
    ): Array<String>?

    @JvmStatic
    private external fun nativeEvaluateKeyResponse(
        httpCode: Int,
        rawBody: String,
        fallbackCredential: String,
        deviceHash: String,
        nowMillis: Long
    ): Array<String>

    @JvmStatic
    private external fun nativeEvaluateProtectedConfig(
        httpCode: Int,
        rawBody: String
    ): Array<String>

    @JvmStatic
    private external fun nativeEvaluateEnforcement(
        httpCode: Int,
        rawBody: String
    ): Int

    @JvmStatic
    private external fun nativeCommitSession(
        token: String,
        credentialCode: String,
        deviceId: String,
        issuedAtMs: Long,
        expiresAtMs: Long,
        durationHours: Int,
        maxDevices: Int,
        configValidated: Boolean,
        configBanned: Boolean
    ): Boolean

    @JvmStatic
    private external fun nativeUpdateConfigState(validated: Boolean, banned: Boolean)

    @JvmStatic
    private external fun nativeClearSession()

    @JvmStatic
    private external fun nativeLockForReauth()

    @JvmStatic
    private external fun nativeIsReauthRequired(): Boolean

    @JvmStatic
    private external fun nativeVerifyAppIdentity(
        context: android.content.Context,
        allowDebuggable: Boolean
    ): Int

    @JvmStatic
    private external fun nativeGetIntegrityStatus(): Int

    @JvmStatic
    private external fun nativeIsSignaturePinned(): Boolean

    @JvmStatic
    private external fun nativeIsAuthorized(nowMillis: Long): Boolean

    @JvmStatic
    private external fun nativeCheckAccessGate(nowMillis: Long): Int

    @JvmStatic
    private external fun nativeGetActiveToken(nowMillis: Long): String?

    @JvmStatic
    private external fun nativeComputeDeviceHash(
        board: String,
        brand: String,
        device: String,
        hardware: String,
        model: String,
        manufacturer: String,
        androidId: String
    ): String
}
