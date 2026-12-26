package com.example.tts

import android.util.Base64
import com.example.system.DiagnosticLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

/**
 * Pure-Kotlin HTTPS client for Google Gemini BYOK Text-to-Speech.
 *
 * Key design fixes:
 * - Connects directly to https://generativelanguage.googleapis.com/v1beta (zero proxy).
 * - Sends the user's API key strictly in the `x-goog-api-key` header (never in URL query params).
 * - "Test Key" performs ONE single lightweight `GET /v1beta/models` call (NO burst synthesis probes)
 *   so key validation is fast, consumes zero audio tokens, and is completely separated from TTS synthesis.
 * - Maps HTTP status codes strictly (400 / 401 / 403 / 404 / 429 / 5xx) using structured JSON `error.status`
 *   and `error.message` — never falsely reporting "429 Quota Exceeded" on 400/403/404/500 responses.
 * - Retries ONLY transient network/5xx errors with exponential backoff (never burst-retries 4xx/429).
 * - Supports current Gemini TTS models (`gemini-3.8-flash-tts`, `gemini-3.8-flash-lite-tts`,
 *   `gemini-3.1-flash-tts*`, `gemini-2.5-flash-preview-tts`, etc.) and excludes text-only models.
 * - Uses clean official TTS `generateContent` payloads without incompatible `systemInstruction` or
 *   forced `temperature: 0.0` parameters that trigger HTTP 400/500 or 0-token outputs on TTS endpoints.
 */
class GeminiTtsClient {

    /**
     * Validates the user's API key and auto-detects the best available Gemini TTS model
     * from a SINGLE lightweight `GET /v1beta/models` call (zero burst `generateContent` probes).
     */
    suspend fun detectAndTestBestModel(apiKey: String): TtsKeyTestState = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            return@withContext TtsKeyTestState.Invalid(
                errorKind = GeminiErrorKind.MISSING_KEY,
                message = "আগে আপনার Gemini API Key বসান।"
            )
        }

        val startMs = System.currentTimeMillis()
        val listResult = fetchModelCandidatesWithRetry(cleanKey)
        val latencyMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)

        when (listResult) {
            is ModelListResult.Error -> {
                TtsKeyTestState.Invalid(
                    errorKind = listResult.errorKind,
                    message = listResult.message,
                    httpCode = listResult.httpCode
                )
            }
            is ModelListResult.Success -> {
                val sorted = listResult.candidates.sortedByDescending { it.score }
                val primary = sorted.firstOrNull()
                if (primary != null) {
                    val fallbacks = sorted.drop(1).map { it.modelId }.take(4)
                    TtsKeyTestState.Valid(
                        modelId = primary.modelId,
                        engineLabel = formatEngineLabel(primary.modelId),
                        latencyMs = latencyMs,
                        fallbackCandidates = fallbacks,
                        modelWarning = null
                    )
                } else {
                    // API Key IS valid (HTTP 200), just no dedicated TTS model listed in /models.
                    // Never mask a valid key as invalid or 429!
                    TtsKeyTestState.Valid(
                        modelId = null,
                        engineLabel = "Key Valid (No Dedicated TTS Model Listed)",
                        latencyMs = latencyMs,
                        fallbackCandidates = emptyList(),
                        modelWarning = "আপনার API Key টি সঠিক (HTTP 200), তবে এই অ্যাকাউন্টের মডেল লিস্টে কোনো ডেডিকেটেড TTS মডেল পাওয়া যায়নি। Offline Android TTS Fallback চালু রাখতে পারেন।"
                    )
                }
            }
        }
    }

    /**
     * Generates verbatim speech audio from a single selected Gemini TTS model.
     * Falls back to at most ONE alternative TTS model only on 404 (not found) or 400 (schema mismatch).
     * Never loops across multiple models on 401/403/429.
     */
    suspend fun synthesizeVerbatim(
        apiKey: String,
        preferredModel: String?,
        fallbackModels: List<String>,
        rawText: String,
        profile: TtsVoiceProfile
    ): GeminiSynthesisResult = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            return@withContext GeminiSynthesisResult.Failure(
                errorKind = GeminiErrorKind.MISSING_KEY,
                message = "Settings → JRS AI Voice Settings-এ Gemini API Key সেট করুন।"
            )
        }

        val sanitizedText = VerbatimPromptBuilder.sanitizeInputText(rawText)
        if (sanitizedText.isEmpty()) {
            return@withContext GeminiSynthesisResult.Failure(
                errorKind = GeminiErrorKind.EMPTY_AUDIO,
                message = "বলানোর জন্য কিছু টেক্সট লিখুন।"
            )
        }

        val candidates = buildSynthesisModelOrder(preferredModel, fallbackModels)
        if (candidates.isEmpty()) {
            return@withContext GeminiSynthesisResult.Failure(
                errorKind = GeminiErrorKind.MODEL_UNAVAILABLE,
                message = "কোনো Gemini TTS মডেল সেট করা নেই। Settings-এ গিয়ে 'Test Key' দিন।"
            )
        }

        var lastFailure: GeminiSynthesisResult.Failure? = null
        // Strict cap: try primary model, and at most ONE fallback only on 404/400 incompatibility.
        for ((index, modelId) in candidates.take(MAX_SYNTH_MODEL_ATTEMPTS).withIndex()) {
            val result = callGenerateAudioWithRetry(
                apiKey = cleanKey,
                modelId = modelId,
                sanitizedText = sanitizedText,
                profile = profile
            )
            if (result is GeminiSynthesisResult.AudioReady) {
                return@withContext result
            }

            val failure = result as GeminiSynthesisResult.Failure
            lastFailure = failure

            val canTryNextModel = index == 0 && (
                failure.errorKind == GeminiErrorKind.MODEL_UNAVAILABLE ||
                    failure.errorKind == GeminiErrorKind.BAD_REQUEST
                )
            if (!canTryNextModel) {
                return@withContext failure
            }
        }

        lastFailure ?: GeminiSynthesisResult.Failure(
            errorKind = GeminiErrorKind.MODEL_UNAVAILABLE,
            message = "Gemini TTS থেকে অডিও তৈরি করা যায়নি।"
        )
    }

    private sealed class ModelListResult {
        data class Success(val candidates: List<GeminiModelCandidate>) : ModelListResult()
        data class Error(
            val errorKind: GeminiErrorKind,
            val message: String,
            val httpCode: Int = 0
        ) : ModelListResult()
    }

    private suspend fun fetchModelCandidatesWithRetry(apiKey: String): ModelListResult {
        var lastError: ModelListResult.Error? = null
        for (attempt in 0..MAX_TRANSIENT_RETRIES) {
            val outcome = fetchModelCandidatesOnce(apiKey)
            if (outcome is ModelListResult.Success) return outcome

            val err = outcome as ModelListResult.Error
            lastError = err

            val shouldRetry = isTransientError(err.errorKind, err.httpCode) &&
                attempt < MAX_TRANSIENT_RETRIES
            if (!shouldRetry) return err

            delay(backoffDelayMs(attempt))
        }
        return lastError ?: ModelListResult.Error(
            GeminiErrorKind.UNKNOWN,
            "Gemini সার্ভারে কানেক্ট করা যায়নি।"
        )
    }

    private fun fetchModelCandidatesOnce(apiKey: String): ModelListResult {
        val conn = runCatching {
            (URL("$BASE_API_URL/models").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("x-goog-api-key", apiKey)
                setRequestProperty("Accept", "application/json")
            }
        }.getOrElse { t ->
            return ModelListResult.Error(
                errorKind = GeminiErrorKind.NETWORK_TIMEOUT,
                message = "Gemini সার্ভারে কানেক্ট করা যায়নি (${t.javaClass.simpleName})।"
            )
        }

        return try {
            val code = conn.responseCode
            val body = readResponseBody(conn, code)
            if (code !in 200..299) {
                val (kind, msg) = mapHttpError(code, body)
                return ModelListResult.Error(kind, msg, httpCode = code)
            }
            val parsed = parseModelListJson(body)
            ModelListResult.Success(parsed)
        } catch (_: SocketTimeoutException) {
            ModelListResult.Error(
                GeminiErrorKind.NETWORK_TIMEOUT,
                "নেটওয়ার্ক টাইমআউট হয়েছে। ইন্টারনেট সংযোগ চেক করুন।"
            )
        } catch (_: UnknownHostException) {
            ModelListResult.Error(
                GeminiErrorKind.NETWORK_TIMEOUT,
                "ইন্টারনেট সংযোগ বা DNS পাওয়া যায়নি।"
            )
        } catch (t: IOException) {
            ModelListResult.Error(
                GeminiErrorKind.NETWORK_TIMEOUT,
                "নেটওয়ার্ক সমস্যা: ${t.javaClass.simpleName}"
            )
        } catch (t: Throwable) {
            ModelListResult.Error(
                GeminiErrorKind.UNKNOWN,
                "মডেল লিস্ট পড়া যায়নি: ${t.javaClass.simpleName}"
            )
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private suspend fun callGenerateAudioWithRetry(
        apiKey: String,
        modelId: String,
        sanitizedText: String,
        profile: TtsVoiceProfile
    ): GeminiSynthesisResult {
        var lastFailure: GeminiSynthesisResult.Failure? = null
        for (attempt in 0..MAX_TRANSIENT_RETRIES) {
            val outcome = callGenerateAudioOnce(
                apiKey = apiKey,
                modelId = modelId,
                sanitizedText = sanitizedText,
                profile = profile
            )
            if (outcome is GeminiSynthesisResult.AudioReady) return outcome

            val fail = outcome as GeminiSynthesisResult.Failure
            lastFailure = fail

            val shouldRetry = isTransientError(fail.errorKind, fail.httpCode) &&
                attempt < MAX_TRANSIENT_RETRIES
            if (!shouldRetry) return fail

            delay(backoffDelayMs(attempt))
        }
        return lastFailure ?: GeminiSynthesisResult.Failure(
            errorKind = GeminiErrorKind.SERVER_ERROR,
            message = "Gemini TTS সার্ভার থেকে রেসপন্স পাওয়া যায়নি।"
        )
    }

    private fun callGenerateAudioOnce(
        apiKey: String,
        modelId: String,
        sanitizedText: String,
        profile: TtsVoiceProfile
    ): GeminiSynthesisResult {
        val cleanModel = modelId.removePrefix("models/").trim()
        if (cleanModel.isEmpty() || !MODEL_ID_REGEX.matches(cleanModel)) {
            return GeminiSynthesisResult.Failure(
                errorKind = GeminiErrorKind.MODEL_UNAVAILABLE,
                message = "অবৈধ মডেল নাম: $cleanModel"
            )
        }

        val startMs = System.currentTimeMillis()
        val endpoint = "$BASE_API_URL/models/$cleanModel:generateContent"
        val boundVoiceName = TtsVoiceProfile.boundVoiceNameFor(profile)
        check(TtsVoiceProfile.isVoiceBindingValid(profile, boundVoiceName)) {
            "Voice binding violation for ${profile.storageKey}: $boundVoiceName"
        }
        val payloadJson = buildGeneratePayloadJson(
            modelId = cleanModel,
            sanitizedText = sanitizedText,
            profile = profile
        )
        DiagnosticLogger.info(
            "TTS",
            "Gemini synthesize profileId=${profile.storageKey} gender=${profile.expectedGender} boundVoice=$boundVoiceName model=$cleanModel"
        )
        runCatching {
            android.util.Log.d(
                LOG_TAG,
                "Synthesizing profileId=${profile.storageKey} gender=${profile.expectedGender} boundVoice=$boundVoiceName model=$cleanModel"
            )
        }

        val conn = runCatching {
            (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = SYNTH_READ_TIMEOUT_MS
                setRequestProperty("x-goog-api-key", apiKey)
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Accept", "application/json")
            }
        }.getOrElse { t ->
            return GeminiSynthesisResult.Failure(
                errorKind = GeminiErrorKind.NETWORK_TIMEOUT,
                message = "Gemini API কানেকশন ব্যর্থ (${t.javaClass.simpleName})।"
            )
        }

        return try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payloadJson)
                writer.flush()
            }
            val code = conn.responseCode
            val body = readResponseBody(conn, code)
            val latencyMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)

            if (code !in 200..299) {
                val (kind, msg) = mapHttpError(code, body, modelId = cleanModel)
                return GeminiSynthesisResult.Failure(
                    errorKind = kind,
                    message = msg,
                    httpCode = code
                )
            }

            parseAudioResponse(body, cleanModel, latencyMs, boundVoiceName, profile)
        } catch (_: SocketTimeoutException) {
            GeminiSynthesisResult.Failure(
                errorKind = GeminiErrorKind.NETWORK_TIMEOUT,
                message = "Gemini রেসপন্স টাইমআউট হয়েছে। আবার চেষ্টা করুন।"
            )
        } catch (_: UnknownHostException) {
            GeminiSynthesisResult.Failure(
                errorKind = GeminiErrorKind.NETWORK_TIMEOUT,
                message = "ইন্টারনেট সংযোগ বা DNS পাওয়া যায়নি।"
            )
        } catch (t: IOException) {
            GeminiSynthesisResult.Failure(
                errorKind = GeminiErrorKind.NETWORK_TIMEOUT,
                message = "নেটওয়ার্ক এরর: ${t.javaClass.simpleName}"
            )
        } catch (t: Throwable) {
            GeminiSynthesisResult.Failure(
                errorKind = GeminiErrorKind.UNKNOWN,
                message = "অডিও জেনারেশন এরর: ${t.javaClass.simpleName}"
            )
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private fun parseAudioResponse(
        jsonBody: String,
        modelId: String,
        latencyMs: Long,
        boundVoiceName: String = "",
        profile: TtsVoiceProfile? = null
    ): GeminiSynthesisResult {
        if (profile != null && !TtsVoiceProfile.isVoiceBindingValid(profile, boundVoiceName)) {
            DiagnosticLogger.warn(
                "TTS",
                "Voice lock mismatch in response parser: profile=${profile.storageKey} expected=${TtsVoiceProfile.boundVoiceNameFor(profile)} got=$boundVoiceName"
            )
            return GeminiSynthesisResult.Failure(
                errorKind = GeminiErrorKind.UNKNOWN,
                message = "ভয়েস লক ভেরিফিকেশন ব্যর্থ হয়েছে ($boundVoiceName)।"
            )
        }
        val root = runCatching { JSONObject(jsonBody) }.getOrElse {
            return GeminiSynthesisResult.Failure(
                errorKind = GeminiErrorKind.EMPTY_AUDIO,
                message = "অডিও রেসপন্স পার্স করা যায়নি।"
            )
        }

        val candidates = root.optJSONArray("candidates")
        if (candidates == null || candidates.length() == 0) {
            val blockReason = root.optJSONObject("promptFeedback")?.optString("blockReason").orEmpty()
            return if (blockReason.isNotBlank()) {
                GeminiSynthesisResult.Failure(
                    errorKind = GeminiErrorKind.TEXT_ONLY_OR_REFUSAL,
                    message = "Gemini অনুরোধটি রিফিউজ করেছে ($blockReason)।"
                )
            } else {
                GeminiSynthesisResult.Failure(
                    errorKind = GeminiErrorKind.EMPTY_AUDIO,
                    message = "Gemini ($modelId) কোনো অডিও আউটপুট পাঠায়নি (0 tokens)।"
                )
            }
        }

        val textOnlyCollector = StringBuilder()
        for (i in 0 until candidates.length()) {
            val candidate = candidates.optJSONObject(i) ?: continue
            val finishReason = candidate.optString("finishReason").orEmpty()
            if (finishReason.equals("MAX_TOKENS", ignoreCase = true)) {
                DiagnosticLogger.warn(
                    "TTS",
                    "Gemini TTS ($modelId) finished with MAX_TOKENS — output may be near token limit."
                )
            }
            val parts = candidate.optJSONObject("content")?.optJSONArray("parts")
            val audioChunks = ArrayList<ByteArray>()
            var resolvedMimeType = ""
            if (parts != null) {
                for (p in 0 until parts.length()) {
                    val part = parts.optJSONObject(p) ?: continue
                    val inlineData = part.optJSONObject("inlineData")
                        ?: part.optJSONObject("inline_data")
                    if (inlineData != null) {
                        val mimeType = inlineData.optString("mimeType")
                            .ifBlank { inlineData.optString("mime_type") }
                            .trim()
                        val b64 = inlineData.optString("data").trim()
                        if (b64.isNotEmpty() && (mimeType.isEmpty() || mimeType.startsWith("audio/", ignoreCase = true))) {
                            val decoded = runCatching {
                                Base64.decode(b64, Base64.DEFAULT)
                            }.getOrNull()
                            if (decoded != null && decoded.isNotEmpty()) {
                                if (resolvedMimeType.isEmpty() && mimeType.isNotEmpty()) {
                                    resolvedMimeType = mimeType
                                }
                                audioChunks.add(decoded)
                            }
                        }
                    }
                    val txt = part.optString("text")
                    if (!txt.isNullOrBlank()) {
                        textOnlyCollector.append(txt).append(' ')
                    }
                }
            }
            if (audioChunks.isNotEmpty()) {
                val combined = combineAudioParts(audioChunks)
                if (combined.size >= MIN_VALID_AUDIO_BYTES) {
                    return GeminiSynthesisResult.AudioReady(
                        audioBytes = combined,
                        mimeType = resolvedMimeType.ifEmpty { "audio/L16;rate=24000" },
                        modelId = modelId,
                        latencyMs = latencyMs,
                        boundVoiceName = boundVoiceName
                    )
                }
            }
            if (finishReason.equals("SAFETY", ignoreCase = true) ||
                finishReason.equals("RECITATION", ignoreCase = true)
            ) {
                return GeminiSynthesisResult.Failure(
                    errorKind = GeminiErrorKind.TEXT_ONLY_OR_REFUSAL,
                    message = "Gemini সেফটি/রিফিউজালের কারণে অডিও দেয়নি ($finishReason)।"
                )
            }
        }

        return if (textOnlyCollector.isNotBlank()) {
            GeminiSynthesisResult.Failure(
                errorKind = GeminiErrorKind.TEXT_ONLY_OR_REFUSAL,
                message = "মডেল ($modelId) অডিওর বদলে শুধু টেক্সট দিয়েছে। Settings-এ 'Test Key' দিয়ে TTS মডেল সিলেক্ট করুন।"
            )
        } else {
            GeminiSynthesisResult.Failure(
                errorKind = GeminiErrorKind.EMPTY_AUDIO,
                message = "Gemini ($modelId) থেকে খালি অডিও রেসপন্স এসেছে (0 audio bytes)।"
            )
        }
    }

    private fun readResponseBody(conn: HttpURLConnection, code: Int): String {
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        if (stream == null) return ""
        return BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { br ->
            br.readText()
        }
    }

    companion object {
        private const val LOG_TAG = "JrsGeminiTts"
        private const val BASE_API_URL = "https://generativelanguage.googleapis.com/v1beta"
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 12_000
        private const val SYNTH_READ_TIMEOUT_MS = 30_000
        private const val MAX_TRANSIENT_RETRIES = 2
        private const val MAX_SYNTH_MODEL_ATTEMPTS = 2
        private const val MIN_VALID_AUDIO_BYTES = 128

        internal fun combineAudioParts(parts: List<ByteArray>): ByteArray {
            if (parts.isEmpty()) return ByteArray(0)
            if (parts.size == 1) return parts[0]
            var total = 0
            for (part in parts) {
                total += part.size
            }
            val merged = ByteArray(total)
            var offset = 0
            for (part in parts) {
                System.arraycopy(part, 0, merged, offset, part.size)
                offset += part.size
            }
            return merged
        }

        private val MODEL_ID_REGEX = Regex("^[a-zA-Z0-9._-]+$")

        val DEFAULT_TTS_PRIORITY: List<String> = listOf(
            "gemini-3.8-flash-tts",
            "gemini-3.8-flash-lite-tts",
            "gemini-3.1-flash-tts-preview",
            "gemini-2.5-flash-preview-tts",
            "gemini-2.5-pro-preview-tts"
        )

        fun isTransientError(kind: GeminiErrorKind, httpCode: Int): Boolean {
            if (httpCode in setOf(500, 502, 503, 504)) return true
            return kind == GeminiErrorKind.SERVER_ERROR || kind == GeminiErrorKind.NETWORK_TIMEOUT
        }

        fun backoffDelayMs(attempt: Int): Long {
            return when (attempt) {
                0 -> 600L
                1 -> 1400L
                else -> 2200L
            }
        }

        /**
         * Builds the official Gemini REST `generateContent` JSON payload for TTS.
         * - For dedicated `*-tts` models: sends exact sanitized transcript WITHOUT `systemInstruction`
         *   or forced `temperature: 0.0` (those fields trigger HTTP 400/500 or 0-token outputs on TTS endpoints,
         *   and Gemini TTS treats text input natively as a verbatim transcript).
         * - For non-dedicated `native-audio` models: uses the strict verbatim wrapper prompt without `temperature`.
         */
        fun buildGeneratePayloadJson(
            modelId: String,
            sanitizedText: String,
            profile: TtsVoiceProfile
        ): String {
            val isDedicatedTtsModel = modelId.contains("tts", ignoreCase = true)
            val promptText = if (isDedicatedTtsModel) {
                sanitizedText
            } else {
                VerbatimPromptBuilder.buildCombinedVerbatimPrompt(profile, sanitizedText)
            }

            val contents = JSONArray().put(
                JSONObject().apply {
                    put("role", "user")
                    put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", promptText))
                    )
                }
            )

            val boundVoiceName = TtsVoiceProfile.boundVoiceNameFor(profile)
            check(TtsVoiceProfile.isVoiceBindingValid(profile, boundVoiceName)) {
                "Voice binding violation for ${profile.storageKey}: $boundVoiceName"
            }
            val generationConfig = JSONObject().apply {
                put("responseModalities", JSONArray().put("AUDIO"))
                put(
                    "speechConfig",
                    JSONObject().put(
                        "voiceConfig",
                        JSONObject().put(
                            "prebuiltVoiceConfig",
                            JSONObject().put("voiceName", boundVoiceName)
                        )
                    )
                )
            }

            return JSONObject().apply {
                put("contents", contents)
                put("generationConfig", generationConfig)
            }.toString()
        }

        fun buildSynthesisModelOrder(
            preferredModel: String?,
            fallbackModels: List<String>
        ): List<String> {
            return buildList {
                val cleanPref = preferredModel?.removePrefix("models/")?.trim().orEmpty()
                if (cleanPref.isNotEmpty() && scoreTtsModel(cleanPref) > 0) {
                    add(cleanPref)
                }
                fallbackModels.forEach { raw ->
                    val clean = raw.removePrefix("models/").trim()
                    if (clean.isNotEmpty() && scoreTtsModel(clean) > 0) {
                        add(clean)
                    }
                }
                DEFAULT_TTS_PRIORITY.forEach { add(it) }
            }.distinct()
        }

        fun formatEngineLabel(modelId: String): String {
            val clean = modelId.removePrefix("models/").trim()
            return if (clean.contains("tts", ignoreCase = true)) {
                "Gemini TTS ($clean)"
            } else {
                "Gemini Audio ($clean)"
            }
        }

        /**
         * Pure-Kotlin structured error parser that reads Gemini's standard
         * `{"error":{"status":"...","message":"..."}}` payload without stub Android `org.json`
         * dependencies, so it runs identically on Android and JVM unit tests.
         */
        fun extractStructuredError(responseBody: String): GeminiApiErrorDetails {
            val trimmed = responseBody.trim()
            if (!trimmed.startsWith("{")) return GeminiApiErrorDetails()

            val statusRegex = Regex(""""status"\s*:\s*"((?:\\.|[^"\\])*)"""")
            val messageRegex = Regex(""""message"\s*:\s*"((?:\\.|[^"\\])*)"""")

            val status = statusRegex.find(trimmed)?.groupValues?.getOrNull(1).orEmpty()
                .replace("\\\"", "\"")
                .trim()
            val message = messageRegex.find(trimmed)?.groupValues?.getOrNull(1).orEmpty()
                .replace("\\\"", "\"")
                .replace("\\n", " ")
                .trim()
                .take(180)
            return GeminiApiErrorDetails(status = status, message = message)
        }

        /**
         * Strict HTTP-code-first error mapper.
         * Never falsely reports "429 Quota Exceeded" when HTTP status is 400, 403, 404, or 500!
         */
        fun mapHttpError(
            httpCode: Int,
            responseBody: String,
            modelId: String? = null
        ): Pair<GeminiErrorKind, String> {
            val details = extractStructuredError(responseBody)
            val statusUpper = details.status.uppercase()
            val msgLower = details.message.lowercase()
            val shortDetail = if (details.message.isNotBlank()) " — ${details.message}" else ""
            val modelTag = if (!modelId.isNullOrBlank()) " ($modelId)" else ""

            return when (httpCode) {
                401 -> GeminiErrorKind.INVALID_KEY to
                    "HTTP 401: ভুল বা অবৈধ Gemini API Key।$shortDetail"

                403 -> {
                    if (msgLower.contains("api key not valid") || statusUpper == "UNAUTHENTICATED") {
                        GeminiErrorKind.INVALID_KEY to
                            "HTTP 403: ভুল বা অবৈধ Gemini API Key।$shortDetail"
                    } else {
                        GeminiErrorKind.PERMISSION_DENIED to
                            "HTTP 403: এই API Key-র অনুমতি নেই অথবা Generative Language API চালু নেই।$shortDetail"
                    }
                }

                400 -> {
                    if (msgLower.contains("api key not valid") ||
                        msgLower.contains("api_key_invalid") ||
                        statusUpper == "UNAUTHENTICATED"
                    ) {
                        GeminiErrorKind.INVALID_KEY to
                            "HTTP 400: অবৈধ Gemini API Key ফরম্যাট বা ভ্যালু।$shortDetail"
                    } else {
                        GeminiErrorKind.BAD_REQUEST to
                            "HTTP 400: অনুরোধ বা অডিও প্যারামিটার গ্রহণ করা হয়নি$modelTag।$shortDetail"
                    }
                }

                404 -> GeminiErrorKind.MODEL_UNAVAILABLE to
                    "HTTP 404: মডেল$modelTag এই API ভার্সনে বা আপনার Key-তে পাওয়া যায়নি।$shortDetail"

                429 -> GeminiErrorKind.QUOTA_EXCEEDED to
                    "HTTP 429: Gemini রেট লিমিট বা কোটা শেষ। কিছুক্ষণ অপেক্ষা করে আবার চেষ্টা করুন।$shortDetail"

                in 500..599 -> GeminiErrorKind.SERVER_ERROR to
                    "HTTP $httpCode: Google Gemini সার্ভারে সাময়িক সমস্যা$modelTag। কিছুক্ষণ পর চেষ্টা করুন।"

                else -> GeminiErrorKind.UNKNOWN to
                    "Gemini রিকোয়েস্ট ব্যর্থ (HTTP $httpCode)$modelTag।$shortDetail"
            }
        }

        fun parseModelListJson(jsonBody: String): List<GeminiModelCandidate> {
            val root = runCatching { JSONObject(jsonBody) }.getOrNull() ?: return emptyList()
            val models = root.optJSONArray("models") ?: return emptyList()
            val result = mutableListOf<GeminiModelCandidate>()

            for (i in 0 until models.length()) {
                val obj = models.optJSONObject(i) ?: continue
                val rawName = obj.optString("name").trim()
                val modelId = rawName.removePrefix("models/").trim()
                if (modelId.isEmpty()) continue

                val methods = obj.optJSONArray("supportedGenerationMethods")
                var supportsGenerate = false
                if (methods != null) {
                    for (m in 0 until methods.length()) {
                        if (methods.optString(m) == "generateContent") {
                            supportsGenerate = true
                            break
                        }
                    }
                }
                if (!supportsGenerate) continue

                val score = scoreTtsModel(modelId)
                if (score <= 0) continue

                result.add(
                    GeminiModelCandidate(
                        modelId = modelId,
                        displayName = obj.optString("displayName").ifBlank { modelId },
                        score = score
                    )
                )
            }

            return result.sortedByDescending { it.score }
        }

        /**
         * Scores ONLY genuine audio-output / TTS-capable models.
         * Explicitly excludes standard text-only models (e.g., `gemini-2.5-flash`, `gemini-2.5-pro`)
         * because calling them with `responseModalities: ["AUDIO"]` triggers HTTP 400 / 0 output tokens.
         */
        fun scoreTtsModel(modelId: String): Int {
            val lower = modelId.lowercase()
            if (lower.contains("embedding") ||
                lower.contains("imagen") ||
                lower.contains("veo") ||
                lower.contains("aqa") ||
                lower.contains("bison") ||
                lower.contains("robotics") ||
                lower.contains("computer-use") ||
                lower.contains("thinking") ||
                lower.contains("transcribe")
            ) {
                return -1
            }

            return when {
                lower == "gemini-3.8-flash-tts" -> 120
                lower == "gemini-3.8-flash-lite-tts" -> 115
                lower.startsWith("gemini-3") && lower.contains("flash") && lower.contains("tts") -> 110
                lower.startsWith("gemini-3") && lower.contains("tts") -> 105
                lower == "gemini-2.5-flash-tts" -> 95
                lower == "gemini-2.5-flash-preview-tts" -> 90
                lower == "gemini-2.5-pro-tts" -> 85
                lower == "gemini-2.5-pro-preview-tts" -> 80
                lower.contains("tts") -> 75
                lower.contains("native-audio") -> 50
                else -> -1
            }
        }
    }
}
