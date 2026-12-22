package com.example.tts

import java.util.Locale

/**
 * Canonical gender classification enforced across online Gemini TTS and offline fallback.
 */
enum class VoiceGender {
    FEMALE,
    MALE
}

/**
 * Deterministic voice profiles for JRS FF Voice BYOK Gemini TTS.
 * Developer: Md Jakariya Hasan | Supported by: MOHAMMAD RISHAD
 *
 * Strict hardcoded prebuilt voice bindings (zero rotation, randomization, or silent drift):
 * - "পরি মনি (Girl)" -> FEMALE, strictly "Kore"
 * - "হিরো আলম (Boy)" -> MALE, strictly "Charon"
 */
enum class TtsVoiceProfile(
    val storageKey: String,
    val displayName: String,
    val shortLabel: String,
    val subtitle: String,
    val geminiVoiceName: String,
    val expectedGender: VoiceGender,
    val voiceStyleDirective: String,
    val androidFallbackPitch: Float,
    val androidFallbackRate: Float
) {
    GIRL_PORI_MONI(
        storageKey = "girl_pori_moni",
        displayName = "পরি মনি (Girl)",
        shortLabel = "পরি মনি",
        subtitle = "Girl Mode • Bound: Kore",
        geminiVoiceName = "Kore",
        expectedGender = VoiceGender.FEMALE,
        voiceStyleDirective = "Deliver in a clear, natural young female voice with accurate Bengali/Banglish/English pronunciation. Never switch to a male voice.",
        androidFallbackPitch = 1.22f,
        androidFallbackRate = 1.00f
    ),
    BOY_HERO_ALOM(
        storageKey = "boy_hero_alom",
        displayName = "হিরো আলম (Boy)",
        shortLabel = "হিরো আলম",
        subtitle = "Boy Mode • Bound: Charon",
        geminiVoiceName = "Charon",
        expectedGender = VoiceGender.MALE,
        voiceStyleDirective = "Deliver in a clear, natural young male voice with accurate Bengali/Banglish/English pronunciation. Never switch to a female voice.",
        androidFallbackPitch = 0.86f,
        androidFallbackRate = 0.98f
    );

    companion object {
        const val BOUND_GIRL_VOICE_NAME = "Kore"
        const val BOUND_BOY_VOICE_NAME = "Charon"

        const val FIXED_GIRL_FALLBACK_PITCH = 1.22f
        const val FIXED_GIRL_FALLBACK_RATE = 1.00f
        const val FIXED_BOY_FALLBACK_PITCH = 0.86f
        const val FIXED_BOY_FALLBACK_RATE = 0.98f

        /**
         * Returns the strictly locked prebuilt Gemini voice name for [profile].
         * Uses canonical enum matching (never string/locale comparisons).
         */
        fun boundVoiceNameFor(profile: TtsVoiceProfile): String = when (profile) {
            GIRL_PORI_MONI -> BOUND_GIRL_VOICE_NAME
            BOY_HERO_ALOM -> BOUND_BOY_VOICE_NAME
        }

        /**
         * Validates that [voiceName] matches the exact locked prebuilt voice for [profile].
         */
        fun isVoiceBindingValid(profile: TtsVoiceProfile, voiceName: String): Boolean {
            return voiceName == boundVoiceNameFor(profile)
        }

        /**
         * Strict canonical ID/storageKey lookup using Locale.ROOT (never localized labels).
         */
        fun canonicalProfileForId(rawId: String?): TtsVoiceProfile {
            return when (rawId?.trim()?.lowercase(Locale.ROOT).orEmpty()) {
                "boy_hero_alom", "boy_jakariya" -> BOY_HERO_ALOM
                "girl_pori_moni", "girl_jannat" -> GIRL_PORI_MONI
                else -> GIRL_PORI_MONI
            }
        }

        fun fromKey(raw: String?): TtsVoiceProfile {
            val clean = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return when (clean) {
                "boy_hero_alom", "boy_jakariya", "hero_alom", "boy" -> BOY_HERO_ALOM
                "girl_pori_moni", "girl_jannat", "pori_moni", "girl" -> GIRL_PORI_MONI
                else -> GIRL_PORI_MONI
            }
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
        val engineHint: String,
        val boundVoiceName: String = TtsVoiceProfile.boundVoiceNameFor(profile)
    ) : TtsSpeakState()

    data class Playing(
        val profile: TtsVoiceProfile,
        val engineType: TtsEngineType,
        val engineBadge: String,
        val textPreview: String,
        val boundVoiceName: String = TtsVoiceProfile.boundVoiceNameFor(profile)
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
        val latencyMs: Long,
        val boundVoiceName: String = ""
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
