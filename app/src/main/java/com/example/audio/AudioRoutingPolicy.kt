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
    const val SOURCE_VOICE_PERFORMANCE = 10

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
     * Ordered native physical hardware mic sources for dual-mode live capture ("My Voice" ON).
     * Prefers VOICE_RECOGNITION first for clean usable hardware mic gain on OEM HALs, then
     * UNPROCESSED on API 24+. Only includes MIC / DEFAULT when UID exclusion is active so the
     * virtual mic never feeds back into itself.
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
     * Standard Root capture preset pair (`MIC` + `VOICE_COMMUNICATION`) matching the original
     * reliable Root AudioPolicy behavior without colliding with `VOICE_RECOGNITION` or `UNPROCESSED`.
     */
    fun globalRootPolicyPresets(): IntArray = primaryPolicyPresets()

    /**
     * Ordered AudioPolicy capture-preset registration attempts exclusively for the isolated Root
     * handler (`RootAudioPolicyProcess`):
     * Starts with `[MIC, VOICE_COMMUNICATION, CAMCORDER]` so Free Fire, SIM calls, WhatsApp,
     * Messenger, and IMO voice/video notes all match cleanly, then falls back to
     * `[MIC, VOICE_COMMUNICATION]`, `[MIC, VOICE_COMMUNICATION, DEFAULT]`, and `[MIC]`.
     * Deliberately excludes `VOICE_RECOGNITION` and `UNPROCESSED` so `My Voice` (`AudioRecord`)
     * always reads the real physical hardware microphone even when `exclUid=false`.
     */
    fun buildRootPolicyPresetAttempts(excludeUidApplied: Boolean): List<IntArray> {
        return listOf(
            extendedPolicyPresets(),
            primaryPolicyPresets(),
            intArrayOf(
                SOURCE_MIC,
                SOURCE_VOICE_COMMUNICATION,
                SOURCE_DEFAULT
            ),
            intArrayOf(SOURCE_MIC)
        )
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
        SOURCE_VOICE_PERFORMANCE -> "VOICE_PERFORMANCE"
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
            source == AudioCapturePresetPolicy.SOURCE_VOICE_COMMUNICATION ||
            source == AudioCapturePresetPolicy.SOURCE_CAMCORDER ||
            source == AudioCapturePresetPolicy.SOURCE_VOICE_RECOGNITION ||
            source == AudioCapturePresetPolicy.SOURCE_UNPROCESSED ||
            source == AudioCapturePresetPolicy.SOURCE_VOICE_PERFORMANCE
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
                val codePart = if (regCode != null) {
                    " (code=$regCode:${AudioPolicyStatusDecoder.describeBinderStatus(regCode)})"
                } else {
                    ""
                }
                val msg = cleanDetail.ifBlank { throwableName ?: "AudioPolicy rejected UID exclusion rule" }
                "OEM/AudioPolicy rejection$codePart: $msg"
            }
        }
    }

    /**
     * Ordered mix registration plan for RootAudioPolicyProcess:
     * When UID exclusion passes builder construction, tries global UID-isolated mixes first,
     * followed cleanly by non-UID-excluded global mixes covering all 5 capture paths
     * (MIC, VOICE_COMMUNICATION, CAMCORDER, VOICE_RECOGNITION, UNPROCESSED) so Android 14
     * `exclUid` rejections never force a narrow fallback or SPEAKER drop.
     */
    fun buildMixRuleAttempts(probeExcludeUidApplied: Boolean): List<MixAttemptSpec> {
        val out = ArrayList<MixAttemptSpec>(10)
        if (probeExcludeUidApplied) {
            AudioCapturePresetPolicy.buildRootPolicyPresetAttempts(excludeUidApplied = true)
                .forEach { presets -> out.add(MixAttemptSpec(excludeUid = true, presets = presets)) }
        }
        AudioCapturePresetPolicy.buildRootPolicyPresetAttempts(excludeUidApplied = false)
            .forEach { presets -> out.add(MixAttemptSpec(excludeUid = false, presets = presets)) }
        return out
    }
}

object AudioPolicyStatusDecoder {
    fun describeBinderStatus(code: Int): String = when (code) {
        0 -> "OK"
        -1 -> "INVALID_OPERATION_OR_DENIED"
        -12 -> "NO_MEMORY"
        -13 -> "PERMISSION_DENIED_SELINUX"
        -16 -> "BUSY_OR_EXISTS"
        -19 -> "NO_INIT_HAL_UNREADY"
        -22 -> "BAD_VALUE_POLICY_REJECTED"
        -32 -> "DEAD_OBJECT_AUDIOSERVER_DIED"
        -38 -> "INVALID_OPERATION_UNSUPPORTED"
        else -> "STATUS_$code"
    }
}

data class AudioserverAttachSnapshot(
    val audioserverPid: String,
    val hasDynamicMixInPolicy: Boolean,
    val hasLoopbackOrSubmixInFlinger: Boolean,
    val mixCount: Int,
    val detail: String
)

object AudioserverVerifyParser {
    private val policyMixTokens = listOf(
        "mpolicymixes",
        "mix ",
        "route_flag_loop_back",
        "loop_back",
        "capturepreset",
        "remote_submix",
        "audiomix"
    )
    private val flingerSubmixTokens = listOf(
        "remote_submix",
        "loopback",
        "virtual",
        "r_submix",
        "submix"
    )

    fun parseDumpsysAttachSummary(
        audioPolicyDump: String,
        audioFlingerDump: String,
        pidofAudioserver: String = ""
    ): AudioserverAttachSnapshot {
        val cleanPid = pidofAudioserver.trim()
            .split(Regex("\\s+"))
            .firstOrNull { it.all { ch -> ch.isDigit() } && it.isNotEmpty() }
            ?: "none"

        val policyLines = audioPolicyDump.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
        val matchedPolicyLines = policyLines.count { line ->
            val lower = line.lowercase()
            policyMixTokens.any { token -> lower.contains(token) }
        }

        val flingerLines = audioFlingerDump.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
        val hasSubmixInFlinger = flingerLines.any { line ->
            val lower = line.lowercase()
            flingerSubmixTokens.any { token -> lower.contains(token) }
        }
        val activeFlingerThreads = flingerLines.count { line ->
            val lower = line.lowercase()
            lower.contains("standby: no") || lower.contains("active clients")
        }

        val detail = "audioserverPid=$cleanPid policyMixMatches=$matchedPolicyLines flingerSubmix=$hasSubmixInFlinger activeFlingerThreads=$activeFlingerThreads"
        return AudioserverAttachSnapshot(
            audioserverPid = cleanPid,
            hasDynamicMixInPolicy = matchedPolicyLines > 0,
            hasLoopbackOrSubmixInFlinger = hasSubmixInFlinger,
            mixCount = matchedPolicyLines,
            detail = detail
        )
    }
}

/**
 * User-selectable local speaker preview behavior during live VoIP calls (Messenger/WhatsApp/IMO)
 * and in-game voice chat (Free Fire) while Root/Shizuku injection is active.
 * Wired/USB/Bluetooth headsets always stay unmuted automatically regardless of speaker mode.
 */
enum class CallMonitorMode(
    val storageKey: String,
    val label: String,
    val overlayShortLabel: String,
    val gainMultiplier: Float
) {
    MUTE(
        storageKey = "mute",
        label = "Mute Speaker (Best Call Clarity)",
        overlayShortLabel = "Hear: OFF",
        gainMultiplier = 0f
    ),
    LOW(
        storageKey = "low",
        label = "Soft Preview (22%)",
        overlayShortLabel = "Hear: LOW",
        gainMultiplier = 0.22f
    ),
    FULL(
        storageKey = "full",
        label = "Full Speaker (100%)",
        overlayShortLabel = "Hear: FULL",
        gainMultiplier = 1.0f
    );

    fun next(): CallMonitorMode = when (this) {
        MUTE -> LOW
        LOW -> FULL
        FULL -> MUTE
    }

    companion object {
        fun fromKey(raw: String?): CallMonitorMode {
            val clean = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.storageKey == clean } ?: MUTE
        }
    }
}

/**
 * Pure-Kotlin local monitor output routing policy so soundboard/music preview never gets trapped
 * in the earpiece during MODE_IN_COMMUNICATION while respecting wired/USB/Bluetooth headsets
 * and active cellular SIM calls.
 */
object OutputDeviceRoutingPolicy {
    // Stable android.media.AudioDeviceInfo type constants
    const val TYPE_BUILTIN_EARPIECE = 1
    const val TYPE_BUILTIN_SPEAKER = 2
    const val TYPE_WIRED_HEADSET = 3
    const val TYPE_WIRED_HEADPHONES = 4
    const val TYPE_BLUETOOTH_SCO = 7
    const val TYPE_BLUETOOTH_A2DP = 8
    const val TYPE_USB_DEVICE = 11
    const val TYPE_USB_HEADSET = 22
    const val TYPE_HEARING_AID = 23
    const val TYPE_BLE_HEADSET = 26
    const val TYPE_BLE_SPEAKER = 27

    private val externalOutputTypes = setOf(
        TYPE_WIRED_HEADSET,
        TYPE_WIRED_HEADPHONES,
        TYPE_BLUETOOTH_SCO,
        TYPE_BLUETOOTH_A2DP,
        TYPE_USB_DEVICE,
        TYPE_USB_HEADSET,
        TYPE_HEARING_AID,
        TYPE_BLE_HEADSET,
        TYPE_BLE_SPEAKER
    )

    fun hasExternalHeadset(connectedOutputTypes: IntArray): Boolean {
        return connectedOutputTypes.any { it in externalOutputTypes }
    }

    fun shouldPinToBuiltInSpeaker(
        audioMode: Int,
        connectedOutputTypes: IntArray
    ): Boolean {
        if (audioMode == RootSessionRecoveryPolicy.AUDIO_MODE_IN_CALL) return false
        if (hasExternalHeadset(connectedOutputTypes)) return false
        return connectedOutputTypes.any { it == TYPE_BUILTIN_SPEAKER }
    }

    fun shouldUseStereoMonitor(sourceChannels: Int): Boolean = sourceChannels <= 1

    /**
     * Resolves the local monitor gain multiplier in [0f, 1f]:
     * - Outside active calls (`MODE_NORMAL`, `MODE_RINGTONE`) or when Injection is OFF -> `1.0f`.
     * - Whenever any wired, USB, or Bluetooth headset is connected -> `1.0f` (no speaker-to-mic AEC coupling).
     * - During live VoIP/game calls (`MODE_IN_COMMUNICATION` / `MODE_IN_CALL`) on speaker -> user's [CallMonitorMode].
     */
    fun resolveCallMonitorGain(
        audioMode: Int,
        isElevatedInjectionActive: Boolean,
        mode: CallMonitorMode,
        hasExternalHeadset: Boolean
    ): Float {
        if (!isElevatedInjectionActive) return 1.0f
        val inActiveCall = audioMode == RootSessionRecoveryPolicy.AUDIO_MODE_IN_COMMUNICATION ||
            audioMode == RootSessionRecoveryPolicy.AUDIO_MODE_IN_CALL
        if (!inActiveCall) return 1.0f
        if (hasExternalHeadset) return 1.0f
        return mode.gainMultiplier.coerceIn(0f, 1f)
    }

    fun shouldMuteLocalMonitorInCall(
        audioMode: Int,
        isElevatedInjectionActive: Boolean,
        muteInCallEnabled: Boolean
    ): Boolean {
        if (!muteInCallEnabled || !isElevatedInjectionActive) return false
        return audioMode == RootSessionRecoveryPolicy.AUDIO_MODE_IN_COMMUNICATION ||
            audioMode == RootSessionRecoveryPolicy.AUDIO_MODE_IN_CALL
    }

    /**
     * Applies a gentle -2.0 dB VoIP AGC headroom trim during live calls / in-game VC when
     * elevated injection is active so Messenger / Free Fire / WhatsApp call AGC never pushes
     * full-scale music/clips into saturation or pumping, while keeping voice notes at full level.
     */
    fun voipUplinkHeadroomScalar(
        audioMode: Int,
        isElevatedActive: Boolean
    ): Float {
        if (!isElevatedActive) return 1.0f
        return if (audioMode == RootSessionRecoveryPolicy.AUDIO_MODE_IN_COMMUNICATION ||
            audioMode == RootSessionRecoveryPolicy.AUDIO_MODE_IN_CALL
        ) {
            0.794328f // -2.0 dB headroom for VoIP/Opus/game-VC AGC
        } else {
            1.0f
        }
    }

    fun monitorBufferBytes(
        minBufferBytes: Int,
        prebufferFrames: Int,
        frameCount: Int,
        monitorChannels: Int
    ): Int {
        val safeChannels = monitorChannels.coerceIn(1, 2)
        val safeMin = minBufferBytes.coerceAtLeast(4096)
        val neededFrames = prebufferFrames.coerceAtLeast(0) + frameCount.coerceAtLeast(0) * 4
        val neededBytes = neededFrames * safeChannels * 2
        return maxOf(safeMin * 2, neededBytes)
    }
}

