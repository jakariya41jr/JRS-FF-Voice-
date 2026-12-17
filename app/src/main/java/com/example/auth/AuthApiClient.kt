package com.example.auth

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * User-facing Bengali messages for Key verification.
 * Never exposes raw HTTP status codes, stack traces, or internal backend details.
 */
object KeyVerifyMessages {
    const val EMPTY_KEY = "অনুগ্রহ করে আপনার Key লিখুন।"
    const val INVALID_KEY =
        "আপনার Key-টি ভুল বা নিষ্ক্রিয়। সঠিক Key দিন অথবা Get Key থেকে নতুন Key নিন।"
    const val EXPIRED_KEY = "আপনার Key-টির মেয়াদ শেষ হয়ে গেছে। Get Key থেকে নতুন Key নিন।"
    const val DEVICE_LIMIT_REACHED = "এই Key-টি ইতিমধ্যে নির্ধারিত ডিভাইস লিমিটে ব্যবহৃত হয়েছে।"
    const val DEVICE_BANNED = "আপনার ডিভাইসটি ব্লক করা হয়েছে।"
    const val NETWORK_ERROR =
        "সার্ভারের সাথে সংযোগ করা যাচ্ছে না। অনুগ্রহ করে ইন্টারনেট সংযোগ পরীক্ষা করে আবার চেষ্টা করুন।"
    const val SESSION_ACTIVE = "Key সফলভাবে যাচাই হয়েছে।"
}

sealed class KeyVerifyResult {
    data class Success(
        val message: String,
        val sessionToken: String?,
        val durationHours: Int? = null,
        val maxDevices: Int? = null
    ) : KeyVerifyResult()

    data class Rejected(val message: String) : KeyVerifyResult()
    data class NetworkError(val message: String) : KeyVerifyResult()
}

data class ParsedKeyResponse(
    val httpCode: Int,
    val ok: Boolean? = null,
    val valid: Boolean? = null,
    val banned: Boolean? = null,
    val expired: Boolean? = null,
    val locked: Boolean? = null,
    val message: String? = null,
    val error: String? = null,
    val token: String? = null,
    val durationHours: Int? = null,
    val maxDevices: Int? = null
)

object KeyVerifyMapper {
    fun evaluateResponse(fields: ParsedKeyResponse): KeyVerifyResult {
        val rawMsg = (fields.message ?: fields.error).orEmpty().trim().lowercase()

        // 1. Device ban check
        if (fields.banned == true ||
            rawMsg.contains("banned") ||
            rawMsg.contains("block") ||
            rawMsg.contains("ব্লক")
        ) {
            return KeyVerifyResult.Rejected(KeyVerifyMessages.DEVICE_BANNED)
        }

        // 2. Expired key check
        if (fields.expired == true ||
            rawMsg.contains("expired") ||
            rawMsg.contains("expire") ||
            rawMsg.contains("মেয়াদ") ||
            rawMsg.contains("মেয়াদ")
        ) {
            return KeyVerifyResult.Rejected(KeyVerifyMessages.EXPIRED_KEY)
        }

        // 3. Device limit / already bound check
        if (rawMsg.contains("limit") ||
            rawMsg.contains("max device") ||
            rawMsg.contains("maxdevice") ||
            rawMsg.contains("another device") ||
            rawMsg.contains("used on") ||
            rawMsg.contains("অন্য ডিভাইস")
        ) {
            return KeyVerifyResult.Rejected(KeyVerifyMessages.DEVICE_LIMIT_REACHED)
        }

        // 4. Explicit valid & active response from Vercel API
        val isApproved = fields.httpCode in 200..299 &&
            fields.ok != false &&
            fields.valid != false &&
            fields.locked != true &&
            (fields.ok == true || fields.valid == true)

        if (isApproved) {
            return KeyVerifyResult.Success(
                message = KeyVerifyMessages.SESSION_ACTIVE,
                sessionToken = fields.token?.takeIf { it.isNotBlank() },
                durationHours = fields.durationHours,
                maxDevices = fields.maxDevices
            )
        }

        // 5. Rejected / invalid / inactive key (HTTP 400/401/403 or ok=false / valid=false)
        if (fields.httpCode in setOf(400, 401, 403) ||
            fields.ok == false ||
            fields.valid == false ||
            fields.locked == true
        ) {
            return KeyVerifyResult.Rejected(KeyVerifyMessages.INVALID_KEY)
        }

        // 6. Server, route, or connection failures
        return KeyVerifyResult.NetworkError(KeyVerifyMessages.NETWORK_ERROR)
    }
}

/**
 * HTTP client for the JRS FF Voice Vercel Key Verification API (`https://jrs-ff-voice-server.vercel.app`).
 * Sends JSON POST `{ "action": "verify_key", "code": "...", "deviceId": "..." }` to `/api/index`.
 */
class AuthApiClient {
    suspend fun verifyKey(keyCode: String, deviceId: String): KeyVerifyResult =
        withContext(Dispatchers.IO) {
            val payload = JSONObject().apply {
                put("action", ACTION_VERIFY_KEY)
                put("code", keyCode)
                put("deviceId", deviceId)
            }

            var lastResult: KeyVerifyResult = KeyVerifyResult.NetworkError(KeyVerifyMessages.NETWORK_ERROR)
            repeat(MAX_ATTEMPTS) { attempt ->
                lastResult = try {
                    val parsed = executePostJson(VERIFY_ENDPOINT, payload)
                    KeyVerifyMapper.evaluateResponse(parsed)
                } catch (_: Throwable) {
                    KeyVerifyResult.NetworkError(KeyVerifyMessages.NETWORK_ERROR)
                }
                if (lastResult !is KeyVerifyResult.NetworkError) {
                    return@withContext lastResult
                }
                if (attempt < MAX_ATTEMPTS - 1) {
                    delay(RETRY_DELAY_MS)
                }
            }
            lastResult
        }

    private fun executePostJson(urlString: String, body: JSONObject): ParsedKeyResponse {
        val conn = (URL(urlString).openConnection() as HttpsURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doInput = true
            doOutput = true
            useCaches = false
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Cache-Control", "no-cache, no-store, must-revalidate")
            setRequestProperty("Pragma", "no-cache")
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

    private fun readResponseFields(conn: HttpURLConnection): ParsedKeyResponse {
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val rawBody = stream?.let { s ->
            BufferedReader(InputStreamReader(s, Charsets.UTF_8)).use { it.readText() }
        }.orEmpty().trim()

        if (rawBody.isEmpty()) {
            return ParsedKeyResponse(httpCode = code)
        }

        return try {
            val json = JSONObject(rawBody)
            ParsedKeyResponse(
                httpCode = code,
                ok = json.optNullableBoolean("ok") ?: json.optNullableBoolean("success"),
                valid = json.optNullableBoolean("valid"),
                banned = json.optNullableBoolean("banned"),
                expired = json.optNullableBoolean("expired"),
                locked = json.optNullableBoolean("locked"),
                message = json.optNullableString("message")
                    ?: json.optNullableString("msg")
                    ?: json.optNullableString("reason"),
                error = json.optNullableString("error"),
                token = json.optNullableString("token")
                    ?: json.optNullableString("sessionToken"),
                durationHours = json.optNullableInt("durationHours"),
                maxDevices = json.optNullableInt("maxDevices")
            )
        } catch (_: Throwable) {
            ParsedKeyResponse(
                httpCode = code,
                message = rawBody.take(240)
            )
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

    companion object {
        const val BASE_URL = "https://jrs-ff-voice-server.vercel.app"
        const val VERIFY_ENDPOINT = "$BASE_URL/api/index"
        const val GET_KEY_URL = BASE_URL
        private const val ACTION_VERIFY_KEY = "verify_key"
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 12_000
        private const val MAX_ATTEMPTS = 2
        private const val RETRY_DELAY_MS = 450L
    }
}
