package com.example.audio

import java.io.File

/**
 * Isolated audio routing backends supported by JRS FF Voice.
 * Each backend owns its own lifecycle, process handles, IPC channel, log file, and error boundary.
 */
enum class AudioBackendType {
    ROOT,
    SHIZUKU,
    SPEAKER
}

data class AudioEngineStartConfig(
    val apkPath: String,
    val preferredSampleRate: Int = 48000,
    val appPackage: String = "",
    val suBinary: String = "su",
    val modeTag: String = "permanent"
)

sealed class AudioEngineStartResult {
    data class Ready(
        val backend: AudioBackendType,
        val sampleRate: Int,
        val detail: String = "",
        val excludeUidApplied: Boolean = false
    ) : AudioEngineStartResult()

    /**
     * Non-fatal backend unavailability or OS restriction; caller should contain the error
     * inside the failing backend and fall back cleanly to [AudioBackendType.SPEAKER].
     */
    data class FallbackRequired(
        val backend: AudioBackendType,
        val reason: String
    ) : AudioEngineStartResult()

    data class Failed(
        val backend: AudioBackendType,
        val reason: String
    ) : AudioEngineStartResult()
}

/**
 * Common contract isolating Root (su), Shizuku (non-root shell), and Speaker/Loudspeaker
 * audio injection backends so a failure in one backend can never crash or affect another.
 */
interface AudioInjectorEngine {
    val backendType: AudioBackendType
    val isRunning: Boolean
    val activeSampleRate: Int
    val lastError: String?
    var onUnexpectedDrop: ((String) -> Unit)?

    fun start(config: AudioEngineStartConfig): AudioEngineStartResult
    fun updateMyVoice(myVoiceEnabled: Boolean)

    fun sendPcm(
        samples: ShortArray,
        sampleCount: Int,
        srcSampleRate: Int,
        srcChannels: Int,
        myVoiceEnabled: Boolean,
        volumeGain: Float
    )

    /**
     * Streams already-resampled mono PCM16 frames matched to [activeSampleRate], avoiding
     * redundant per-chunk resampling and phase discontinuities.
     */
    fun sendPcmPrepared(
        monoSamples: ShortArray,
        sampleCount: Int,
        myVoiceEnabled: Boolean,
        volumeGain: Float
    ) = sendPcm(
        samples = monoSamples,
        sampleCount = sampleCount,
        srcSampleRate = activeSampleRate,
        srcChannels = 1,
        myVoiceEnabled = myVoiceEnabled,
        volumeGain = volumeGain
    )

    /**
     * Optional file-based clip notification used by backends with command-file IPC (e.g. Shizuku).
     * Root uses stdin/stdout binary PCM streaming directly via [sendPcm].
     */
    fun playClipFile(wavFile: File, myVoiceEnabled: Boolean): Boolean = false

    fun stopClip(myVoiceEnabled: Boolean)
    fun sendPing(myVoiceEnabled: Boolean): Boolean
    fun resumeUplink(myVoiceEnabled: Boolean): Boolean = sendPing(myVoiceEnabled)
    fun verifyAttach(myVoiceEnabled: Boolean): Boolean = sendPing(myVoiceEnabled)
    fun stop()
    fun resetStaleState()
    fun getLogFile(): File? = null
}

