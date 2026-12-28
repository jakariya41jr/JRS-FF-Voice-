package com.example.auth

import com.example.network.ApiRequest
import com.example.network.AppVersionInterceptor
import com.example.network.AuthTokenInterceptor
import com.example.network.BackendConfig
import com.example.network.HttpClientExecutor
import com.example.network.SessionEnforcementInterceptor
import com.example.security.NativeKeyStatus
import com.example.security.NativeSecurityBridge
import com.example.security.SecurityCoreOps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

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
    const val SECURITY_LOCK =
        "নিরাপত্তা যাচাই ব্যর্থ হয়েছে। অনুগ্রহ করে অ্যাপটি বন্ধ করে আবার লগইন করুন।"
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

/**
 * Thin mapper delegating backend response evaluation and session status decisions
 * to the native C++ layer (`libjrs_core.so`).
 */
object KeyVerifyMapper {
    fun evaluateRawResponse(
        httpCode: Int,
        rawBody: String,
        fallbackCredential: String = "",
        deviceHash: String = "",
        nowMillis: Long = System.currentTimeMillis(),
        ops: SecurityCoreOps = NativeSecurityBridge
    ): KeyVerifyResult {
        val eval = ops.evaluateKeyResponse(
            httpCode = httpCode,
            rawBody = rawBody,
            fallbackCredential = fallbackCredential,
            deviceHash = deviceHash,
            nowMillis = nowMillis
        )
        return when (eval.status) {
            NativeKeyStatus.APPROVED -> {
                val session = AuthSession(
                    token = eval.token,
                    credentialCode = fallbackCredential,
                    deviceId = eval.deviceHash.ifEmpty { deviceHash },
                    issuedAtMillis = nowMillis,
                    expiresAtMillis = eval.expiresAtMillis,
                    durationHours = eval.durationHours,
                    maxDevices = eval.maxDevices
                )
                val defaultValidatedConfig = RemoteRuntimeConfig(
                    validated = true,
                    banned = false,
                    durationHours = eval.durationHours ?: 24,
                    maxDevices = eval.maxDevices ?: 1,
                    totalSteps = 6,
                    keyPrefix = ""
                )
                KeyVerifyResult.Success(session, defaultValidatedConfig)
            }
            NativeKeyStatus.BANNED ->
                KeyVerifyResult.Rejected(KeyVerifyMessages.DEVICE_BANNED, shouldClearSavedKey = true)
            NativeKeyStatus.EXPIRED ->
                KeyVerifyResult.Rejected(KeyVerifyMessages.EXPIRED_KEY, shouldClearSavedKey = true)
            NativeKeyStatus.DEVICE_LOCKED ->
                KeyVerifyResult.Rejected(KeyVerifyMessages.DEVICE_LOCKED_MISMATCH, shouldClearSavedKey = true)
            NativeKeyStatus.INVALID ->
                KeyVerifyResult.Rejected(KeyVerifyMessages.INVALID_KEY, shouldClearSavedKey = true)
            NativeKeyStatus.NETWORK_ERROR ->
                KeyVerifyResult.NetworkError(KeyVerifyMessages.NETWORK_ERROR)
        }
    }
}

/**
 * Thin backend API client delegating endpoint resolution, JSON payload creation,
 * header/token injection, and auth response evaluation to native C++ (`libjrs_core.so`).
 */
class AuthApiClient(
    private val sessionManager: SessionManager,
    private val coreOps: SecurityCoreOps = sessionManager.coreOps,
    private val onForceUpdateRequired: (ForceUpdateInfo) -> Unit = {},
    onSessionInvalidated: (String) -> Unit = {}
) {
    private val executor = HttpClientExecutor(
        interceptors = listOf(
            AppVersionInterceptor(),
            AuthTokenInterceptor(sessionManager, coreOps),
            SessionEnforcementInterceptor(
                sessionManager = sessionManager,
                coreOps = coreOps,
                onForceUpdateRequired = onForceUpdateRequired,
                onSessionInvalidated = onSessionInvalidated
            )
        )
    )

    suspend fun fetchDynamicLinks(deviceHash: String): DynamicLinks? = withContext(Dispatchers.IO) {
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

        val fallbackPayload = coreOps.buildPublicConfigPayload(deviceHash)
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

            val verifyPayload = coreOps.buildVerifyPayload(keyCode, deviceHash)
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
                    KeyVerifyMapper.evaluateRawResponse(
                        httpCode = response.httpCode,
                        rawBody = response.body,
                        fallbackCredential = keyCode,
                        deviceHash = deviceHash,
                        ops = coreOps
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
            val config = fetchProtectedRuntimeConfig(
                deviceHash = deviceHash,
                fallbackDefaults = approved.runtimeConfig,
                pendingAuthToken = approved.session.token
            )
            if (config == null) {
                sessionManager.clearSession(KeyVerifyMessages.NETWORK_ERROR)
                return@withContext KeyVerifyResult.NetworkError(KeyVerifyMessages.NETWORK_ERROR)
            }
            if (!config.validated || config.banned) {
                val reason = if (config.banned) KeyVerifyMessages.DEVICE_BANNED else KeyVerifyMessages.INVALID_KEY
                sessionManager.clearSession(reason)
                return@withContext KeyVerifyResult.Rejected(reason, shouldClearSavedKey = true)
            }

            if (!sessionManager.startSession(approved.session, config)) {
                val reason = sessionManager.sessionNotice.value ?: KeyVerifyMessages.INVALID_KEY
                return@withContext KeyVerifyResult.Rejected(reason, shouldClearSavedKey = true)
            }
            KeyVerifyResult.Success(approved.session, config)
        }

    suspend fun revalidateActiveSession(): KeyVerifyResult = withContext(Dispatchers.IO) {
        val gate = sessionManager.checkAccessGate()
        val current = sessionManager.session.value
        if (current == null || gate != com.example.security.NativeGateStatus.GRANTED || !current.isValid()) {
            val reason = when (gate) {
                com.example.security.NativeGateStatus.BANNED -> KeyVerifyMessages.DEVICE_BANNED
                com.example.security.NativeGateStatus.EXPIRED -> KeyVerifyMessages.EXPIRED_KEY
                com.example.security.NativeGateStatus.TAMPERED -> KeyVerifyMessages.SECURITY_LOCK
                else -> KeyVerifyMessages.SESSION_EXPIRED_LOGIN_REQUIRED
            }
            sessionManager.clearSession(reason)
            return@withContext KeyVerifyResult.Rejected(
                reason,
                shouldClearSavedKey = gate != com.example.security.NativeGateStatus.UNAUTHENTICATED
            )
        }

        val verifyPayload = coreOps.buildVerifyPayload(current.credentialCode, current.deviceId)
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
            KeyVerifyMapper.evaluateRawResponse(
                httpCode = response.httpCode,
                rawBody = response.body,
                fallbackCredential = current.credentialCode,
                deviceHash = current.deviceId,
                ops = coreOps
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
                val config = fetchProtectedRuntimeConfig(
                    deviceHash = current.deviceId,
                    fallbackDefaults = verifyResult.runtimeConfig,
                    pendingAuthToken = null
                ) ?: return@withContext KeyVerifyResult.NetworkError(KeyVerifyMessages.NETWORK_ERROR)
                if (!config.validated || config.banned) {
                    val reason = if (config.banned) KeyVerifyMessages.DEVICE_BANNED else KeyVerifyMessages.SESSION_EXPIRED_LOGIN_REQUIRED
                    sessionManager.clearSession(reason)
                    KeyVerifyResult.Rejected(reason, shouldClearSavedKey = true)
                } else {
                    if (!sessionManager.startSession(verifyResult.session, config)) {
                        val reason = sessionManager.sessionNotice.value ?: KeyVerifyMessages.SESSION_EXPIRED_LOGIN_REQUIRED
                        KeyVerifyResult.Rejected(reason, shouldClearSavedKey = true)
                    } else {
                        KeyVerifyResult.Success(verifyResult.session, config)
                    }
                }
            }
        }
    }

    private fun fetchProtectedRuntimeConfig(
        deviceHash: String,
        fallbackDefaults: RemoteRuntimeConfig,
        pendingAuthToken: String? = null
    ): RemoteRuntimeConfig? {
        return try {
            val payload = coreOps.buildPublicConfigPayload(deviceHash)
            val preCommitHeaders = if (!pendingAuthToken.isNullOrBlank()) {
                mapOf(
                    "Authorization" to "Bearer $pendingAuthToken",
                    "X-Auth-Token" to pendingAuthToken
                )
            } else {
                emptyMap()
            }
            val response = executor.execute(
                ApiRequest(
                    url = BackendConfig.publicConfigEndpoint,
                    method = "POST",
                    headers = preCommitHeaders,
                    body = payload,
                    requiresAuthToken = pendingAuthToken.isNullOrBlank(),
                    deviceId = deviceHash
                )
            )
            val eval = coreOps.evaluateProtectedConfig(response.httpCode, response.body)
            when {
                eval.networkError -> null
                !eval.approved -> fallbackDefaults.copy(validated = false, banned = eval.banned)
                else -> RemoteRuntimeConfig(
                    validated = true,
                    banned = false,
                    durationHours = if (eval.durationHours > 0) eval.durationHours else fallbackDefaults.durationHours,
                    maxDevices = if (eval.maxDevices > 0) eval.maxDevices else fallbackDefaults.maxDevices,
                    totalSteps = if (eval.totalSteps > 0) eval.totalSteps else fallbackDefaults.totalSteps,
                    keyPrefix = eval.keyPrefix,
                    supportLink = null
                )
            }
        } catch (_: Throwable) {
            null
        }
    }
}
