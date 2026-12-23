package com.example.system

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import com.example.BuildConfig
import com.example.data.prefs.AppPreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

enum class PrivilegeModePreference(val storageKey: String, val displayLabel: String) {
    AUTO("auto", "Auto-Detect"),
    ROOT("root", "Permanent Root"),
    SHIZUKU("shizuku", "Temp Root / Shizuku Mode");

    val isTempRootShizukuMode: Boolean
        get() = this == SHIZUKU

    companion object {
        fun fromKey(raw: String?): PrivilegeModePreference {
            return entries.firstOrNull { it.storageKey == raw } ?: AUTO
        }
    }
}

enum class ActivePrivilegeBackend {
    CHECKING,
    ROOT,
    SHIZUKU,
    NONE
}

data class ShizukuServiceStatus(
    val isRunning: Boolean = false,
    val isPermissionGranted: Boolean = false,
    val isPermissionExplicitlyDenied: Boolean = false,
    val isBinderDead: Boolean = false,
    val shizukuUid: Int? = null
) {
    val serviceStatusLabel: String
        get() = when {
            isRunning -> "Running"
            isBinderDead -> "Binder Died"
            else -> "Stopped"
        }

    val permissionStatusLabel: String
        get() = when {
            isBinderDead && !isRunning -> "Binder Died — Tap to Retry"
            !isRunning -> "Service Stopped"
            isPermissionGranted -> "Permission Granted"
            isPermissionExplicitlyDenied -> "Permission Denied"
            else -> "Permission Required"
        }
}

object ShizukuRebindBackoffPolicy {
    const val MAX_AUTO_REBIND_ATTEMPTS = 4
    private val delaysMs = longArrayOf(2_000L, 4_500L, 9_000L, 18_000L)

    fun delayMsForAttempt(attemptOneBased: Int): Long {
        if (attemptOneBased <= 0) return delaysMs.first()
        val idx = (attemptOneBased - 1).coerceIn(0, delaysMs.lastIndex)
        return delaysMs[idx]
    }
}

object PrivilegeResolutionPolicy {
    fun resolveBackend(
        preference: PrivilegeModePreference,
        isCheckingStartup: Boolean,
        rootGranted: Boolean,
        shizukuRunning: Boolean,
        shizukuGranted: Boolean
    ): ActivePrivilegeBackend {
        val shizukuReady = shizukuRunning && shizukuGranted
        return when (preference) {
            PrivilegeModePreference.ROOT -> when {
                rootGranted -> ActivePrivilegeBackend.ROOT
                isCheckingStartup -> ActivePrivilegeBackend.CHECKING
                else -> ActivePrivilegeBackend.NONE
            }
            PrivilegeModePreference.SHIZUKU -> when {
                shizukuReady -> ActivePrivilegeBackend.SHIZUKU
                isCheckingStartup -> ActivePrivilegeBackend.CHECKING
                else -> ActivePrivilegeBackend.NONE
            }
            PrivilegeModePreference.AUTO -> when {
                rootGranted -> ActivePrivilegeBackend.ROOT
                isCheckingStartup -> ActivePrivilegeBackend.CHECKING
                shizukuReady -> ActivePrivilegeBackend.SHIZUKU
                else -> ActivePrivilegeBackend.NONE
            }
        }
    }

    /**
     * Resolves whether injection failures or missing privileges should silently fall back
     * to user-space / soundboard-only mode instead of blocking UI controls.
     */
    fun shouldUseSoundboardFallback(
        preference: PrivilegeModePreference,
        rootGranted: Boolean,
        shizukuRunning: Boolean,
        shizukuGranted: Boolean
    ): Boolean {
        val shizukuReady = shizukuRunning && shizukuGranted
        return when (preference) {
            PrivilegeModePreference.SHIZUKU -> true
            PrivilegeModePreference.AUTO -> !rootGranted || !shizukuReady
            PrivilegeModePreference.ROOT -> false
        }
    }
}

sealed class ShizukuPermissionTriggerResult {
    data object AlreadyGranted : ShizukuPermissionTriggerResult()
    data object PromptShown : ShizukuPermissionTriggerResult()
    data object ServiceNotRunning : ShizukuPermissionTriggerResult()
    data class Failed(val reason: String) : ShizukuPermissionTriggerResult()
}

/**
 * Unified privilege & command execution layer supporting Root (su) and Shizuku (Non-Root).
 * Handles background startup root probing, safe fallback to Non-Root mode, Shizuku binder
 * lifecycle listeners, and zero-leak cleanup.
 */
class PrivilegeManager(
    private val context: Context,
    private val prefs: AppPreferences,
    private val rootChecker: RootChecker,
    private val onActiveBackendLostOrChanged: (ActivePrivilegeBackend) -> Unit = {}
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val listenersRegistered = AtomicBoolean(false)
    private val disposed = AtomicBoolean(false)

    private val _modePreference = MutableStateFlow(prefs.privilegeMode.value)
    val modePreference: StateFlow<PrivilegeModePreference> = _modePreference.asStateFlow()

    private val _shizukuStatus = MutableStateFlow(ShizukuServiceStatus())
    val shizukuStatus: StateFlow<ShizukuServiceStatus> = _shizukuStatus.asStateFlow()

    private val _activeBackend = MutableStateFlow(ActivePrivilegeBackend.CHECKING)
    val activeBackend: StateFlow<ActivePrivilegeBackend> = _activeBackend.asStateFlow()

    private val _isCheckingStartup = MutableStateFlow(true)
    val isCheckingStartup: StateFlow<Boolean> = _isCheckingStartup.asStateFlow()

    private val _shizukuRebindState = MutableStateFlow("Idle")
    val shizukuRebindState: StateFlow<String> = _shizukuRebindState.asStateFlow()

    private val _isRebindingShizuku = MutableStateFlow(false)
    val isRebindingShizuku: StateFlow<Boolean> = _isRebindingShizuku.asStateFlow()

    private val rebindAttempts = AtomicInteger(0)
    private var rebindJob: Job? = null

    @Volatile
    private var shellService: IShizukuShellService? = null

    @Volatile
    private var pendingServiceBind: CompletableDeferred<IShizukuShellService?>? = null

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(appContext.packageName, ShizukuShellService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("shizuku_shell")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val userServiceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val stub = service?.let { IShizukuShellService.Stub.asInterface(it) }
            shellService = stub
            pendingServiceBind?.complete(stub)
            pendingServiceBind = null
            if (stub != null) {
                rebindJob?.cancel()
                rebindJob = null
                rebindAttempts.set(0)
                _isRebindingShizuku.value = false
                val uid = runCatching { stub.probeUid() }.getOrNull()
                _shizukuStatus.value = _shizukuStatus.value.copy(
                    isRunning = true,
                    isPermissionGranted = true,
                    isPermissionExplicitlyDenied = false,
                    shizukuUid = uid
                )
                _shizukuRebindState.value = "Connected (UID ${uid ?: 2000})"
                DiagnosticLogger.ok("SHIZUKU", "UserService connected (uid=${uid ?: 2000})")
                recomputeActiveBackend()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            shellService = null
            pendingServiceBind?.complete(null)
            pendingServiceBind = null
            DiagnosticLogger.warn("SHIZUKU", "UserService disconnected — scheduling auto-rebind")
            refreshShizukuStatusPassively()
            scheduleAutoRebind("Service disconnected")
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        if (disposed.get()) return@OnBinderReceivedListener
        DiagnosticLogger.info("SHIZUKU", "Binder received from Shizuku daemon")
        scope.launch(Dispatchers.IO) {
            refreshShizukuStatusPassivelyInternal()
            val status = _shizukuStatus.value
            if (status.isRunning && status.isPermissionGranted) {
                rebindAttempts.set(0)
                val bound = bindShizukuShellServiceIfReady()
                if (bound != null) {
                    _shizukuRebindState.value = "Connected (UID ${status.shizukuUid ?: 2000})"
                } else {
                    scheduleAutoRebind("Binder received, awaiting shell service")
                }
            } else if (status.isRunning) {
                _shizukuRebindState.value = "Permission Required"
            }
            recomputeActiveBackend()
        }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        if (disposed.get()) return@OnBinderDeadListener
        shellService = null
        pendingServiceBind?.complete(null)
        pendingServiceBind = null
        _shizukuStatus.value = ShizukuServiceStatus(
            isRunning = false,
            isPermissionGranted = false,
            isPermissionExplicitlyDenied = false,
            isBinderDead = true,
            shizukuUid = null
        )
        _shizukuRebindState.value = "Binder Died — Rebinding..."
        DiagnosticLogger.warn("SHIZUKU", "Shizuku binder died (possible OEM background kill)")
        recomputeActiveBackend()
        scheduleAutoRebind("Binder dead")
    }

    private val permissionResultListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (disposed.get() || requestCode != SHIZUKU_PERMISSION_REQUEST_CODE) return@OnRequestPermissionResultListener
        val granted = grantResult == PackageManager.PERMISSION_GRANTED
        _shizukuStatus.value = _shizukuStatus.value.copy(
            isRunning = runCatching { Shizuku.pingBinder() }.getOrDefault(false),
            isPermissionGranted = granted,
            isPermissionExplicitlyDenied = !granted,
            shizukuUid = if (granted) runCatching { Shizuku.getUid() }.getOrNull() else null
        )
        if (granted) {
            DiagnosticLogger.ok("SHIZUKU", "Shizuku permission granted")
            rebindAttempts.set(0)
            scope.launch(Dispatchers.IO) {
                val svc = bindShizukuShellServiceIfReady()
                _shizukuRebindState.value = if (svc != null) {
                    "Connected (UID ${_shizukuStatus.value.shizukuUid ?: 2000})"
                } else {
                    "Permission Granted (Binding...)"
                }
            }
        } else {
            DiagnosticLogger.warn("SHIZUKU", "Shizuku permission denied by user")
            _shizukuRebindState.value = "Permission Denied"
        }
        recomputeActiveBackend()
    }

    init {
        registerShizukuListeners()
    }

    private fun registerShizukuListeners() {
        if (!listenersRegistered.compareAndSet(false, true)) return
        runCatching {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permissionResultListener)
        }
    }

    /**
     * Runs on app launch on a background thread (Dispatchers.IO) so UI never freezes (no ANR).
     * Automatically triggers the Root (su) permission dialog when mode is AUTO or ROOT.
     * Never forces a Shizuku permission prompt when Root is granted or denied.
     */
    suspend fun checkPrivilegesOnStartup(): ActivePrivilegeBackend = withContext(Dispatchers.IO) {
        _isCheckingStartup.value = true
        recomputeActiveBackend()

        val pref = _modePreference.value
        if (pref != PrivilegeModePreference.SHIZUKU) {
            val rootState = rootChecker.checkRootAccessWithBackoff(reason = "startup")
            if (rootState == RootAccessState.GRANTED) {
                prefs.hasSavedRootMode = true
                if (pref == PrivilegeModePreference.AUTO) {
                    // Keep Root Mode active and saved as default when root is granted
                    prefs.setPrivilegeMode(PrivilegeModePreference.ROOT)
                    _modePreference.value = PrivilegeModePreference.ROOT
                }
            }
        } else {
            rootChecker.markCheckingSkippedForNonRoot()
        }

        // Passive Shizuku status inspection only (never prompts on startup)
        refreshShizukuStatusPassivelyInternal()
        _isCheckingStartup.value = false
        recomputeActiveBackend()
    }

    suspend fun retryRootAccess(): ActivePrivilegeBackend = withContext(Dispatchers.IO) {
        _isCheckingStartup.value = true
        recomputeActiveBackend()
        val state = rootChecker.checkRootAccessWithBackoff(reason = "manual_retry")
        if (state == RootAccessState.GRANTED) {
            prefs.hasSavedRootMode = true
            if (_modePreference.value == PrivilegeModePreference.SHIZUKU) {
                setModePreference(PrivilegeModePreference.AUTO)
            }
        }
        _isCheckingStartup.value = false
        recomputeActiveBackend()
    }

    fun toggleTempRootShizukuMode(enabled: Boolean) {
        val next = if (enabled) {
            PrivilegeModePreference.SHIZUKU
        } else if (rootChecker.isRootGranted) {
            PrivilegeModePreference.ROOT
        } else {
            PrivilegeModePreference.AUTO
        }
        setModePreference(next)
    }

    fun setModePreference(mode: PrivilegeModePreference) {
        prefs.setPrivilegeMode(mode)
        _modePreference.value = mode
        scope.launch(Dispatchers.IO) {
            if (mode == PrivilegeModePreference.ROOT || mode == PrivilegeModePreference.AUTO) {
                if (!rootChecker.isRootGranted) {
                    _isCheckingStartup.value = true
                    recomputeActiveBackend()
                    val state = rootChecker.checkRootAccessWithBackoff(reason = "mode_switch")
                    if (state == RootAccessState.GRANTED) {
                        prefs.hasSavedRootMode = true
                    }
                    _isCheckingStartup.value = false
                }
            }
            refreshShizukuStatusPassivelyInternal()
            recomputeActiveBackend()
        }
    }

    fun checkShizukuStatusSafe(): ShizukuServiceStatus {
        return try {
            refreshShizukuStatusPassivelyInternal()
            _shizukuStatus.value
        } catch (_: Throwable) {
            ShizukuServiceStatus(
                isRunning = false,
                isPermissionGranted = false,
                isPermissionExplicitlyDenied = false,
                shizukuUid = null
            )
        }
    }

    fun refreshShizukuStatusPassively() {
        scope.launch(Dispatchers.IO) {
            refreshShizukuStatusPassivelyInternal()
            recomputeActiveBackend()
        }
    }

    private fun refreshShizukuStatusPassivelyInternal() {
        val running = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!running) {
            shellService = null
            val wasBinderDead = _shizukuStatus.value.isBinderDead
            _shizukuStatus.value = ShizukuServiceStatus(
                isRunning = false,
                isPermissionGranted = false,
                isPermissionExplicitlyDenied = false,
                isBinderDead = wasBinderDead,
                shizukuUid = null
            )
            return
        }

        val granted = runCatching {
            !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

        val uid = if (granted) runCatching { Shizuku.getUid() }.getOrNull() else null
        val prevDenied = _shizukuStatus.value.isPermissionExplicitlyDenied
        _shizukuStatus.value = ShizukuServiceStatus(
            isRunning = true,
            isPermissionGranted = granted,
            isPermissionExplicitlyDenied = if (granted) false else prevDenied,
            isBinderDead = false,
            shizukuUid = uid
        )
    }

    /**
     * Resets exhausted auto-rebind attempts when returning to the foreground so
     * OEM background kills never leave Shizuku permanently stuck in a dead state.
     */
    fun onForegroundReturn() {
        if (disposed.get()) return
        if (rebindAttempts.get() >= ShizukuRebindBackoffPolicy.MAX_AUTO_REBIND_ATTEMPTS) {
            rebindAttempts.set(0)
        }
        refreshShizukuStatusPassively()
    }

    fun requestShizukuPermission(): ShizukuPermissionTriggerResult {
        val running = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!running) {
            refreshShizukuStatusPassively()
            return ShizukuPermissionTriggerResult.ServiceNotRunning
        }

        return try {
            if (Shizuku.isPreV11()) {
                return ShizukuPermissionTriggerResult.Failed("Shizuku version is too old. Update Shizuku.")
            }
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                _shizukuStatus.value = _shizukuStatus.value.copy(
                    isRunning = true,
                    isPermissionGranted = true,
                    isPermissionExplicitlyDenied = false,
                    shizukuUid = runCatching { Shizuku.getUid() }.getOrNull()
                )
                scope.launch(Dispatchers.IO) { bindShizukuShellServiceIfReady() }
                recomputeActiveBackend()
                ShizukuPermissionTriggerResult.AlreadyGranted
            } else {
                Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST_CODE)
                ShizukuPermissionTriggerResult.PromptShown
            }
        } catch (t: Throwable) {
            ShizukuPermissionTriggerResult.Failed(t.message ?: "Unable to request Shizuku permission")
        }
    }

    /**
     * Unified privileged command runner: uses Root (`su`) when Root Mode is active,
     * or Shizuku UserService (`IShizukuShellService`) when Shizuku Mode is active.
     */
    suspend fun executeCommand(command: String): Pair<Int, String> = withContext(Dispatchers.IO) {
        when (activeBackend.value) {
            ActivePrivilegeBackend.ROOT -> rootChecker.executeSuCommand(command)
            ActivePrivilegeBackend.SHIZUKU -> executeViaShizuku(command)
            ActivePrivilegeBackend.CHECKING, ActivePrivilegeBackend.NONE ->
                Pair(-1, "No privileged backend active (Non-Root fallback)")
        }
    }

    private suspend fun executeViaShizuku(command: String): Pair<Int, String> {
        val service = bindShizukuShellServiceIfReady()
            ?: return Pair(-1, "Shizuku service unavailable or permission revoked")

        return try {
            val raw = service.exec(command) ?: return Pair(-1, "Empty Shizuku response")
            val newlineIdx = raw.indexOf('\n')
            if (newlineIdx <= 0) {
                Pair(0, raw)
            } else {
                val exitCode = raw.substring(0, newlineIdx).trim().toIntOrNull() ?: -1
                val output = raw.substring(newlineIdx + 1)
                Pair(exitCode, output)
            }
        } catch (t: Throwable) {
            shellService = null
            DiagnosticLogger.warn("SHIZUKU", "Execution lost connection: ${t.message ?: t.javaClass.simpleName}")
            refreshShizukuStatusPassivelyInternal()
            recomputeActiveBackend()
            scheduleAutoRebind("Command connection lost")
            Pair(-1, "Shizuku connection lost during execution")
        }
    }

    fun isShizukuUserServiceBound(): Boolean {
        val svc = shellService ?: return false
        return runCatching { svc.asBinder().pingBinder() }.getOrDefault(false)
    }

    suspend fun pingShizukuHeartbeat(): Boolean = withContext(Dispatchers.IO) {
        val statusBefore = _shizukuStatus.value
        val running = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!running) {
            shellService = null
            refreshShizukuStatusPassivelyInternal()
            recomputeActiveBackend()
            if (shouldAttemptAutoRebind()) {
                DiagnosticLogger.warn("KEEPALIVE", "Heartbeat detected Shizuku offline — auto-rebind triggered")
                scheduleAutoRebind("Heartbeat ping failed")
            }
            return@withContext false
        }

        val granted = runCatching {
            !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

        if (!granted) {
            refreshShizukuStatusPassivelyInternal()
            recomputeActiveBackend()
            _shizukuRebindState.value = if (_shizukuStatus.value.isPermissionExplicitlyDenied) {
                "Permission Denied"
            } else {
                "Permission Required"
            }
            return@withContext false
        }

        if (!isShizukuUserServiceBound()) {
            val rebound = bindShizukuShellServiceIfReady()
            if (rebound == null) {
                _shizukuRebindState.value = "Disconnected — Tap to Retry"
                return@withContext false
            }
            DiagnosticLogger.ok("KEEPALIVE", "Heartbeat rebound Shizuku UserService")
        }

        if (!statusBefore.isRunning || !statusBefore.isPermissionGranted) {
            refreshShizukuStatusPassivelyInternal()
            recomputeActiveBackend()
        }
        val uid = _shizukuStatus.value.shizukuUid ?: runCatching { Shizuku.getUid() }.getOrNull()
        _shizukuRebindState.value = "Connected (UID ${uid ?: 2000})"
        true
    }

    suspend fun retryShizukuBindNow(): Boolean = withContext(Dispatchers.IO) {
        rebindJob?.cancel()
        rebindJob = null
        rebindAttempts.set(0)
        _isRebindingShizuku.value = true
        _shizukuRebindState.value = "Retrying Shizuku..."
        DiagnosticLogger.info("SHIZUKU", "Manual Tap-to-Retry recovery started")
        try {
            refreshShizukuStatusPassivelyInternal()
            val status = _shizukuStatus.value
            if (!status.isRunning) {
                _shizukuRebindState.value = "Service Stopped — Tap to Retry"
                DiagnosticLogger.warn("SHIZUKU", "Manual retry: Shizuku daemon is not running")
                recomputeActiveBackend()
                return@withContext false
            }
            if (!status.isPermissionGranted) {
                _shizukuRebindState.value = if (status.isPermissionExplicitlyDenied) {
                    "Permission Denied"
                } else {
                    "Permission Required"
                }
                DiagnosticLogger.warn("SHIZUKU", "Manual retry: Shizuku permission not granted")
                recomputeActiveBackend()
                return@withContext false
            }
            val service = bindShizukuShellServiceIfReady()
            recomputeActiveBackend()
            if (service != null) {
                val uid = runCatching { service.probeUid() }.getOrNull() ?: status.shizukuUid ?: 2000
                _shizukuRebindState.value = "Connected (UID $uid)"
                DiagnosticLogger.ok("SHIZUKU", "Manual retry succeeded (UID $uid)")
                true
            } else {
                _shizukuRebindState.value = "Disconnected — Tap to Retry"
                DiagnosticLogger.warn("SHIZUKU", "Manual retry failed to bind UserService")
                false
            }
        } finally {
            _isRebindingShizuku.value = false
        }
    }

    suspend fun probeShizukuShell(): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        DiagnosticLogger.info("SHIZUKU", "Re-probing Shizuku shell backend...")
        val bound = retryShizukuBindNow()
        if (!bound) {
            return@withContext false to _shizukuRebindState.value
        }
        val (code, out) = executeViaShizuku("id -u && getenforce 2>/dev/null || echo Unknown")
        if (code == 0) {
            val lines = out.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val uid = lines.firstOrNull() ?: "2000"
            val selinux = lines.getOrNull(1)?.let { RootAudioParser.parseSelinuxMode(it) } ?: "Unknown"
            val vcNote = if (uid == "0") "Root IPC ready" else "OS blocks non-root VC mic injection"
            val msg = "Shizuku IPC Active (uid=$uid, SELinux=$selinux • $vcNote)"
            DiagnosticLogger.ok("SHIZUKU", "Re-probe OK: $msg")
            true to msg
        } else {
            val msg = "Shizuku IPC probe failed: ${out.trim().ifEmpty { "code=$code" }}"
            DiagnosticLogger.warn("SHIZUKU", msg)
            false to msg
        }
    }

    private fun shouldAttemptAutoRebind(): Boolean {
        val pref = _modePreference.value
        return pref == PrivilegeModePreference.SHIZUKU ||
            (pref == PrivilegeModePreference.AUTO && !rootChecker.isRootGranted)
    }

    private fun scheduleAutoRebind(reason: String) {
        if (disposed.get() || !shouldAttemptAutoRebind()) return
        if (rebindJob?.isActive == true) return
        val attempt = rebindAttempts.incrementAndGet()
        if (attempt > ShizukuRebindBackoffPolicy.MAX_AUTO_REBIND_ATTEMPTS) {
            _isRebindingShizuku.value = false
            _shizukuRebindState.value = if (_shizukuStatus.value.isBinderDead) {
                "Binder Died — Tap to Retry"
            } else {
                "Stopped — Tap to Retry"
            }
            DiagnosticLogger.warn("SHIZUKU", "Auto-rebind paused after $attempt attempts ($reason) — will retry on foreground return")
            return
        }

        val delayMs = ShizukuRebindBackoffPolicy.delayMsForAttempt(attempt)
        _isRebindingShizuku.value = true
        _shizukuRebindState.value = "Rebinding ($attempt/${ShizukuRebindBackoffPolicy.MAX_AUTO_REBIND_ATTEMPTS})..."
        DiagnosticLogger.info("SHIZUKU", "Auto-rebind attempt $attempt/${ShizukuRebindBackoffPolicy.MAX_AUTO_REBIND_ATTEMPTS} in ${delayMs}ms ($reason)")

        rebindJob = scope.launch(Dispatchers.IO) {
            delay(delayMs)
            if (disposed.get()) return@launch
            refreshShizukuStatusPassivelyInternal()
            val status = _shizukuStatus.value
            if (status.isRunning && status.isPermissionGranted) {
                val svc = bindShizukuShellServiceIfReady()
                recomputeActiveBackend()
                if (svc != null) {
                    rebindAttempts.set(0)
                    _isRebindingShizuku.value = false
                    _shizukuRebindState.value = "Connected (UID ${status.shizukuUid ?: 2000})"
                    DiagnosticLogger.ok("SHIZUKU", "Auto-rebind succeeded on attempt $attempt")
                    return@launch
                }
            }
            _isRebindingShizuku.value = false
            recomputeActiveBackend()
            if (attempt < ShizukuRebindBackoffPolicy.MAX_AUTO_REBIND_ATTEMPTS) {
                rebindJob = null
                scheduleAutoRebind("Retry after $reason")
            } else {
                _shizukuRebindState.value = if (_shizukuStatus.value.isBinderDead) {
                    "Binder Died — Tap to Retry"
                } else {
                    "Stopped — Tap to Retry"
                }
                DiagnosticLogger.warn("SHIZUKU", "Auto-rebind exhausted — awaiting manual Tap to Retry or foreground return")
            }
        }
    }

    private suspend fun bindShizukuShellServiceIfReady(): IShizukuShellService? {
        shellService?.let { existing ->
            if (runCatching { existing.asBinder().pingBinder() }.getOrDefault(false)) {
                return existing
            }
            shellService = null
        }

        val running = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val granted = running && runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

        if (!running || !granted) {
            refreshShizukuStatusPassivelyInternal()
            return null
        }

        val deferred = CompletableDeferred<IShizukuShellService?>()
        pendingServiceBind = deferred
        val bound = runCatching {
            Shizuku.bindUserService(userServiceArgs, userServiceConnection)
            true
        }.getOrDefault(false)
        if (!bound) {
            pendingServiceBind = null
            return null
        }

        val result = withTimeoutOrNull(3000L) { deferred.await() }
        if (result == null) {
            pendingServiceBind = null
        }
        return result
    }

    private fun recomputeActiveBackend(): ActivePrivilegeBackend {
        val prev = _activeBackend.value
        val shizuku = _shizukuStatus.value
        val resolved = PrivilegeResolutionPolicy.resolveBackend(
            preference = _modePreference.value,
            isCheckingStartup = _isCheckingStartup.value,
            rootGranted = rootChecker.isRootGranted,
            shizukuRunning = shizuku.isRunning,
            shizukuGranted = shizuku.isPermissionGranted
        )
        _activeBackend.value = resolved
        if (prev != resolved && (prev == ActivePrivilegeBackend.ROOT || prev == ActivePrivilegeBackend.SHIZUKU) &&
            resolved == ActivePrivilegeBackend.NONE
        ) {
            onActiveBackendLostOrChanged(resolved)
        }
        return resolved
    }

    fun dispose() {
        if (!disposed.compareAndSet(false, true)) return
        rebindJob?.cancel()
        rebindJob = null
        if (listenersRegistered.compareAndSet(true, false)) {
            runCatching { Shizuku.removeBinderReceivedListener(binderReceivedListener) }
            runCatching { Shizuku.removeBinderDeadListener(binderDeadListener) }
            runCatching { Shizuku.removeRequestPermissionResultListener(permissionResultListener) }
        }
        runCatching { Shizuku.unbindUserService(userServiceArgs, userServiceConnection, true) }
        shellService = null
        pendingServiceBind?.cancel()
        pendingServiceBind = null
    }

    companion object {
        const val SHIZUKU_PERMISSION_REQUEST_CODE = 4109
    }
}
