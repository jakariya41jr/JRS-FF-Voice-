package com.example.tts

enum class TtsVoiceProfile(
    val storageKey: String,
    val displayName: String,
    val shortLabel: String,
    val subtitle: String,
    val geminiVoiceName: String,
    val voiceStyleDirective: String,
    val androidFallbackPitch: Float,
    val androidFallbackRate: Float
) {
    GIRL_JANNAT(
        storageKey = "girl_jannat",
        displayName = "Girl Mode (Jannat)",
        shortLabel = "Jannat",
        subtitle = "Natural young female voice",
        geminiVoiceName = "Kore",
        voiceStyleDirective = "Deliver in a clear, natural young female voice with accurate Bengali/Banglish/English pronunciation.",
        androidFallbackPitch = 1.24f,
        androidFallbackRate = 1.02f
    ),
    BOY_JAKARIYA(
        storageKey = "boy_jakariya",
        displayName = "Boy Mode (Jakariya)",
        shortLabel = "Jakariya",
        subtitle = "Natural confident male voice",
        geminiVoiceName = "Orus",
        voiceStyleDirective = "Deliver in a clear, natural young male voice with accurate Bengali/Banglish/English pronunciation.",
        androidFallbackPitch = 0.88f,
        androidFallbackRate = 1.00f
    );

    companion object {
        fun fromKey(raw: String?): TtsVoiceProfile {
            return entries.firstOrNull { it.storageKey.equals(raw?.trim(), ignoreCase = true) }
                ?: GIRL_JANNAT
        }
    }
}

enum class TtsEngineType(val displayLabel: String) {
    NONE("Not Configured"),
    GEMINI("Google Gemini TTS"),
    ANDROID_FALLBACK("Android TTS Fallback (Offline)")
}

enum class GeminiErrorKind {
    MISSING_KEY,
    INVALID_KEY,
    PERMISSION_DENIED,
    BAD_REQUEST,
    QUOTA_EXCEEDED,
    NETWORK_TIMEOUT,
    SERVER_ERROR,
    TEXT_ONLY_OR_REFUSAL,
    MODEL_UNAVAILABLE,
    EMPTY_AUDIO,
    UNKNOWN
}

sealed class TtsKeyTestState {
    data object Idle : TtsKeyTestState()
    data object Testing : TtsKeyTestState()

    /**
     * API key itself was validated via a single lightweight GET /v1beta/models call.
     * Kept strictly separate from audio synthesis so unsupported TTS params or model
     * unavailability never falsely mark a valid API key as invalid or 429.
     */
    data class Valid(
        val modelId: String?,
        val engineLabel: String,
        val latencyMs: Long,
        val fallbackCandidates: List<String>,
        val modelWarning: String? = null
    ) : TtsKeyTestState()

    data class Invalid(
        val errorKind: GeminiErrorKind,
        val message: String,
        val httpCode: Int = 0
    ) : TtsKeyTestState()
}

sealed class TtsSpeakState {
    data object Idle : TtsSpeakState()
    data class Synthesizing(
        val profile: TtsVoiceProfile,
        val engineHint: String
    ) : TtsSpeakState()

    data class Playing(
        val profile: TtsVoiceProfile,
        val engineType: TtsEngineType,
        val engineBadge: String,
        val textPreview: String
    ) : TtsSpeakState()

    data class Error(
        val message: String,
        val errorKind: GeminiErrorKind = GeminiErrorKind.UNKNOWN
    ) : TtsSpeakState()
}

sealed class GeminiSynthesisResult {
    data class AudioReady(
        val audioBytes: ByteArray,
        val mimeType: String,
        val modelId: String,
        val latencyMs: Long
    ) : GeminiSynthesisResult()

    data class Failure(
        val errorKind: GeminiErrorKind,
        val message: String,
        val httpCode: Int = 0
    ) : GeminiSynthesisResult()
}

data class GeminiModelCandidate(
    val modelId: String,
    val displayName: String,
    val score: Int
)

data class GeminiApiErrorDetails(
    val status: String = "",
    val message: String = ""
)
