package com.example.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process as AndroidProcess
import com.example.data.db.SoundCardEntity
import com.example.data.prefs.AppPreferences
import com.example.security.NativeSecurityBridge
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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
    private val activeAudioStreamDepth = AtomicInteger(0)
    private val injectionGeneration = AtomicLong(0L)
    private val routeConfigSeq = AtomicLong(0L)

    private inline fun <T> withAudioStreamActive(block: () -> T): T {
        if (activeAudioStreamDepth.getAndIncrement() == 0) {
            NativeSecurityBridge.setAudioStreamActive(true)
        }
        return try {
            block()
        } finally {
            if (activeAudioStreamDepth.decrementAndGet() <= 0) {
                activeAudioStreamDepth.set(0)
                NativeSecurityBridge.setAudioStreamActive(false)
            }
        }
    }
    private val routeConfigMutex = Mutex()
    private val userRequestedInjection = AtomicBoolean(false)
    private val isRecoveringRoot = AtomicBoolean(false)
    private var rootRecoveryJob: Job? = null

    @Volatile
    private var rootRecordingCallback: AudioManager.AudioRecordingCallback? = null

    @Volatile
    private var rootModeChangedListener: Any? = null

    @Volatile
    private var lastTransitionRebindMs: Long = 0L

    @Volatile
    private var lastObservedCaptureSources: String = ""

    @Volatile
    private var lastAppliedMicBlock: Boolean? = null

    @Volatile
    private var lastMicMixApplyMs: Long = 0L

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
        if (prevMode != InjectionMode.ACTIVE_AUDIOPOLICY && prevMode != InjectionMode.STARTING) return
        if (!isRecoveringRoot.compareAndSet(false, true)) return

        val injGen = injectionGeneration.get()
        DiagnosticLogger.warn("AUDIO", "Root injector interrupted mid-session: $reason")
        logActiveRoutingSnapshot("root_drop_detected")

        rootRecoveryJob?.cancel()
        rootRecoveryJob = engineScope.launch {
            try {
                // Attempt bounded automatic Root AudioPolicy recovery before ever falling back,
                // so IMO/WhatsApp/Messenger handoffs never silently downgrade Injection to Speaker Mode.
                val suReady = rootChecker.isRootGranted || (
                    rootChecker.checkRootAccessWithBackoff(reason = "Auto-recovery after drop") ==
                        com.example.system.RootAccessState.GRANTED
                    )
                if (injectionGeneration.get() != injGen) return@launch

                for (attempt in 1..RootSessionRecoveryPolicy.MAX_AUTO_RECOVERY_ATTEMPTS) {
                    if (!RootSessionRecoveryPolicy.shouldAttemptAutoRecovery(
                            currentMode = _injectionStatus.value.mode,
                            isRootGranted = suReady,
                            attemptNumber = attempt,
                            isManualShutdown = injectionGeneration.get() != injGen
                        )
                    ) {
                        break
                    }

                    _injectionStatus.value = InjectionStatus(
                        mode = InjectionMode.ACTIVE_AUDIOPOLICY,
                        label = "Recovering Root AudioPolicy ($attempt/${RootSessionRecoveryPolicy.MAX_AUTO_RECOVERY_ATTEMPTS})...",
                        diagnosticReason = "Session handoff detected ($reason) — re-registering automatically"
                    )

                    delay(RootSessionRecoveryPolicy.backoffDelayMs(attempt))
                    if (injectionGeneration.get() != injGen) return@launch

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

                    if (result is AudioEngineStartResult.Ready) {
                        setActiveEngine(rootEngine)
                        rootEngine.updateMyVoice(_myVoiceEnabled.value)
                        withContext(Dispatchers.IO) {
                            val block = !_myVoiceEnabled.value
                            rootChecker.applyMicBlockState(blockMic = block)
                            lastAppliedMicBlock = block
                            lastMicMixApplyMs = System.currentTimeMillis()
                        }
                        runCatching { audioManager.isMicrophoneMute = false }
                        registerRootUplinkLockCallbacks()
                        _injectionStatus.value = InjectionStatus(
                            mode = InjectionMode.ACTIVE_AUDIOPOLICY,
                            label = "Injection ON (Root AudioPolicy)",
                            diagnosticReason = "Recovered automatically (#$attempt) • ${result.detail}"
                        )
                        DiagnosticLogger.ok("AUDIO", "Root AudioPolicy recovered on attempt #$attempt (${result.detail})")
                        logActiveRoutingSnapshot("root_recovered")
                        updateRouteState()
                        return@launch
                    } else {
                        val err = when (result) {
                            is AudioEngineStartResult.Failed -> result.reason
                            is AudioEngineStartResult.FallbackRequired -> result.reason
                            else -> "unknown"
                        }
                        DiagnosticLogger.warn("AUDIO", "Root auto-recovery attempt #$attempt failed: $err")
                    }
                }

                if (injectionGeneration.get() != injGen) return@launch

                // Exhausted automatic recovery retries; switch to genuine ALSA Loopback if present,
                // otherwise surface FAILED with the exact binder/HAL error rather than silently
                // falling back to Speaker Mode.
                val caps = withContext(Dispatchers.IO) { rootChecker.probeAudioRoutingCapabilities() }
                if (rootChecker.isRootGranted && caps.loopbackCardIndex != null && caps.tinyplayPath != null) {
                    rootChecker.applyAlsaUplinkState(
                        injecting = _playingCardId.value != null,
                        keepLiveMicOn = _myVoiceEnabled.value
                    )
                    _injectionStatus.value = InjectionStatus(
                        mode = InjectionMode.ACTIVE_ALSA_LOOPBACK,
                        label = "Injection ON (ALSA Loopback)",
                        diagnosticReason = "AudioPolicy dropped ($reason); switched to ALSA Card ${caps.loopbackCardIndex}"
                    )
                    DiagnosticLogger.warn("AUDIO", "Switched to ALSA Loopback Card ${caps.loopbackCardIndex}")
                } else {
                    unregisterRootUplinkLockCallbacks()
                    restoreNormalAudioState()
                    setActiveEngine(speakerEngine)
                    speakerEngine.stop()
                    val halDetail = "audioserver=${caps.audioServerPid ?: "none"}, " +
                        "AudioPolicy=${if (caps.audioPolicyServiceOk) "OK" else "FAIL"}, " +
                        "AudioFlinger=${if (caps.audioFlingerOk) "OK" else "FAIL"}, " +
                        "SELinux=${caps.selinuxMode}"
                    _injectionStatus.value = InjectionStatus(
                        mode = InjectionMode.FAILED,
                        label = "Root AudioPolicy Lost",
                        diagnosticReason = "Binder/HAL error after retries: $reason • $halDetail"
                    )
                    DiagnosticLogger.error("AUDIO", "Root AudioPolicy failed after recovery retries ($reason • $halDetail)")
                }
                logActiveRoutingSnapshot("root_drop_failed")
                updateRouteState()
            } finally {
                isRecoveringRoot.set(false)
            }
        }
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
        logActiveRoutingSnapshot("shizuku_drop")
        updateRouteState()
    }

    fun sendHeartbeatCheck(): Boolean {
        if (isRecoveringRoot.get()) return true
        return when (_injectionStatus.value.mode) {
            InjectionMode.ACTIVE_AUDIOPOLICY -> {
                when (activeEngine.backendType) {
                    AudioBackendType.ROOT -> {
                        val alive = rootEngine.sendPing(_myVoiceEnabled.value)
                        if (!alive && !isRecoveringRoot.get()) {
                            engineScope.launch {
                                handleUnexpectedRootInjectorDrop("Heartbeat ping failed (root app_process exited)")
                            }
                        }
                        alive || isRecoveringRoot.get()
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
            userRequestedInjection.set(false)
            return resetInjection(force = true)
        }

        if (!accessGateCheck()) {
            userRequestedInjection.set(false)
            shutdown()
            return false
        }

        userRequestedInjection.set(true)
        rootRecoveryJob?.cancel()
        rootRecoveryJob = null
        isRecoveringRoot.set(false)

        val modePref = prefs.privilegeMode.value
        val isTempShizukuMode = modePref == PrivilegeModePreference.SHIZUKU

        if (isTempShizukuMode) {
            return enableShizukuIpcBackend()
        }
        return enableRootAudioPolicyBackend(modePref)
    }

    /**
     * Strictly isolated Shizuku IPC backend startup (`filesDir/shizuku_ipc/` file bridge, uid=2000).
     * Never shares pipes, recovery jobs, or status handling with Root AudioPolicy.
     */
    private fun enableShizukuIpcBackend(): Boolean {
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

            if (shizuku.isRunning && shizuku.isPermissionGranted) {
                val result = withContext(Dispatchers.IO) {
                    if (rootEngine.isRunning || rootRecordingCallback != null || rootModeChangedListener != null) {
                        DiagnosticLogger.info("AUDIO", "Stopping active Root engine before starting isolated Shizuku engine")
                        unregisterRootUplinkLockCallbacks()
                        rootEngine.stop()
                        rootEngine.resetStaleState()
                        stopLoopbackProcessOnly()
                    }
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
            logActiveRoutingSnapshot("shizuku_enable_complete")
            updateRouteState()
        }
        return true
    }

    /**
     * Strictly isolated Root AudioPolicy backend startup (`su` + `app_process` binary PCM pipe, uid=0).
     * Never probes, depends on, or shares state with Shizuku IPC bridging.
     */
    private fun enableRootAudioPolicyBackend(modePref: PrivilegeModePreference): Boolean {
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
                val caps = withContext(Dispatchers.IO) { rootChecker.probeAudioRoutingCapabilities() }
                val reason = "Root (su) / Binder unavailable (su=${caps.suBinaryPath ?: "none"}, SELinux=${caps.selinuxMode}, Binder=${if (caps.binderReady) "OK" else "FAIL"}, audioserver=${caps.audioServerPid ?: "none"}). Tap Retry."
                DiagnosticLogger.error("AUDIO", reason)
                _injectionStatus.value = InjectionStatus(
                    mode = InjectionMode.FAILED,
                    label = "Root Unavailable (Binder/su Error)",
                    diagnosticReason = reason
                )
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
                if (shizukuEngine.isRunning) {
                    DiagnosticLogger.info("SHIZUKU", "Stopping active Shizuku engine before starting isolated Root engine")
                    shizukuEngine.stop()
                    shizukuEngine.resetStaleState()
                }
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
                    withContext(Dispatchers.IO) {
                        val block = !_myVoiceEnabled.value
                        rootChecker.applyMicBlockState(blockMic = block)
                        lastAppliedMicBlock = block
                        lastMicMixApplyMs = System.currentTimeMillis()
                    }
                    try {
                        audioManager.isMicrophoneMute = false
                    } catch (_: Throwable) {
                    }
                    registerRootUplinkLockCallbacks()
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
                    val envNote = "su=${caps.suBinaryPath ?: suBinary}, SELinux=${caps.selinuxMode}, " +
                        "Binder=${if (caps.binderReady) "OK" else "FAIL"}, " +
                        "audioserver=${caps.audioServerPid ?: "none"}, " +
                        "AudioPolicy=${if (caps.audioPolicyServiceOk) "OK" else "FAIL"}, " +
                        "AudioFlinger=${if (caps.audioFlingerOk) "OK" else "FAIL"}"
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
                        DiagnosticLogger.warn("AUDIO", "Switched to ALSA Loopback Card ${caps.loopbackCardIndex} ($envNote)")
                    } else {
                        unregisterRootUplinkLockCallbacks()
                        restoreNormalAudioState()
                        setActiveEngine(speakerEngine)
                        speakerEngine.stop()
                        _injectionStatus.value = InjectionStatus(
                            mode = InjectionMode.FAILED,
                            label = "Root Injection Failed",
                            diagnosticReason = "Binder/HAL error: $failReason • $envNote"
                        )
                        DiagnosticLogger.error("AUDIO", "Root AudioPolicy failed with no silent SPEAKER fallback ($failReason • $envNote)")
                    }
                }
            }
            updateRouteState()
        }
        return true
    }

    /**
     * Re-attaches the user's desired elevated backend (Root AudioPolicy or Shizuku) if it was
     * detached during Recents swipe, process hiccup, or mode transition — keeping both backends
     * strictly isolated and never disturbing an already-healthy active session.
     */
    fun ensureActiveInjectionAttached(trigger: String): Boolean {
        if (!accessGateCheck()) return false
        val currentMode = _injectionStatus.value.mode
        val pref = prefs.privilegeMode.value

        // If Root or Shizuku is already healthy and running, just re-sync config & log snapshot.
        if (currentMode == InjectionMode.ACTIVE_AUDIOPOLICY && activeEngine.isRunning) {
            return true
        }
        if (currentMode == InjectionMode.STARTING || isRecoveringRoot.get()) {
            return true
        }

        val shouldAutoAttach = RootSessionRecoveryPolicy.shouldAutoAttachOnTrigger(
            userRequestedInjection = userRequestedInjection.get(),
            currentMode = currentMode,
            isEngineRunning = activeEngine.isRunning,
            isRecovering = isRecoveringRoot.get()
        )
        if (!shouldAutoAttach) return false

        DiagnosticLogger.info("AUDIO", "Re-attaching audio injection (trigger=$trigger, pref=$pref, prevMode=$currentMode)")
        return setInjectionEnabled(true)
    }

    /**
     * Cleanly resets injection state back to OFF (Speaker Mode) without stopping soundboard UI
     * or clearing session auth. Guards against accidental reset_injection -> SPEAKER cycles
     * while Root AudioPolicy is active and healthy unless [force] is explicitly true.
     */
    fun resetInjection(force: Boolean = false): Boolean {
        val currentMode = _injectionStatus.value.mode
        val isPlayingNow = _playingCardId.value != null
        val rootHealthy = activeEngine.backendType == AudioBackendType.ROOT &&
            activeEngine.isRunning &&
            runCatching { rootEngine.sendPing(_myVoiceEnabled.value) }.getOrDefault(false)
        if (!RootSessionRecoveryPolicy.shouldAllowResetInjection(currentMode, rootHealthy, force, isPlayingNow)) {
            DiagnosticLogger.info(
                "AUDIO",
                "Ignored reset_injection while active/playing (mode=$currentMode, playing=$isPlayingNow, rootHealthy=$rootHealthy)"
            )
            val desiredVoice = _myVoiceEnabled.value
            engineScope.launch(Dispatchers.IO) {
                routeConfigMutex.withLock {
                    activeEngine.updateMyVoice(desiredVoice)
                    if (activeEngine.backendType == AudioBackendType.ROOT && activeEngine.isRunning) {
                        activeEngine.resumeUplink(desiredVoice)
                    }
                    logActiveRoutingSnapshot("reset_injection_guarded")
                }
            }
            return true
        }

        if (force) {
            userRequestedInjection.set(false)
        }
        unregisterRootUplinkLockCallbacks()
        injectionGeneration.incrementAndGet()
        rootRecoveryJob?.cancel()
        rootRecoveryJob = null
        isRecoveringRoot.set(false)
        val prevBackend = activeEngine.backendType
        setActiveEngine(speakerEngine)
        _injectionStatus.value = InjectionStatus(
            mode = InjectionMode.OFF,
            label = "Injection OFF (Speaker Mode)",
            diagnosticReason = null
        )
        logActiveRoutingSnapshot("reset_injection")
        updateRouteState()
        engineScope.launch(Dispatchers.IO) {
            when (prevBackend) {
                AudioBackendType.ROOT -> {
                    lastAppliedMicBlock = null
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
        DiagnosticLogger.info(
            "AUDIO",
            "Injection toggled by user (prevMode=$currentMode, target=${if (shouldEnable) "ON" else "OFF"}, backend=${activeEngine.backendType})"
        )
        return setInjectionEnabled(shouldEnable)
    }

    val callMonitorMode: StateFlow<CallMonitorMode> = prefs.callMonitorMode

    /**
     * Independent soundboard volume slider: applies perceptual quadratic curve without
     * altering My Voice or Injection state.
     */
    fun updateVolume(volume: Float) {
        prefs.setVolume(volume)
        val gain = steadyVolumeScalar()
        val monitorMult = currentMonitorGainMultiplier()
        val localGain = (gain * monitorMult).coerceIn(0f, 1f)
        try {
            activeTrack?.setVolume(localGain)
        } catch (_: Throwable) {
        }
        try {
            activePlayer?.setVolume(localGain, localGain)
        } catch (_: Throwable) {
        }
    }

    fun setNormalizeVolume(enabled: Boolean) {
        prefs.setNormalizeVolume(enabled)
    }

    fun setCallMonitorMode(mode: CallMonitorMode) {
        prefs.setCallMonitorMode(mode)
        val localGain = (steadyVolumeScalar() * currentMonitorGainMultiplier()).coerceIn(0f, 1f)
        try {
            activeTrack?.setVolume(localGain)
        } catch (_: Throwable) {
        }
    }

    fun cycleCallMonitorMode(): CallMonitorMode {
        val next = prefs.cycleCallMonitorMode()
        val localGain = (steadyVolumeScalar() * currentMonitorGainMultiplier()).coerceIn(0f, 1f)
        try {
            activeTrack?.setVolume(localGain)
        } catch (_: Throwable) {
        }
        return next
    }

    fun setMuteMonitorInCall(enabled: Boolean) {
        setCallMonitorMode(if (enabled) CallMonitorMode.MUTE else CallMonitorMode.LOW)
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
        val seq = routeConfigSeq.incrementAndGet()
        _myVoiceEnabled.value = enabled
        updateRouteState()
        // Serialize Config/Route IPC strictly in causal order so rapid my_voice_on/off toggles
        // never race, reorder commands, starve the mic ring buffer, or disturb active clip playback.
        engineScope.launch(Dispatchers.IO) {
            routeConfigMutex.withLock {
                if (seq < routeConfigSeq.get()) return@withLock
                val desired = _myVoiceEnabled.value
                activeEngine.updateMyVoice(desired)
                if (desired && activeEngine.backendType == AudioBackendType.ROOT && activeEngine.isRunning) {
                    rootChecker.applyMicBlockState(blockMic = false)
                    lastAppliedMicBlock = false
                    lastMicMixApplyMs = System.currentTimeMillis()
                }
                if (!desired && activeEngine.backendType == AudioBackendType.ROOT && activeEngine.isRunning) {
                    rootChecker.applyMicBlockState(blockMic = true)
                    lastAppliedMicBlock = true
                    lastMicMixApplyMs = System.currentTimeMillis()
                    // Allow immediate AudioRecord.stop()+release() on Root side to settle before snapshot verification.
                    delay(65L)
                }
                if (_injectionStatus.value.mode == InjectionMode.ACTIVE_ALSA_LOOPBACK && rootChecker.isRootGranted) {
                    rootChecker.applyAlsaUplinkState(
                        injecting = _playingCardId.value != null,
                        keepLiveMicOn = desired
                    )
                }
                logActiveRoutingSnapshot("my_voice_${if (desired) "on" else "off"}")
            }
        }
        return true
    }

    fun toggleMyVoice(): Boolean {
        return setMyVoiceEnabled(!_myVoiceEnabled.value)
    }

    fun stopInjectionSafelyForPrivilegeLoss() {
        val mode = _injectionStatus.value.mode
        if (mode == InjectionMode.OFF) return
        userRequestedInjection.set(false)
        unregisterRootUplinkLockCallbacks()
        injectionGeneration.incrementAndGet()
        rootRecoveryJob?.cancel()
        rootRecoveryJob = null
        isRecoveringRoot.set(false)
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
                        finishPlaybackCleanup(gen, naturalCompletion = false)
                    }
                } else {
                    finishPlaybackCleanup(gen, naturalCompletion = true)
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
                            startMediaPlayerFallback(syntheticCard, file, gen, onCompleted)
                        }.getOrDefault(false)
                        if (!mpStarted) {
                            onError?.invoke("Unable to play synthesized TTS audio.")
                            finishPlaybackCleanup(gen, naturalCompletion = false)
                            onCompleted?.invoke()
                        }
                    } else {
                        finishPlaybackCleanup(gen, naturalCompletion = true)
                        onCompleted?.invoke()
                    }
                }
            } catch (t: Throwable) {
                onError?.invoke("Audio engine guard caught error: ${t.message ?: t.javaClass.simpleName}")
                finishPlaybackCleanup(gen, naturalCompletion = false)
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

        if (card.id == TTS_CARD_ID) {
            val bufferedOk = playBufferedTtsUtterance(
                file = file,
                caps = caps,
                clipLinearGain = clipLinearGain,
                generation = generation,
                cancelled = cancelled
            )
            if (bufferedOk || cancelled.get() || playbackGeneration.get() != generation) {
                return bufferedOk
            }
        }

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

        var shizukuClipTemp: File? = null
        if (activeEngine.backendType == AudioBackendType.SHIZUKU &&
            activeEngine.isRunning &&
            !cancelled.get()
        ) {
            val rendered = File(appContext.cacheDir, "jrs_shizuku_clip_${System.currentTimeMillis()}.wav")
            val decodedForShizuku = PcmAudioDecoder.decodeAllPcm(file) {
                cancelled.get() || playbackGeneration.get() != generation
            }
            val wavReady = if (decodedForShizuku != null) {
                val gained = decodedForShizuku.samples
                val shizukuNorm = PcmLoudnessNormalizer.analyzeNormalizedGain(
                    samples = gained,
                    sampleCount = gained.size,
                    sampleRate = decodedForShizuku.sampleRate,
                    channels = decodedForShizuku.channelCount,
                    userGainDb = card.normalizedGainDb,
                    normalizeEnabled = prefs.normalizeVolume.value
                )
                val shizukuGain = (shizukuNorm.linearGain * steadyVolumeScalar()).coerceIn(0f, 3.0f)
                PcmLimiterMath.applySteadyGainAndLimit(gained, gained.size, shizukuGain)
                val targetRate = AudioCapturePresetPolicy.normalizeInjectionSampleRate(
                    isElevatedActive = true,
                    engineSampleRate = activeEngine.activeSampleRate
                )
                val resampled = PcmResampler.toMonoAndResample(
                    samples = gained,
                    sampleCount = gained.size,
                    srcRate = decodedForShizuku.sampleRate,
                    srcChannels = decodedForShizuku.channelCount,
                    dstRate = targetRate
                )
                ClipPcmFormatter.applySoftEdges(resampled, resampled.size, targetRate, 1)
                val padded = ClipPcmFormatter.padLeadAndTail(
                    samples = resampled,
                    sampleCount = resampled.size,
                    sampleRate = targetRate,
                    channels = 1
                )
                PcmAudioDecoder.writeFullPcmShortsToWav(rendered, padded, padded.size, targetRate, 1)
            } else {
                val fallbackGain = (clipLinearGain * steadyVolumeScalar()).coerceIn(0f, 3.0f)
                PcmAudioDecoder.renderNormalizedWav(file, rendered, fallbackGain) {
                    cancelled.get() || playbackGeneration.get() != generation
                }
            }
            if (wavReady && !cancelled.get() && playbackGeneration.get() == generation) {
                shizukuClipTemp = rendered
                val queued = activeEngine.playClipFile(rendered, _myVoiceEnabled.value)
                DiagnosticLogger.info("SHIZUKU", "Shizuku clip dispatch queued=$queued myVoice=${_myVoiceEnabled.value} bytes=${rendered.length()}")
            } else {
                runCatching { rendered.delete() }
            }
        }

        val isCancelledNow: () -> Boolean = { cancelled.get() || playbackGeneration.get() != generation }

        awaitElevatedEngineReadyIfExpected("clip_start", isCancelledNow)

        val backendType = activeEngine.backendType
        val isRootActiveOrRecovering = backendType == AudioBackendType.ROOT &&
            (activeEngine.isRunning || isRecoveringRoot.get())
        val isElevatedActive = isRootActiveOrRecovering || (backendType == AudioBackendType.SHIZUKU && activeEngine.isRunning)
        val targetRate = AudioCapturePresetPolicy.normalizeInjectionSampleRate(
            isElevatedActive = isElevatedActive,
            engineSampleRate = activeEngine.activeSampleRate
        )

        // Clear any leftover ring buffer and stale BUF telemetry from a previous clip before starting the new stream.
        if (isRootActiveOrRecovering && activeEngine.isRunning && !isCancelledNow()) {
            activeEngine.stopClip(_myVoiceEnabled.value)
        }

        // Immediately assert uplink lock and run capture-session attachment watcher asynchronously
        // so outgoing SFX/music starts instantaneously without blocking decode on sources=[none].
        if (isElevatedActive && !isCancelledNow()) {
            ensureUplinkBoundAtStreamStart("clip_start", generation, isCancelledNow)
        }
        logActiveRoutingSnapshot("clip_start")

        var totalDurMs = card.durationMs.coerceAtLeast(1L)
        val playbackStartMs = System.currentTimeMillis()
        var ringRef: ReservedPcmRingBuffer? = null
        var monitorRingRef: ReservedPcmRingBuffer? = null
        var predecodedMonitorRef: ShortArray? = null
        var resolvedRate = if (targetRate > 0) targetRate else 48000
        var resolvedChannels = if (targetRate > 0) 1 else 1
        var formatError = false
        var decodeSucceeded = false
        val formatReadyLatch = java.util.concurrent.CountDownLatch(1)

        val initialAudioMode = runCatching { audioManager.mode }.getOrDefault(AudioManager.MODE_NORMAL)
        val initialHasHeadset = isExternalHeadsetConnected()
        val initialMonitorMode = prefs.callMonitorMode.value
        val initialMonitorGainMult = OutputDeviceRoutingPolicy.resolveCallMonitorGain(
            audioMode = initialAudioMode,
            isElevatedInjectionActive = isElevatedActive,
            mode = initialMonitorMode,
            hasExternalHeadset = initialHasHeadset
        )
        val muteLocalMonitor = initialMonitorGainMult <= 0.001f
        val wantIndependentMonitor = isElevatedActive && !muteLocalMonitor

        val expectedPreDecode = card.durationMs in 1L..18_000L && file.length() in 1L..1_500_000L
        val actualStreamPath = java.util.concurrent.atomic.AtomicReference(
            if (expectedPreDecode) "predecoded" else "streaming"
        )

        // Producer thread decodes, limits, continuously resamples (zero phase jumps),
        // shapes soft edges + tail silence, and fills the reserved 8s PCM ring buffer.
        val producerThread = Thread {
            try {
                runCatching { AndroidProcess.setThreadPriority(AndroidProcess.THREAD_PRIORITY_MORE_FAVORABLE) }

                // Only pre-buffer short clips (<= 18s and <= 1.5MB) in memory so longer songs and
                // heavy MP3/M4A/MP4 files start streaming within ~20ms and never time out formatReadyLatch.
                val preDecoded = if (expectedPreDecode) {
                    PcmAudioDecoder.decodeAllPcm(
                        file = file,
                        maxSamples = ClipPcmFormatter.MAX_PREBUFFER_CLIP_SAMPLES,
                        isCancelled = isCancelledNow
                    )
                } else {
                    null
                }
                if (preDecoded != null && !isCancelledNow()) {
                    val srcRate = preDecoded.sampleRate.coerceIn(8000, 192000)
                    val outRate = if (targetRate > 0) targetRate else preDecoded.sampleRate.coerceIn(8000, 48000)
                    val outCh = if (targetRate > 0) 1 else preDecoded.channelCount.coerceIn(1, 2)
                    val loudness = PcmLoudnessNormalizer.analyzeNormalizedGain(
                        samples = preDecoded.samples,
                        sampleCount = preDecoded.samples.size,
                        sampleRate = srcRate,
                        channels = preDecoded.channelCount,
                        userGainDb = card.normalizedGainDb,
                        normalizeEnabled = prefs.normalizeVolume.value
                    )
                    DiagnosticLogger.info(
                        "AUDIO",
                        String.format(
                            java.util.Locale.US,
                            "ClipNormalized title=%s inRmsDb=%.1f inPeakDb=%.1f gainDb=%.1f",
                            card.title.take(24),
                            loudness.inputRmsDbfs,
                            loudness.inputPeakDbfs,
                            loudness.appliedGainDb
                        )
                    )
                    PcmLimiterMath.applySteadyGainAndLimit(
                        samples = preDecoded.samples,
                        sampleCount = preDecoded.samples.size,
                        linearGain = loudness.linearGain,
                        threshold = 0.85f
                    )
                    val matched = if (targetRate > 0 || srcRate != outRate) {
                        PcmResampler.toMonoAndResample(
                            samples = preDecoded.samples,
                            sampleCount = preDecoded.samples.size,
                            srcRate = srcRate,
                            srcChannels = preDecoded.channelCount,
                            dstRate = outRate
                        )
                    } else {
                        preDecoded.samples
                    }
                    if (matched.isNotEmpty() && !isCancelledNow()) {
                        ClipPcmFormatter.applySoftEdges(matched, matched.size, outRate, outCh)
                        val padded = ClipPcmFormatter.padLeadAndTail(
                            samples = matched,
                            sampleCount = matched.size,
                            sampleRate = outRate,
                            channels = outCh
                        )
                        val capSamples = ClipPcmFormatter.durationSamples(
                            outRate,
                            outCh,
                            ClipPcmFormatter.RING_BUFFER_DURATION_MS
                        )
                        val ring = ReservedPcmRingBuffer(capSamples, outCh)
                        resolvedRate = outRate
                        resolvedChannels = outCh
                        totalDurMs = maxOf(
                            totalDurMs,
                            ((padded.size / outCh) * 1000L) / outRate.coerceAtLeast(1)
                        )
                        if (wantIndependentMonitor) {
                            predecodedMonitorRef = padded
                        }
                        ringRef = ring
                        formatReadyLatch.countDown()

                        // Push pre-buffered clip into reserved ring buffer with smooth backpressure.
                        ring.write(
                            src = padded,
                            offset = 0,
                            sampleCount = padded.size,
                            blockUntilSpaceMs = 15_000L,
                            isCancelled = isCancelledNow
                        )
                        ring.markEndOfStream()
                        decodeSucceeded = true
                        return@Thread
                    }
                }

                if (isCancelledNow()) {
                    formatError = true
                    formatReadyLatch.countDown()
                    return@Thread
                }

                // Streaming path for long music tracks (>18s): continuous-phase resampler + 8s ring buffer.
                actualStreamPath.set("streaming")
                var streamResampler: StreamingLinearResampler? = null
                var streamNormalizer: StreamingLoudnessNormalizer? = null
                var streamRing: ReservedPcmRingBuffer? = null
                var streamMonitorRing: ReservedPcmRingBuffer? = null
                var outRate = 48000
                var outCh = 1
                var fadeInFramePos = 0

                val streamingGainDb = if (prefs.normalizeVolume.value) {
                    val rawDb = if (kotlin.math.abs(card.normalizedGainDb) < 0.05f) {
                        PcmLoudnessNormalizer.analyzeStreamingTrackGain(
                            file = file,
                            normalizeEnabled = true,
                            fallbackGainDb = 0f,
                            isCancelled = isCancelledNow
                        )
                    } else {
                        card.normalizedGainDb
                    }
                    rawDb.coerceIn(PcmLoudnessNormalizer.MIN_NORM_GAIN_DB, 6.0f)
                } else {
                    0f
                }

                val decodedInfo = PcmAudioDecoder.streamDecodedPcm(
                    file = file,
                    isCancelled = isCancelledNow,
                    onFormatReady = { sr, ch, probedDurMs ->
                        val safeSr = sr.coerceIn(8000, 192000)
                        val safeCh = ch.coerceIn(1, 2)
                        outRate = if (targetRate > 0) targetRate else safeSr.coerceIn(8000, 48000)
                        outCh = if (targetRate > 0) 1 else safeCh
                        if (probedDurMs > 0L) totalDurMs = probedDurMs
                        if (targetRate > 0 || safeSr != outRate) {
                            streamResampler = StreamingLinearResampler(safeSr, safeCh, outRate)
                        }
                        streamNormalizer = StreamingLoudnessNormalizer(
                            sampleRate = safeSr,
                            channels = safeCh,
                            userGainDb = streamingGainDb,
                            normalizeEnabled = prefs.normalizeVolume.value,
                            softKneeThreshold = 0.85f
                        )
                        val capSamples = ClipPcmFormatter.durationSamples(
                            outRate,
                            outCh,
                            ClipPcmFormatter.RING_BUFFER_DURATION_MS
                        )
                        val ring = ReservedPcmRingBuffer(capSamples, outCh)
                        val mRing = if (wantIndependentMonitor) {
                            val monCapSamples = ClipPcmFormatter.durationSamples(
                                outRate,
                                outCh,
                                ClipPcmFormatter.MONITOR_RING_BUFFER_DURATION_MS
                            )
                            ReservedPcmRingBuffer(monCapSamples, outCh)
                        } else {
                            null
                        }
                        resolvedRate = outRate
                        resolvedChannels = outCh
                        streamRing = ring
                        streamMonitorRing = mRing
                        ringRef = ring
                        monitorRingRef = mRing
                        formatReadyLatch.countDown()

                        // Prepend brief lead-in silence so uplink gates open cleanly on the first beat.
                        val leadSamples = ClipPcmFormatter.durationSamples(
                            outRate,
                            outCh,
                            ClipPcmFormatter.CLIP_LEAD_IN_MS
                        )
                        if (leadSamples > 0) {
                            val leadBuf = ShortArray(leadSamples)
                            mRing?.write(leadBuf, 0, leadSamples, 0L, isCancelledNow)
                            ring.write(leadBuf, 0, leadSamples, 500L, isCancelledNow)
                        }
                    },
                    onPcmChunk = { samples, count, _ ->
                        val ring = streamRing ?: return@streamDecodedPcm
                        if (isCancelledNow()) return@streamDecodedPcm
                        val normalizer = streamNormalizer
                        if (normalizer != null) {
                            normalizer.applyChunk(samples, count)
                        } else {
                            PcmLimiterMath.applySteadyGainAndLimit(
                                samples = samples,
                                sampleCount = count,
                                linearGain = clipLinearGain,
                                threshold = 0.85f
                            )
                        }
                        val prepared = streamResampler?.processChunk(samples, count)
                            ?: if (count == samples.size) samples else samples.copyOf(count)
                        if (prepared.isNotEmpty()) {
                            fadeInFramePos = ClipPcmFormatter.applyFadeInOnly(
                                samples = prepared,
                                sampleCount = prepared.size,
                                sampleRate = outRate,
                                channels = outCh,
                                startOffsetFrames = fadeInFramePos
                            )
                            // Feed independent local speaker monitor ring first (non-blocking) so Root BUF pacing
                            // and su pipe backpressure can never starve, stall, or stutter local speaker playback.
                            streamMonitorRing?.write(
                                src = prepared,
                                offset = 0,
                                sampleCount = prepared.size,
                                blockUntilSpaceMs = 0L,
                                isCancelled = isCancelledNow
                            )
                            ring.write(
                                src = prepared,
                                offset = 0,
                                sampleCount = prepared.size,
                                blockUntilSpaceMs = 2000L,
                                isCancelled = isCancelledNow
                            )
                        }
                    }
                )

                val activeRing = streamRing
                val activeMonitorRing = streamMonitorRing
                if (activeRing != null && decodedInfo != null && decodedInfo.totalFrames > 0L) {
                    if (!isCancelledNow()) {
                        val tailSamples = ClipPcmFormatter.durationSamples(
                            outRate,
                            outCh,
                            ClipPcmFormatter.CLIP_TAIL_PADDING_MS
                        )
                        if (tailSamples > 0) {
                            val tailBuf = ShortArray(tailSamples)
                            activeMonitorRing?.write(tailBuf, 0, tailSamples, 0L, isCancelledNow)
                            activeRing.write(tailBuf, 0, tailSamples, 1500L, isCancelledNow)
                        }
                    }
                    activeMonitorRing?.markEndOfStream()
                    activeRing.markEndOfStream()
                    decodeSucceeded = true
                } else {
                    formatError = true
                    activeMonitorRing?.markEndOfStream()
                    activeRing?.markEndOfStream()
                }
            } catch (_: Throwable) {
                formatError = true
                monitorRingRef?.markEndOfStream()
                ringRef?.markEndOfStream()
            } finally {
                formatReadyLatch.countDown()
            }
        }.apply {
            name = "JrsClipDecodeProducer"
            isDaemon = true
            start()
        }

        // Wait for format probe & reserved ring buffer allocation (generous guard for slow OEM codecs under game load).
        val latchReady = try {
            formatReadyLatch.await(6000L, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            ringRef?.wakeAll()
            return false
        }

        val ring = ringRef
        if (!latchReady || formatError || ring == null || isCancelledNow()) {
            if (!isCancelledNow()) {
                DiagnosticLogger.warn(
                    "AUDIO",
                    "Clip decode failed title=${card.title.take(24)} fmt=${card.format} dur=${card.durationMs}ms " +
                        "bytes=${file.length()} latchReady=$latchReady formatError=$formatError ringNull=${ring == null}"
                )
            }
            ring?.wakeAll()
            runCatching { producerThread.join(250L) }
            if (shizukuClipTemp != null) {
                runCatching { shizukuClipTemp.delete() }
            }
            return false
        }

        // Wait for pre-buffer cushion (840ms for streaming songs, 160ms for short clips) before starting sink.
        val prebufferMs = if (expectedPreDecode) {
            ClipPcmFormatter.PREBUFFER_DURATION_MS
        } else {
            ClipPcmFormatter.STREAM_PREBUFFER_DURATION_MS
        }
        val prebufferWaitTimeoutMs = if (expectedPreDecode) 450L else 1800L
        val prebufferSamples = ClipPcmFormatter.durationSamples(
            resolvedRate,
            resolvedChannels,
            prebufferMs
        )
        val prefillPrimeSamples = if (expectedPreDecode) {
            prebufferSamples
        } else {
            minOf(
                prebufferSamples,
                ClipPcmFormatter.durationSamples(
                    resolvedRate,
                    resolvedChannels,
                    RootUplinkFlowPolicy.STREAM_INITIAL_PRIME_MS
                )
            )
        }
        ring.waitForPrebufferOrEos(prebufferSamples, timeoutMs = prebufferWaitTimeoutMs, isCancelled = isCancelledNow)
        if (isCancelledNow()) {
            ring.wakeAll()
            runCatching { producerThread.join(250L) }
            if (shizukuClipTemp != null) {
                runCatching { shizukuClipTemp.delete() }
            }
            return false
        }

        val monitorChannels = 2
        val monitorChConfig = AudioFormat.CHANNEL_OUT_STEREO
        val minBuf = AudioTrack.getMinBufferSize(
            resolvedRate,
            monitorChConfig,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)
        val frameSamples = ClipPcmFormatter.frameSamples(resolvedRate, resolvedChannels, ClipPcmFormatter.FRAME_DURATION_MS)
        val frameMs = ClipPcmFormatter.FRAME_DURATION_MS.toLong()
        val framesPerChunk = (frameSamples / resolvedChannels.coerceAtLeast(1)).coerceAtLeast(160)
        val prebufferFrames = (prebufferSamples / resolvedChannels.coerceAtLeast(1)).coerceAtLeast(framesPerChunk)
        val trackBufBytes = OutputDeviceRoutingPolicy.monitorBufferBytes(
            minBufferBytes = minBuf,
            prebufferFrames = prebufferFrames,
            frameCount = framesPerChunk,
            monitorChannels = monitorChannels
        )
        val preferredSpeaker = findPreferredSpeakerIfNoHeadset()
        val currentAudioMode = initialAudioMode
        val hasExternalHeadset = initialHasHeadset

        // When Call Monitor is MUTE during a live phone speaker call with elevated injection,
        // skip local speaker playback so AEC has zero echo reference to cancel the song/clip.
        // Wired/Bluetooth headsets, LOW/FULL modes, and outside-call voice notes play cleanly.
        val track: AudioTrack? = if (muteLocalMonitor) {
            null
        } else runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(resolvedRate)
                        .setChannelMask(monitorChConfig)
                        .build()
                )
                .setBufferSizeInBytes(trackBufBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
                .also { newTrack ->
                    if (preferredSpeaker != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        runCatching { newTrack.setPreferredDevice(preferredSpeaker) }
                    }
                    newTrack.setVolume((steadyVolumeScalar() * initialMonitorGainMult).coerceIn(0f, 1f))
                    newTrack.play()
                    activeTrack = newTrack
                }
        }.getOrNull()

        // Isolated audio-priority mixer pump: reads exact 20ms frames from the reserved ring buffer,
        // applies UnderrunGuardrail fade recovery, and feeds Root uplink without blocking on UI or My Voice.
        var totalWrittenFrames = 0L
        var totalConsumedSamples = 0L
        var totalPumpedSamples = 0L
        val expectedTotalSamples = ((totalDurMs * resolvedRate.toLong() * resolvedChannels.toLong()) / 1000L)
            .coerceAtLeast(frameSamples.toLong())

        val mixerFrame = ShortArray(frameSamples)
        val monitorStereoFrame = if (OutputDeviceRoutingPolicy.shouldUseStereoMonitor(resolvedChannels)) {
            ShortArray(framesPerChunk * monitorChannels)
        } else {
            null
        }
        val guardrail = UnderrunGuardrail(sampleRate = resolvedRate, channels = resolvedChannels)
        var dryAfterEos = false
        var lastTrackVol = (steadyVolumeScalar() * initialMonitorGainMult).coerceIn(0f, 1f)
        var lastLoopNs = 0L
        var maxLoopGapMs = 0L
        val cachedAudioMode = java.util.concurrent.atomic.AtomicInteger(currentAudioMode)
        val cachedHasHeadset = AtomicBoolean(hasExternalHeadset)

        val writeMonitorFrameBlocking: (AudioTrack, ShortArray, Int, Int, () -> Boolean) -> Int = { t, frame, offset, count, cancelCheck ->
            val audioModeNow = cachedAudioMode.get()
            val elevatedNow = (activeEngine.backendType == AudioBackendType.ROOT ||
                activeEngine.backendType == AudioBackendType.SHIZUKU) && activeEngine.isRunning
            val liveMonitorMult = OutputDeviceRoutingPolicy.resolveCallMonitorGain(
                audioMode = audioModeNow,
                isElevatedInjectionActive = elevatedNow,
                mode = prefs.callMonitorMode.value,
                hasExternalHeadset = cachedHasHeadset.get()
            )
            val targetTrackVol = (steadyVolumeScalar() * liveMonitorMult).coerceIn(0f, 1f)
            if (kotlin.math.abs(targetTrackVol - lastTrackVol) > 0.002f) {
                t.setVolume(targetTrackVol)
                lastTrackVol = targetTrackVol
            }
            val outBuf: ShortArray
            val outOff: Int
            val outSamples: Int
            if (monitorStereoFrame != null) {
                val copyFrames = minOf(count, monitorStereoFrame.size / 2)
                var d = 0
                for (i in 0 until copyFrames) {
                    val s = frame[offset + i]
                    monitorStereoFrame[d++] = s
                    monitorStereoFrame[d++] = s
                }
                outBuf = monitorStereoFrame
                outOff = 0
                outSamples = d
            } else {
                outBuf = frame
                outOff = offset
                outSamples = count
            }
            val written = writeAllBlocking(t, outBuf, outOff, outSamples, cancelCheck)
            written / monitorChannels
        }

        // Completely decouple local speaker AudioTrack playback from mixerThread, su pipe I/O,
        // and Root BUF: flow-control pacing:
        // - Predecoded clips (<=18s): play the immutable PCM array directly with WRITE_BLOCKING.
        // - Streaming songs (>18s): drain a dedicated 10s monitorRing fed directly by producerThread.
        val independentPredecoded = predecodedMonitorRef
        val independentMonitorRing = monitorRingRef
        val monitorWrittenFrames = java.util.concurrent.atomic.AtomicLong(0L)
        val monitorGuardrail = UnderrunGuardrail(sampleRate = resolvedRate, channels = resolvedChannels)
        val hasIndependentMonitor = track != null && wantIndependentMonitor &&
            (independentPredecoded != null || independentMonitorRing != null)

        val monitorThread: Thread? = if (hasIndependentMonitor && track != null) {
            Thread {
                runCatching { AndroidProcess.setThreadPriority(AndroidProcess.THREAD_PRIORITY_AUDIO) }
                try {
                    if (independentPredecoded != null) {
                        var off = 0
                        while (off < independentPredecoded.size && !isCancelledNow()) {
                            val take = minOf(frameSamples, independentPredecoded.size - off)
                            val writtenFrames = writeMonitorFrameBlocking(
                                track,
                                independentPredecoded,
                                off,
                                take,
                                isCancelledNow
                            )
                            if (writtenFrames <= 0) break
                            monitorWrittenFrames.addAndGet(writtenFrames.toLong())
                            off += take
                        }
                    } else if (independentMonitorRing != null) {
                        val monFrame = ShortArray(frameSamples)
                        val monPrebuffer = minOf(independentMonitorRing.capacitySamples, prebufferSamples)
                        independentMonitorRing.waitForPrebufferOrEos(
                            targetSamples = monPrebuffer,
                            timeoutMs = 1500L,
                            isCancelled = isCancelledNow
                        )
                        while (!isCancelledNow()) {
                            val read = independentMonitorRing.readInto(monFrame, 0, frameSamples)
                            val isMonEos = independentMonitorRing.isEndOfStream
                            val samplesToWrite: Int
                            if (read == frameSamples) {
                                monitorGuardrail.onValidSamples(monFrame, read)
                                samplesToWrite = read
                            } else if (read > 0) {
                                if (isMonEos) {
                                    monitorGuardrail.onValidSamples(monFrame, read)
                                    samplesToWrite = read
                                } else {
                                    monitorGuardrail.fillUnderrunFade(monFrame, read, frameSamples, countAsUnderrun = true)
                                    samplesToWrite = frameSamples
                                }
                            } else if (isMonEos && independentMonitorRing.availableSamples == 0) {
                                break
                            } else {
                                // Brief decoder stall: smooth fade instead of hard silence gap.
                                monitorGuardrail.fillUnderrunFade(monFrame, 0, frameSamples, countAsUnderrun = true)
                                samplesToWrite = frameSamples
                            }
                            val writtenFrames = writeMonitorFrameBlocking(
                                track,
                                monFrame,
                                0,
                                samplesToWrite,
                                isCancelledNow
                            )
                            if (writtenFrames <= 0) break
                            monitorWrittenFrames.addAndGet(writtenFrames.toLong())
                        }
                    }
                } catch (_: Throwable) {
                }
            }.apply {
                name = "JrsLocalMonitorWriter"
                isDaemon = true
                start()
            }
        } else {
            null
        }

        val mixerThread = Thread {
            runCatching { AndroidProcess.setThreadPriority(AndroidProcess.THREAD_PRIORITY_AUDIO) }
            withAudioStreamActive {
                try {
                    var nextFrameDeadlineNs = System.nanoTime()
                while (!isCancelledNow()) {
                    val nowLoopNs = System.nanoTime()
                    if (lastLoopNs > 0L) {
                        val gapMs = (nowLoopNs - lastLoopNs) / 1_000_000L
                        if (gapMs > maxLoopGapMs) maxLoopGapMs = gapMs
                    }
                    lastLoopNs = nowLoopNs
                    val read = ring.readInto(mixerFrame, 0, frameSamples)
                    val isEos = ring.isEndOfStream
                    val hasSamplesToSend: Boolean

                    if (read == frameSamples) {
                        guardrail.onValidSamples(mixerFrame, read)
                        totalConsumedSamples += read
                        totalPumpedSamples += frameSamples
                        hasSamplesToSend = true
                    } else if (read > 0) {
                        guardrail.fillUnderrunFade(
                            dst = mixerFrame,
                            validSamples = read,
                            totalSamples = frameSamples,
                            countAsUnderrun = !isEos
                        )
                        totalConsumedSamples += read
                        totalPumpedSamples += frameSamples
                        hasSamplesToSend = true
                        if (isEos && ring.availableSamples == 0) dryAfterEos = true
                    } else if (isEos && ring.availableSamples == 0) {
                        guardrail.fillUnderrunFade(
                            dst = mixerFrame,
                            validSamples = 0,
                            totalSamples = frameSamples,
                            countAsUnderrun = false
                        )
                        val hasTailEnergy = mixerFrame.any { it != 0.toShort() }
                        if (!hasTailEnergy) {
                            dryAfterEos = true
                            break
                        }
                        totalPumpedSamples += frameSamples
                        hasSamplesToSend = true
                    } else {
                        // Brief underrun mid-clip/music: smooth 32ms decay instead of hard frame drop.
                        guardrail.fillUnderrunFade(
                            dst = mixerFrame,
                            validSamples = 0,
                            totalSamples = frameSamples,
                            countAsUnderrun = true
                        )
                        totalPumpedSamples += frameSamples
                        hasSamplesToSend = true
                    }

                    val uplinkVolScalar = OutputDeviceRoutingPolicy.resolveUplinkVolumeScalar(prefs.volume.value)
                    val elevatedUplinkActive = (activeEngine.backendType == AudioBackendType.ROOT ||
                        activeEngine.backendType == AudioBackendType.SHIZUKU) && activeEngine.isRunning
                    val audioModeNow = cachedAudioMode.get()
                    val uplinkGain = uplinkVolScalar * OutputDeviceRoutingPolicy.voipUplinkHeadroomScalar(
                        audioMode = audioModeNow,
                        isElevatedActive = elevatedUplinkActive
                    )
                    if (hasSamplesToSend) {
                        sendFrameToActiveUplink(
                            frame = mixerFrame,
                            sampleCount = frameSamples,
                            srcSampleRate = resolvedRate,
                            srcChannels = resolvedChannels,
                            myVoiceEnabled = _myVoiceEnabled.value,
                            volumeGain = uplinkGain
                        )

                        if (track != null && !hasIndependentMonitor) {
                            try {
                                val framesWritten = writeMonitorFrameBlocking(
                                    track,
                                    mixerFrame,
                                    0,
                                    frameSamples,
                                    isCancelledNow
                                )
                                totalWrittenFrames += framesWritten
                            } catch (_: Throwable) {
                            }
                        }
                    }

                    if (playbackGeneration.get() == generation && expectedTotalSamples > 0L) {
                        _playbackProgress.value = (totalConsumedSamples.toFloat() / expectedTotalSamples.toFloat())
                            .coerceIn(0f, 1f)
                    }

                        // Prime elevated uplink with initial 260ms cushion (leaving ~580ms in host ring),
                        // then lock pacing via synchronized Root buffer telemetry. Never zero-sleep on underruns.
                        if (elevatedUplinkActive || track == null) {
                            if (read == frameSamples && totalPumpedSamples <= prefillPrimeSamples.toLong()) {
                                nextFrameDeadlineNs = System.nanoTime()
                            } else {
                                var targetSleepMs = frameMs
                                if (read == frameSamples &&
                                    activeEngine.backendType == AudioBackendType.ROOT &&
                                    activeEngine.isRunning
                                ) {
                                    val nowWallMs = System.currentTimeMillis()
                                    val remoteSnap = injectorClient.snapshotRemoteBuffer()
                                    val reportMs = remoteSnap.lastReportMs
                                    val hasFreshReport = reportMs > 0L &&
                                        (nowWallMs - reportMs) <= RootUplinkFlowPolicy.REPORT_STALE_TIMEOUT_MS
                                    if (hasFreshReport) {
                                        val effectiveRemoteMs = RootUplinkFlowPolicy.effectiveRemoteBufferMs(
                                            reportedBufferSamples = remoteSnap.reportedSamples,
                                            samplesSentSinceReport = remoteSnap.samplesSentSinceReport,
                                            sampleRate = injectorClient.activeSampleRate,
                                            elapsedSinceReportMs = nowWallMs - reportMs
                                        )
                                        val targetCushionMs = if (actualStreamPath.get() == "streaming") {
                                            RootUplinkFlowPolicy.TARGET_CUSHION_STREAM_MS
                                        } else {
                                            RootUplinkFlowPolicy.TARGET_CUSHION_CLIP_MS
                                        }
                                        targetSleepMs = RootUplinkFlowPolicy.computeFrameSleepMs(
                                            frameMs = frameMs,
                                            targetCushionMs = targetCushionMs,
                                            hasFreshReport = true,
                                            effectiveRemoteMs = effectiveRemoteMs
                                        )
                                    }
                                }
                                if (targetSleepMs <= 0L) {
                                    nextFrameDeadlineNs = System.nanoTime()
                                } else {
                                    nextFrameDeadlineNs += targetSleepMs * 1_000_000L
                                    val sleepNs = nextFrameDeadlineNs - System.nanoTime()
                                    if (sleepNs > 1_000_000L) {
                                        try {
                                            Thread.sleep(sleepNs / 1_000_000L, (sleepNs % 1_000_000L).toInt())
                                        } catch (_: InterruptedException) {
                                            break
                                        }
                                    } else if (sleepNs < -frameMs * 15_000_000L) {
                                        nextFrameDeadlineNs = System.nanoTime()
                                    }
                                }
                            }
                        }
                }
            } catch (_: Throwable) {
            }
            }
        }.apply {
            name = "JrsClipMixerPump"
            start()
        }

        // Wait until mixer thread finishes (or cancels), refreshing audio mode/headset & security gate off the audio thread.
        var lastGateCheckMs = System.currentTimeMillis()
        var lastRoutePollMs = lastGateCheckMs
        while (mixerThread.isAlive && !isCancelledNow()) {
            val nowMs = System.currentTimeMillis()
            if (nowMs - lastRoutePollMs >= 500L) {
                lastRoutePollMs = nowMs
                cachedAudioMode.set(runCatching { audioManager.mode }.getOrDefault(cachedAudioMode.get()))
                cachedHasHeadset.set(isExternalHeadsetConnected())
            }
            if (nowMs - lastGateCheckMs >= 2000L) {
                lastGateCheckMs = nowMs
                if (!accessGateCheck()) {
                    cancelled.set(true)
                    engineScope.launch { shutdown() }
                    break
                }
            }
            try {
                mixerThread.join(40L)
            } catch (_: InterruptedException) {
                break
            }
        }
        // If mixerThread finished before the independent local speaker monitor, keep polling route & security gate until it completes.
        if (monitorThread != null) {
            while (monitorThread.isAlive && !isCancelledNow()) {
                val nowMs = System.currentTimeMillis()
                if (nowMs - lastRoutePollMs >= 500L) {
                    lastRoutePollMs = nowMs
                    cachedAudioMode.set(runCatching { audioManager.mode }.getOrDefault(cachedAudioMode.get()))
                    cachedHasHeadset.set(isExternalHeadsetConnected())
                }
                if (nowMs - lastGateCheckMs >= 2000L) {
                    lastGateCheckMs = nowMs
                    if (!accessGateCheck()) {
                        cancelled.set(true)
                        engineScope.launch { shutdown() }
                        break
                    }
                }
                try {
                    monitorThread.join(40L)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
        ring.wakeAll()
        independentMonitorRing?.wakeAll()
        if (isCancelledNow()) {
            if (track != null) {
                interruptTrack(track)
            }
            monitorThread?.interrupt()
            runCatching { producerThread.join(200L) }
            runCatching { mixerThread.join(200L) }
            runCatching { monitorThread?.join(250L) }
        } else {
            runCatching { producerThread.join(500L) }
        }

        val completedNormally = !isCancelledNow()
        if (track != null) {
            if (completedNormally) {
                runCatching { monitorThread?.join(1500L) }
                val finalWrittenFrames = if (hasIndependentMonitor) {
                    monitorWrittenFrames.get()
                } else {
                    totalWrittenFrames
                }
                waitForTrackDrain(
                    track = track,
                    totalWrittenFrames = finalWrittenFrames,
                    sampleRate = resolvedRate,
                    extraDrainMs = if (activeEngine.backendType == AudioBackendType.ROOT && activeEngine.isRunning) {
                        TtsAudioBufferingHelper.ROOT_RING_DRAIN_MS
                    } else {
                        120L
                    },
                    cancelled = cancelled,
                    generation = generation
                )
            }
            if (activeTrack === track) {
                activeTrack = null
            }
            releaseTrack(track, flushPending = false)
        } else if (completedNormally && activeEngine.backendType == AudioBackendType.ROOT && activeEngine.isRunning) {
            try {
                Thread.sleep(TtsAudioBufferingHelper.ROOT_RING_DRAIN_MS)
            } catch (_: InterruptedException) {
            }
        }
        val activeLoopProc = loopbackProcess
        if (completedNormally && activeLoopProc != null) {
            val elapsedMs = (System.currentTimeMillis() - playbackStartMs).coerceAtLeast(0L)
            val remainingWaitMs = (totalDurMs - elapsedMs + 600L).coerceIn(350L, 10_000L)
            try {
                activeLoopProc.waitFor(remainingWaitMs, TimeUnit.MILLISECONDS)
            } catch (_: Throwable) {
            }
        }
        if (shizukuClipTemp != null) {
            val cleanupTarget = shizukuClipTemp
            engineScope.launch(Dispatchers.IO) {
                delay(TtsAudioBufferingHelper.SHIZUKU_EXTRA_DRAIN_MS + totalDurMs.coerceAtMost(2000L))
                runCatching { cleanupTarget.delete() }
            }
        }
        DiagnosticLogger.info(
            "AUDIO",
            "ClipSummary title=${card.title.take(24)} path=${actualStreamPath.get()} " +
                "rate=${resolvedRate}Hz ch=$resolvedChannels dur=${System.currentTimeMillis() - playbackStartMs}ms " +
                "underruns=${guardrail.underrunEvents} drops=${ring.droppedSamplesTotal} " +
                "monUnderruns=${monitorGuardrail.underrunEvents} monDrops=${independentMonitorRing?.droppedSamplesTotal ?: 0L} " +
                "maxGapMs=$maxLoopGapMs mode=$currentAudioMode monitorMuted=$muteLocalMonitor " +
                "indepMon=$hasIndependentMonitor " +
                "rootRunning=${activeEngine.backendType == AudioBackendType.ROOT && activeEngine.isRunning} " +
                "completed=$completedNormally"
        )
        return decodeSucceeded || dryAfterEos || totalConsumedSamples > 0L
    }

    /**
     * Synthesized TTS playback pipeline:
     * 1. Decodes & buffers the entire utterance BEFORE starting any audio route.
     * 2. Resamples once continuously to the active backend rate (zero chunk-boundary clicks).
     * 3. Prepends lead-in silence and appends tail silence padding across Non-Root, Root,
     *    ALSA Loopback, and Shizuku/Sui backends.
     * 4. Streams synchronized 20ms chunks without dropping partial AudioTrack writes.
     * 5. Waits for full buffer draining before completing — never sends premature CMD_STOP_CLIP.
     */
    private fun playBufferedTtsUtterance(
        file: File,
        caps: RootAudioCapabilities,
        clipLinearGain: Float,
        generation: Long,
        cancelled: AtomicBoolean
    ): Boolean {
        val isCancelledNow: () -> Boolean = { cancelled.get() || playbackGeneration.get() != generation }
        if (isCancelledNow()) return false

        awaitElevatedEngineReadyIfExpected("tts_start", isCancelledNow)
        if (isCancelledNow()) return false

        val decoded = PcmAudioDecoder.decodeAllPcm(file) {
            isCancelledNow()
        } ?: return false

        if (isCancelledNow()) return false

        val ttsLoudness = PcmLoudnessNormalizer.analyzeNormalizedGain(
            samples = decoded.samples,
            sampleCount = decoded.samples.size,
            sampleRate = decoded.sampleRate,
            channels = decoded.channelCount,
            userGainDb = 0f,
            normalizeEnabled = prefs.normalizeVolume.value
        )
        DiagnosticLogger.info(
            "AUDIO",
            String.format(
                java.util.Locale.US,
                "TtsNormalized inRmsDb=%.1f inPeakDb=%.1f gainDb=%.1f",
                ttsLoudness.inputRmsDbfs,
                ttsLoudness.inputPeakDbfs,
                ttsLoudness.appliedGainDb
            )
        )
        val backendType = activeEngine.backendType
        val isRootActiveOrRecovering = backendType == AudioBackendType.ROOT &&
            (activeEngine.isRunning || isRecoveringRoot.get())
        val isElevatedActive = isRootActiveOrRecovering || (backendType == AudioBackendType.SHIZUKU && activeEngine.isRunning)

        PcmLimiterMath.applySteadyGainAndLimit(
            samples = decoded.samples,
            sampleCount = decoded.samples.size,
            linearGain = if (prefs.normalizeVolume.value) ttsLoudness.linearGain else clipLinearGain,
            threshold = 0.85f
        )

        if (isElevatedActive && !isCancelledNow()) {
            ensureUplinkBoundAtStreamStart("tts_start", generation, isCancelledNow)
        }
        val targetRate = if (isElevatedActive) {
            AudioCapturePresetPolicy.normalizeInjectionSampleRate(
                isElevatedActive = true,
                engineSampleRate = activeEngine.activeSampleRate
            )
        } else {
            decoded.sampleRate.coerceIn(8000, 48000)
        }
        val targetChannels = if (isElevatedActive) 1 else decoded.channelCount.coerceIn(1, 2)

        val preparedSamples = if (isElevatedActive) {
            PcmResampler.toMonoAndResample(
                samples = decoded.samples,
                sampleCount = decoded.samples.size,
                srcRate = decoded.sampleRate,
                srcChannels = decoded.channelCount,
                dstRate = targetRate
            )
        } else {
            decoded.samples
        }
        if (preparedSamples.isEmpty()) return false

        val paddedSamples = TtsAudioBufferingHelper.padWithLeadAndTailSilence(
            samples = preparedSamples,
            sampleRate = targetRate,
            channels = targetChannels,
            leadInMs = TtsAudioBufferingHelper.LEAD_IN_SILENCE_MS,
            tailMs = TtsAudioBufferingHelper.TAIL_PADDING_MS
        )
        val totalFrames = (paddedSamples.size / targetChannels).toLong()
        val totalDurMs = ((totalFrames * 1000L) / targetRate.coerceAtLeast(1)).coerceAtLeast(1L)

        // Optional ALSA Loopback path (Root Magisk/KernelSU/APatch fallback when AudioPolicy unavailable)
        if (_injectionStatus.value.mode == InjectionMode.ACTIVE_ALSA_LOOPBACK &&
            caps.loopbackCardIndex != null &&
            caps.tinyplayPath != null &&
            !cancelled.get()
        ) {
            val wavTarget = File(appContext.cacheDir, "jrs_loopback_tts_${System.currentTimeMillis()}.wav")
            val gainScaled = paddedSamples.copyOf()
            val vol = steadyVolumeScalar().coerceIn(0f, 1.5f)
            if (vol < 0.999f || vol > 1.001f) {
                for (i in gainScaled.indices) {
                    gainScaled[i] = (gainScaled[i].toFloat() * vol).roundToInt().coerceIn(-32768, 32767).toShort()
                }
            }
            if (PcmAudioDecoder.writeFullPcmShortsToWav(wavTarget, gainScaled, gainScaled.size, targetRate, targetChannels)) {
                if (!cancelled.get() && playbackGeneration.get() == generation) {
                    activeLoopbackWav = wavTarget
                    loopbackProcess = rootChecker.startLoopbackPlayback(wavTarget, caps)
                } else {
                    runCatching { wavTarget.delete() }
                }
            }
        }

        // Optional Shizuku / Sui path: write full resampled + padded mono WAV matching exact AudioPolicy rate
        var shizukuTempWav: File? = null
        if (backendType == AudioBackendType.SHIZUKU && activeEngine.isRunning && !cancelled.get()) {
            val wavForShizuku = File(appContext.cacheDir, "jrs_shizuku_tts_${System.currentTimeMillis()}.wav")
            val vol = steadyVolumeScalar().coerceIn(0f, 1.5f)
            val scaledForShizuku = if (vol < 0.999f || vol > 1.001f) {
                ShortArray(paddedSamples.size) { i ->
                    (paddedSamples[i].toFloat() * vol).roundToInt().coerceIn(-32768, 32767).toShort()
                }
            } else {
                paddedSamples
            }
            if (PcmAudioDecoder.writeFullPcmShortsToWav(wavForShizuku, scaledForShizuku, scaledForShizuku.size, targetRate, 1)) {
                if (!cancelled.get() && playbackGeneration.get() == generation) {
                    shizukuTempWav = wavForShizuku
                    activeEngine.playClipFile(wavForShizuku, _myVoiceEnabled.value)
                } else {
                    runCatching { wavForShizuku.delete() }
                }
            }
        }

        val monitorChannels = 2
        val monitorChConfig = AudioFormat.CHANNEL_OUT_STEREO
        val minBuf = AudioTrack.getMinBufferSize(
            targetRate,
            monitorChConfig,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(4096)
        val chunkSamples = TtsAudioBufferingHelper.computeChunkSamples(targetRate, targetChannels, chunkMs = 20)
        val prebufferSamples = ClipPcmFormatter.durationSamples(
            targetRate,
            targetChannels,
            ClipPcmFormatter.PREBUFFER_DURATION_MS
        )
        val chunkFrames = (chunkSamples / targetChannels.coerceAtLeast(1)).coerceAtLeast(160)
        val prebufferFrames = (prebufferSamples / targetChannels.coerceAtLeast(1)).coerceAtLeast(chunkFrames)
        val ttsBufBytes = OutputDeviceRoutingPolicy.monitorBufferBytes(
            minBufferBytes = minBuf,
            prebufferFrames = prebufferFrames,
            frameCount = chunkFrames,
            monitorChannels = monitorChannels
        )
        val preferredSpeaker = findPreferredSpeakerIfNoHeadset()
        val ttsElevatedAtStart = (backendType == AudioBackendType.ROOT || backendType == AudioBackendType.SHIZUKU) &&
            activeEngine.isRunning
        val ttsInitialAudioMode = runCatching { audioManager.mode }.getOrDefault(AudioManager.MODE_NORMAL)
        val ttsHasHeadset = isExternalHeadsetConnected()
        val ttsMonitorGainMult = OutputDeviceRoutingPolicy.resolveCallMonitorGain(
            audioMode = ttsInitialAudioMode,
            isElevatedInjectionActive = ttsElevatedAtStart,
            mode = prefs.callMonitorMode.value,
            hasExternalHeadset = ttsHasHeadset
        )
        val muteTtsMonitor = ttsMonitorGainMult <= 0.001f

        val localTrack: AudioTrack? = if (muteTtsMonitor) {
            null
        } else {
            try {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(targetRate)
                            .setChannelMask(monitorChConfig)
                            .build()
                    )
                    .setBufferSizeInBytes(ttsBufBytes)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            } catch (_: Throwable) {
                return false
            }
        }

        if (localTrack != null) {
            if (preferredSpeaker != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                runCatching { localTrack.setPreferredDevice(preferredSpeaker) }
            }
            localTrack.setVolume((steadyVolumeScalar() * ttsMonitorGainMult).coerceIn(0f, 1f))
            localTrack.play()
            activeTrack = localTrack
        }

        var offset = 0
        var totalWrittenFrames = 0L
        var chunkCounter = 0
        val startMs = System.currentTimeMillis()
        var nextFrameDeadlineNs = System.nanoTime()
        val chunkDurationNs = ((chunkSamples / targetChannels.coerceAtLeast(1)).toLong() * 1_000_000_000L) /
            targetRate.coerceAtLeast(1)
        val ttsStereoFrame = if (OutputDeviceRoutingPolicy.shouldUseStereoMonitor(targetChannels)) {
            ShortArray(chunkFrames * monitorChannels)
        } else {
            null
        }
        var sentSamples = 0L
        var lastTtsTrackVol = (steadyVolumeScalar() * ttsMonitorGainMult).coerceIn(0f, 1f)
        val cachedTtsAudioMode = java.util.concurrent.atomic.AtomicInteger(ttsInitialAudioMode)
        val cachedTtsHasHeadset = AtomicBoolean(ttsHasHeadset)
        val isTtsCancelledNow: () -> Boolean = { cancelled.get() || playbackGeneration.get() != generation }

        val writeTtsMonitorFrameBlocking: (AudioTrack, ShortArray, Int, Int, () -> Boolean) -> Int = { t, buf, off, len, cancelCheck ->
            val elevatedNow = (activeEngine.backendType == AudioBackendType.ROOT ||
                activeEngine.backendType == AudioBackendType.SHIZUKU) && activeEngine.isRunning
            val liveMonitorMult = OutputDeviceRoutingPolicy.resolveCallMonitorGain(
                audioMode = cachedTtsAudioMode.get(),
                isElevatedInjectionActive = elevatedNow,
                mode = prefs.callMonitorMode.value,
                hasExternalHeadset = cachedTtsHasHeadset.get()
            )
            val targetTtsVol = (steadyVolumeScalar() * liveMonitorMult).coerceIn(0f, 1f)
            if (kotlin.math.abs(targetTtsVol - lastTtsTrackVol) > 0.002f) {
                t.setVolume(targetTtsVol)
                lastTtsTrackVol = targetTtsVol
            }
            val outBuf: ShortArray
            val outOff: Int
            val outLen: Int
            if (ttsStereoFrame != null) {
                val copyFrames = minOf(len, ttsStereoFrame.size / 2)
                var d = 0
                for (i in 0 until copyFrames) {
                    val s = buf[off + i]
                    ttsStereoFrame[d++] = s
                    ttsStereoFrame[d++] = s
                }
                outBuf = ttsStereoFrame
                outOff = 0
                outLen = d
            } else {
                outBuf = buf
                outOff = off
                outLen = len
            }
            val written = writeAllBlocking(t, outBuf, outOff, outLen, cancelCheck)
            written / monitorChannels
        }

        val ttsMonitorWrittenFrames = java.util.concurrent.atomic.AtomicLong(0L)
        val ttsMonitorThread: Thread? = if (localTrack != null && ttsElevatedAtStart) {
            Thread {
                runCatching { AndroidProcess.setThreadPriority(AndroidProcess.THREAD_PRIORITY_AUDIO) }
                try {
                    var monOff = 0
                    while (monOff < paddedSamples.size && !isTtsCancelledNow()) {
                        val take = minOf(chunkSamples, paddedSamples.size - monOff)
                        val writtenFrames = writeTtsMonitorFrameBlocking(
                            localTrack,
                            paddedSamples,
                            monOff,
                            take,
                            isTtsCancelledNow
                        )
                        if (writtenFrames <= 0) break
                        ttsMonitorWrittenFrames.addAndGet(writtenFrames.toLong())
                        monOff += take
                    }
                } catch (_: Throwable) {
                }
            }.apply {
                name = "JrsTtsMonitorWriter"
                isDaemon = true
                start()
            }
        } else {
            null
        }

        withAudioStreamActive {
            try {
                while (offset < paddedSamples.size && !isTtsCancelledNow()) {
                    if (chunkCounter > 0 && chunkCounter % 25 == 0) {
                        cachedTtsAudioMode.set(runCatching { audioManager.mode }.getOrDefault(cachedTtsAudioMode.get()))
                        cachedTtsHasHeadset.set(isExternalHeadsetConnected())
                    }
                    if (chunkCounter > 0 && chunkCounter % 100 == 0 && !accessGateCheck()) {
                        cancelled.set(true)
                        engineScope.launch { shutdown() }
                        break
                    }
                    chunkCounter++

                val take = minOf(chunkSamples, paddedSamples.size - offset)
                val uplinkVolScalar = OutputDeviceRoutingPolicy.resolveUplinkVolumeScalar(prefs.volume.value)
                val rootUplinkActive = activeEngine.backendType == AudioBackendType.ROOT && activeEngine.isRunning
                val elevatedUplinkActive = rootUplinkActive ||
                    (activeEngine.backendType == AudioBackendType.SHIZUKU && activeEngine.isRunning)
                val ttsUplinkGain = uplinkVolScalar * OutputDeviceRoutingPolicy.voipUplinkHeadroomScalar(
                    audioMode = cachedTtsAudioMode.get(),
                    isElevatedActive = elevatedUplinkActive
                )

                val chunk = if (offset == 0 && take == paddedSamples.size) {
                    paddedSamples
                } else {
                    paddedSamples.copyOfRange(offset, offset + take)
                }
                sendFrameToActiveUplink(
                    frame = chunk,
                    sampleCount = take,
                    srcSampleRate = targetRate,
                    srcChannels = targetChannels,
                    myVoiceEnabled = _myVoiceEnabled.value,
                    volumeGain = ttsUplinkGain
                )

                if (localTrack != null && ttsMonitorThread == null) {
                    val writtenFrames = writeTtsMonitorFrameBlocking(
                        localTrack,
                        paddedSamples,
                        offset,
                        take,
                        isTtsCancelledNow
                    )
                    if (writtenFrames <= 0) break
                    totalWrittenFrames += writtenFrames
                }
                offset += take
                sentSamples += take

                if (playbackGeneration.get() == generation && paddedSamples.isNotEmpty()) {
                    _playbackProgress.value = (offset.toFloat() / paddedSamples.size.toFloat()).coerceIn(0f, 1f)
                }

                // Prime 160ms pre-buffer cushion before engaging steady 20ms pacing so TTS never stutters or drops.
                if (elevatedUplinkActive) {
                    if (sentSamples <= prebufferSamples.toLong()) {
                        nextFrameDeadlineNs = System.nanoTime()
                    } else {
                        nextFrameDeadlineNs += chunkDurationNs
                        val sleepNs = nextFrameDeadlineNs - System.nanoTime()
                        if (sleepNs > 1_000_000L) {
                            try {
                                Thread.sleep(sleepNs / 1_000_000L, (sleepNs % 1_000_000L).toInt())
                            } catch (_: InterruptedException) {
                                break
                            }
                        } else if (sleepNs < -chunkDurationNs * 15L) {
                            nextFrameDeadlineNs = System.nanoTime()
                        }
                    }
                }
            }
        } finally {
            val completedNormally = !cancelled.get() && playbackGeneration.get() == generation
            if (completedNormally) {
                val extraDrainMs = when {
                    backendType == AudioBackendType.ROOT && activeEngine.isRunning ->
                        TtsAudioBufferingHelper.ROOT_RING_DRAIN_MS
                    backendType == AudioBackendType.SHIZUKU && activeEngine.isRunning ->
                        TtsAudioBufferingHelper.SHIZUKU_EXTRA_DRAIN_MS
                    else -> 160L
                }
                if (localTrack != null) {
                    while (ttsMonitorThread != null && ttsMonitorThread.isAlive && !isTtsCancelledNow()) {
                        try {
                            ttsMonitorThread.join(40L)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                    val finalTtsWrittenFrames = if (ttsMonitorThread != null) {
                        ttsMonitorWrittenFrames.get()
                    } else {
                        totalWrittenFrames
                    }
                    waitForTrackDrain(
                        track = localTrack,
                        totalWrittenFrames = finalTtsWrittenFrames,
                        sampleRate = targetRate,
                        extraDrainMs = extraDrainMs,
                        cancelled = cancelled,
                        generation = generation
                    )
                } else if (backendType == AudioBackendType.ROOT && activeEngine.isRunning) {
                    try {
                        Thread.sleep(TtsAudioBufferingHelper.ROOT_RING_DRAIN_MS)
                    } catch (_: InterruptedException) {
                    }
                }
                if (backendType == AudioBackendType.SHIZUKU && activeEngine.isRunning) {
                    val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                    val remainingShizuku = (totalDurMs - elapsed + TtsAudioBufferingHelper.SHIZUKU_EXTRA_DRAIN_MS)
                        .coerceAtLeast(0L)
                    if (remainingShizuku > 0L) {
                        try {
                            Thread.sleep(remainingShizuku.coerceAtMost(3000L))
                        } catch (_: InterruptedException) {
                        }
                    }
                }
                val activeLoopProc = loopbackProcess
                if (activeLoopProc != null) {
                    val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                    val waitMs = (totalDurMs - elapsed + 1000L).coerceIn(500L, 12_000L)
                    try {
                        activeLoopProc.waitFor(waitMs, TimeUnit.MILLISECONDS)
                    } catch (_: Throwable) {
                    }
                }
                if (playbackGeneration.get() == generation) {
                    _playbackProgress.value = 1f
                }
            }
            if (localTrack != null) {
                if (!completedNormally) {
                    interruptTrack(localTrack)
                    ttsMonitorThread?.interrupt()
                    runCatching { ttsMonitorThread?.join(250L) }
                }
                if (activeTrack === localTrack) {
                    activeTrack = null
                }
                releaseTrack(localTrack, flushPending = false)
            }
            if (shizukuTempWav != null) {
                val target = shizukuTempWav
                engineScope.launch(Dispatchers.IO) {
                    delay(1200L)
                    runCatching { target.delete() }
                }
            }
        }
        }
        return true
    }

    private fun writeAllBlocking(
        track: AudioTrack,
        samples: ShortArray,
        startOffset: Int,
        length: Int,
        isCancelled: () -> Boolean
    ): Int {
        var writtenTotal = 0
        while (writtenTotal < length && !isCancelled()) {
            val res = track.write(
                samples,
                startOffset + writtenTotal,
                length - writtenTotal,
                AudioTrack.WRITE_BLOCKING
            )
            if (res <= 0) break
            writtenTotal += res
        }
        return writtenTotal
    }

    private fun waitForTrackDrain(
        track: AudioTrack,
        totalWrittenFrames: Long,
        sampleRate: Int,
        extraDrainMs: Long,
        cancelled: AtomicBoolean,
        generation: Long
    ) {
        if (totalWrittenFrames <= 0L || sampleRate <= 0) return
        val startWaitMs = System.currentTimeMillis()
        val initialHead = runCatching { track.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(0L)
        val remainingFrames = (totalWrittenFrames - initialHead).coerceAtLeast(0L)
        val maxWaitMs = TtsAudioBufferingHelper.estimateDrainWaitMs(
            remainingFrames = remainingFrames,
            sampleRate = sampleRate,
            extraSafetyMs = 450L
        )
        while (!cancelled.get() &&
            playbackGeneration.get() == generation &&
            (System.currentTimeMillis() - startWaitMs) < maxWaitMs
        ) {
            val head = runCatching { track.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(totalWrittenFrames)
            if (head >= totalWrittenFrames) break
            try {
                Thread.sleep(15L)
            } catch (_: InterruptedException) {
                break
            }
        }
        if (extraDrainMs > 0L && !cancelled.get() && playbackGeneration.get() == generation) {
            try {
                Thread.sleep(extraDrainMs)
            } catch (_: InterruptedException) {
            }
        }
    }

    private fun startMediaPlayerFallback(
        card: SoundCardEntity,
        file: File,
        generation: Long,
        onCompleted: (() -> Unit)? = null
    ): Boolean {
        DiagnosticLogger.warn(
            "AUDIO",
            "MediaPlayer fallback active title=${card.title.take(24)} dur=${card.durationMs}ms " +
                "rootRunning=${activeEngine.backendType == AudioBackendType.ROOT && activeEngine.isRunning}"
        )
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
                finishPlaybackCleanup(generation, naturalCompletion = true)
                onCompleted?.invoke()
            }
            player.setOnErrorListener { _, _, _ ->
                finishPlaybackCleanup(generation, naturalCompletion = false)
                onCompleted?.invoke()
                true
            }
            player.prepare()
            val preferredSpeaker = findPreferredSpeakerIfNoHeadset()
            if (preferredSpeaker != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching { player.setPreferredDevice(preferredSpeaker) }
            }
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

    private fun finishPlaybackCleanup(generation: Long, naturalCompletion: Boolean = false) {
        if (playbackGeneration.get() != generation) return
        stopPlaybackResources()
        // Never send CMD_STOP_CLIP after natural EOF — let Root ring buffer & Shizuku/Sui tail drain naturally.
        // Never downgrade ACTIVE_AUDIOPOLICY on clip completion.
        if (!naturalCompletion && activeEngine.isRunning) {
            val engine = activeEngine
            val keepMyVoice = _myVoiceEnabled.value
            engineScope.launch(Dispatchers.IO) {
                engine.stopClip(keepMyVoice)
            }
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
            val engine = activeEngine
            val keepMyVoice = _myVoiceEnabled.value
            engineScope.launch(Dispatchers.IO) {
                engine.stopClip(keepMyVoice)
            }
        }
        logActiveRoutingSnapshot("clip_stop")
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
            val engine = activeEngine
            engineScope.launch(Dispatchers.IO) {
                engine.stopClip(false)
            }
        }
        updateRouteState()
        engineScope.launch(Dispatchers.IO) {
            if (_injectionStatus.value.mode == InjectionMode.ACTIVE_ALSA_LOOPBACK) {
                rootChecker.restoreHardwareMicCleanly()
            }
            val elevatedActive = _injectionStatus.value.mode == InjectionMode.ACTIVE_AUDIOPOLICY ||
                rootEngine.isRunning || shizukuEngine.isRunning || isRecoveringRoot.get()
            if (!elevatedActive) {
                restoreNormalAudioState()
            }
        }
    }

    /**
     * Full teardown when overlay stops or app exits: unregisters AudioPolicy cleanly
     * and restores normal mic/audio state so phone calls work normally.
     */
    fun shutdown(waitForStopMs: Long = 0L) {
        userRequestedInjection.set(false)
        unregisterRootUplinkLockCallbacks()
        playbackGeneration.incrementAndGet()
        injectionGeneration.incrementAndGet()
        rootRecoveryJob?.cancel()
        rootRecoveryJob = null
        isRecoveringRoot.set(false)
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

        val teardownWork = Runnable {
            runCatching { rootEngine.stop() }
            runCatching { rootEngine.resetStaleState() }
            runCatching { shizukuEngine.stop() }
            runCatching { shizukuEngine.resetStaleState() }
            runCatching { speakerEngine.stop() }
            runCatching { stopLoopbackProcessOnly() }
            runCatching {
                kotlinx.coroutines.runBlocking {
                    rootChecker.restoreHardwareMicCleanly()
                }
            }
            runCatching { restoreNormalAudioState() }
        }

        if (waitForStopMs > 0L) {
            val worker = Thread(teardownWork, "JrsCleanShutdown").apply {
                isDaemon = true
                start()
            }
            try {
                worker.join(waitForStopMs.coerceAtMost(2000L))
            } catch (_: InterruptedException) {
            }
        } else {
            engineScope.launch(Dispatchers.IO) {
                teardownWork.run()
            }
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

    private fun isExternalHeadsetConnected(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        return runCatching {
            val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            val types = IntArray(outputs.size) { outputs[it].type }
            OutputDeviceRoutingPolicy.hasExternalHeadset(types)
        }.getOrDefault(false)
    }

    private fun currentMonitorGainMultiplier(): Float {
        val elevated = (activeEngine.backendType == AudioBackendType.ROOT ||
            activeEngine.backendType == AudioBackendType.SHIZUKU) && activeEngine.isRunning
        val audioMode = runCatching { audioManager.mode }.getOrDefault(AudioManager.MODE_NORMAL)
        return OutputDeviceRoutingPolicy.resolveCallMonitorGain(
            audioMode = audioMode,
            isElevatedInjectionActive = elevated,
            mode = prefs.callMonitorMode.value,
            hasExternalHeadset = isExternalHeadsetConnected()
        )
    }

    private fun findPreferredSpeakerIfNoHeadset(): AudioDeviceInfo? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null
        return runCatching {
            val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            val types = IntArray(outputs.size) { outputs[it].type }
            if (!OutputDeviceRoutingPolicy.shouldPinToBuiltInSpeaker(audioManager.mode, types)) {
                return null
            }
            outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        }.getOrNull()
    }

    private fun restoreNormalAudioState() {
        try {
            audioManager.isMicrophoneMute = false
            val currentMode = audioManager.mode
            val elevatedActive = _injectionStatus.value.mode == InjectionMode.ACTIVE_AUDIOPOLICY ||
                isRecoveringRoot.get() || rootEngine.isRunning || shizukuEngine.isRunning
            if (RootSessionRecoveryPolicy.shouldResetAudioModeToNormal(currentMode, elevatedActive)) {
                audioManager.mode = AudioManager.MODE_NORMAL
            }
        } catch (_: Throwable) {
        }
    }

    private fun registerRootUplinkLockCallbacks() {
        if (activeEngine.backendType != AudioBackendType.ROOT) return
        val mainHandler = Handler(Looper.getMainLooper())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && rootRecordingCallback == null) {
            val cb = object : AudioManager.AudioRecordingCallback() {
                override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
                    if (activeEngine.backendType != AudioBackendType.ROOT ||
                        _injectionStatus.value.mode == InjectionMode.OFF ||
                        !userRequestedInjection.get()
                    ) {
                        return
                    }
                    val sourcesList = configs
                        ?.map { cfg -> AudioCapturePresetPolicy.sourceName(cfg.clientAudioSource) }
                        ?.distinct()
                        ?: emptyList()
                    val sourcesLabel = if (sourcesList.isEmpty()) "none" else sourcesList.joinToString(",")
                    runCatching { audioManager.isMicrophoneMute = false }
                    reassertRootUplinkOnTransition(
                        trigger = "capture_transition",
                        detail = "sources=[$sourcesLabel]",
                        sourcesChanged = sourcesLabel != lastObservedCaptureSources
                    )
                    lastObservedCaptureSources = sourcesLabel
                }
            }
            val regOk = runCatching {
                audioManager.registerAudioRecordingCallback(cb, mainHandler)
                true
            }.getOrDefault(false)
            if (regOk) {
                rootRecordingCallback = cb
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && rootModeChangedListener == null) {
            val listener = AudioManager.OnModeChangedListener { mode ->
                if (activeEngine.backendType != AudioBackendType.ROOT ||
                    _injectionStatus.value.mode == InjectionMode.OFF ||
                    !userRequestedInjection.get()
                ) {
                    return@OnModeChangedListener
                }
                runCatching { audioManager.isMicrophoneMute = false }
                reassertRootUplinkOnTransition(
                    trigger = "audio_mode_$mode",
                    detail = "mode=$mode",
                    sourcesChanged = true
                )
            }
            val modeRegOk = runCatching {
                audioManager.addOnModeChangedListener(appContext.mainExecutor, listener)
                true
            }.getOrDefault(false)
            if (modeRegOk) {
                rootModeChangedListener = listener
            }
        }
    }

    private fun unregisterRootUplinkLockCallbacks() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            rootRecordingCallback?.let { cb ->
                runCatching { audioManager.unregisterAudioRecordingCallback(cb) }
            }
            rootRecordingCallback = null
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val listener = rootModeChangedListener as? AudioManager.OnModeChangedListener
            if (listener != null) {
                runCatching { audioManager.removeOnModeChangedListener(listener) }
            }
            rootModeChangedListener = null
        }
        lastObservedCaptureSources = ""
    }

    private fun reassertRootUplinkOnTransition(
        trigger: String,
        detail: String,
        sourcesChanged: Boolean
    ) {
        val now = System.currentTimeMillis()
        if (!sourcesChanged && (now - lastTransitionRebindMs) < 120L) {
            return
        }
        lastTransitionRebindMs = now
        engineScope.launch(Dispatchers.IO) {
            val desiredVoice = routeConfigMutex.withLock {
                if (activeEngine.backendType != AudioBackendType.ROOT ||
                    _injectionStatus.value.mode == InjectionMode.OFF ||
                    !userRequestedInjection.get()
                ) {
                    return@withLock null
                }
                if (!rootEngine.isRunning) {
                    if (!isRecoveringRoot.get()) {
                        withContext(Dispatchers.Main.immediate) {
                            handleUnexpectedRootInjectorDrop("Root process missing during $trigger ($detail)")
                        }
                    }
                    return@withLock null
                }
                val voice = _myVoiceEnabled.value
                rootEngine.resumeUplink(voice)
                voice
            } ?: return@launch

            // Avoid spawning repeated su/tinymix subprocesses during live gameplay/calls when mic block state is unchanged.
            val desiredBlock = !desiredVoice
            if (lastAppliedMicBlock != desiredBlock) {
                rootChecker.applyMicBlockState(blockMic = desiredBlock)
                lastAppliedMicBlock = desiredBlock
                lastMicMixApplyMs = System.currentTimeMillis()
            }
            if (sourcesChanged) {
                logActiveRoutingSnapshot(trigger)
            }
        }
    }

    private fun awaitElevatedEngineReadyIfExpected(
        trigger: String,
        isCancelledNow: () -> Boolean
    ) {
        val currentMode = _injectionStatus.value.mode
        val expectElevated = userRequestedInjection.get() ||
            currentMode == InjectionMode.STARTING ||
            currentMode == InjectionMode.ACTIVE_AUDIOPOLICY ||
            isRecoveringRoot.get()
        if (!expectElevated || activeEngine.isRunning || isCancelledNow()) {
            return
        }

        if (currentMode != InjectionMode.STARTING && !isRecoveringRoot.get()) {
            ensureActiveInjectionAttached(trigger)
        }

        val deadlineMs = System.currentTimeMillis() + 1800L
        while (!isCancelledNow() && System.currentTimeMillis() < deadlineMs) {
            val engine = activeEngine
            val elevatedRunning = (engine.backendType == AudioBackendType.ROOT ||
                engine.backendType == AudioBackendType.SHIZUKU) && engine.isRunning
            if (elevatedRunning || _injectionStatus.value.mode == InjectionMode.FAILED) {
                break
            }
            if (_injectionStatus.value.mode != InjectionMode.STARTING && !isRecoveringRoot.get()) {
                break
            }
            try {
                Thread.sleep(40L)
            } catch (_: InterruptedException) {
                break
            }
        }
    }

    private fun ensureUplinkBoundAtStreamStart(
        trigger: String,
        generation: Long,
        isCancelledNow: () -> Boolean
    ) {
        runCatching { audioManager.isMicrophoneMute = false }
        if (activeEngine.backendType == AudioBackendType.ROOT && activeEngine.isRunning) {
            engineScope.launch(Dispatchers.IO) {
                routeConfigMutex.withLock {
                    if (activeEngine.backendType == AudioBackendType.ROOT && activeEngine.isRunning) {
                        val voiceOn = _myVoiceEnabled.value
                        activeEngine.resumeUplink(voiceOn)
                    }
                }
            }
        }
        val initialSources = readActiveRecordingSources()
        if (initialSources != null && AudioCaptureAttachmentPolicy.shouldWaitForCaptureSession(true, initialSources)) {
            DiagnosticLogger.info(
                "AUDIO",
                "$trigger saw sources=[none]; streaming into Root uplink while watching capture attachment"
            )
            startCaptureAttachmentRetryWatcher(generation, isCancelledNow)
        }
    }

    private fun sendFrameToActiveUplink(
        frame: ShortArray,
        sampleCount: Int,
        srcSampleRate: Int,
        srcChannels: Int,
        myVoiceEnabled: Boolean,
        volumeGain: Float
    ) {
        if (sampleCount <= 0) return
        val engine = activeEngine
        if (engine.backendType == AudioBackendType.ROOT && engine.isRunning) {
            if (srcChannels == 1 && srcSampleRate == engine.activeSampleRate) {
                engine.sendPcmPrepared(
                    monoSamples = frame,
                    sampleCount = sampleCount,
                    myVoiceEnabled = myVoiceEnabled,
                    volumeGain = volumeGain
                )
            } else {
                engine.sendPcm(
                    samples = frame,
                    sampleCount = sampleCount,
                    srcSampleRate = srcSampleRate,
                    srcChannels = srcChannels,
                    myVoiceEnabled = myVoiceEnabled,
                    volumeGain = volumeGain
                )
            }
            return
        }
        if (userRequestedInjection.get() &&
            !engine.isRunning &&
            _injectionStatus.value.mode != InjectionMode.STARTING &&
            _injectionStatus.value.mode != InjectionMode.FAILED &&
            !isRecoveringRoot.get()
        ) {
            ensureActiveInjectionAttached("mid_stream_reattach")
        }
    }

    private fun readActiveRecordingSources(): IntArray? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return null
        return runCatching {
            audioManager.activeRecordingConfigurations
                .map { cfg -> cfg.clientAudioSource }
                .distinct()
                .toIntArray()
        }.getOrNull()
    }


    private fun startCaptureAttachmentRetryWatcher(
        generation: Long,
        isCancelledNow: () -> Boolean
    ) {
        engineScope.launch(Dispatchers.IO) {
            val startMs = System.currentTimeMillis()
            DiagnosticLogger.info(
                "AUDIO",
                "clip_start_capture_hold_retry started (interval=${AudioCaptureAttachmentPolicy.CAPTURE_RETRY_INTERVAL_MS}ms, max=${AudioCaptureAttachmentPolicy.CAPTURE_RETRY_MAX_MS}ms)"
            )
            while (!isCancelledNow() && playbackGeneration.get() == generation) {
                delay(AudioCaptureAttachmentPolicy.CAPTURE_RETRY_INTERVAL_MS)
                val elapsed = System.currentTimeMillis() - startMs
                val elevatedActive = (activeEngine.backendType == AudioBackendType.ROOT ||
                    activeEngine.backendType == AudioBackendType.SHIZUKU) &&
                    (activeEngine.isRunning || isRecoveringRoot.get())
                val polled = readActiveRecordingSources() ?: break
                if (AudioCaptureAttachmentPolicy.hasRoutableCaptureSession(polled)) {
                    logActiveRoutingSnapshot("clip_start_capture_attached_late")
                    routeConfigMutex.withLock {
                        activeEngine.updateMyVoice(_myVoiceEnabled.value)
                        if (activeEngine.backendType == AudioBackendType.ROOT && activeEngine.isRunning) {
                            activeEngine.resumeUplink(_myVoiceEnabled.value)
                        }
                    }
                    break
                }
                if (!AudioCaptureAttachmentPolicy.shouldRetryCaptureAttachment(elevatedActive, elapsed, polled)) {
                    break
                }
            }
        }
    }

    private fun logActiveRoutingSnapshot(trigger: String) {
        runCatching {
            val activeSources = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                runCatching {
                    audioManager.activeRecordingConfigurations
                        .map { cfg -> AudioCapturePresetPolicy.sourceName(cfg.clientAudioSource) }
                        .distinct()
                        .joinToString(",")
                        .ifBlank { "none" }
                }.getOrDefault("restricted")
            } else {
                "api<24"
            }
            val outputTypes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                runCatching {
                    audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                        .map { it.type }
                        .distinct()
                        .joinToString(",")
                        .ifBlank { "none" }
                }.getOrDefault("err")
            } else {
                "api<23"
            }
            val prefSpk = findPreferredSpeakerIfNoHeadset() != null
            val spkOn = runCatching {
                @Suppress("DEPRECATION")
                audioManager.isSpeakerphoneOn
            }.getOrDefault(false)
            val rootErr = rootEngine.lastError?.take(120) ?: "none"
            val rootExclUid = (rootEngine as? RootAudioInjectorEngine)?.excludeUidApplied ?: false
            val shizukuErr = shizukuEngine.lastError?.take(120) ?: "none"
            DiagnosticLogger.info(
                "AUDIO",
                "Route[$trigger] pkg=${appContext.packageName} active=${activeEngine.backendType} " +
                    "mode=${_injectionStatus.value.mode} myVoice=${_myVoiceEnabled.value} " +
                    "playing=${_playingCardId.value != null} audioMode=${audioManager.mode} " +
                    "spkOn=$spkOn prefSpk=$prefSpk outs=[$outputTypes] " +
                    "micMute=${audioManager.isMicrophoneMute} sources=[$activeSources] | " +
                    "root(run=${rootEngine.isRunning},rate=${rootEngine.activeSampleRate},exclUid=$rootExclUid,err=$rootErr) | " +
                    "shizuku(run=${shizukuEngine.isRunning},rate=${shizukuEngine.activeSampleRate},err=$shizukuErr)"
            )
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

    private fun releaseTrack(track: AudioTrack, flushPending: Boolean = true) {
        if (flushPending) {
            interruptTrack(track)
        } else {
            try {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.stop()
                }
            } catch (_: Throwable) {
            }
        }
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

/**
 * Pure-Kotlin buffering, padding, and drain-timing helpers for full-utterance TTS playback
 * across Non-Root, Root (Magisk/KernelSU/APatch), and Shizuku/Sui backends.
 */
object TtsAudioBufferingHelper {
    const val LEAD_IN_SILENCE_MS: Long = 40L
    const val TAIL_PADDING_MS: Long = 420L
    const val ROOT_RING_DRAIN_MS: Long = 260L
    const val SHIZUKU_EXTRA_DRAIN_MS: Long = 260L

    fun computeChunkSamples(
        sampleRate: Int,
        channels: Int,
        chunkMs: Int = 20
    ): Int {
        val safeRate = sampleRate.coerceAtLeast(8000)
        val safeChannels = channels.coerceIn(1, 2)
        val frames = ((safeRate.toLong() * chunkMs.coerceIn(10, 100)) / 1000L).toInt().coerceAtLeast(160)
        return frames * safeChannels
    }

    fun padWithLeadAndTailSilence(
        samples: ShortArray,
        sampleRate: Int,
        channels: Int,
        leadInMs: Long = LEAD_IN_SILENCE_MS,
        tailMs: Long = TAIL_PADDING_MS
    ): ShortArray {
        val safeRate = sampleRate.coerceAtLeast(8000)
        val safeChannels = channels.coerceIn(1, 2)
        val leadFrames = ((safeRate.toLong() * leadInMs.coerceAtLeast(0L)) / 1000L).toInt()
        val tailFrames = ((safeRate.toLong() * tailMs.coerceAtLeast(0L)) / 1000L).toInt()
        val leadSamples = leadFrames * safeChannels
        val tailSamples = tailFrames * safeChannels
        val alignedLen = samples.size - (samples.size % safeChannels)
        if (leadSamples == 0 && tailSamples == 0 && alignedLen == samples.size) {
            return samples
        }
        val out = ShortArray(leadSamples + alignedLen + tailSamples)
        System.arraycopy(samples, 0, out, leadSamples, alignedLen)
        return out
    }

    fun estimateDrainWaitMs(
        remainingFrames: Long,
        sampleRate: Int,
        extraSafetyMs: Long = 450L
    ): Long {
        if (remainingFrames <= 0L || sampleRate <= 0) return extraSafetyMs.coerceAtLeast(0L)
        val playMs = (remainingFrames * 1000L) / sampleRate.toLong()
        return (playMs + extraSafetyMs.coerceAtLeast(0L)).coerceIn(200L, 4_000L)
    }
}
