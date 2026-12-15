package com.example.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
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
            audioManager.mode = AudioManager.MODE_NORMAL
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

    fun updateVolume(volume: Float) {
        prefs.setVolume(volume)
        val clamped = volume.coerceIn(0f, 1f)
        try {
            activePlayer?.setVolume(clamped, clamped)
        } catch (_: Throwable) {
        }
    }

    fun setMyVoiceEnabled(enabled: Boolean): Boolean {
        if (!rootChecker.isRootGranted) {
            _myVoiceEnabled.value = false
            return false
        }
        _myVoiceEnabled.value = enabled
        try {
            audioManager.isMicrophoneMute = !enabled
            if (_playingCardId.value == null) {
                audioManager.mode = if (enabled) AudioManager.MODE_IN_COMMUNICATION else AudioManager.MODE_NORMAL
            }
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

        val volume = prefs.volume.value.coerceIn(0f, 1f)
        val player = MediaPlayer()
        return try {
            // Route soundboard audio into the voice chat communication stream while active
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            // Keep direct live mic blocked unless "My Voice" toggle is explicitly ON
            audioManager.isMicrophoneMute = !_myVoiceEnabled.value

            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            player.setDataSource(file.absolutePath)
            player.setVolume(volume, volume)
            player.setOnCompletionListener {
                finishPlaybackCleanup(player)
            }
            player.setOnErrorListener { mp, _, _ ->
                finishPlaybackCleanup(mp)
                true
            }
            player.prepare()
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
        releasePlayer(player)
        _playingCardId.value = null
        _playingCardTitle.value = null
        _playbackProgress.value = 0f

        try {
            val keepMic = _myVoiceEnabled.value
            audioManager.isMicrophoneMute = !keepMic
            audioManager.mode = if (keepMic) AudioManager.MODE_IN_COMMUNICATION else AudioManager.MODE_NORMAL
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
            audioManager.mode = if (keepMic) AudioManager.MODE_IN_COMMUNICATION else AudioManager.MODE_NORMAL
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
