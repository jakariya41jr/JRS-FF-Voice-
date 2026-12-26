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
import com.example.system.ActivePrivilegeBackend
import com.example.system.DiagnosticLogger
import com.example.system.PrivilegeModePreference
import com.example.system.RootAudioCapabilities
import com.example.system.RootChecker
import com.example.system.ShizukuServiceStatus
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
    context: Context,
    private val prefs: AppPreferences,
    private val rootChecker: RootChecker,
    private val accessGateCheck: () -> Boolean = { true }
) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val injectorClient = RootAudioInjectorClient(appContext)
    private val rootEngine: AudioInjectorEngine = RootAudioInjectorEngine(injectorClient)
    private val shizukuEngine: AudioInjectorEngine = ShizukuAudioInjectorEngine(appContext)
    private val speakerEngine: AudioInjectorEngine = SpeakerAudioInjectorEngine()

    @Volatile
    private var activeEngine: AudioInjectorEngine = speakerEngine

    private val _activeEngineType = MutableStateFlow(AudioBackendType.SPEAKER)
    val activeEngineType: StateFlow<AudioBackendType> = _activeEngineType.asStateFlow()

    val activeBackendType: AudioBackendType
        get() = activeEngine.backendType

    private fun setActiveEngine(engine: AudioInjectorEngine) {
        activeEngine = engine
        _activeEngineType.value = engine.backendType
    }

    val lastShizukuError: String?
        get() = shizukuEngine.lastError

    fun shizukuLogFile(): File? = shizukuEngine.getLogFile()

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

    @Volatile
    private var activeBackendProvider: () -> ActivePrivilegeBackend = {
        if (rootChecker.isRootGranted) ActivePrivilegeBackend.ROOT else ActivePrivilegeBackend.NONE
    }

    @Volatile
    private var shizukuStatusProvider: () -> ShizukuServiceStatus = { ShizukuServiceStatus() }

    val audioCapabilities: StateFlow<RootAudioCapabilities> = rootChecker.audioCapabilities

    fun attachPrivilegeProvider(
        activeBackendProvider: () -> ActivePrivilegeBackend,
        shizukuStatusProvider: () -> ShizukuServiceStatus
    ) {
        this.activeBackendProvider = activeBackendProvider
        this.shizukuStatusProvider = shizukuStatusProvider
    }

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
        rootEngine.onUnexpectedDrop = { reason ->
            engineScope.launch {
                handleUnexpectedRootInjectorDrop(reason)
            }
        }
        shizukuEngine.onUnexpectedDrop = { reason ->
            engineScope.launch {
                handleUnexpectedShizukuInjectorDrop(reason)
            }
        }
        enforceDefaultMicBlock()
    }

    private suspend fun handleUnexpectedRootInjectorDrop(reason: String) {
        if (activeEngine.backendType != AudioBackendType.ROOT) return
        val prevMode = _injectionStatus.value.mode
        if (prevMode != InjectionMode.ACTIVE_AUDIOPOLICY) return
        DiagnosticLogger.error("AUDIO", "Root injector dropped mid-session: $reason")
        val caps = withContext(Dispatchers.IO) { rootChecker.probeAudioRoutingCapabilities() }
        if (rootChecker.isRootGranted && caps.loopbackCardIndex != null && caps.tinyplayPath != null) {
            rootChecker.applyAlsaUplinkState(
                injecting = _playingCardId.value != null,
                keepLiveMicOn = _myVoiceEnabled.value
            )
            _injectionStatus.value = InjectionStatus(
                mode = InjectionMode.ACTIVE_ALSA_LOOPBACK,
                label = "Fallback Active (ALSA Loopback)",
                diagnosticReason = "AudioPolicy dropped ($reason); switched safely to ALSA Card ${caps.loopbackCardIndex}"
            )
            DiagnosticLogger.warn("AUDIO", "Switched safely to ALSA Loopback Card ${caps.loopbackCardIndex}")
        } else {
            restoreNormalAudioState()
            setActiveEngine(speakerEngine)
            _injectionStatus.value = InjectionStatus(
                mode = InjectionMode.SPEAKER_FALLBACK,
                label = "Fallback Active (Tap to Retry)",
                diagnosticReason = "Injector dropped ($reason) • SELinux=${caps.selinuxMode}, Binder=${if (caps.binderReady) "OK" else "FAIL"}. Soundboard ready — tap Retry/Re-probe."
            )
            DiagnosticLogger.warn("AUDIO", "Switched safely to Speaker Fallback after drop (SELinux=${caps.selinuxMode})")
        }
        updateRouteState()
    }

    private fun handleUnexpectedShizukuInjectorDrop(reason: String) {
        if (activeEngine.backendType != AudioBackendType.SHIZUKU) return
        DiagnosticLogger.warn("SHIZUKU", "Shizuku injector dropped; falling back to Speaker: $reason")
        setActiveEngine(speakerEngine)
        speakerEngine.start(AudioEngineStartConfig(apkPath = "", preferredSampleRate = 48000))
        _injectionStatus.value = InjectionStatus(
            mode = InjectionMode.SPEAKER_FALLBACK,
            label = "Speaker Fallback (Shizuku Dropped)",
            diagnosticReason = "Shizuku stopped ($reason). Soundboard & Speaker playback remain active."
        )
        updateRouteState()
    }

    fun sendHeartbeatCheck(): Boolean {
        return when (_injectionStatus.value.mode) {
            InjectionMode.ACTIVE_AUDIOPOLICY -> {
                when (activeEngine.backendType) {
                    AudioBackendType.ROOT -> {
                        val alive = rootEngine.sendPing(_myVoiceEnabled.value)
                        if (!alive) {
                            engineScope.launch {
                                handleUnexpectedRootInjectorDrop("Heartbeat ping failed (process exited)")
                            }
                        }
                        alive
                    }
                    AudioBackendType.SHIZUKU -> {
                        val alive = shizukuEngine.sendPing(_myVoiceEnabled.value)
                        if (!alive) {
                            engineScope.launch {
                                handleUnexpectedShizukuInjectorDrop("Shizuku heartbeat ping failed")
                            }
                        }
                        alive
                    }
                    AudioBackendType.SPEAKER -> true
                }
            }
            InjectionMode.ACTIVE_ALSA_LOOPBACK -> rootChecker.isRootGranted
            else -> true
        }
    }

    /**
     * Resets My Voice to OFF without forcing MODE_IN_COMMUNICATION when idle,
     * so normal device audio and phone calls remain unaffected.
     */
    fun enforceDefaultMicBlock() {
        _myVoiceEnabled.value = false
        activeEngine.updateMyVoice(false)
        updateRouteState()
    }

    fun setOverlayRunning(running: Boolean) {
        _isOverlayRunning.value = running
    }

    /**
     * Toggles Voice Injection ON or OFF independently of My Voice, Volume, and playing clips.
     * - Permanent Root Mode: preserves existing Root AudioPolicy -> ALSA Loopback pipeline.
     * - Temp Root / Shizuku Mode: safely probes Shizuku availability and binder permission first,
     *   never assumes /system mount or permissive SELinux, and falls back gracefully to
     *   user-space soundboard mode without crashing or locking UI controls.
     */
    fun setInjectionEnabled(enabled: Boolean): Boolean {
        if (!enabled) {
            return resetInjection()
        }

        if (!accessGateCheck()) {
            shutdown()
            return false
        }

        val modePref = prefs.privilegeMode.value
        val isTempShizukuMode = modePref == PrivilegeModePreference.SHIZUKU

        if (isTempShizukuMode) {
            val injGen = injectionGeneration.incrementAndGet()
            _injectionStatus.value = InjectionStatus(
                mode = InjectionMode.STARTING,
                label = "Starting isolated Shizuku backend...",
                diagnosticReason = null
            )
            updateRouteState()

            engineScope.launch {
                val shizuku = withContext(Dispatchers.IO) { shizukuStatusProvider() }
                if (injectionGeneration.get() != injGen) return@launch

                // Strictly isolate Shizuku backend from Root pipes and state.
                if (shizuku.isRunning && shizuku.isPermissionGranted) {
                    val result = withContext(Dispatchers.IO) {
                        val apkPath = rootChecker.getAppApkPath()
                        shizukuEngine.resetStaleState()
                        shizukuEngine.start(
                            AudioEngineStartConfig(
                                apkPath = apkPath,
                                preferredSampleRate = 48000,
                                appPackage = appContext.packageName,
                                modeTag = "shizuku"
                            )
                        )
                    }
                    if (injectionGeneration.get() != injGen) {
                        if (result is AudioEngineStartResult.Ready) {
                            withContext(Dispatchers.IO) { shizukuEngine.stop() }
                        }
                        return@launch
                    }
                    when (result) {
                        is AudioEngineStartResult.Ready -> {
                            setActiveEngine(shizukuEngine)
                            shizukuEngine.updateMyVoice(_myVoiceEnabled.value)
                            runCatching { audioManager.isMicrophoneMute = false }
                            _injectionStatus.value = InjectionStatus(
                                mode = InjectionMode.ACTIVE_AUDIOPOLICY,
                                label = "Injection ON (Shizuku AudioPolicy)",
                                diagnosticReason = result.detail
                            )
                        }
                        is AudioEngineStartResult.FallbackRequired -> {
                            restoreNormalAudioState()
                            setActiveEngine(speakerEngine)
                            speakerEngine.start(AudioEngineStartConfig(apkPath = "", preferredSampleRate = 48000))
                            _injectionStatus.value = InjectionStatus(
                                mode = InjectionMode.SPEAKER_FALLBACK,
                                label = "Shizuku Fallback (Speaker Mode)",
                                diagnosticReason = "${result.reason} • See shizuku_inject.log. Speaker/Soundboard mode remains active."
                            )
                        }
                        is AudioEngineStartResult.Failed -> {
                            restoreNormalAudioState()
                            setActiveEngine(speakerEngine)
                            speakerEngine.start(AudioEngineStartConfig(apkPath = "", preferredSampleRate = 48000))
                            _injectionStatus.value = InjectionStatus(
                                mode = InjectionMode.SPEAKER_FALLBACK,
                                label = "Shizuku Fallback (Speaker Mode)",
                                diagnosticReason = "${result.reason} • Speaker/Soundboard mode remains active."
                            )
                        }
                    }
                } else {
                    restoreNormalAudioState()
                    setActiveEngine(speakerEngine)
                    speakerEngine.start(AudioEngineStartConfig(apkPath = "", preferredSampleRate = 48000))
                    val label: String
                    val reason: String
                    when {
                        shizuku.isRunning && shizuku.isPermissionExplicitlyDenied -> {
                            label = "Speaker Fallback (Shizuku Denied)"
                            reason = "Shizuku binder permission denied. Grant it in Settings → Shizuku, or keep using Speaker mode."
                            DiagnosticLogger.warn("SHIZUKU", "Shizuku permission denied; using Speaker fallback")
                        }
                        shizuku.isRunning -> {
                            label = "Speaker Fallback (Perm Required)"
                            reason = "Shizuku is running but needs permission. Speaker & Soundboard controls remain active."
                            DiagnosticLogger.warn("SHIZUKU", "Shizuku permission required; using Speaker fallback")
                        }
                        else -> {
                            label = "Speaker Fallback (Shizuku Off)"
                            reason = "Shizuku is not running. Start Shizuku for elevated routing, or use Speaker mode normally."
                            DiagnosticLogger.warn("SHIZUKU", "Shizuku daemon not running; using Speaker fallback")
                        }
                    }
                    _injectionStatus.value = InjectionStatus(
                        mode = InjectionMode.SPEAKER_FALLBACK,
                        label = label,
                        diagnosticReason = reason
                    )
                }
                updateRouteState()
            }
            return true
        }

        // Permanent Root / Auto-Detect flow: re-attempt su readiness with backoff if not granted yet
        // so transient startup races never permanently latch SPEAKER_FALLBACK or FAILED.
        val injGen = injectionGeneration.incrementAndGet()
        _injectionStatus.value = InjectionStatus(
            mode = InjectionMode.STARTING,
            label = if (rootChecker.isRootGranted) "Starting Root AudioPolicy..." else "Waiting for Root (su)...",
            diagnosticReason = null
        )
        updateRouteState()

        engineScope.launch {
            var suReady = rootChecker.isRootGranted
            if (!suReady) {
                val rechecked = rootChecker.checkRootAccessWithBackoff(
                    reason = "Injection toggle/retry"
                )
                if (injectionGeneration.get() != injGen) return@launch
                suReady = rechecked == com.example.system.RootAccessState.GRANTED
            }

            if (!suReady) {
                val caps = rootChecker.audioCapabilities.value
                if (modePref == PrivilegeModePreference.AUTO) {
                    val shizuku = withContext(Dispatchers.IO) { shizukuStatusProvider() }
                    val label = when {
                        shizuku.isRunning && shizuku.isPermissionGranted -> "Shizuku Mode (Tap to Retry Root)"
                        shizuku.isRunning -> "Soundboard Fallback (Tap to Retry)"
                        else -> "Soundboard Fallback (Tap to Retry)"
                    }
                    val reason = "Root (su) not ready after retries (SELinux=${caps.selinuxMode}). Tap Retry/Re-probe anytime."
                    DiagnosticLogger.warn("AUDIO", reason)
                    _injectionStatus.value = InjectionStatus(
                        mode = InjectionMode.SPEAKER_FALLBACK,
                        label = label,
                        diagnosticReason = reason
                    )
                } else {
                    val reason = "Permanent Root (su) unavailable after retries (SELinux=${caps.selinuxMode}). Tap Retry/Re-probe."
                    DiagnosticLogger.warn("AUDIO", reason)
                    _injectionStatus.value = InjectionStatus(
                        mode = InjectionMode.FAILED,
                        label = "Root Unavailable (Tap to Retry)",
                        diagnosticReason = reason
                    )
                }
                updateRouteState()
                return@launch
            }

            _injectionStatus.value = InjectionStatus(
                mode = InjectionMode.STARTING,
                label = "Starting Root AudioPolicy...",
                diagnosticReason = null
            )
            updateRouteState()

            val suBinary = rootChecker.resolvedSuPath ?: "su"
            val result = withContext(Dispatchers.IO) {
                val apkPath = rootChecker.getAppApkPath()
                rootEngine.resetStaleState()
                rootEngine.start(
                    AudioEngineStartConfig(
                        apkPath = apkPath,
                        preferredSampleRate = 48000,
                        appPackage = appContext.packageName,
                        suBinary = suBinary,
                        modeTag = "permanent"
                    )
                )
            }

            if (injectionGeneration.get() != injGen) {
                if (result is AudioEngineStartResult.Ready) {
                    withContext(Dispatchers.IO) { rootEngine.stop() }
                }
                return@launch
            }

            when (result) {
                is AudioEngineStartResult.Ready -> {
                    setActiveEngine(rootEngine)
                    rootEngine.updateMyVoice(_myVoiceEnabled.value)
                    try {
                        audioManager.isMicrophoneMute = false
                    } catch (_: Throwable) {
                    }
                    _injectionStatus.value = InjectionStatus(
                        mode = InjectionMode.ACTIVE_AUDIOPOLICY,
                        label = "Injection ON (Root AudioPolicy)",
                        diagnosticReason = result.detail
                    )
                    DiagnosticLogger.ok("AUDIO", "Root AudioPolicy started cleanly (${result.detail})")
                }
                is AudioEngineStartResult.Failed, is AudioEngineStartResult.FallbackRequired -> {
                    val failReason = when (result) {
                        is AudioEngineStartResult.Failed -> result.reason
                        is AudioEngineStartResult.FallbackRequired -> result.reason
                        else -> "Unknown Root AudioPolicy failure"
                    }
                    val caps = withContext(Dispatchers.IO) { rootChecker.probeAudioRoutingCapabilities() }
                    val envNote = "su=${caps.suBinaryPath ?: suBinary}, SELinux=${caps.selinuxMode}, Binder=${if (caps.binderReady) "OK" else "FAIL"}, Audio=${if (caps.audioServiceReady) "OK" else "FAIL"}"
                    DiagnosticLogger.error("AUDIO", "Root AudioPolicy start failed: $failReason • $envNote")
                    if (caps.loopbackCardIndex != null && caps.tinyplayPath != null) {
                        rootChecker.applyAlsaUplinkState(
                            injecting = _playingCardId.value != null,
                            keepLiveMicOn = _myVoiceEnabled.value
                        )
                        _injectionStatus.value = InjectionStatus(
                            mode = InjectionMode.ACTIVE_ALSA_LOOPBACK,
                            label = "Injection ON (ALSA Loopback)",
                            diagnosticReason = "AudioPolicy failed ($failReason); using ALSA Card ${caps.loopbackCardIndex} ($envNote)"
                        )
                        DiagnosticLogger.warn("AUDIO", "Fell back to ALSA Loopback Card ${caps.loopbackCardIndex} ($envNote)")
                    } else {
                        restoreNormalAudioState()
                        setActiveEngine(speakerEngine)
                        speakerEngine.start(AudioEngineStartConfig(apkPath = "", preferredSampleRate = 48000))
                        _injectionStatus.value = InjectionStatus(
                            mode = InjectionMode.SPEAKER_FALLBACK,
                            label = "Fallback Active (Tap to Retry)",
                            diagnosticReason = "AudioPolicy fallback: $failReason • $envNote • Tap Retry/Re-probe anytime."
                        )
                        DiagnosticLogger.warn("AUDIO", "Safe Speaker Fallback active (retryable) • $envNote")
                    }
                }
            }
            updateRouteState()
        }
        return true
    }

    /**
     * Cleanly resets injection state back to OFF (Speaker Mode) without stopping soundboard UI
     * or clearing session auth. Safe to call after FAILED or SPEAKER_FALLBACK states.
     */
    fun resetInjection(): Boolean {
        injectionGeneration.incrementAndGet()
        val prevBackend = activeEngine.backendType
        setActiveEngine(speakerEngine)
        _injectionStatus.value = InjectionStatus(
            mode = InjectionMode.OFF,
            label = "Injection OFF (Speaker Mode)",
            diagnosticReason = null
        )
        updateRouteState()
        engineScope.launch(Dispatchers.IO) {
            when (prevBackend) {
                AudioBackendType.ROOT -> {
                    rootEngine.resetStaleState()
                    stopLoopbackProcessOnly()
                    rootChecker.restoreHardwareMicCleanly()
                }
                AudioBackendType.SHIZUKU -> {
                    shizukuEngine.resetStaleState()
                }
                AudioBackendType.SPEAKER -> {
                    speakerEngine.resetStaleState()
                }
            }
            restoreNormalAudioState()
        }
        return true
    }

    fun toggleInjection(): Boolean {
        val currentMode = _injectionStatus.value.mode
        val shouldEnable = currentMode == InjectionMode.OFF ||
            currentMode == InjectionMode.FAILED ||
            currentMode == InjectionMode.SPEAKER_FALLBACK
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
     * Toggles live microphone pass-through. Keeps soundboard volume steady and stays responsive
     * in Temp Root / Shizuku / Fallback modes even when deep VC injection is unavailable.
     */
    fun setMyVoiceEnabled(enabled: Boolean): Boolean {
        if (enabled && !accessGateCheck()) {
            _myVoiceEnabled.value = false
            shutdown()
            return false
        }
        _myVoiceEnabled.value = enabled
        activeEngine.updateMyVoice(enabled)
        if (_injectionStatus.value.mode == InjectionMode.ACTIVE_ALSA_LOOPBACK && rootChecker.isRootGranted) {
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
        val prevBackend = activeEngine.backendType
        setActiveEngine(speakerEngine)
        if (prefs.privilegeMode.value == PrivilegeModePreference.SHIZUKU) {
            _injectionStatus.value = InjectionStatus(
                mode = InjectionMode.SPEAKER_FALLBACK,
                label = "Speaker Fallback (Shizuku Off)",
                diagnosticReason = "Shizuku disconnected — Speaker & Soundboard controls remain active."
            )
        } else {
            _myVoiceEnabled.value = false
            _injectionStatus.value = InjectionStatus(
                mode = InjectionMode.OFF,
                label = "Injection OFF (Speaker Mode)",
                diagnosticReason = "Privilege disconnected — switched safely to Non-Root playback"
            )
        }
        updateRouteState()
        engineScope.launch(Dispatchers.IO) {
            when (prevBackend) {
                AudioBackendType.ROOT -> {
                    rootEngine.stop()
                    stopLoopbackProcessOnly()
                }
                AudioBackendType.SHIZUKU -> {
                    shizukuEngine.stop()
                }
                AudioBackendType.SPEAKER -> {
                    speakerEngine.stop()
                }
            }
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

    /**
     * Routes a temporary synthesized TTS audio file (WAV/PCM) through the exact same
     * PCM + RootAudioInjectorClient / ALSA Loopback / Speaker pipeline used by soundboard cards,
     * preserving "My Voice" gating, volume scaling, limiter, and overlay status.
     */
    fun playTempAudioFile(
        file: File,
        title: String,
        deleteAfterPlayback: Boolean = false,
        onError: ((String) -> Unit)? = null,
        onCompleted: (() -> Unit)? = null
    ): Boolean {
        if (!accessGateCheck()) {
            shutdown()
            return false
        }
        if (!file.exists() || file.length() == 0L) {
            onError?.invoke("TTS audio buffer is empty.")
            return false
        }

        val gen = playbackGeneration.incrementAndGet()
        cancelFlag.set(true)
        playbackJob?.cancel()
        stopPlaybackResources()

        val currentCancel = AtomicBoolean(false)
        cancelFlag = currentCancel

        val syntheticCard = SoundCardEntity(
            id = TTS_CARD_ID,
            title = title.ifBlank { "AI Voice" },
            filePath = file.absolutePath,
            format = "WAV",
            durationMs = 0L,
            normalizedGainDb = 0f,
            isPinned = false
        )

        _playingCardId.value = TTS_CARD_ID
        _playingCardTitle.value = syntheticCard.title
        _playbackProgress.value = 0f
        updateRouteState()

        runCatching { audioManager.isMicrophoneMute = false }

        playbackJob = engineScope.launch {
            try {
                val injMode = _injectionStatus.value.mode
                val caps = rootChecker.audioCapabilities.value
                if (injMode == InjectionMode.ACTIVE_ALSA_LOOPBACK) {
                    runCatching {
                        rootChecker.applyAlsaUplinkState(
                            injecting = true,
                            keepLiveMicOn = _myVoiceEnabled.value
                        )
                    }
                }

                val streamed = withContext(Dispatchers.IO) {
                    runCatching {
                        playViaPcmAndVoiceRoute(syntheticCard, file, caps, gen, currentCancel)
                    }.getOrElse { err ->
                        onError?.invoke("Audio routing error: ${err.message ?: err.javaClass.simpleName}")
                        false
                    }
                }

                if (playbackGeneration.get() == gen && !currentCancel.get()) {
                    if (!streamed) {
                        val mpStarted = runCatching {
                            startMediaPlayerFallback(syntheticCard, file, gen)
                        }.getOrDefault(false)
                        if (!mpStarted) {
                            onError?.invoke("Unable to play synthesized TTS audio.")
                            finishPlaybackCleanup(gen)
                            onCompleted?.invoke()
                        }
                    } else {
                        finishPlaybackCleanup(gen)
                        onCompleted?.invoke()
                    }
                }
            } catch (t: Throwable) {
                onError?.invoke("Audio engine guard caught error: ${t.message ?: t.javaClass.simpleName}")
                finishPlaybackCleanup(gen)
                onCompleted?.invoke()
            } finally {
                if (deleteAfterPlayback && playbackGeneration.get() != gen) {
                    runCatching { file.delete() }
                }
            }
        }
        return true
    }

    companion object {
        const val TTS_CARD_ID: Long = -9001L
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
            val wavTarget = File(appContext.cacheDir, "jrs_loopback_${System.currentTimeMillis()}.wav")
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

        if (activeEngine.backendType == AudioBackendType.SHIZUKU &&
            activeEngine.isRunning &&
            !cancelled.get()
        ) {
            val wavForShizuku = if (file.extension.equals("wav", ignoreCase = true)) {
                file
            } else {
                val rendered = File(appContext.cacheDir, "jrs_shizuku_clip_${System.currentTimeMillis()}.wav")
                val gain = (clipLinearGain * steadyVolumeScalar()).coerceIn(0f, 3.0f)
                if (PcmAudioDecoder.renderNormalizedWav(file, rendered, gain) {
                        cancelled.get() || playbackGeneration.get() != generation
                    }
                ) rendered else null
            }
            if (wavForShizuku != null && !cancelled.get() && playbackGeneration.get() == generation) {
                activeEngine.playClipFile(wavForShizuku, _myVoiceEnabled.value)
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

                if (activeEngine.isRunning) {
                    activeEngine.sendPcm(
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
        if (activeEngine.isRunning) {
            activeEngine.stopClip(_myVoiceEnabled.value)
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
        if (activeEngine.isRunning) {
            activeEngine.stopClip(_myVoiceEnabled.value)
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
        if (activeEngine.isRunning) {
            activeEngine.stopClip(false)
        }
        updateRouteState()
        engineScope.launch(Dispatchers.IO) {
            if (_injectionStatus.value.mode == InjectionMode.ACTIVE_ALSA_LOOPBACK) {
                rootChecker.restoreHardwareMicCleanly()
            }
            if (!rootEngine.isRunning && !shizukuEngine.isRunning) {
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
        setActiveEngine(speakerEngine)
        _injectionStatus.value = InjectionStatus(
            mode = InjectionMode.OFF,
            label = "Injection OFF (Speaker Mode)",
            diagnosticReason = null
        )
        updateRouteState()
        engineScope.launch(Dispatchers.IO) {
            rootEngine.stop()
            rootEngine.resetStaleState()
            shizukuEngine.stop()
            shizukuEngine.resetStaleState()
            speakerEngine.stop()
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
