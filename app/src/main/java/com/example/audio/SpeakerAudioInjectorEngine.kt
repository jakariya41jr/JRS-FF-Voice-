package com.example.audio

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Zero-permission Loudspeaker / Speaker fallback backend.
 * Keeps soundboard playback, voice previews, and UI controls working normally when neither
 * Root nor Shizuku injection is available or permitted on the device.
 */
class SpeakerAudioInjectorEngine : AudioInjectorEngine {

    override val backendType: AudioBackendType = AudioBackendType.SPEAKER

    private val running = AtomicBoolean(false)

    @Volatile
    private var sampleRate: Int = 48000

    override val isRunning: Boolean
        get() = running.get()

    override val activeSampleRate: Int
        get() = sampleRate

    override val lastError: String? = null

    override var onUnexpectedDrop: ((String) -> Unit)? = null

    override fun start(config: AudioEngineStartConfig): AudioEngineStartResult {
        sampleRate = config.preferredSampleRate.coerceIn(16000, 96000)
        running.set(true)
        return AudioEngineStartResult.Ready(
            backend = AudioBackendType.SPEAKER,
            sampleRate = sampleRate,
            detail = "Speaker / Loudspeaker playback ready (no special permissions required)"
        )
    }

    override fun updateMyVoice(myVoiceEnabled: Boolean) {
        // Local speaker mode has no virtual mic process to notify.
    }

    override fun sendPcm(
        samples: ShortArray,
        sampleCount: Int,
        srcSampleRate: Int,
        srcChannels: Int,
        myVoiceEnabled: Boolean,
        volumeGain: Float
    ) {
        // Local AudioTrack/MediaPlayer handles loudspeaker playback directly in SoundEngine.
    }

    override fun stopClip(myVoiceEnabled: Boolean) {
        // Handled locally by SoundEngine's AudioTrack/MediaPlayer teardown.
    }

    override fun sendPing(myVoiceEnabled: Boolean): Boolean = running.get()

    override fun stop() {
        running.set(false)
    }

    override fun resetStaleState() {
        running.set(false)
        sampleRate = 48000
    }
}
