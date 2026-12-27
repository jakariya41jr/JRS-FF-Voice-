package com.example.audio

import java.io.File

/**
 * Thin [AudioInjectorEngine] adapter wrapping the existing [RootAudioInjectorClient] untouched.
 * Preserves su -c, stdin/stdout binary pipe (CMD_CONFIG, CMD_PCM, CMD_STOP_CLIP, CMD_SHUTDOWN,
 * CMD_PING), Root lifecycle, PID/handle cleanup, and Root error handling exactly as implemented.
 */
class RootAudioInjectorEngine(
    val client: RootAudioInjectorClient
) : AudioInjectorEngine {

    override val backendType: AudioBackendType = AudioBackendType.ROOT

    @Volatile
    private var cachedError: String? = null

    override val isRunning: Boolean
        get() = client.isRunning

    override val activeSampleRate: Int
        get() = client.activeSampleRate

    override val lastError: String?
        get() = cachedError

    override var onUnexpectedDrop: ((String) -> Unit)?
        get() = client.onUnexpectedDrop
        set(value) {
            client.onUnexpectedDrop = value
        }

    val excludeUidApplied: Boolean
        get() = client.excludeUidApplied

    override fun start(config: AudioEngineStartConfig): AudioEngineStartResult {
        return when (
            val result = client.start(
                suBinary = config.suBinary,
                apkPath = config.apkPath,
                preferredSampleRate = config.preferredSampleRate,
                appPackage = config.appPackage,
                modeTag = config.modeTag
            )
        ) {
            is InjectorStartResult.Ready -> {
                cachedError = null
                val detail = if (result.excludeUidApplied) {
                    "Dynamic AudioPolicy (${result.sampleRate} Hz, su=${config.suBinary}, UID isolated)"
                } else {
                    "Dynamic AudioPolicy (${result.sampleRate} Hz, su=${config.suBinary})"
                }
                AudioEngineStartResult.Ready(
                    backend = AudioBackendType.ROOT,
                    sampleRate = result.sampleRate,
                    detail = detail,
                    excludeUidApplied = result.excludeUidApplied
                )
            }
            is InjectorStartResult.Failed -> {
                cachedError = result.reason
                AudioEngineStartResult.Failed(
                    backend = AudioBackendType.ROOT,
                    reason = result.reason
                )
            }
        }
    }

    override fun updateMyVoice(myVoiceEnabled: Boolean) {
        client.updateMyVoice(myVoiceEnabled)
    }

    override fun sendPcm(
        samples: ShortArray,
        sampleCount: Int,
        srcSampleRate: Int,
        srcChannels: Int,
        myVoiceEnabled: Boolean,
        volumeGain: Float
    ) {
        client.sendPcm(
            samples = samples,
            sampleCount = sampleCount,
            srcSampleRate = srcSampleRate,
            srcChannels = srcChannels,
            myVoiceEnabled = myVoiceEnabled,
            volumeGain = volumeGain
        )
    }

    override fun sendPcmPrepared(
        monoSamples: ShortArray,
        sampleCount: Int,
        myVoiceEnabled: Boolean,
        volumeGain: Float
    ) {
        client.sendPcmPrepared(
            monoSamples = monoSamples,
            sampleCount = sampleCount,
            myVoiceEnabled = myVoiceEnabled,
            volumeGain = volumeGain
        )
    }

    override fun stopClip(myVoiceEnabled: Boolean) {
        client.stopClip(myVoiceEnabled)
    }

    override fun sendPing(myVoiceEnabled: Boolean): Boolean {
        return client.sendPing(myVoiceEnabled)
    }

    override fun resumeUplink(myVoiceEnabled: Boolean): Boolean {
        return client.resumeUplink(myVoiceEnabled)
    }

    override fun verifyAttach(myVoiceEnabled: Boolean): Boolean {
        return client.verifyAttach(myVoiceEnabled)
    }

    override fun stop() {
        client.stop()
    }

    override fun resetStaleState() {
        cachedError = null
        client.resetStaleState()
    }

    override fun getLogFile(): File? = null
}

