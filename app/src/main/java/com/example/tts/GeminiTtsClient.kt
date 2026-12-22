package com.example.tts

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

/**
 * Pure-Kotlin HTTPS client for Google Gemini BYOK Text-to-Speech.
 * - Connects directly to https://generativelanguage.googleapis.com (zero JRS server proxy).
 * - Sends user API key strictly via the `x-goog-api-key` header (never in URL query params).
 * - Auto-detects the best audio-capable Gemini TTS model for the user's key.
 */
class GeminiTtsClient {

    suspend fun detectAndTestBestModel(apiKey: String): TtsKeyTestState = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            return@withContext TtsKeyTestState.Invalid(
                errorKind = GeminiErrorKind.MISSING_KEY,
                message = "আগে আপনার Gemini API Key বসান।"
            )
        }

        val listResult = fetchModelCandidates(cleanKey)
        if (listResult is ModelListResult.Error) {
            return@withContext TtsKeyTestState.Invalid(
                errorKind = listResult.errorKind,
                message = listResult.message
            )
        }

        val discovered = (listResult as ModelListResult.Success).candidates
        val orderedPool = buildCandidatePool(discovered)
        if (orderedPool.isEmpty()) {
            return@withContext TtsKeyTestState.Invalid(
                errorKind = GeminiErrorKind.MODEL_UNAVAILABLE,
                message = "এই Key দিয়ে অডিও-সক্ষম কোনো Gemini মডেল পাওয়া যায়নি।"
            )
        }

        var lastFailure: GeminiSynthesisResult.Failure? = null
        val probeModels = orderedPool.take(MAX_PROBE_CANDIDATES)
        for (modelId in probeModels) {
            val probeResult = callGenerateAudio(
                apiKey = cleanKey,
                modelId = modelId,
                sanitizedText = VerbatimPromptBuilder.buildProbeText(),
                profile = TtsVoiceProfile.GIRL_JANNAT,
                includeSystemInstruction = true
            )
            when (probeResult) {
                is GeminiSynthesisResult.AudioReady -> {
                    val remaining = orderedPool.filter { it != modelId }.take(4)
                    return@withContext TtsKeyTestState.Valid(
                        modelId = modelId,
                        engineLabel = formatEngineLabel(modelId),
                        latencyMs = probeResult.latencyMs,
                        fallbackCandidates = remaining
                    )
                }
                is GeminiSynthesisResult.Failure -> {
                    lastFailure = probeResult
                    // Fail fast on auth or quota exhaustion across the project
                    if (probeResult.errorKind == GeminiErrorKind.INVALID_KEY ||
                        probeResult.errorKind == GeminiErrorKind.QUOTA_EXCEEDED
                    ) {
                        return@withContext TtsKeyTestState.Invalid(
                            errorKind = probeResult.errorKind,
                            message = probeResult.message
                        )
                    }
                }
            }
        }

        val finalError = lastFailure
        TtsKeyTestState.Invalid(
            errorKind = finalError?.errorKind ?: GeminiErrorKind.MODEL_UNAVAILABLE,
            message = finalError?.message
                ?: "অডিও আউটপুট দিতে সক্ষম কোনো Gemini মডেল পাওয়া যায়নি।"
        )
    }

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

        val candidates = buildList {
            if (!preferredModel.isNullOrBlank()) add(preferredModel.trim())
            fallbackModels.forEach { if (it.isNotBlank()) add(it.trim()) }
            DEFAULT_TTS_PRIORITY.forEach { add(it) }
        }.distinct().take(4)

        var lastFailure: GeminiSynthesisResult.Failure? = null
        for (modelId in candidates) {
            // Attempt 1: strict systemInstruction + user verbatim text
            val first = callGenerateAudio(
                apiKey = cleanKey,
                modelId = modelId,
                sanitizedText = sanitizedText,
                profile = profile,
                includeSystemInstruction = true
            )
            if (first is GeminiSynthesisResult.AudioReady) {
                return@withContext first
            }

            val failure1 = first as GeminiSynthesisResult.Failure
            if (failure1.errorKind == GeminiErrorKind.INVALID_KEY ||
                failure1.errorKind == GeminiErrorKind.QUOTA_EXCEEDED
            ) {
                return@withContext failure1
            }

            // Attempt 2 (safe retry): combined verbatim prompt for TTS models rejecting systemInstruction
            // or transient text-only output
            if (failure1.httpCode == 400 ||
                failure1.errorKind == GeminiErrorKind.TEXT_ONLY_OR_REFUSAL
            ) {
                val retry = callGenerateAudio(
                    apiKey = cleanKey,
                    modelId = modelId,
                    sanitizedText = sanitizedText,
                    profile = profile,
                    includeSystemInstruction = false
                )
                if (retry is GeminiSynthesisResult.AudioReady) {
                    return@withContext retry
                }
                val failure2 = retry as GeminiSynthesisResult.Failure
                if (failure2.errorKind == GeminiErrorKind.INVALID_KEY ||
                    failure2.errorKind == GeminiErrorKind.QUOTA_EXCEEDED
                ) {
                    return@withContext failure2
                }
                lastFailure = failure2
            } else {
                lastFailure = failure1
            }
        }

        lastFailure ?: GeminiSynthesisResult.Failure(
            errorKind = GeminiErrorKind.MODEL_UNAVAILABLE,
            message = "Gemini TTS থেকে অডিও তৈরি করা যায়নি।"
        )
    }

    private sealed class ModelListResult {
        data class Success(val candidates: List<GeminiModelCandidate>) : ModelListResult()
        data class Error(val errorKind: GeminiErrorKind, val message: String) : ModelListResult()
    }

    private fun fetchModelCandidates(apiKey: String): ModelListResult {
        val conn = runCatching {
            (URL("$BASE_API_URL/models").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("x-goog-api-key", apiKey)
                setRequestProperty("Accept", "application/json")
            }
        }.getOrElse {
            return ModelListResult.Error(
                GeminiErrorKind.NETWORK_TIMEOUT,
                "Gemini সার্ভারে কানেক্ট করা যায়নি।"
            )
        }

        return try {
            val code = conn.responseCode
            val body = readResponseBody(conn, code)
            if (code !in 200..299) {
                val mapped = mapHttpError(code, body)
                return ModelListResult.Error(mapped.first, mapped.second)
            }
            val parsed = parseModelListJson(body)
            ModelListResult.Success(parsed)
        } catch (_: SocketTimeoutException) {
            ModelListResult.Error(
                GeminiErrorKind.NETWORK_TIMEOUT,
                "নেটওয়ার্ক টাইমআউট হয়েছে। ইন্টারনেট সংযোগ চেক করুন।"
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

    private fun callGenerateAudio(
        apiKey: String,
        modelId: String,
        sanitizedText: String,
        profile: TtsVoiceProfile,
        includeSystemInstruction: Boolean
    ): GeminiSynthesisResult {
        val cleanModel = modelId.removePrefix("models/").trim()
        if (cleanModel.isEmpty() || !MODEL_ID_REGEX.matches(cleanModel)) {
            return GeminiSynthesisResult.Failure(
                errorKind = GeminiErrorKind.MODEL_UNAVAILABLE,
                message = "অবৈধ মডেল নাম।"
            )
        }

        val startMs = System.currentTimeMillis()
        val endpoint = "$BASE_API_URL/models/$cleanModel:generateContent"
        val payload = buildGeneratePayload(sanitizedText, profile, includeSystemInstruction)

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
        }.getOrElse {
            return GeminiSynthesisResult.Failure(
                errorKind = GeminiErrorKind.NETWORK_TIMEOUT,
                message = "Gemini API কানেকশন ব্যর্থ হয়েছে।"
            )
        }

        return try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }
            val code = conn.responseCode
            val body = readResponseBody(conn, code)
            val latencyMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)

            if (code !in 200..299) {
                val (kind, msg) = mapHttpError(code, body)
                return GeminiSynthesisResult.Failure(
                    errorKind = kind,
                    message = msg,
                    httpCode = code
                )
            }

            parseAudioResponse(body, cleanModel, latencyMs)
        } catch (_: SocketTimeoutException) {
            GeminiSynthesisResult.Failure(
                errorKind = GeminiErrorKind.NETWORK_TIMEOUT,
                message = "Gemini রেসপন্স টাইমআউট হয়েছে।"
            )
        } catch (t: Throwable) {
            GeminiSynthesisResult.Failure(
                errorKind = GeminiErrorKind.UNKNOWN,
                message = "নেটওয়ার্ক এরর: ${t.javaClass.simpleName}"
            )
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private fun buildGeneratePayload(
        sanitizedText: String,
        profile: TtsVoiceProfile,
        includeSystemInstruction: Boolean
    ): JSONObject {
        val userText = if (includeSystemInstruction) {
            VerbatimPromptBuilder.buildVerbatimUserPrompt(sanitizedText)
        } else {
            VerbatimPromptBuilder.buildCombinedVerbatimPrompt(profile, sanitizedText)
        }

        val contents = JSONArray().put(
            JSONObject().apply {
                put("role", "user")
                put(
                    "parts",
                    JSONArray().put(JSONObject().put("text", userText))
                )
            }
        )

        val generationConfig = JSONObject().apply {
            put("responseModalities", JSONArray().put("AUDIO"))
            put("temperature", 0.0)
            put(
                "speechConfig",
                JSONObject().put(
                    "voiceConfig",
                    JSONObject().put(
                        "prebuiltVoiceConfig",
                        JSONObject().put("voiceName", profile.geminiVoiceName)
                    )
                )
            )
        }

        return JSONObject().apply {
            if (includeSystemInstruction) {
                put(
                    "systemInstruction",
                    JSONObject().put(
                        "parts",
                        JSONArray().put(
                            JSONObject().put("text", VerbatimPromptBuilder.buildSystemInstruction(profile))
                        )
                    )
                )
            }
            put("contents", contents)
            put("generationConfig", generationConfig)
        }
    }

    private fun parseAudioResponse(
        jsonBody: String,
        modelId: String,
        latencyMs: Long
    ): GeminiSynthesisResult {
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
                    message = "Gemini কোনো অডিও রেসপন্স পাঠায়নি।"
                )
            }
        }

        val textOnlyCollector = StringBuilder()
        for (i in 0 until candidates.length()) {
            val candidate = candidates.optJSONObject(i) ?: continue
            val finishReason = candidate.optString("finishReason").orEmpty()
            val parts = candidate.optJSONObject("content")?.optJSONArray("parts")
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
                            if (decoded != null && decoded.size >= MIN_VALID_AUDIO_BYTES) {
                                return GeminiSynthesisResult.AudioReady(
                                    audioBytes = decoded,
                                    mimeType = mimeType.ifEmpty { "audio/L16;rate=24000" },
                                    modelId = modelId,
                                    latencyMs = latencyMs
                                )
                            }
                        }
                    }
                    val txt = part.optString("text")
                    if (!txt.isNullOrBlank()) {
                        textOnlyCollector.append(txt).append(' ')
                    }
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

        return if (VerbatimPromptBuilder.looksLikeRefusalOrChatter(textOnlyCollector.toString())) {
            GeminiSynthesisResult.Failure(
                errorKind = GeminiErrorKind.TEXT_ONLY_OR_REFUSAL,
                message = "Gemini অডিওর বদলে শুধু টেক্সট রেসপন্স দিয়েছে।"
            )
        } else {
            GeminiSynthesisResult.Failure(
                errorKind = GeminiErrorKind.EMPTY_AUDIO,
                message = "Gemini থেকে খালি বা অকার্যকর অডিও এসেছে।"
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
        private const val BASE_API_URL = "https://generativelanguage.googleapis.com/v1beta"
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 12_000
        private const val SYNTH_READ_TIMEOUT_MS = 22_000
        private const val MAX_PROBE_CANDIDATES = 5
        private const val MIN_VALID_AUDIO_BYTES = 128

        private val MODEL_ID_REGEX = Regex("^[a-zA-Z0-9._-]+$")

        val DEFAULT_TTS_PRIORITY: List<String> = listOf(
            "gemini-2.5-flash-preview-tts",
            "gemini-2.5-pro-preview-tts",
            "gemini-2.5-flash",
            "gemini-2.5-pro"
        )

        fun formatEngineLabel(modelId: String): String {
            val clean = modelId.removePrefix("models/").trim()
            return if (clean.contains("tts", ignoreCase = true)) {
                "Gemini TTS ($clean)"
            } else {
                "Gemini Audio ($clean)"
            }
        }

        fun mapHttpError(httpCode: Int, responseBody: String): Pair<GeminiErrorKind, String> {
            val lowerBody = responseBody.lowercase()
            return when {
                httpCode == 401 || httpCode == 403 ||
                    lowerBody.contains("api_key_invalid") ||
                    lowerBody.contains("api key not valid") ||
                    lowerBody.contains("permission_denied") ->
                    GeminiErrorKind.INVALID_KEY to "ভুল বা অননুমোদিত Gemini API Key (HTTP $httpCode)।"

                httpCode == 429 || lowerBody.contains("resource_exhausted") || lowerBody.contains("quota") ->
                    GeminiErrorKind.QUOTA_EXCEEDED to "Gemini কোটা / লিমিট শেষ (429)। পরে আবার চেষ্টা করুন বা Fallback চালু রাখুন।"

                httpCode == 404 || lowerBody.contains("not found") ->
                    GeminiErrorKind.MODEL_UNAVAILABLE to "এই মডেলটি এই Key-তে উপলব্ধ নয় (404)।"

                httpCode == 400 && lowerBody.contains("api key") ->
                    GeminiErrorKind.INVALID_KEY to "অবৈধ Gemini API Key ফরম্যাট।"

                httpCode == 400 ->
                    GeminiErrorKind.MODEL_UNAVAILABLE to "মডেলটি এই অডিও রিকোয়েস্ট সাপোর্ট করে না (400)।"

                httpCode in 500..599 ->
                    GeminiErrorKind.NETWORK_TIMEOUT to "Gemini সার্ভারে সাময়িক সমস্যা (HTTP $httpCode)।"

                else ->
                    GeminiErrorKind.UNKNOWN to "Gemini রিকোয়েস্ট ব্যর্থ (HTTP $httpCode)।"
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

        fun scoreTtsModel(modelId: String): Int {
            val lower = modelId.lowercase()
            if (lower.contains("embedding") ||
                lower.contains("imagen") ||
                lower.contains("veo") ||
                lower.contains("aqa") ||
                lower.contains("bison") ||
                lower.contains("robotics")
            ) {
                return -1
            }

            return when {
                lower == "gemini-2.5-flash-preview-tts" -> 100
                lower.contains("flash") && lower.contains("tts") -> 95
                lower == "gemini-2.5-pro-preview-tts" -> 90
                lower.contains("tts") -> 88
                lower.contains("native-audio") -> 70
                lower == "gemini-2.5-flash" -> 50
                lower == "gemini-2.5-pro" -> 40
                lower.startsWith("gemini-2.") && lower.contains("flash") -> 30
                else -> -1
            }
        }

        fun buildCandidatePool(discovered: List<GeminiModelCandidate>): List<String> {
            val list = LinkedHashSet<String>()
            discovered.sortedByDescending { it.score }.forEach { list.add(it.modelId) }
            // Keep official TTS candidates as secondary safety net only if list API omits preview tags
            if (list.none { it.contains("tts", ignoreCase = true) }) {
                list.add("gemini-2.5-flash-preview-tts")
                list.add("gemini-2.5-pro-preview-tts")
            }
            return list.toList()
        }
    }
}
