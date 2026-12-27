package com.example.audio

/**
 * Pure-Kotlin AudioPolicy capture-preset, mic fallback ordering, and session-recovery policy.
 * Shared across RootAudioPolicyProcess, ShizukuAudioPolicyProcess, and SoundEngine, and directly
 * unit-testable on the JVM with zero Android framework dependencies.
 */
object AudioCapturePresetPolicy {
    // Stable android.media.MediaRecorder.AudioSource integer constants
    const val SOURCE_DEFAULT = 0
    const val SOURCE_MIC = 1
    const val SOURCE_CAMCORDER = 5
    const val SOURCE_VOICE_RECOGNITION = 6
    const val SOURCE_VOICE_COMMUNICATION = 7
    const val SOURCE_UNPROCESSED = 9

    /**
     * Untouched baseline presets used for Free Fire game audio & cellular/SIM/VoIP calls.
     */
    fun primaryPolicyPresets(): IntArray = intArrayOf(
        SOURCE_MIC,
        SOURCE_VOICE_COMMUNICATION
    )

    /**
     * Extended presets keeping Free Fire & SIM call hooks first and unchanged, while adding
     * CAMCORDER capture matching used by WhatsApp, Messenger, IMO voice notes, and native phone recorders.
     */
    fun extendedPolicyPresets(): IntArray = intArrayOf(
        SOURCE_MIC,
        SOURCE_VOICE_COMMUNICATION,
        SOURCE_CAMCORDER
    )

    /**
     * Ordered physical mic sources for dual-mode live capture ("My Voice" ON).
     * Prefers VOICE_RECOGNITION first (consistent gain and low latency across OEM HALs), then
     * UNPROCESSED (API 24+) as secondary. Only includes MIC / DEFAULT when UID exclusion is active
     * so the virtual mic never feeds back into itself. Omits CAMCORDER to avoid video-mic
     * attenuation or conflicts during Free Fire, SIM calls, and VoIP sessions.
     */
    fun buildMicCaptureFallbackOrder(
        apiLevel: Int,
        excludeUidApplied: Boolean
    ): IntArray {
        val list = ArrayList<Int>(4)
        list.add(SOURCE_VOICE_RECOGNITION)
        if (apiLevel >= 24) {
            list.add(SOURCE_UNPROCESSED)
        }
        if (excludeUidApplied) {
            list.add(SOURCE_MIC)
            list.add(SOURCE_DEFAULT)
        }
        return list.toIntArray()
    }

    /**
     * Ordered AudioPolicy capture-preset registration attempts exclusively for the isolated Root
     * handler (`RootAudioPolicyProcess`).
     * - When UID exclusion is active (`uid=0` excluded), safely registers all major mic-using
     *   capture presets so Free Fire, SIM/VoIP calls, browsers/WebRTC, and recorders all receive
     *   injected audio without self-feedback.
     * - When UID exclusion is unavailable, omits VOICE_RECOGNITION and UNPROCESSED so Root's
     *   own live mic recorder never loops back into itself.
     * Always omits CAMCORDER to prevent OEM video-mic HAL rejections.
     */
    fun buildRootPolicyPresetAttempts(excludeUidApplied: Boolean): List<IntArray> {
        return if (excludeUidApplied) {
            listOf(
                intArrayOf(
                    SOURCE_MIC,
                    SOURCE_VOICE_COMMUNICATION,
                    SOURCE_DEFAULT,
                    SOURCE_VOICE_RECOGNITION,
                    SOURCE_UNPROCESSED
                ),
                intArrayOf(
                    SOURCE_MIC,
                    SOURCE_VOICE_COMMUNICATION,
                    SOURCE_DEFAULT
                ),
                primaryPolicyPresets()
            )
        } else {
            listOf(
                intArrayOf(
                    SOURCE_MIC,
                    SOURCE_VOICE_COMMUNICATION,
                    SOURCE_DEFAULT
                ),
                primaryPolicyPresets()
            )
        }
    }

    const val DEFAULT_MIX_SAMPLE_RATE = 48000

    /**
     * Normalizes the mix sample rate for elevated AudioPolicy injection so clips, music, and TTS
     * always feed a consistent 48 kHz mix stream (falling back to 48 kHz rather than 16 kHz if the
     * engine rate is transiently unset during recovery).
     */
    fun normalizeInjectionSampleRate(
        isElevatedActive: Boolean,
        engineSampleRate: Int
    ): Int {
        if (!isElevatedActive) return 0
        return if (engineSampleRate in 16000..48000) {
            engineSampleRate
        } else {
            DEFAULT_MIX_SAMPLE_RATE
        }
    }

    fun sourceName(source: Int): String = when (source) {
        SOURCE_DEFAULT -> "DEFAULT"
        SOURCE_MIC -> "MIC"
        SOURCE_CAMCORDER -> "CAMCORDER"
        SOURCE_VOICE_RECOGNITION -> "VOICE_RECOGNITION"
        SOURCE_VOICE_COMMUNICATION -> "VOICE_COMMUNICATION"
        SOURCE_UNPROCESSED -> "UNPROCESSED"
        else -> "SOURCE($source)"
    }

    fun formatPresetsSummary(presets: IntArray): String {
        return presets.joinToString(prefix = "[", postfix = "]", separator = ",") { sourceName(it) }
    }
}

object RootSessionRecoveryPolicy {
    const val MAX_AUTO_RECOVERY_ATTEMPTS = 3
    private val BACKOFF_DELAYS_MS = longArrayOf(250L, 600L, 1200L)

    // Stable android.media.AudioManager mode constants
    const val AUDIO_MODE_NORMAL = 0
    const val AUDIO_MODE_RINGTONE = 1
    const val AUDIO_MODE_IN_CALL = 2
    const val AUDIO_MODE_IN_COMMUNICATION = 3

    fun shouldAttemptAutoRecovery(
        currentMode: InjectionMode,
        isRootGranted: Boolean,
        attemptNumber: Int,
        isManualShutdown: Boolean
    ): Boolean {
        if (isManualShutdown || !isRootGranted) return false
        if (attemptNumber !in 1..MAX_AUTO_RECOVERY_ATTEMPTS) return false
        return currentMode == InjectionMode.ACTIVE_AUDIOPOLICY || currentMode == InjectionMode.STARTING
    }

    fun backoffDelayMs(attemptNumber: Int): Long {
        if (BACKOFF_DELAYS_MS.isEmpty()) return 300L
        val idx = (attemptNumber - 1).coerceIn(0, BACKOFF_DELAYS_MS.lastIndex)
        return BACKOFF_DELAYS_MS[idx]
    }

    /**
     * Protects active cellular/SIM calls, Free Fire voice chat, and WhatsApp/Messenger/IMO VoIP calls
     * from having AudioManager.mode forced back to MODE_NORMAL during clip cleanup or transient recovery.
     */
    fun shouldResetAudioModeToNormal(
        currentAudioMode: Int,
        isElevatedSessionActive: Boolean
    ): Boolean {
        if (isElevatedSessionActive) return false
        return currentAudioMode != AUDIO_MODE_RINGTONE &&
            currentAudioMode != AUDIO_MODE_IN_CALL &&
            currentAudioMode != AUDIO_MODE_IN_COMMUNICATION
    }

    /**
     * Guards against killing Root AudioPolicy on a single transient AudioTrack write error during
     * an IMO / Messenger / WhatsApp session handoff. Only treats sustained failures or repeated
     * DEAD_OBJECT (-6) errors as fatal so recovery can re-register cleanly.
     */
    fun shouldTreatWriteErrorAsFatal(
        consecutiveErrors: Int,
        writeCode: Int
    ): Boolean {
        if (consecutiveErrors <= 0) return false
        if (writeCode == -6 && consecutiveErrors >= 3) return true // AudioTrack.ERROR_DEAD_OBJECT
        return consecutiveErrors >= 20
    }

    /**
     * Prevents accidental reset_injection -> SPEAKER downgrades while Root AudioPolicy is active
     * and healthy, or while audio is actively playing, unless the caller explicitly forces OFF.
     */
    fun shouldAllowResetInjection(
        currentMode: InjectionMode,
        isRootActiveAndHealthy: Boolean,
        forceReset: Boolean,
        isPlaying: Boolean = false
    ): Boolean {
        if (forceReset) return true
        if (isPlaying && currentMode != InjectionMode.OFF) return false
        return !(currentMode == InjectionMode.ACTIVE_AUDIOPOLICY && isRootActiveAndHealthy)
    }

    /**
     * Strictly respects the user's explicit Injection state on lifecycle/overlay triggers
     * (`app_resume`, `overlay_start`, `overlay_task_removed`, `keepalive_*`). Never auto-starts
     * Root AudioPolicy or `app_process` when Injection Mode is OFF (or already running/starting).
     */
    fun shouldAutoAttachOnTrigger(
        userRequestedInjection: Boolean,
        currentMode: InjectionMode,
        isEngineRunning: Boolean,
        isRecovering: Boolean
    ): Boolean {
        if (currentMode == InjectionMode.ACTIVE_AUDIOPOLICY && isEngineRunning) return false
        if (currentMode == InjectionMode.STARTING || isRecovering) return false
        return userRequestedInjection || currentMode == InjectionMode.ACTIVE_AUDIOPOLICY
    }
}

object AudioCaptureAttachmentPolicy {
    const val CAPTURE_WAIT_TIMEOUT_MS = 1200L
    const val CAPTURE_WAIT_POLL_MS = 60L
    const val CAPTURE_RETRY_INTERVAL_MS = 250L
    const val CAPTURE_RETRY_MAX_MS = 6000L
    const val MIC_CLOSE_DEBOUNCE_MS = 200L

    fun shouldReleaseRootMicImmediately(myVoiceEnabled: Boolean): Boolean = !myVoiceEnabled

    fun isRoutableCaptureSource(source: Int): Boolean {
        return source == AudioCapturePresetPolicy.SOURCE_MIC ||
            source == AudioCapturePresetPolicy.SOURCE_VOICE_COMMUNICATION
    }

    fun hasRoutableCaptureSession(activeSources: IntArray): Boolean {
        return activeSources.any { isRoutableCaptureSource(it) }
    }

    fun shouldWaitForCaptureSession(
        isElevatedActive: Boolean,
        activeSources: IntArray
    ): Boolean {
        return isElevatedActive && !hasRoutableCaptureSession(activeSources)
    }

    fun shouldRetryCaptureAttachment(
        isElevatedActive: Boolean,
        elapsedMs: Long,
        activeSources: IntArray
    ): Boolean {
        if (!isElevatedActive) return false
        if (elapsedMs >= CAPTURE_RETRY_MAX_MS) return false
        return !hasRoutableCaptureSession(activeSources)
    }
}

object RootPolicyDiagnostics {
    data class MixAttemptSpec(
        val excludeUid: Boolean,
        val presets: IntArray
    )

    fun classifyExcludeUidFailure(
        sdkInt: Int,
        regCode: Int? = null,
        throwableName: String? = null,
        detail: String? = null
    ): String {
        val cleanDetail = detail?.trim().orEmpty()
        val combined = "$throwableName $cleanDetail"
        return when {
            combined.contains("SecurityException", ignoreCase = true) ||
                combined.contains("permission", ignoreCase = true) ||
                combined.contains("MODIFY_AUDIO_ROUTING", ignoreCase = true) -> {
                val msg = cleanDetail.ifBlank { throwableName ?: "UID exclusion permission denied" }
                "SecurityException: $msg"
            }
            sdkInt < 28 ||
                combined.contains("NoSuchMethodException", ignoreCase = true) ||
                combined.contains("NoSuchFieldException", ignoreCase = true) ||
                combined.contains("SDK check", ignoreCase = true) ||
                combined.contains("UnsupportedOperationException", ignoreCase = true) -> {
                val msg = cleanDetail.ifBlank { throwableName ?: "UID exclusion API unsupported on SDK=$sdkInt" }
                "SDK check (SDK=$sdkInt): $msg"
            }
            else -> {
                val codePart = if (regCode != null) " (code=$regCode)" else ""
                val msg = cleanDetail.ifBlank { throwableName ?: "AudioPolicy rejected UID exclusion rule" }
                "OEM/AudioPolicy rejection$codePart: $msg"
            }
        }
    }

    /**
     * Ordered mix registration plan for RootAudioPolicyProcess:
     * When UID exclusion passes builder construction, try the UID-isolated mixes first,
     * followed cleanly by compatible non-UID-excluded fallback mixes (omitting VOICE_RECOGNITION
     * and UNPROCESSED) so OEM registerAudioPolicy rejections recover cleanly without failing startup.
     */
    fun buildMixRuleAttempts(probeExcludeUidApplied: Boolean): List<MixAttemptSpec> {
        val out = ArrayList<MixAttemptSpec>(5)
        if (probeExcludeUidApplied) {
            AudioCapturePresetPolicy.buildRootPolicyPresetAttempts(excludeUidApplied = true)
                .forEach { presets -> out.add(MixAttemptSpec(excludeUid = true, presets = presets)) }
        }
        AudioCapturePresetPolicy.buildRootPolicyPresetAttempts(excludeUidApplied = false)
            .forEach { presets -> out.add(MixAttemptSpec(excludeUid = false, presets = presets)) }
        return out
    }
}

