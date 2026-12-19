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
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

enum class AudioRouteState {
    IDLE_MIC_BLOCKED,
    MY_VOICE_ON,
    PLAYING_SOUNDBOARD
}

enum class InjectionMode {
    OFF,
    STARTING,
    ACTIVE_AUDIOPOLICY,
    ACTIVE_ALSA_LOOPBACK,
    SPEAKER_FALLBACK,
    FAILED
}

data class InjectionStatus(
    val mode: InjectionMode = InjectionMode.OFF,
    val label: String = "Injection OFF (Speaker Mode)",
    val diagnosticReason: String? = null
) {
    val isToggleOn: Boolean
        get() = mode == InjectionMode.STARTING ||
            mode == InjectionMode.ACTIVE_AUDIOPOLICY ||
            mode == InjectionMode.ACTIVE_ALSA_LOOPBACK ||
            mode == InjectionMode.SPEAKER_FALLBACK
}

class SoundEngine(
    private val context: Context,
    private val prefs: AppPreferences,
    private val rootChecker: RootChecker,
    private val accessGateCheck: () -> Boolean = { true }
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val injectorClient = RootAudioInjectorClient()

    private val playbackGeneration = AtomicLong(0L)
    private val injectionGeneration = AtomicLong(0L)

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

    private val _injectionStatus = MutableStateFlow(InjectionStatus())
    val injectionStatus: StateFlow<InjectionStatus> = _injectionStatus.asStateFlow()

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

    /**
     * Resets My Voice to OFF without forcing MODE_IN_COMMUNICATION when idle,
     * so normal device audio and phone calls remain unaffected.
     */
    fun enforceDefaultMicBlock() {
        _myVoiceEnabled.value = false
        injectorClient.updateMyVoice(false)
        updateRouteState()
    }

    fun setOverlayRunning(running: Boolean) {
        _isOverlayRunning.value = running
    }

    /**
     * Toggles Root Dynamic AudioPolicy Injection ON or OFF independently of My Voice,
     * Volume, and currently playing clips.
     */
    fun setInjectionEnabled(enabled: Boolean): Boolean {
        if (!enabled) {
            injectionGeneration.incrementAndGet()
            _injectionStatus.value = InjectionStatus(
                mode = InjectionMode.OFF,
                label = "Injection OFF (Speaker Mode)",
                diagnosticReason = null
            )
            updateRouteState()
            engineScope.launch(Dispatchers.IO) {
                injectorClient.stop()
                stopLoopbackProcessOnly()
                rootChecker.restoreHardwareMicCleanly()
                restoreNormalAudioState()
            }
            return true
        }

        if (!accessGateCheck()) {
            shutdown()
            return false
        }

        if (!rootChecker.isRootGranted) {
            _injectionStatus.value = InjectionStatus(
                mode = InjectionMode.FAILED,
                label = "Injection Failed / Unsupported",
                diagnosticReason = "Root access (su) is not granted."
            )
            updateRouteState()
            return false
        }

        val injGen = injectionGeneration.incrementAndGet()
        _injectionStatus.value = InjectionStatus(
            mode = InjectionMode.STARTING,
            label = "Starting Root AudioPolicy...",
            diagnosticReason = null
        )
        updateRouteState()

        engineScope.launch {
            val result = withContext(Dispatchers.IO) {
                val suBinary = rootChecker.resolvedSuPath ?: "su"
                val apkPath = rootChecker.getAppApkPath()
                injectorClient.start(
                    suBinary = suBinary,
                    apkPath = apkPath,
                    preferredSampleRate = 48000
                )
            }

            if (injectionGeneration.get() != injGen) {
                if (result is InjectorStartResult.Ready) {
                    withContext(Dispatchers.IO) { injectorClient.stop() }
                }
                return@launch
            }

            when (result) {
                is InjectorStartResult.Ready -> {
                    injectorClient.updateMyVoice(_myVoiceEnabled.value)
                    try {
                        audioManager.isMicrophoneMute = false
                    } catch (_: Throwable) {
                    }
                    val detail = if (result.excludeUidApplied) {
                        "Dynamic AudioPolicy (${result.sampleRate} Hz, UID isolated)"
                    } else {
                        "Dynamic AudioPolicy (${result.sampleRate} Hz)"
                    }
                    _injectionStatus.value = InjectionStatus(
                        mode = InjectionMode.ACTIVE_AUDIOPOLICY,
                        label = "Injection ON (Root AudioPolicy)",
                        diagnosticReason = detail
                    )
                }
                is InjectorStartResult.Failed -> {
                    val caps = rootChecker.audioCapabilities.value
                    if (caps.loopbackCardIndex != null && caps.tinyplayPath != null) {
                        rootChecker.applyAlsaUplinkState(
                            injecting = _playingCardId.value != null,
                            keepLiveMicOn = _myVoiceEnabled.value
                        )
                        _injectionStatus.value = InjectionStatus(
                            mode = InjectionMode.ACTIVE_ALSA_LOOPBACK,
                            label = "Injection ON (ALSA Loopback)",
                            diagnosticReason = "AudioPolicy failed (${result.reason}); using ALSA Card ${caps.loopbackCardIndex}"
                        )
                    } else {
                        restoreNormalAudioState()
                        _injectionStatus.value = InjectionStatus(
                            mode = InjectionMode.FAILED,
                            label = "Injection Failed / Unsupported",
                            diagnosticReason = result.reason
                        )
                    }
                }
            }
            updateRouteState()
        }
        return true
    }

    fun toggleInjection(): Boolean {
        val currentMode = _injectionStatus.value.mode
        val shouldEnable = currentMode == InjectionMode.OFF || currentMode == InjectionMode.FAILED
        return setInjectionEnabled(shouldEnable)
    }

    /**
     * Independent soundboard volume slider: applies perceptual quadratic curve without
     * altering My Voice or Injection state.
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
     * Toggles direct live microphone pass-through ONLY. Keeps soundboard volume steady
     * and never cuts off or mutes active soundboard playback or Injection state.
     */
    fun setMyVoiceEnabled(enabled: Boolean): Boolean {
        if (enabled && !accessGateCheck()) {
            _myVoiceEnabled.value = false
            shutdown()
            return false
        }
        if (!rootChecker.isRootGranted) {
            _myVoiceEnabled.value = false
            return false
        }
        _myVoiceEnabled.value = enabled
        injectorClient.updateMyVoice(enabled)
        if (_injectionStatus.value.mode == InjectionMode.ACTIVE_ALSA_LOOPBACK) {
            val isSoundboardPlaying = _playingCardId.value != null
            engineScope.launch {
                rootChecker.applyAlsaUplinkState(
                    injecting = isSoundboardPlaying,
                    keepLiveMicOn = enabled
                )
            }
        }
        updateRouteState()
        return true
    }

    fun toggleMyVoice(): Boolean {
        return setMyVoiceEnabled(!_myVoiceEnabled.value)
    }

    fun stopInjectionSafelyForPrivilegeLoss() {
        val mode = _injectionStatus.value.mode
        if (mode == InjectionMode.OFF) return
        injectionGeneration.incrementAndGet()
        _myVoiceEnabled.value = false
        _injectionStatus.value = InjectionStatus(
            mode = InjectionMode.OFF,
            label = "Injection OFF (Speaker Mode)",
            diagnosticReason = "Privilege disconnected — switched safely to Non-Root playback"
        )
        updateRouteState()
        engineScope.launch(Dispatchers.IO) {
            injectorClient.stop()
            stopLoopbackProcessOnly()
            restoreNormalAudioState()
        }
    }

    fun playOrStopCard(card: SoundCardEntity): Boolean {
        if (_playingCardId.value == card.id) {
            stopPlaybackOnly()
            return true
        }
        if (!accessGateCheck()) {
            shutdown()
            return false
        }

        val file = File(card.filePath)
        if (!file.exists() || file.length() == 0L) {
            return false
        }

        val gen = playbackGeneration.incrementAndGet()
        cancelFlag.set(true)
        playbackJob?.cancel()
        stopPlaybackResources()

        val currentCancel = AtomicBoolean(false)
        cancelFlag = currentCancel

        _playingCardId.value = card.id
        _playingCardTitle.value = card.title
        _playbackProgress.value = 0f
        updateRouteState()

        try {
            audioManager.isMicrophoneMute = false
        } catch (_: Throwable) {
        }

        playbackJob = engineScope.launch {
            val injMode = _injectionStatus.value.mode
            val caps = rootChecker.audioCapabilities.value
            if (injMode == InjectionMode.ACTIVE_ALSA_LOOPBACK) {
                rootChecker.applyAlsaUplinkState(
                    injecting = true,
                    keepLiveMicOn = _myVoiceEnabled.value
                )
            }

            val streamed = withContext(Dispatchers.IO) {
                playViaPcmAndVoiceRoute(card, file, caps, gen, currentCancel)
            }

            if (playbackGeneration.get() == gen && !currentCancel.get()) {
                if (!streamed) {
                    val mpStarted = startMediaPlayerFallback(card, file, gen)
                    if (!mpStarted) {
                        finishPlaybackCleanup(gen)
                    }
                } else {
                    finishPlaybackCleanup(gen)
                }
            }
        }
        return true
    }

    private fun playViaPcmAndVoiceRoute(
        card: SoundCardEntity,
        file: File,
        caps: RootAudioCapabilities,
        generation: Long,
        cancelled: AtomicBoolean
    ): Boolean {
        val clipGainDb = if (prefs.normalizeVolume.value) card.normalizedGainDb.coerceIn(-9f, 9f) else 0f
        val clipLinearGain = PcmLimiterMath.dbToLinear(clipGainDb)

        if (_injectionStatus.value.mode == InjectionMode.ACTIVE_ALSA_LOOPBACK &&
            caps.loopbackCardIndex != null &&
            caps.tinyplayPath != null &&
            !cancelled.get()
        ) {
            val wavTarget = File(context.cacheDir, "jrs_loopback_${System.currentTimeMillis()}.wav")
            val loopbackLinear = (clipLinearGain * steadyVolumeScalar()).coerceIn(0f, 3.0f)
            if (PcmAudioDecoder.renderNormalizedWav(file, wavTarget, loopbackLinear) {
                    cancelled.get() || playbackGeneration.get() != generation
                }
            ) {
                if (!cancelled.get() && playbackGeneration.get() == generation) {
                    activeLoopbackWav = wavTarget
                    loopbackProcess = rootChecker.startLoopbackPlayback(wavTarget, caps)
                } else {
                    runCatching { wavTarget.delete() }
                }
            }
        }

        var track: AudioTrack? = null
        var totalDurMs = card.durationMs.coerceAtLeast(1L)
        var detectedRate = 48000
        var detectedChannels = 1
        var chunkCounter = 0

        val decodedInfo = PcmAudioDecoder.streamDecodedPcm(
            file = file,
            isCancelled = { cancelled.get() || playbackGeneration.get() != generation },
            onFormatReady = { sampleRate, channelCount, probedDurMs ->
                detectedRate = sampleRate
                detectedChannels = channelCount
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

                // Local monitor plays on USAGE_MEDIA so Android VoIP AEC never suppresses it
                // and AudioPolicy loopback capture (MIC / VOICE_COMMUNICATION) stays isolated.
                val newTrack = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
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
                if (cancelled.get() || playbackGeneration.get() != generation) return@streamDecodedPcm
                if (chunkCounter % 25 == 0 && !accessGateCheck()) {
                    cancelled.set(true)
                    engineScope.launch { shutdown() }
                    return@streamDecodedPcm
                }
                chunkCounter++

                PcmLimiterMath.applySteadyGainAndLimit(samples, count, clipLinearGain)
                val volScalar = steadyVolumeScalar()

                if (injectorClient.isRunning) {
                    injectorClient.sendPcm(
                        samples = samples,
                        sampleCount = count,
                        srcSampleRate = detectedRate,
                        srcChannels = detectedChannels,
                        myVoiceEnabled = _myVoiceEnabled.value,
                        volumeGain = volScalar
                    )
                }

                try {
                    t.setVolume(volScalar)
                    t.write(samples, 0, count, AudioTrack.WRITE_BLOCKING)
                } catch (_: Throwable) {
                    return@streamDecodedPcm
                }
                if (totalDurMs > 0L && playbackGeneration.get() == generation) {
                    _playbackProgress.value = (posMs.toFloat() / totalDurMs.toFloat()).coerceIn(0f, 1f)
                }
            }
        )

        val finishedTrack = track
        if (finishedTrack != null) {
            if (!cancelled.get() && playbackGeneration.get() == generation) {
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
        if (!cancelled.get() && playbackGeneration.get() == generation && activeLoopProc != null) {
            try {
                activeLoopProc.waitFor(220L, TimeUnit.MILLISECONDS)
            } catch (_: Throwable) {
            }
        }
        return decodedInfo != null && decodedInfo.totalFrames > 0L
    }

    private fun startMediaPlayerFallback(card: SoundCardEntity, file: File, generation: Long): Boolean {
        val player = MediaPlayer()
        return try {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            player.setDataSource(file.absolutePath)
            player.setOnCompletionListener {
                finishPlaybackCleanup(generation)
            }
            player.setOnErrorListener { _, _, _ ->
                finishPlaybackCleanup(generation)
                true
            }
            player.prepare()
            val gain = steadyVolumeScalar()
            player.setVolume(gain, gain)
            attachFallbackLimiter(player.audioSessionId, card.normalizedGainDb)
            activePlayer = player
            player.start()
            startFallbackProgressTicker(player, generation)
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

    private fun startFallbackProgressTicker(player: MediaPlayer, generation: Long) {
        progressJob?.cancel()
        progressJob = engineScope.launch {
            while (isActive && activePlayer === player && playbackGeneration.get() == generation) {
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

    private fun finishPlaybackCleanup(generation: Long) {
        if (playbackGeneration.get() != generation) return
        stopPlaybackResources()
        if (injectorClient.isRunning) {
            injectorClient.stopClip(_myVoiceEnabled.value)
        }
        updateRouteState()
        if (_injectionStatus.value.mode == InjectionMode.ACTIVE_ALSA_LOOPBACK) {
            engineScope.launch {
                rootChecker.applyAlsaUplinkState(
                    injecting = false,
                    keepLiveMicOn = _myVoiceEnabled.value
                )
            }
        }
    }

    fun stopPlaybackOnly() {
        playbackGeneration.incrementAndGet()
        cancelFlag.set(true)
        playbackJob?.cancel()
        playbackJob = null
        stopPlaybackResources()
        if (injectorClient.isRunning) {
            injectorClient.stopClip(_myVoiceEnabled.value)
        }
        updateRouteState()
        if (_injectionStatus.value.mode == InjectionMode.ACTIVE_ALSA_LOOPBACK) {
            engineScope.launch {
                rootChecker.applyAlsaUplinkState(
                    injecting = false,
                    keepLiveMicOn = _myVoiceEnabled.value
                )
            }
        }
    }

    fun stopAll() {
        playbackGeneration.incrementAndGet()
        cancelFlag.set(true)
        playbackJob?.cancel()
        playbackJob = null
        _myVoiceEnabled.value = false
        stopPlaybackResources()
        if (injectorClient.isRunning) {
            injectorClient.stopClip(false)
        }
        updateRouteState()
        engineScope.launch(Dispatchers.IO) {
            if (_injectionStatus.value.mode == InjectionMode.ACTIVE_ALSA_LOOPBACK) {
                rootChecker.restoreHardwareMicCleanly()
            }
            if (!injectorClient.isRunning) {
                restoreNormalAudioState()
            }
        }
    }

    /**
     * Full teardown when overlay stops or app exits: unregisters AudioPolicy cleanly
     * and restores normal mic/audio state so phone calls work normally.
     */
    fun shutdown() {
        playbackGeneration.incrementAndGet()
        injectionGeneration.incrementAndGet()
        cancelFlag.set(true)
        playbackJob?.cancel()
        playbackJob = null
        _myVoiceEnabled.value = false
        stopPlaybackResources()
        _injectionStatus.value = InjectionStatus(
            mode = InjectionMode.OFF,
            label = "Injection OFF (Speaker Mode)",
            diagnosticReason = null
        )
        updateRouteState()
        engineScope.launch(Dispatchers.IO) {
            injectorClient.stop()
            stopLoopbackProcessOnly()
            rootChecker.restoreHardwareMicCleanly()
            restoreNormalAudioState()
        }
    }

    private fun stopPlaybackResources() {
        progressJob?.cancel()
        progressJob = null
        releaseEffects()

        activeTrack?.let { interruptTrack(it) }
        activeTrack = null

        activePlayer?.let { releasePlayer(it) }
        activePlayer = null

        stopLoopbackProcessAsync()

        _playingCardId.value = null
        _playingCardTitle.value = null
        _playbackProgress.value = 0f
    }

    private fun stopLoopbackProcessAsync() {
        val proc = loopbackProcess
        val wav = activeLoopbackWav
        loopbackProcess = null
        activeLoopbackWav = null
        if (proc != null || wav != null) {
            engineScope.launch(Dispatchers.IO) {
                rootChecker.stopLoopbackPlayback(proc, wav)
                runCatching { wav?.delete() }
            }
        }
    }

    private fun stopLoopbackProcessOnly() {
        val proc = loopbackProcess
        val wav = activeLoopbackWav
        loopbackProcess = null
        activeLoopbackWav = null
        if (proc != null || wav != null) {
            rootChecker.stopLoopbackPlayback(proc, wav)
            runCatching { wav?.delete() }
        }
    }

    private fun restoreNormalAudioState() {
        try {
            audioManager.isMicrophoneMute = false
            audioManager.mode = AudioManager.MODE_NORMAL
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
