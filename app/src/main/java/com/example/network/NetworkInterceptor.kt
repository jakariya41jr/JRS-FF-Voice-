package com.example.network

import com.example.BuildConfig
import com.example.auth.AppVersionPayloadHelper
import com.example.auth.ForceUpdateInfo
import com.example.auth.ForceUpdateParser
import com.example.auth.KeyVerifyMessages
import com.example.auth.SessionManager
import com.example.security.NativeEnforcementStatus
import com.example.security.SecurityCoreOps
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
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
 * Attaches current BuildConfig versionCode and versionName to every outgoing request
 * (headers + GET query params + JSON POST body) so the server can enforce Minimum Version.
 */
class AppVersionInterceptor(
    private val versionCode: Int = BuildConfig.VERSION_CODE,
    private val versionName: String = BuildConfig.VERSION_NAME,
    private val packageName: String = BuildConfig.APPLICATION_ID
) : NetworkInterceptor {
    override fun intercept(chain: NetworkChain): ApiResponse {
        val original = chain.request()
        val updatedHeaders = LinkedHashMap<String, String>(original.headers.size + 4)
        updatedHeaders.putAll(original.headers)
        updatedHeaders["X-App-Version-Code"] = versionCode.toString()
        updatedHeaders["X-App-Version-Name"] = versionName
        updatedHeaders["X-App-Platform"] = "android"
        if (packageName.isNotBlank()) {
            updatedHeaders["X-App-Package"] = packageName
        }

        val updatedUrl = if (original.method.equals("GET", ignoreCase = true)) {
            AppVersionPayloadHelper.appendVersionQueryParams(original.url, versionCode, versionName)
        } else {
            original.url
        }

        val updatedBody = if (!original.method.equals("GET", ignoreCase = true)) {
            AppVersionPayloadHelper.injectVersionIntoJsonBody(
                rawBody = original.body,
                versionCode = versionCode,
                versionName = versionName,
                packageName = packageName
            )
        } else {
            original.body
        }

        return chain.proceed(
            original.copy(
                url = updatedUrl,
                headers = updatedHeaders,
                body = updatedBody
            )
        )
    }
}

/**
 * Delegates request header assembly and token attachment to the native C++ layer
 * so header keys and bearer token handling stay out of Kotlin/DEX.
 */
class AuthTokenInterceptor(
    private val sessionManager: SessionManager,
    private val coreOps: SecurityCoreOps = sessionManager.coreOps
) : NetworkInterceptor {
    override fun intercept(chain: NetworkChain): ApiResponse {
        val original = chain.request()
        val nativeHeaders = coreOps.buildHeaders(
            deviceId = original.deviceId,
            requiresAuth = original.requiresAuthToken,
            nowMillis = System.currentTimeMillis()
        )
        if (nativeHeaders == null) {
            sessionManager.clearSession(KeyVerifyMessages.SESSION_EXPIRED_LOGIN_REQUIRED)
            return ApiResponse(
                httpCode = 401,
                body = """{"ok":false,"valid":false,"expired":true}"""
            )
        }

        val updatedHeaders = LinkedHashMap<String, String>(original.headers.size + nativeHeaders.size)
        updatedHeaders.putAll(original.headers)
        updatedHeaders.putAll(nativeHeaders)

        return chain.proceed(original.copy(headers = updatedHeaders))
    }
}

/**
 * Evaluates backend responses for mandatory Force Update directives (on every request)
 * and protected API auth enforcement via native C++, clearing the session immediately
 * if the backend reports an outdated app version or invalid/blocked/expired token.
 */
class SessionEnforcementInterceptor(
    private val sessionManager: SessionManager,
    private val coreOps: SecurityCoreOps = sessionManager.coreOps,
    private val versionCode: Int = BuildConfig.VERSION_CODE,
    private val versionName: String = BuildConfig.VERSION_NAME,
    private val onForceUpdateRequired: (ForceUpdateInfo) -> Unit = {},
    private val onSessionInvalidated: (String) -> Unit
) : NetworkInterceptor {
    constructor(
        sessionManager: SessionManager,
        coreOps: SecurityCoreOps = sessionManager.coreOps,
        onSessionInvalidated: (String) -> Unit
    ) : this(
        sessionManager = sessionManager,
        coreOps = coreOps,
        versionCode = BuildConfig.VERSION_CODE,
        versionName = BuildConfig.VERSION_NAME,
        onForceUpdateRequired = {},
        onSessionInvalidated = onSessionInvalidated
    )

    override fun intercept(chain: NetworkChain): ApiResponse {
        val request = chain.request()
        val response = chain.proceed(request)

        val forceUpdate = ForceUpdateParser.parseIfRequired(
            httpCode = response.httpCode,
            rawJson = response.body,
            currentVersionCode = versionCode,
            currentVersionName = versionName
        )
        if (forceUpdate != null) {
            sessionManager.clearSession(forceUpdate.message)
            onSessionInvalidated(forceUpdate.message)
            onForceUpdateRequired(forceUpdate)
            return response
        }

        if (!request.requiresAuthToken) {
            return response
        }

        when (coreOps.evaluateEnforcement(response.httpCode, response.body)) {
            NativeEnforcementStatus.OK -> Unit
            NativeEnforcementStatus.BANNED -> {
                val notice = KeyVerifyMessages.DEVICE_BANNED
                sessionManager.clearSession(notice)
                onSessionInvalidated(notice)
            }
            NativeEnforcementStatus.EXPIRED -> {
                val notice = KeyVerifyMessages.EXPIRED_KEY
                sessionManager.clearSession(notice)
                onSessionInvalidated(notice)
            }
            NativeEnforcementStatus.INVALID -> {
                val notice = KeyVerifyMessages.SESSION_EXPIRED_LOGIN_REQUIRED
                sessionManager.clearSession(notice)
                onSessionInvalidated(notice)
            }
        }

        return response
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
