package com.example.auth

import com.example.network.ApiRequest
import com.example.network.AuthTokenInterceptor
import com.example.network.BackendConfig
import com.example.network.HttpClientExecutor
import com.example.network.SessionEnforcementInterceptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * User-facing Bengali messages for credential verification and session enforcement.
 */
object KeyVerifyMessages {
    const val EMPTY_KEY = "অনুগ্রহ করে আপনার Access Key লিখুন।"
    const val INVALID_KEY =
        "আপনার Key-টি ভুল অথবা নিষ্ক্রিয়। সঠিক Key দিন অথবা Get Key থেকে নতুন Key সংগ্রহ করুন।"
    const val EXPIRED_KEY =
        "আপনার Key-টির মেয়াদ শেষ হয়ে গেছে। অনুগ্রহ করে নতুন Key সংগ্রহ করে আবার লগইন করুন।"
    const val DEVICE_LOCKED_MISMATCH =
        "এই Key-টি অন্য একটি ডিভাইসে লক করা আছে অথবা ডিভাইস লিমিট পূর্ণ হয়েছে। এই ডিভাইসে ব্যবহার করা যাবে না।"
    const val DEVICE_BANNED = "আপনার ডিভাইসটি ব্লক করা হয়েছে।"
    const val SESSION_EXPIRED_LOGIN_REQUIRED =
        "সেশন মেয়াদোত্তীর্ণ বা অকার্যকর হয়েছে। অনুগ্রহ করে আবার লগইন করুন।"
    const val NETWORK_ERROR =
        "সার্ভারের সাথে সংযোগ করা যাচ্ছে না। অনুগ্রহ করে ইন্টারনেট সংযোগ পরীক্ষা করে আবার চেষ্টা করুন।"
    const val SESSION_ACTIVE = "সেশন সফলভাবে যাচাই হয়েছে।"
}

sealed class KeyVerifyResult {
    data class Success(
        val session: AuthSession,
        val runtimeConfig: RemoteRuntimeConfig
    ) : KeyVerifyResult()

    data class Rejected(
        val message: String,
        val shouldClearSavedKey: Boolean = true
    ) : KeyVerifyResult()

    data class NetworkError(val message: String) : KeyVerifyResult()
}

data class ParsedKeyResponse(
    val httpCode: Int,
    val ok: Boolean? = null,
    val valid: Boolean? = null,
    val banned: Boolean? = null,
    val expired: Boolean? = null,
    val locked: Boolean? = null,
    val deviceMismatch: Boolean? = null,
    val message: String? = null,
    val error: String? = null,
    val token: String? = null,
    val durationHours: Int? = null,
    val maxDevices: Int? = null,
    val expiresAtMillis: Long? = null
)

object KeyVerifyMapper {
    fun evaluateResponse(
        fields: ParsedKeyResponse,
        fallbackCredential: String = "",
        deviceHash: String = "",
        nowMillis: Long = System.currentTimeMillis()
    ): KeyVerifyResult {
        val rawMsg = (fields.message ?: fields.error).orEmpty().trim().lowercase()

        if (fields.banned == true ||
            rawMsg.contains("banned") ||
            rawMsg.contains("block") ||
            rawMsg.contains("ব্লক")
        ) {
            return KeyVerifyResult.Rejected(KeyVerifyMessages.DEVICE_BANNED, shouldClearSavedKey = true)
        }

        if (fields.expired == true ||
            rawMsg.contains("expired") ||
            rawMsg.contains("expire") ||
            rawMsg.contains("মেয়াদ") ||
            rawMsg.contains("মেয়াদ")
        ) {
            return KeyVerifyResult.Rejected(KeyVerifyMessages.EXPIRED_KEY, shouldClearSavedKey = true)
        }

        if (fields.deviceMismatch == true ||
            fields.locked == true ||
            rawMsg.contains("limit") ||
            rawMsg.contains("max device") ||
            rawMsg.contains("maxdevice") ||
            rawMsg.contains("another device") ||
            rawMsg.contains("different device") ||
            rawMsg.contains("other device") ||
            rawMsg.contains("wrong device") ||
            rawMsg.contains("device mismatch") ||
            rawMsg.contains("mismatch") ||
            rawMsg.contains("already bound") ||
            rawMsg.contains("used on") ||
            rawMsg.contains("device lock") ||
            rawMsg.contains("অন্য ডিভাইস")
        ) {
            return KeyVerifyResult.Rejected(
                KeyVerifyMessages.DEVICE_LOCKED_MISMATCH,
                shouldClearSavedKey = true
            )
        }

        val isApproved = fields.httpCode in 200..299 &&
            fields.ok != false &&
            fields.valid != false &&
            fields.locked != true &&
            fields.deviceMismatch != true &&
            (fields.ok == true || fields.valid == true)

        if (isApproved) {
            val resolvedToken = fields.token?.takeIf { it.isNotBlank() } ?: fallbackCredential
            val resolvedExpiry = fields.expiresAtMillis ?: fields.durationHours?.takeIf { it > 0 }?.let { hours ->
                nowMillis + hours * 3_600_000L
            }
            val session = AuthSession(
                token = resolvedToken,
                credentialCode = fallbackCredential,
                deviceId = deviceHash,
                issuedAtMillis = nowMillis,
                expiresAtMillis = resolvedExpiry,
                durationHours = fields.durationHours,
                maxDevices = fields.maxDevices
            )
            val defaultValidatedConfig = RemoteRuntimeConfig(
                validated = true,
                banned = false,
                durationHours = fields.durationHours ?: 24,
                maxDevices = fields.maxDevices ?: 1,
                totalSteps = 6,
                keyPrefix = ""
            )
            return KeyVerifyResult.Success(session, defaultValidatedConfig)
        }

        if (fields.httpCode in setOf(400, 401, 403, 409, 423) ||
            fields.ok == false ||
            fields.valid == false
        ) {
            return KeyVerifyResult.Rejected(KeyVerifyMessages.INVALID_KEY, shouldClearSavedKey = true)
        }

        return KeyVerifyResult.NetworkError(KeyVerifyMessages.NETWORK_ERROR)
    }
}

/**
 * Backend API client using the NetworkInterceptor pipeline so protected requests
 * attach the active in-memory auth token while config sync stays isolated from auth keys/tokens.
 */
class AuthApiClient(
    private val sessionManager: SessionManager,
    onSessionInvalidated: (String) -> Unit = {}
) {
    private val executor = HttpClientExecutor(
        interceptors = listOf(
            AuthTokenInterceptor(sessionManager),
            SessionEnforcementInterceptor(sessionManager, onSessionInvalidated)
        )
    )

    /**
     * Fetches the latest dynamic links from the backend (`GET /config` first, falling back
     * to `POST /api/index` `action=get_public_config` if `/config` is unavailable).
     * Never modifies saved Gate Keys or active auth tokens.
     */
    suspend fun fetchDynamicLinks(deviceHash: String): DynamicLinks? = withContext(Dispatchers.IO) {
        // 1. Primary: GET /config
        val configResponse = runCatching {
            executor.execute(
                ApiRequest(
                    url = BackendConfig.configEndpoint,
                    method = "GET",
                    requiresAuthToken = false,
                    deviceId = deviceHash
                )
            )
        }.getOrNull()

        if (configResponse != null && configResponse.httpCode in 200..299) {
            DynamicLinkParser.parseConfigResponse(
                rawJson = configResponse.body,
                fallbackGetKeyPortalUrl = BackendConfig.getKeyPortalUrl
            )?.let { return@withContext it }
        }

        // 2. Fallback: POST /api/index {"action":"get_public_config", ...}
        val fallbackPayload = JSONObject().apply {
            put("action", ACTION_PUBLIC_CONFIG)
            put("device_hash", deviceHash)
            put("deviceId", deviceHash)
        }.toString()

        val publicResponse = runCatching {
            executor.execute(
                ApiRequest(
                    url = BackendConfig.publicConfigEndpoint,
                    method = "POST",
                    body = fallbackPayload,
                    requiresAuthToken = false,
                    deviceId = deviceHash
                )
            )
        }.getOrNull()

        if (publicResponse != null && publicResponse.httpCode in 200..299) {
            return@withContext DynamicLinkParser.parseConfigResponse(
                rawJson = publicResponse.body,
                fallbackGetKeyPortalUrl = BackendConfig.getKeyPortalUrl
            )
        }

        null
    }

    suspend fun verifyAndStartSession(keyCode: String, deviceHash: String): KeyVerifyResult =
        withContext(Dispatchers.IO) {
            sessionManager.clearSession(null)

            val verifyPayload = JSONObject().apply {
                put("action", ACTION_VERIFY_KEY)
                put("key", keyCode)
                put("code", keyCode)
                put("device_hash", deviceHash)
                put("deviceId", deviceHash)
            }.toString()

            var verifyResult: KeyVerifyResult = KeyVerifyResult.NetworkError(KeyVerifyMessages.NETWORK_ERROR)
            repeat(BackendConfig.MAX_RETRY_ATTEMPTS) { attempt ->
                verifyResult = try {
                    val response = executor.execute(
                        ApiRequest(
                            url = BackendConfig.verifyKeyEndpoint,
                            method = "POST",
                            body = verifyPayload,
                            requiresAuthToken = false,
                            deviceId = deviceHash
                        )
                    )
                    val parsed = parseKeyResponse(response.httpCode, response.body)
                    KeyVerifyMapper.evaluateResponse(
                        fields = parsed,
                        fallbackCredential = keyCode,
                        deviceHash = deviceHash
                    )
                } catch (_: Throwable) {
                    KeyVerifyResult.NetworkError(KeyVerifyMessages.NETWORK_ERROR)
                }
                if (verifyResult !is KeyVerifyResult.NetworkError) return@repeat
                if (attempt < BackendConfig.MAX_RETRY_ATTEMPTS - 1) {
                    delay(BackendConfig.RETRY_DELAY_MS)
                }
            }

            if (verifyResult !is KeyVerifyResult.Success) {
                return@withContext verifyResult
            }

            val approved = verifyResult as KeyVerifyResult.Success
            sessionManager.startSession(approved.session, approved.runtimeConfig.copy(validated = false))

            val config = fetchProtectedRuntimeConfig(deviceHash, approved.runtimeConfig)
            if (config == null) {
                sessionManager.clearSession(KeyVerifyMessages.NETWORK_ERROR)
                return@withContext KeyVerifyResult.NetworkError(KeyVerifyMessages.NETWORK_ERROR)
            }
            if (!config.validated || config.banned) {
                val reason = if (config.banned) KeyVerifyMessages.DEVICE_BANNED else KeyVerifyMessages.INVALID_KEY
                sessionManager.clearSession(reason)
                return@withContext KeyVerifyResult.Rejected(reason, shouldClearSavedKey = true)
            }

            sessionManager.startSession(approved.session, config)
            KeyVerifyResult.Success(approved.session, config)
        }

    suspend fun revalidateActiveSession(): KeyVerifyResult = withContext(Dispatchers.IO) {
        val current = sessionManager.session.value
        if (current == null || !current.isValid()) {
            sessionManager.clearSession(KeyVerifyMessages.EXPIRED_KEY)
            return@withContext KeyVerifyResult.Rejected(KeyVerifyMessages.EXPIRED_KEY, shouldClearSavedKey = true)
        }

        val verifyPayload = JSONObject().apply {
            put("action", ACTION_VERIFY_KEY)
            put("key", current.credentialCode)
            put("code", current.credentialCode)
            put("device_hash", current.deviceId)
            put("deviceId", current.deviceId)
        }.toString()

        val verifyResult = try {
            val response = executor.execute(
                ApiRequest(
                    url = BackendConfig.verifyKeyEndpoint,
                    method = "POST",
                    body = verifyPayload,
                    requiresAuthToken = true,
                    deviceId = current.deviceId
                )
            )
            val parsed = parseKeyResponse(response.httpCode, response.body)
            KeyVerifyMapper.evaluateResponse(
                fields = parsed,
                fallbackCredential = current.credentialCode,
                deviceHash = current.deviceId
            )
        } catch (_: Throwable) {
            KeyVerifyResult.NetworkError(KeyVerifyMessages.NETWORK_ERROR)
        }

        when (verifyResult) {
            is KeyVerifyResult.Rejected -> {
                sessionManager.clearSession(verifyResult.message)
                verifyResult
            }
            is KeyVerifyResult.NetworkError -> verifyResult
            is KeyVerifyResult.Success -> {
                val config = fetchProtectedRuntimeConfig(current.deviceId, verifyResult.runtimeConfig)
                    ?: return@withContext KeyVerifyResult.NetworkError(KeyVerifyMessages.NETWORK_ERROR)
                if (!config.validated || config.banned) {
                    val reason = if (config.banned) KeyVerifyMessages.DEVICE_BANNED else KeyVerifyMessages.SESSION_EXPIRED_LOGIN_REQUIRED
                    sessionManager.clearSession(reason)
                    KeyVerifyResult.Rejected(reason, shouldClearSavedKey = true)
                } else {
                    sessionManager.startSession(verifyResult.session, config)
                    KeyVerifyResult.Success(verifyResult.session, config)
                }
            }
        }
    }

    private fun fetchProtectedRuntimeConfig(
        deviceHash: String,
        fallbackDefaults: RemoteRuntimeConfig
    ): RemoteRuntimeConfig? {
        return try {
            val payload = JSONObject().apply {
                put("action", ACTION_PUBLIC_CONFIG)
                put("device_hash", deviceHash)
                put("deviceId", deviceHash)
            }.toString()

            val response = executor.execute(
                ApiRequest(
                    url = BackendConfig.publicConfigEndpoint,
                    method = "POST",
                    body = payload,
                    requiresAuthToken = true,
                    deviceId = deviceHash
                )
            )

            if (response.httpCode !in 200..299) {
                return if (response.httpCode == 401 || response.httpCode == 403) {
                    fallbackDefaults.copy(validated = false)
                } else {
                    null
                }
            }

            val json = JSONObject(response.body)
            val ok = json.optNullableBoolean("ok") ?: false
            val banned = json.optNullableBoolean("banned") ?: false
            if (!ok || banned) {
                return fallbackDefaults.copy(validated = false, banned = banned)
            }

            val autoCfg = json.optJSONObject("autoKeyConfig")

            RemoteRuntimeConfig(
                validated = true,
                banned = false,
                durationHours = autoCfg?.optInt("durationHours", fallbackDefaults.durationHours)
                    ?: fallbackDefaults.durationHours,
                maxDevices = autoCfg?.optInt("maxDevices", fallbackDefaults.maxDevices)
                    ?: fallbackDefaults.maxDevices,
                totalSteps = autoCfg?.optInt("totalSteps", fallbackDefaults.totalSteps)
                    ?: fallbackDefaults.totalSteps,
                keyPrefix = autoCfg?.optString("prefix", "") ?: "",
                supportLink = null
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun parseKeyResponse(code: Int, rawBody: String): ParsedKeyResponse {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return ParsedKeyResponse(httpCode = code)

        return try {
            val json = JSONObject(trimmed)
            ParsedKeyResponse(
                httpCode = code,
                ok = json.optNullableBoolean("ok") ?: json.optNullableBoolean("success"),
                valid = json.optNullableBoolean("valid"),
                banned = json.optNullableBoolean("banned"),
                expired = json.optNullableBoolean("expired"),
                locked = json.optNullableBoolean("locked"),
                deviceMismatch = json.optNullableBoolean("device_mismatch")
                    ?: json.optNullableBoolean("deviceMismatch"),
                message = json.optNullableString("message")
                    ?: json.optNullableString("msg")
                    ?: json.optNullableString("reason"),
                error = json.optNullableString("error"),
                token = json.optNullableString("token")
                    ?: json.optNullableString("sessionToken")
                    ?: json.optNullableString("accessToken"),
                durationHours = json.optNullableInt("durationHours"),
                maxDevices = json.optNullableInt("maxDevices"),
                expiresAtMillis = json.optNullableLong("expiresAt")
            )
        } catch (_: Throwable) {
            ParsedKeyResponse(httpCode = code, message = trimmed.take(240))
        }
    }

    private fun JSONObject.optNullableBoolean(key: String): Boolean? {
        if (!has(key) || isNull(key)) return null
        return when (val v = opt(key)) {
            is Boolean -> v
            is String -> when (v.trim().lowercase()) {
                "true", "1", "yes" -> true
                "false", "0", "no" -> false
                else -> null
            }
            is Number -> v.toInt() != 0
            else -> null
        }
    }

    private fun JSONObject.optNullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key, "").takeIf { it.isNotBlank() }
    }

    private fun JSONObject.optNullableInt(key: String): Int? {
        if (!has(key) || isNull(key)) return null
        return when (val v = opt(key)) {
            is Number -> v.toInt()
            is String -> v.trim().toIntOrNull()
            else -> null
        }
    }

    private fun JSONObject.optNullableLong(key: String): Long? {
        if (!has(key) || isNull(key)) return null
        return when (val v = opt(key)) {
            is Number -> v.toLong()
            is String -> v.trim().toLongOrNull()
            else -> null
        }
    }

    companion object {
        private const val ACTION_VERIFY_KEY = "verify_key"
        private const val ACTION_PUBLIC_CONFIG = "get_public_config"
    }
}
