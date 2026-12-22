package com.example.tts

import android.content.Context
import com.example.audio.SoundEngine
import com.example.data.prefs.AppPreferences
import com.example.system.DiagnosticLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Shared coordinator for BYOK Gemini Text-to-Voice across DashboardScreen,
 * FloatingOverlayService, and SettingsScreen.
 */
class TtsController(
    context: Context,
    private val prefs: AppPreferences,
    private val soundEngine: SoundEngine,
    val keyStorage: GeminiKeyStorage = GeminiKeyStorage(context)
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val geminiClient = GeminiTtsClient()
    private val cacheBridge = TtsAudioCacheBridge(context)

    private var activeJob: Job? = null

    @Volatile
    private var activeRequestId: Long = 0L

    val hasApiKey: StateFlow<Boolean> = keyStorage.hasApiKey
    val maskedKey: StateFlow<String> = keyStorage.maskedKey
    val isKeystoreDegraded: StateFlow<Boolean> = keyStorage.isKeystoreDegraded

    val detectedModel: StateFlow<String?> = prefs.ttsDetectedModel
    val detectedEngineLabel: StateFlow<String> = prefs.ttsDetectedEngineLabel
    val lastVerifiedAtMs: StateFlow<Long> = prefs.ttsLastVerifiedAtMs
    val androidFallbackEnabled: StateFlow<Boolean> = prefs.ttsAndroidFallbackEnabled

    private val _selectedProfile = MutableStateFlow(
        TtsVoiceProfile.canonicalProfileForId(prefs.ttsVoiceProfileKey.value)
    )
    val selectedProfile: StateFlow<TtsVoiceProfile> = _selectedProfile.asStateFlow()

    private val _keyTestState = MutableStateFlow<TtsKeyTestState>(TtsKeyTestState.Idle)
    val keyTestState: StateFlow<TtsKeyTestState> = _keyTestState.asStateFlow()

    private val _speakState = MutableStateFlow<TtsSpeakState>(TtsSpeakState.Idle)
    val speakState: StateFlow<TtsSpeakState> = _speakState.asStateFlow()

    private val _lastUsedEngineBadge = MutableStateFlow(
        if (prefs.ttsDetectedModel.value != null) {
            prefs.ttsDetectedEngineLabel.value.ifBlank {
                GeminiTtsClient.formatEngineLabel(prefs.ttsDetectedModel.value.orEmpty())
            }
        } else {
            "Set Gemini Key in Settings"
        }
    )
    val lastUsedEngineBadge: StateFlow<String> = _lastUsedEngineBadge.asStateFlow()

    init {
        scope.launch {
            soundEngine.playingCardId.collect { playingId ->
                if (playingId != SoundEngine.TTS_CARD_ID && _speakState.value is TtsSpeakState.Playing) {
                    _speakState.value = TtsSpeakState.Idle
                }
            }
        }
    }

    fun selectVoiceProfile(profile: TtsVoiceProfile) {
        prefs.setTtsVoiceProfileKey(profile.storageKey)
        _selectedProfile.value = profile
        runCatching {
            android.util.Log.d(
                "JrsGeminiTts",
                "Selected profileId=${profile.storageKey} gender=${profile.expectedGender} boundVoice=${TtsVoiceProfile.boundVoiceNameFor(profile)}"
            )
        }
    }

    fun setAndroidFallbackEnabled(enabled: Boolean) {
        prefs.setTtsAndroidFallbackEnabled(enabled)
    }

    fun saveAndTestApiKey(rawKey: String) {
        val candidate = rawKey.trim()
        val effectiveKey = candidate.ifEmpty { keyStorage.getApiKey() }
        if (effectiveKey.isEmpty()) {
            _keyTestState.value = TtsKeyTestState.Invalid(
                errorKind = GeminiErrorKind.MISSING_KEY,
                message = "আগে আপনার Gemini API Key বসান।"
            )
            return
        }

        if (candidate.isNotEmpty()) {
            keyStorage.saveApiKey(candidate)
        }

        scope.launch {
            _keyTestState.value = TtsKeyTestState.Testing
            val result = geminiClient.detectAndTestBestModel(effectiveKey)
            _keyTestState.value = result
            when (result) {
                is TtsKeyTestState.Valid -> {
                    val detectedId = result.modelId
                    if (!detectedId.isNullOrBlank()) {
                        prefs.saveTtsDetectedModelInfo(
                            modelId = detectedId,
                            engineLabel = result.engineLabel,
                            fallbackModels = result.fallbackCandidates,
                            verifiedAtMs = System.currentTimeMillis()
                        )
                        _lastUsedEngineBadge.value = result.engineLabel
                    } else {
                        prefs.clearTtsDetectedModelInfo()
                        _lastUsedEngineBadge.value = if (prefs.ttsAndroidFallbackEnabled.value) {
                            "Key Valid • Offline TTS Ready"
                        } else {
                            "Key Valid • No TTS Model"
                        }
                    }
                }
                is TtsKeyTestState.Invalid -> {
                    if (result.errorKind == GeminiErrorKind.INVALID_KEY) {
                        prefs.clearTtsDetectedModelInfo()
                        _lastUsedEngineBadge.value = "Invalid Gemini Key"
                    }
                }
                else -> Unit
            }
        }
    }

    fun clearApiKey() {
        stopSpeaking()
        keyStorage.clearApiKey()
        prefs.clearTtsDetectedModelInfo()
        _keyTestState.value = TtsKeyTestState.Idle
        _speakState.value = TtsSpeakState.Idle
        _lastUsedEngineBadge.value = "Set Gemini Key in Settings"
    }

    fun speakAndInject(
        rawText: String,
        onStatusMessage: ((String) -> Unit)? = null
    ) {
        val text = VerbatimPromptBuilder.sanitizeInputText(rawText)
        if (text.isEmpty()) {
            val msg = "বলানোর জন্য কিছু টেক্সট লিখুন।"
            _speakState.value = TtsSpeakState.Error(msg, GeminiErrorKind.EMPTY_AUDIO)
            onStatusMessage?.invoke(msg)
            return
        }

        val lockedProfile = _selectedProfile.value
        val lockedVoiceName = TtsVoiceProfile.boundVoiceNameFor(lockedProfile)
        val requestId = ++activeRequestId
        val apiKey = keyStorage.getApiKey()
        val fallbackAllowed = prefs.ttsAndroidFallbackEnabled.value

        activeJob?.cancel()
        activeJob = scope.launch {
            // If no Gemini key is configured, allow optional local fallback clearly labeled
            if (apiKey.isEmpty()) {
                if (fallbackAllowed) {
                    runAndroidFallback(
                        requestId = requestId,
                        text = text,
                        profile = lockedProfile,
                        reasonNotice = "Gemini Key নেই — Android TTS Fallback (Offline) ব্যবহার হচ্ছে।",
                        onStatusMessage = onStatusMessage
                    )
                } else if (requestId == activeRequestId) {
                    val msg = "Settings → JRS AI Voice Settings-এ Gemini API Key বসান।"
                    _speakState.value = TtsSpeakState.Error(msg, GeminiErrorKind.MISSING_KEY)
                    onStatusMessage?.invoke(msg)
                }
                return@launch
            }

            val preferredModel = prefs.ttsDetectedModel.value
            val hintLabel = preferredModel?.let { GeminiTtsClient.formatEngineLabel(it) } ?: "Google Gemini TTS"
            _speakState.value = TtsSpeakState.Synthesizing(
                profile = lockedProfile,
                engineHint = hintLabel,
                boundVoiceName = lockedVoiceName
            )

            var result = geminiClient.synthesizeVerbatim(
                apiKey = apiKey,
                preferredModel = preferredModel,
                fallbackModels = prefs.ttsFallbackModels.value,
                rawText = text,
                profile = lockedProfile
            )

            if (requestId != activeRequestId) return@launch

            // Reject mismatched voice metadata (never cache) and regenerate once with the locked voice.
            if (result is GeminiSynthesisResult.AudioReady &&
                !TtsVoiceProfile.isVoiceBindingValid(lockedProfile, result.boundVoiceName)
            ) {
                DiagnosticLogger.warn(
                    "TTS",
                    "Voice mismatch detected for profile=${lockedProfile.storageKey} expected=$lockedVoiceName got=${result.boundVoiceName} — regenerating once"
                )
                result = geminiClient.synthesizeVerbatim(
                    apiKey = apiKey,
                    preferredModel = preferredModel,
                    fallbackModels = prefs.ttsFallbackModels.value,
                    rawText = text,
                    profile = lockedProfile
                )
                if (requestId != activeRequestId) return@launch
            }

            when (val finalResult = result) {
                is GeminiSynthesisResult.AudioReady -> {
                    // Fail closed if returned voice metadata still does not match the strictly locked profile voice.
                    if (!TtsVoiceProfile.isVoiceBindingValid(lockedProfile, finalResult.boundVoiceName)) {
                        val msg = "ভয়েস লক ভেরিফিকেশন ব্যর্থ হয়েছে (${finalResult.boundVoiceName} != $lockedVoiceName)।"
                        DiagnosticLogger.error("TTS", msg)
                        _speakState.value = TtsSpeakState.Error(msg, GeminiErrorKind.UNKNOWN)
                        onStatusMessage?.invoke(msg)
                        return@launch
                    }

                    val engineLabel = GeminiTtsClient.formatEngineLabel(finalResult.modelId)
                    if (finalResult.modelId != prefs.ttsDetectedModel.value) {
                        prefs.saveTtsDetectedModelInfo(
                            modelId = finalResult.modelId,
                            engineLabel = engineLabel,
                            fallbackModels = prefs.ttsFallbackModels.value,
                            verifiedAtMs = System.currentTimeMillis()
                        )
                    }
                    _lastUsedEngineBadge.value = engineLabel

                    val wavFile = cacheBridge.writeGeminiAudioToWavFile(
                        audioBytes = finalResult.audioBytes,
                        mimeType = finalResult.mimeType,
                        profile = lockedProfile,
                        boundVoiceName = finalResult.boundVoiceName
                    )
                    if (requestId != activeRequestId) return@launch
                    if (wavFile == null) {
                        handleGeminiFailure(
                            requestId = requestId,
                            failure = GeminiSynthesisResult.Failure(
                                GeminiErrorKind.EMPTY_AUDIO,
                                "Gemini অডিও ক্যাশ বাফারে লেখা যায়নি।"
                            ),
                            text = text,
                            profile = lockedProfile,
                            fallbackAllowed = fallbackAllowed,
                            onStatusMessage = onStatusMessage
                        )
                        return@launch
                    }

                    playWavThroughEngine(
                        requestId = requestId,
                        wavFile = wavFile,
                        profile = lockedProfile,
                        engineType = TtsEngineType.GEMINI,
                        engineBadge = engineLabel,
                        text = text,
                        onStatusMessage = onStatusMessage
                    )
                }
                is GeminiSynthesisResult.Failure -> {
                    handleGeminiFailure(
                        requestId = requestId,
                        failure = finalResult,
                        text = text,
                        profile = lockedProfile,
                        fallbackAllowed = fallbackAllowed,
                        onStatusMessage = onStatusMessage
                    )
                }
            }
        }
    }

    private suspend fun handleGeminiFailure(
        requestId: Long,
        failure: GeminiSynthesisResult.Failure,
        text: String,
        profile: TtsVoiceProfile,
        fallbackAllowed: Boolean,
        onStatusMessage: ((String) -> Unit)?
    ) {
        if (requestId != activeRequestId) return
        if (failure.errorKind == GeminiErrorKind.INVALID_KEY) {
            _lastUsedEngineBadge.value = "Invalid Gemini Key"
            _speakState.value = TtsSpeakState.Error(failure.message, failure.errorKind)
            onStatusMessage?.invoke(failure.message)
            return
        }

        if (fallbackAllowed) {
            runAndroidFallback(
                requestId = requestId,
                text = text,
                profile = profile,
                reasonNotice = "${failure.message} → Android TTS Fallback চালু হয়েছে।",
                onStatusMessage = onStatusMessage
            )
        } else {
            _speakState.value = TtsSpeakState.Error(failure.message, failure.errorKind)
            onStatusMessage?.invoke(failure.message)
        }
    }

    private suspend fun runAndroidFallback(
        requestId: Long,
        text: String,
        profile: TtsVoiceProfile,
        reasonNotice: String,
        onStatusMessage: ((String) -> Unit)?
    ) {
        if (requestId != activeRequestId) return
        val fallbackBadge = "Android TTS Fallback (Offline)"
        val lockedVoice = TtsVoiceProfile.boundVoiceNameFor(profile)
        _speakState.value = TtsSpeakState.Synthesizing(
            profile = profile,
            engineHint = fallbackBadge,
            boundVoiceName = lockedVoice
        )
        val fallbackFile = cacheBridge.synthesizeWithAndroidFallback(text, profile)
        if (requestId != activeRequestId) return
        if (fallbackFile == null) {
            val msg = "Android TTS Fallback (${profile.displayName}) পাওয়া যায়নি বা বিপরীত জেন্ডার ভয়েস ব্লক করা হয়েছে।"
            _speakState.value = TtsSpeakState.Error(msg, GeminiErrorKind.UNKNOWN)
            onStatusMessage?.invoke(msg)
            return
        }
        _lastUsedEngineBadge.value = fallbackBadge
        onStatusMessage?.invoke(reasonNotice)
        playWavThroughEngine(
            requestId = requestId,
            wavFile = fallbackFile,
            profile = profile,
            engineType = TtsEngineType.ANDROID_FALLBACK,
            engineBadge = fallbackBadge,
            text = text,
            onStatusMessage = onStatusMessage
        )
    }

    private fun playWavThroughEngine(
        requestId: Long,
        wavFile: java.io.File,
        profile: TtsVoiceProfile,
        engineType: TtsEngineType,
        engineBadge: String,
        text: String,
        onStatusMessage: ((String) -> Unit)?
    ) {
        if (requestId != activeRequestId) return
        val preview = text.take(28)
        val boundVoice = TtsVoiceProfile.boundVoiceNameFor(profile)
        _speakState.value = TtsSpeakState.Playing(
            profile = profile,
            engineType = engineType,
            engineBadge = engineBadge,
            textPreview = preview,
            boundVoiceName = boundVoice
        )

        val started = runCatching {
            soundEngine.playTempAudioFile(
                file = wavFile,
                title = "${profile.shortLabel}: $preview",
                deleteAfterPlayback = false,
                onError = { err ->
                    if (requestId == activeRequestId) {
                        _speakState.value = TtsSpeakState.Error(err, GeminiErrorKind.UNKNOWN)
                        onStatusMessage?.invoke(err)
                    }
                },
                onCompleted = {
                    if (requestId == activeRequestId && _speakState.value is TtsSpeakState.Playing) {
                        _speakState.value = TtsSpeakState.Idle
                    }
                }
            )
        }.getOrElse { err ->
            val msg = "অডিও রাউটিং গার্ড: ${err.message ?: err.javaClass.simpleName}"
            if (requestId == activeRequestId) {
                _speakState.value = TtsSpeakState.Error(msg, GeminiErrorKind.UNKNOWN)
                onStatusMessage?.invoke(msg)
            }
            false
        }

        if (!started && requestId == activeRequestId && _speakState.value is TtsSpeakState.Playing) {
            _speakState.value = TtsSpeakState.Idle
        }
    }

    fun stopSpeaking() {
        activeRequestId++
        activeJob?.cancel()
        activeJob = null
        if (soundEngine.playingCardId.value == SoundEngine.TTS_CARD_ID) {
            soundEngine.stopPlaybackOnly()
        }
        _speakState.value = TtsSpeakState.Idle
    }

    fun dispose() {
        activeJob?.cancel()
        cacheBridge.dispose()
        scope.cancel()
    }
}
