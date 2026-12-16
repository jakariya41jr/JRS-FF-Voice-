package com.example.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import com.example.data.db.SoundCardEntity
import com.example.data.prefs.AppPreferences
import com.example.system.RootAudioCapabilities
import com.example.system.RootChecker
import com.example.system.VoiceChatRouteMode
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
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

enum class AudioRouteState {
    IDLE_MIC_BLOCKED,
    MY_VOICE_ON,
    PLAYING_SOUNDBOARD
}

class SoundEngine(
    private val context: Context,
    private val prefs: AppPreferences,
    private val rootChecker: RootChecker
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile
    private var activeTrack: AudioTrack? = null

    @Volatile
    private var activePlayer: MediaPlayer? = null

    @Volatile
    private var loopbackProcess: Process? = null

    @Volatile
    private var activeLoopbackWav: File? = null

    private var dynamicsProcessing: DynamicsProcessing? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var playbackJob: Job? = null
    private var progressJob: Job? = null
    private var cancelFlag = AtomicBoolean(false)

    val audioCapabilities: StateFlow<RootAudioCapabilities> = rootChecker.audioCapabilities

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
     * Independent soundboard volume slider: applies perceptual cubic curve without
     * altering My Voice mic pass-through state or audio mode.
     */
    fun updateVolume(volume: Float) {
        prefs.setVolume(volume)
        val gain = steadyVolumeScalar()
        try {
            activeTrack?.setVolume(gain)
        } catch (_: Throwable) {
        }
        try {
            activePlayer?.setVolume(gain, gain)
        } catch (_: Throwable) {
        }
    }

    fun setNormalizeVolume(enabled: Boolean) {
        prefs.setNormalizeVolume(enabled)
    }

    /**
     * Toggles direct live microphone pass-through ONLY. Keeps soundboard volume steady,
     * avoids speakerphone feedback loops, and NEVER cuts off or mutes active soundboard routing.
     */
    fun setMyVoiceEnabled(enabled: Boolean): Boolean {
        if (!rootChecker.isRootGranted) {
            _myVoiceEnabled.value = false
            return false
        }
        _myVoiceEnabled.value = enabled
        val isSoundboardPlaying = _playingCardId.value != null
        try {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            if (enabled && audioManager.isSpeakerphoneOn) {
                audioManager.isSpeakerphoneOn = false
            }
            // Keep AudioFlinger capture open while a soundboard clip is actively routing;
            // hardware physical mic is muted independently via root tinymix/HAL guard.
            audioManager.isMicrophoneMute = if (isSoundboardPlaying) false else !enabled
        } catch (_: Throwable) {
        }
        updateRouteState()
        engineScope.launch {
            if (isSoundboardPlaying) {
                rootChecker.applySoundboardInjectionState(
                    injecting = true,
                    keepLiveMicOn = enabled
                )
            } else {
                rootChecker.applyMicBlockState(blockMic = !enabled)
            }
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

        val currentCancel = AtomicBoolean(false)
        cancelFlag = currentCancel

        _playingCardId.value = card.id
        _playingCardTitle.value = card.title
        _playbackProgress.value = 0f
        updateRouteState()

        try {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            // Leave AudioFlinger capture unmuted during active soundboard routing so
            // Free Fire receives the soundboard stream even when My Voice is OFF
            // (physical mic is muted independently at root HAL/tinymix level).
            audioManager.isMicrophoneMute = false
            // Avoid forcing speakerphone on while routing communication voice chat
            if (_myVoiceEnabled.value && audioManager.isSpeakerphoneOn) {
                audioManager.isSpeakerphoneOn = false
            }
            audioManager.setParameters("incall_music_enabled=true")
        } catch (_: Throwable) {
        }

        playbackJob = engineScope.launch {
            rootChecker.applySoundboardInjectionState(
                injecting = true,
                keepLiveMicOn = _myVoiceEnabled.value
            )

            val caps = rootChecker.audioCapabilities.value
            val streamed = withContext(Dispatchers.IO) {
                playViaPcmAndVoiceRoute(card, file, caps, currentCancel)
            }

            if (!currentCancel.get() && !streamed) {
                // Fallback to MediaPlayer on USAGE_VOICE_COMMUNICATION if MediaCodec cannot decode format
                val mpStarted = startMediaPlayerFallback(card, file)
                if (!mpStarted) {
                    finishPlaybackCleanup()
                }
            } else if (!currentCancel.get() && streamed) {
                finishPlaybackCleanup()
            }
        }
        return true
    }

    private fun playViaPcmAndVoiceRoute(
        card: SoundCardEntity,
        file: File,
        caps: RootAudioCapabilities,
        cancelled: AtomicBoolean
    ): Boolean {
        val clipGainDb = if (prefs.normalizeVolume.value) card.normalizedGainDb.coerceIn(-9f, 9f) else 0f
        val clipLinearGain = PcmLimiterMath.dbToLinear(clipGainDb)

        // If kernel exposes ALSA snd_aloop + tinyplay, render normalized WAV and inject directly into loopback card
        if (caps.routeMode == VoiceChatRouteMode.ALSA_LOOPBACK && !cancelled.get()) {
            val wavTarget = File(context.cacheDir, "jrs_loopback_${System.currentTimeMillis()}.wav")
            val loopbackLinear = (clipLinearGain * steadyVolumeScalar()).coerceIn(0f, 3.0f)
            if (PcmAudioDecoder.renderNormalizedWav(file, wavTarget, loopbackLinear) { cancelled.get() }) {
                activeLoopbackWav = wavTarget
                loopbackProcess = rootChecker.startLoopbackPlayback(wavTarget, caps)
            }
        }

        var track: AudioTrack? = null
        var totalDurMs = card.durationMs.coerceAtLeast(1L)

        val decodedInfo = PcmAudioDecoder.streamDecodedPcm(
            file = file,
            isCancelled = { cancelled.get() },
            onFormatReady = { sampleRate, channelCount, probedDurMs ->
                if (probedDurMs > 0L) totalDurMs = probedDurMs
                val chConfig = if (channelCount <= 1) {
                    AudioFormat.CHANNEL_OUT_MONO
                } else {
                    AudioFormat.CHANNEL_OUT_STEREO
                }
                val minBuf = AudioTrack.getMinBufferSize(
                    sampleRate,
                    chConfig,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(4096)

                val newTrack = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(chConfig)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf * 2)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()

                newTrack.setVolume(steadyVolumeScalar())
                newTrack.play()
                track = newTrack
                activeTrack = newTrack
            },
            onPcmChunk = { samples, count, posMs ->
                val t = track ?: return@streamDecodedPcm
                if (cancelled.get()) return@streamDecodedPcm
                PcmLimiterMath.applySteadyGainAndLimit(samples, count, clipLinearGain)
                try {
                    t.setVolume(steadyVolumeScalar())
                    t.write(samples, 0, count, AudioTrack.WRITE_BLOCKING)
                } catch (_: Throwable) {
                    return@streamDecodedPcm
                }
                if (totalDurMs > 0L) {
                    _playbackProgress.value = (posMs.toFloat() / totalDurMs.toFloat()).coerceIn(0f, 1f)
                }
            }
        )

        val finishedTrack = track
        if (finishedTrack != null) {
            if (!cancelled.get()) {
                // Allow brief drain so the final syllable isn't clipped before releasing
                try {
                    Thread.sleep(90L)
                } catch (_: InterruptedException) {
                }
            }
            if (activeTrack === finishedTrack) {
                activeTrack = null
            }
            releaseTrack(finishedTrack)
        }
        val activeLoopProc = loopbackProcess
        if (!cancelled.get() && activeLoopProc != null) {
            try {
                activeLoopProc.waitFor(220L, TimeUnit.MILLISECONDS)
            } catch (_: Throwable) {
            }
        }
        return decodedInfo != null && decodedInfo.totalFrames > 0L
    }

    private fun startMediaPlayerFallback(card: SoundCardEntity, file: File): Boolean {
        val player = MediaPlayer()
        return try {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            player.setDataSource(file.absolutePath)
            player.setOnCompletionListener {
                finishPlaybackCleanup()
            }
            player.setOnErrorListener { _, _, _ ->
                finishPlaybackCleanup()
                true
            }
            player.prepare()
            val gain = steadyVolumeScalar()
            player.setVolume(gain, gain)
            attachFallbackLimiter(player.audioSessionId, card.normalizedGainDb)
            activePlayer = player
            player.start()
            startFallbackProgressTicker(player)
            true
        } catch (_: Throwable) {
            releasePlayer(player)
            false
        }
    }

    private fun steadyVolumeScalar(): Float {
        val v = prefs.volume.value.coerceIn(0f, 1f)
        return (v * v).coerceIn(0f, 1f)
    }

    private fun attachFallbackLimiter(audioSessionId: Int, clipGainDb: Float) {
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
                    true
                ).build()
                val dp = DynamicsProcessing(0, audioSessionId, config).apply {
                    setInputGainAllChannelsTo(effectiveGainDb)
                    setLimiterAllChannelsTo(
                        DynamicsProcessing.Limiter(
                            true, true, 0,
                            2.0f, 60.0f, 8.0f, -1.5f, 0.0f
                        )
                    )
                    enabled = true
                }
                dynamicsProcessing = dp
                return
            } catch (_: Throwable) {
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

    private fun startFallbackProgressTicker(player: MediaPlayer) {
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

    private fun finishPlaybackCleanup() {
        stopPlaybackResources(resetModeToNormal = false)
        updateRouteState()
        engineScope.launch {
            rootChecker.applySoundboardInjectionState(
                injecting = false,
                keepLiveMicOn = _myVoiceEnabled.value
            )
        }
    }

    fun stopPlaybackOnly() {
        cancelFlag.set(true)
        playbackJob?.cancel()
        playbackJob = null
        stopPlaybackResources(resetModeToNormal = false)
        updateRouteState()
        engineScope.launch {
            rootChecker.applySoundboardInjectionState(
                injecting = false,
                keepLiveMicOn = _myVoiceEnabled.value
            )
        }
    }

    fun stopAll() {
        cancelFlag.set(true)
        playbackJob?.cancel()
        playbackJob = null
        _myVoiceEnabled.value = false
        stopPlaybackResources(resetModeToNormal = true)
        updateRouteState()
        engineScope.launch {
            rootChecker.resetAudioRoutingCleanly()
        }
    }

    private fun stopPlaybackResources(resetModeToNormal: Boolean) {
        progressJob?.cancel()
        progressJob = null
        releaseEffects()

        activeTrack?.let { interruptTrack(it) }
        activeTrack = null

        activePlayer?.let { releasePlayer(it) }
        activePlayer = null

        val proc = loopbackProcess
        val wav = activeLoopbackWav
        loopbackProcess = null
        activeLoopbackWav = null
        if (proc != null || wav != null) {
            engineScope.launch(Dispatchers.IO) {
                rootChecker.stopLoopbackPlayback(proc, wav)
                try {
                    wav?.delete()
                } catch (_: Throwable) {
                }
            }
        }

        _playingCardId.value = null
        _playingCardTitle.value = null
        _playbackProgress.value = 0f

        try {
            audioManager.setParameters("incall_music_enabled=false")
            if (resetModeToNormal) {
                audioManager.isMicrophoneMute = true
                audioManager.mode = AudioManager.MODE_NORMAL
            } else {
                val keepMic = _myVoiceEnabled.value
                audioManager.isMicrophoneMute = !keepMic
                if (keepMic || _isOverlayRunning.value) {
                    audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun updateRouteState() {
        _routeState.value = when {
            _playingCardId.value != null -> AudioRouteState.PLAYING_SOUNDBOARD
            _myVoiceEnabled.value -> AudioRouteState.MY_VOICE_ON
            else -> AudioRouteState.IDLE_MIC_BLOCKED
        }
    }

    private fun interruptTrack(track: AudioTrack) {
        try {
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                track.pause()
                track.flush()
                track.stop()
            }
        } catch (_: Throwable) {
        }
    }

    private fun releaseTrack(track: AudioTrack) {
        interruptTrack(track)
        try {
            track.release()
        } catch (_: Throwable) {
        }
        if (activeTrack === track) {
            activeTrack = null
        }
    }

    private fun releasePlayer(player: MediaPlayer) {
        try {
            if (player.isPlaying) player.stop()
        } catch (_: Throwable) {
        }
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
