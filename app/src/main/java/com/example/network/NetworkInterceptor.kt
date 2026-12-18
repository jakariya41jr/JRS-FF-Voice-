package com.example.network

import com.example.auth.KeyVerifyMessages
import com.example.auth.SessionManager
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.HttpsURLConnection

data class ApiRequest(
    val url: String,
    val method: String = "POST",
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
    val requiresAuthToken: Boolean = true,
    val deviceId: String = ""
)

data class ApiResponse(
    val httpCode: Int,
    val body: String
)

interface NetworkInterceptor {
    fun intercept(chain: NetworkChain): ApiResponse
}

interface NetworkChain {
    fun request(): ApiRequest
    fun proceed(request: ApiRequest): ApiResponse
}

/**
 * Automatically injects the current in-memory auth token into every outgoing API/data request.
 */
class AuthTokenInterceptor(
    private val sessionManager: SessionManager
) : NetworkInterceptor {
    override fun intercept(chain: NetworkChain): ApiResponse {
        val original = chain.request()
        val updatedHeaders = original.headers.toMutableMap()
        updatedHeaders["Accept"] = "application/json"
        updatedHeaders["Cache-Control"] = "no-cache, no-store, must-revalidate"
        updatedHeaders["Pragma"] = "no-cache"

        if (original.deviceId.isNotBlank()) {
            updatedHeaders["X-Device-Id"] = original.deviceId
        }

        val token = sessionManager.currentTokenOrNull()
        if (!token.isNullOrBlank()) {
            updatedHeaders["Authorization"] = "Bearer $token"
            updatedHeaders["X-Auth-Token"] = token
        } else if (original.requiresAuthToken) {
            sessionManager.clearSession(KeyVerifyMessages.SESSION_EXPIRED_LOGIN_REQUIRED)
            return ApiResponse(
                httpCode = 401,
                body = """{"ok":false,"valid":false,"expired":true,"message":"Session token missing"}"""
            )
        }

        return chain.proceed(original.copy(headers = updatedHeaders))
    }
}

/**
 * Validates responses on protected calls and immediately clears the session if
 * the server reports an invalid, blocked, or expired token.
 */
class SessionEnforcementInterceptor(
    private val sessionManager: SessionManager,
    private val onSessionInvalidated: (String) -> Unit
) : NetworkInterceptor {
    override fun intercept(chain: NetworkChain): ApiResponse {
        val request = chain.request()
        val response = chain.proceed(request)

        if (!request.requiresAuthToken) {
            return response
        }

        val trimmed = response.body.trim()
        val okFlag = extractBooleanField(trimmed, "ok") ?: extractBooleanField(trimmed, "success")
        val validFlag = extractBooleanField(trimmed, "valid")
        val expiredFlag = extractBooleanField(trimmed, "expired") == true
        val bannedFlag = extractBooleanField(trimmed, "banned") == true
        val lowerBody = trimmed.lowercase()

        val unauthorizedStatus = response.httpCode == 401 || response.httpCode == 403
        val rejectedPayload = okFlag == false || validFlag == false || expiredFlag || bannedFlag

        if (unauthorizedStatus || rejectedPayload) {
            val notice = when {
                bannedFlag || lowerBody.contains("banned") || lowerBody.contains("blocked") ->
                    KeyVerifyMessages.DEVICE_BANNED
                expiredFlag || lowerBody.contains("expired") ->
                    KeyVerifyMessages.EXPIRED_KEY
                else ->
                    KeyVerifyMessages.SESSION_EXPIRED_LOGIN_REQUIRED
            }
            sessionManager.clearSession(notice)
            onSessionInvalidated(notice)
        }

        return response
    }

    private fun extractBooleanField(json: String, field: String): Boolean? {
        val regex = Regex(""""$field"\s*:\s*(true|false|"true"|"false")""", RegexOption.IGNORE_CASE)
        val match = regex.find(json)?.groupValues?.getOrNull(1)?.trim('"')?.lowercase()
        return when (match) {
            "true" -> true
            "false" -> false
            else -> null
        }
    }
}

class RealNetworkChain(
    private val interceptors: List<NetworkInterceptor>,
    private val index: Int,
    private val request: ApiRequest,
    private val transport: (ApiRequest) -> ApiResponse
) : NetworkChain {
    override fun request(): ApiRequest = request

    override fun proceed(request: ApiRequest): ApiResponse {
        return if (index < interceptors.size) {
            val next = RealNetworkChain(interceptors, index + 1, request, transport)
            interceptors[index].intercept(next)
        } else {
            transport(request)
        }
    }
}

class HttpClientExecutor(
    private val interceptors: List<NetworkInterceptor>
) {
    fun execute(request: ApiRequest): ApiResponse {
        val chain = RealNetworkChain(interceptors, 0, request, ::performHttpCall)
        return chain.proceed(request)
    }

    private fun performHttpCall(request: ApiRequest): ApiResponse {
        val conn = (URL(request.url).openConnection() as HttpsURLConnection).apply {
            requestMethod = request.method
            connectTimeout = BackendConfig.CONNECT_TIMEOUT_MS
            readTimeout = BackendConfig.READ_TIMEOUT_MS
            doInput = true
            doOutput = request.body != null && request.method != "GET"
            useCaches = false
            request.headers.forEach { (k, v) -> setRequestProperty(k, v) }
            if (request.body != null && request.method != "GET") {
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
        }
        return try {
            if (request.body != null && request.method != "GET") {
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(request.body)
                    writer.flush()
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.let { s ->
                BufferedReader(InputStreamReader(s, Charsets.UTF_8)).use { it.readText() }
            }.orEmpty()
            ApiResponse(httpCode = code, body = body)
        } finally {
            conn.disconnect()
        }
    }
}
