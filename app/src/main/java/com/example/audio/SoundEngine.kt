package com.example.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import com.example.data.db.SoundCardEntity
import com.example.data.prefs.AppPreferences
import com.example.system.RootChecker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.roundToInt

enum class AudioRouteState {
    IDLE_MIC_BLOCKED,
    MY_VOICE_ON,
    PLAYING_SOUNDBOARD
}

class SoundEngine(
    context: Context,
    private val prefs: AppPreferences,
    private val rootChecker: RootChecker
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var activePlayer: MediaPlayer? = null
    private var dynamicsProcessing: DynamicsProcessing? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var progressJob: Job? = null

    private val _myVoiceEnabled = MutableStateFlow(false)
    val myVoiceEnabled: StateFlow<Boolean> = _myVoiceEnabled.asStateFlow()

    private val _playingCardId = MutableStateFlow<Long?>(null)
    val playingCardId: StateFlow<Long?> = _playingCardId.asStateFlow()

    private val _playingCardTitle = MutableStateFlow<String?>(null)
    val playingCardTitle: StateFlow<String?> = _playingCardTitle.asStateFlow()

    private val _playbackProgress = MutableStateFlow(0f)
    val playbackProgress: StateFlow<Float> = _playbackProgress.asStateFlow()

    private val _routeState = MutableStateFlow(AudioRouteState.IDLE_MIC_BLOCKED)
    val routeState: StateFlow<AudioRouteState> = _routeState.asStateFlow()

    private val _isOverlayRunning = MutableStateFlow(false)
    val isOverlayRunning: StateFlow<Boolean> = _isOverlayRunning.asStateFlow()

    init {
        enforceDefaultMicBlock()
    }

    fun enforceDefaultMicBlock() {
        _myVoiceEnabled.value = false
        try {
            audioManager.isMicrophoneMute = true
            // Keep audio mode consistent rather than bouncing between NORMAL & COMMUNICATION
            if (rootChecker.isRootGranted) {
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            }
        } catch (_: Throwable) {
        }
        updateRouteState()
        engineScope.launch {
            rootChecker.applyMicBlockState(blockMic = true)
        }
    }

    fun setOverlayRunning(running: Boolean) {
        _isOverlayRunning.value = running
    }

    /**
     * Independent soundboard volume slider: applies perceptual cubic curve to the active player
     * without disturbing My Voice state or audio routing mode.
     */
    fun updateVolume(volume: Float) {
        prefs.setVolume(volume)
        applySteadyPlayerGain(activePlayer)
    }

    fun setNormalizeVolume(enabled: Boolean) {
        prefs.setNormalizeVolume(enabled)
    }

    /**
     * Toggles direct live microphone pass-through ONLY. Never modifies soundboard volume or
     * bounces AudioManager mode while a clip is playing.
     */
    fun setMyVoiceEnabled(enabled: Boolean): Boolean {
        if (!rootChecker.isRootGranted) {
            _myVoiceEnabled.value = false
            return false
        }
        _myVoiceEnabled.value = enabled
        try {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            audioManager.isMicrophoneMute = !enabled
        } catch (_: Throwable) {
        }
        updateRouteState()
        engineScope.launch {
            rootChecker.applyMicBlockState(blockMic = !enabled)
        }
        return true
    }

    fun toggleMyVoice(): Boolean {
        return setMyVoiceEnabled(!_myVoiceEnabled.value)
    }

    fun playOrStopCard(card: SoundCardEntity): Boolean {
        if (!rootChecker.isRootGranted) {
            return false
        }
        if (_playingCardId.value == card.id) {
            stopPlaybackOnly()
            return true
        }
        stopPlaybackOnly()

        val file = File(card.filePath)
        if (!file.exists() || file.length() == 0L) {
            return false
        }

        val player = MediaPlayer()
        return try {
            // Keep communication mode steady without ducking external streams
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            audioManager.isMicrophoneMute = !_myVoiceEnabled.value

            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            player.setDataSource(file.absolutePath)
            player.setOnCompletionListener {
                finishPlaybackCleanup(player)
            }
            player.setOnErrorListener { mp, _, _ ->
                finishPlaybackCleanup(mp)
                true
            }
            player.prepare()

            applySteadyPlayerGain(player)
            attachLimiterAndNormalization(player.audioSessionId, card.normalizedGainDb)

            activePlayer = player
            _playingCardId.value = card.id
            _playingCardTitle.value = card.title
            _playbackProgress.value = 0f
            updateRouteState()

            engineScope.launch {
                rootChecker.applySoundboardInjectionState(
                    injecting = true,
                    keepLiveMicOn = _myVoiceEnabled.value
                )
            }

            player.start()
            startProgressTicker(player)
            true
        } catch (_: Throwable) {
            finishPlaybackCleanup(player)
            false
        }
    }

    private fun applySteadyPlayerGain(player: MediaPlayer?) {
        if (player == null) return
        val v = prefs.volume.value.coerceIn(0f, 1f)
        // Smooth perceptual taper avoids sudden jumps at low/mid levels
        val steadyGain = (v * v).coerceIn(0f, 1f)
        try {
            player.setVolume(steadyGain, steadyGain)
        } catch (_: Throwable) {
        }
    }

    private fun attachLimiterAndNormalization(audioSessionId: Int, clipGainDb: Float) {
        releaseEffects()
        if (audioSessionId == AudioManager.ERROR || audioSessionId == 0) return

        val effectiveGainDb = if (prefs.normalizeVolume.value) clipGainDb.coerceIn(-9f, 9f) else 0f

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                val config = DynamicsProcessing.Config.Builder(
                    DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                    1,
                    false, 0,
                    false, 0,
                    false, 0,
                    true // Limiter enabled to prevent loud peaks and uneven spikes
                ).build()
                val dp = DynamicsProcessing(0, audioSessionId, config).apply {
                    setInputGainAllChannelsTo(effectiveGainDb)
                    setLimiterAllChannelsTo(
                        DynamicsProcessing.Limiter(
                            true,   // inUse
                            true,   // enabled
                            0,      // linkGroup
                            2.0f,   // attackTime ms
                            60.0f,  // releaseTime ms
                            8.0f,   // ratio
                            -1.5f,  // threshold dBFS (soft peak ceiling)
                            0.0f    // postGain dB
                        )
                    )
                    enabled = true
                }
                dynamicsProcessing = dp
                return
            } catch (_: Throwable) {
                // Fall back to LoudnessEnhancer below on devices without DynamicsProcessing HAL
            }
        }

        if (prefs.normalizeVolume.value && effectiveGainDb > 0.25f) {
            try {
                loudnessEnhancer = LoudnessEnhancer(audioSessionId).apply {
                    setTargetGain((effectiveGainDb * 100f).roundToInt().coerceIn(0, 750))
                    enabled = true
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun releaseEffects() {
        try {
            dynamicsProcessing?.enabled = false
            dynamicsProcessing?.release()
        } catch (_: Throwable) {
        }
        dynamicsProcessing = null

        try {
            loudnessEnhancer?.enabled = false
            loudnessEnhancer?.release()
        } catch (_: Throwable) {
        }
        loudnessEnhancer = null
    }

    private fun startProgressTicker(player: MediaPlayer) {
        progressJob?.cancel()
        progressJob = engineScope.launch {
            while (isActive && activePlayer === player) {
                try {
                    if (player.isPlaying && player.duration > 0) {
                        _playbackProgress.value =
                            (player.currentPosition.toFloat() / player.duration.toFloat()).coerceIn(0f, 1f)
                    }
                } catch (_: Throwable) {
                    break
                }
                delay(60L)
            }
        }
    }

    private fun finishPlaybackCleanup(player: MediaPlayer) {
        progressJob?.cancel()
        progressJob = null
        releaseEffects()
        releasePlayer(player)
        _playingCardId.value = null
        _playingCardTitle.value = null
        _playbackProgress.value = 0f

        try {
            // Keep steady communication mode if My Voice is ON or Overlay is running, preventing gain jumps
            val keepMic = _myVoiceEnabled.value
            audioManager.isMicrophoneMute = !keepMic
            if (keepMic || _isOverlayRunning.value) {
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            }
        } catch (_: Throwable) {
        }
        updateRouteState()
        engineScope.launch {
            rootChecker.applySoundboardInjectionState(
                injecting = false,
                keepLiveMicOn = _myVoiceEnabled.value
            )
        }
    }

    fun stopPlaybackOnly() {
        progressJob?.cancel()
        progressJob = null
        releaseEffects()
        val player = activePlayer
        activePlayer = null
        if (player != null) {
            try {
                if (player.isPlaying) player.stop()
            } catch (_: Throwable) {
            }
            releasePlayer(player)
        }
        _playingCardId.value = null
        _playingCardTitle.value = null
        _playbackProgress.value = 0f

        try {
            val keepMic = _myVoiceEnabled.value
            audioManager.isMicrophoneMute = !keepMic
            if (keepMic || _isOverlayRunning.value) {
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            }
        } catch (_: Throwable) {
        }
        updateRouteState()
        engineScope.launch {
            rootChecker.applySoundboardInjectionState(
                injecting = false,
                keepLiveMicOn = _myVoiceEnabled.value
            )
        }
    }

    fun stopAll() {
        progressJob?.cancel()
        progressJob = null
        releaseEffects()
        val player = activePlayer
        activePlayer = null
        if (player != null) {
            try {
                if (player.isPlaying) player.stop()
            } catch (_: Throwable) {
            }
            releasePlayer(player)
        }
        _playingCardId.value = null
        _playingCardTitle.value = null
        _playbackProgress.value = 0f
        _myVoiceEnabled.value = false

        try {
            audioManager.isMicrophoneMute = true
            audioManager.mode = AudioManager.MODE_NORMAL
        } catch (_: Throwable) {
        }
        updateRouteState()
        engineScope.launch {
            rootChecker.resetAudioRoutingCleanly()
        }
    }

    private fun updateRouteState() {
        _routeState.value = when {
            _playingCardId.value != null -> AudioRouteState.PLAYING_SOUNDBOARD
            _myVoiceEnabled.value -> AudioRouteState.MY_VOICE_ON
            else -> AudioRouteState.IDLE_MIC_BLOCKED
        }
    }

    private fun releasePlayer(player: MediaPlayer) {
        try {
            player.reset()
            player.release()
        } catch (_: Throwable) {
        }
        if (activePlayer === player) {
            activePlayer = null
        }
    }
}
