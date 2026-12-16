package com.example.auth

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection

/**
 * User-facing Bengali messages — never exposes raw HTTP status codes,
 * stack traces, or technical backend strings.
 */
object AuthMessages {
    const val WRONG_PASSWORD = "আপনার পাসওয়ার্ড ভুল হয়েছে।"
    const val APP_TURNED_OFF = "আপাতত JRS FF Voice অ্যাপটি সাময়িক সময়ের জন্য বন্ধ আছে।"
    const val NETWORK_ERROR =
        "সার্ভারের সাথে সংযোগ করা যাচ্ছে না। অনুগ্রহ করে ইন্টারনেট সংযোগ পরীক্ষা করে আবার চেষ্টা করুন।"
    const val EMPTY_PASSWORD = "অনুগ্রহ করে আপনার পাসওয়ার্ড লিখুন।"
    const val SESSION_ACTIVE = "সেশন সক্রিয় আছে।"
}

sealed class LoginResult {
    data class Success(val message: String, val sessionToken: String?) : LoginResult()
    data class SystemOff(val message: String) : LoginResult()
    data class InvalidCredentials(val message: String) : LoginResult()
    data class NetworkError(val message: String) : LoginResult()
}

sealed class StatusCheckResult {
    data class Active(val message: String?) : StatusCheckResult()
    data class SystemOff(val message: String) : StatusCheckResult()
    data class Revoked(val message: String) : StatusCheckResult()
    data object UnsupportedOrSkipped : StatusCheckResult()
    data class NetworkError(val message: String) : StatusCheckResult()
}

data class ParsedAuthFields(
    val httpCode: Int,
    val success: Boolean? = null,
    val status: String? = null,
    val enabled: Boolean? = null,
    val active: Boolean? = null,
    val valid: Boolean? = null,
    val authorized: Boolean? = null,
    val authenticated: Boolean? = null,
    val revoked: Boolean? = null,
    val message: String? = null,
    val error: String? = null,
    val token: String? = null
)

object AuthDecisionMapper {
    private val offTokens = setOf("off", "disabled", "closed", "inactive", "maintenance", "false", "0")
    private val onTokens = setOf(
        "on", "enabled", "open", "active", "ok", "true", "1", "running", "online", "live", "ready", "success"
    )

    private fun isRunningBannerMessage(lowerMsg: String): Boolean {
        return lowerMsg.contains("server running") ||
            lowerMsg.contains("bot running") ||
            lowerMsg.contains("is running") ||
            lowerMsg.contains("bot server") ||
            lowerMsg.contains("system is on") ||
            lowerMsg.contains("online")
    }

    private fun isOffMessage(lowerMsg: String): Boolean {
        if (lowerMsg.isBlank() || isRunningBannerMessage(lowerMsg)) return false
        if (lowerMsg.contains("password")) return false
        return lowerMsg.contains("turned off") ||
            lowerMsg.contains("system is off") ||
            lowerMsg.contains("currently off") ||
            lowerMsg.contains("system off") ||
            lowerMsg.contains("app is off") ||
            lowerMsg.contains("disabled") ||
            lowerMsg.contains("maintenance")
    }

    fun evaluateLoginResponse(fields: ParsedAuthFields): LoginResult {
        val rawMsg = (fields.message ?: fields.error).orEmpty().trim().lowercase()
        val normalizedStatus = fields.status?.trim()?.lowercase()

        // 1. Remote OFF / disabled check (strictly ignores false "bot server running" banners)
        val isSystemOff = fields.httpCode == 403 ||
            (normalizedStatus != null && normalizedStatus in offTokens) ||
            fields.enabled == false ||
            fields.active == false ||
            (fields.success == false && isOffMessage(rawMsg))

        if (isSystemOff) {
            return LoginResult.SystemOff(AuthMessages.APP_TURNED_OFF)
        }

        // 2. Valid credentials check
        val isSuccess = fields.httpCode in 200..299 && (
            fields.success == true ||
                fields.authenticated == true ||
                fields.valid == true ||
                (fields.success == null && normalizedStatus != null && normalizedStatus in onTokens)
            )

        if (isSuccess) {
            return LoginResult.Success(
                message = AuthMessages.SESSION_ACTIVE,
                sessionToken = fields.token?.takeIf { it.isNotBlank() }
            )
        }

        // 3. Invalid or outdated password check (401 or success=false)
        if (fields.httpCode == 401 ||
            fields.success == false ||
            fields.valid == false ||
            fields.authenticated == false ||
            fields.authorized == false
        ) {
            return LoginResult.InvalidCredentials(AuthMessages.WRONG_PASSWORD)
        }

        // 4. Server / gateway error (5xx, 404, 429, malformed HTML response, etc.)
        return LoginResult.NetworkError(AuthMessages.NETWORK_ERROR)
    }

    fun evaluateStatusResponse(fields: ParsedAuthFields): StatusCheckResult {
        val rawMsg = (fields.message ?: fields.error).orEmpty().trim().lowercase()
        val normalizedStatus = fields.status?.trim()?.lowercase()

        // Positive running/online server health check response should never lock the user out
        if (fields.httpCode in 200..299 &&
            normalizedStatus !in offTokens &&
            fields.enabled != false &&
            fields.active != false &&
            fields.revoked != true &&
            fields.valid != false &&
            fields.authorized != false &&
            fields.authenticated != false &&
            fields.success != false &&
            (isRunningBannerMessage(rawMsg) ||
                fields.success == true ||
                fields.enabled == true ||
                fields.active == true ||
                fields.valid == true ||
                fields.authorized == true ||
                (normalizedStatus != null && normalizedStatus in onTokens))
        ) {
            return StatusCheckResult.Active(AuthMessages.SESSION_ACTIVE)
        }

        val isUnknownAction = (fields.httpCode == 400 || fields.httpCode == 404 || fields.httpCode == 405) &&
            (rawMsg.contains("unknown action") ||
                rawMsg.contains("invalid action") ||
                rawMsg.contains("unsupported") ||
                rawMsg.contains("method not allowed") ||
                rawMsg.isEmpty())

        if (isUnknownAction) {
            return StatusCheckResult.UnsupportedOrSkipped
        }

        val isSystemOff = fields.httpCode == 403 ||
            (normalizedStatus != null && normalizedStatus in offTokens) ||
            fields.enabled == false ||
            fields.active == false ||
            (fields.success == false && isOffMessage(rawMsg))

        if (isSystemOff) {
            return StatusCheckResult.SystemOff(AuthMessages.APP_TURNED_OFF)
        }

        val isRevoked = fields.httpCode == 401 ||
            fields.revoked == true ||
            fields.valid == false ||
            fields.authorized == false ||
            fields.authenticated == false ||
            fields.success == false

        if (isRevoked) {
            return StatusCheckResult.Revoked(AuthMessages.WRONG_PASSWORD)
        }

        if (fields.httpCode >= 500) {
            return StatusCheckResult.NetworkError(AuthMessages.NETWORK_ERROR)
        }

        return StatusCheckResult.UnsupportedOrSkipped
    }
}

/**
 * Direct client for the Vercel backend (`https://jrs-ff-voice-server.vercel.app/api`).
 * Never contains or sends any Telegram Bot Token.
 */
class AuthApiClient {
    suspend fun login(password: String, userId: String): LoginResult = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("action", "login")
            put("password", password)
            put("userId", userId)
        }
        try {
            val fields = executePostJson(AUTH_ENDPOINT, payload)
            AuthDecisionMapper.evaluateLoginResponse(fields)
        } catch (_: Throwable) {
            LoginResult.NetworkError(AuthMessages.NETWORK_ERROR)
        }
    }

    suspend fun checkStatus(userId: String, sessionToken: String? = null): StatusCheckResult =
        withContext(Dispatchers.IO) {
            val payload = JSONObject().apply {
                put("action", "status")
                put("userId", userId)
                if (!sessionToken.isNullOrBlank()) {
                    put("token", sessionToken)
                }
            }
            try {
                var fields = executePostJson(AUTH_ENDPOINT, payload)
                var mapped = AuthDecisionMapper.evaluateStatusResponse(fields)
                if (mapped is StatusCheckResult.UnsupportedOrSkipped && fields.httpCode in setOf(400, 404, 405)) {
                    val encodedId = URLEncoder.encode(userId, "UTF-8")
                    val getUrl = "$AUTH_ENDPOINT?action=status&userId=$encodedId"
                    fields = executeGet(getUrl)
                    mapped = AuthDecisionMapper.evaluateStatusResponse(fields)
                }
                mapped
            } catch (_: Throwable) {
                StatusCheckResult.NetworkError(AuthMessages.NETWORK_ERROR)
            }
        }

    private fun executePostJson(urlString: String, body: JSONObject): ParsedAuthFields {
        val conn = (URL(urlString).openConnection() as HttpsURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doInput = true
            doOutput = true
            useCaches = false
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("Accept", "application/json")
        }
        return try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(body.toString())
                writer.flush()
            }
            readResponseFields(conn)
        } finally {
            conn.disconnect()
        }
    }

    private fun executeGet(urlString: String): ParsedAuthFields {
        val conn = (URL(urlString).openConnection() as HttpsURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doInput = true
            useCaches = false
            setRequestProperty("Accept", "application/json")
        }
        return try {
            readResponseFields(conn)
        } finally {
            conn.disconnect()
        }
    }

    private fun readResponseFields(conn: HttpURLConnection): ParsedAuthFields {
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val rawBody = stream?.let { s ->
            BufferedReader(InputStreamReader(s, Charsets.UTF_8)).use { it.readText() }
        }.orEmpty().trim()

        if (rawBody.isEmpty()) {
            return ParsedAuthFields(httpCode = code)
        }

        return try {
            val json = JSONObject(rawBody)
            ParsedAuthFields(
                httpCode = code,
                success = json.optNullableBoolean("success")
                    ?: json.optNullableBoolean("ok"),
                status = json.optNullableString("status")
                    ?: json.optNullableString("systemStatus")
                    ?: json.optNullableString("system"),
                enabled = json.optNullableBoolean("enabled")
                    ?: json.optNullableBoolean("systemEnabled")
                    ?: json.optNullableBoolean("isEnabled"),
                active = json.optNullableBoolean("active")
                    ?: json.optNullableBoolean("isActive"),
                valid = json.optNullableBoolean("valid"),
                authorized = json.optNullableBoolean("authorized"),
                authenticated = json.optNullableBoolean("authenticated"),
                revoked = json.optNullableBoolean("revoked"),
                message = json.optNullableString("message")
                    ?: json.optNullableString("msg")
                    ?: json.optNullableString("reason"),
                error = json.optNullableString("error"),
                token = json.optNullableString("token")
                    ?: json.optNullableString("sessionToken")
            )
        } catch (_: Throwable) {
            ParsedAuthFields(
                httpCode = code,
                message = rawBody.take(240)
            )
        }
    }

    private fun JSONObject.optNullableBoolean(key: String): Boolean? {
        if (!has(key) || isNull(key)) return null
        val v = opt(key)
        return when (v) {
            is Boolean -> v
            is String -> when (v.trim().lowercase()) {
                "true", "1", "yes", "on", "running", "online" -> true
                "false", "0", "no", "off" -> false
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

    companion object {
        const val AUTH_ENDPOINT = "https://jrs-ff-voice-server.vercel.app/api"
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 12_000
    }
}
