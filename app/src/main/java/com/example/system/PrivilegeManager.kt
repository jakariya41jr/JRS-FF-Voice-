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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.util.concurrent.atomic.AtomicBoolean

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
    val shizukuUid: Int? = null
) {
    val serviceStatusLabel: String
        get() = if (isRunning) "Running" else "Not Running"

    val permissionStatusLabel: String
        get() = when {
            !isRunning -> "Service Stopped"
            isPermissionGranted -> "Permission Granted"
            isPermissionExplicitlyDenied -> "Permission Denied"
            else -> "Permission Required"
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
                val uid = runCatching { stub.probeUid() }.getOrNull()
                _shizukuStatus.value = _shizukuStatus.value.copy(
                    isRunning = true,
                    isPermissionGranted = true,
                    isPermissionExplicitlyDenied = false,
                    shizukuUid = uid
                )
                recomputeActiveBackend()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            shellService = null
            pendingServiceBind?.complete(null)
            pendingServiceBind = null
            refreshShizukuStatusPassively()
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        if (disposed.get()) return@OnBinderReceivedListener
        refreshShizukuStatusPassively()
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
            shizukuUid = null
        )
        recomputeActiveBackend()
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
            scope.launch(Dispatchers.IO) {
                bindShizukuShellServiceIfReady()
            }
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
            val rootState = rootChecker.checkRootAccess()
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
        val state = rootChecker.checkRootAccess()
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
                    val state = rootChecker.checkRootAccess()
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
            _shizukuStatus.value = ShizukuServiceStatus(
                isRunning = false,
                isPermissionGranted = false,
                isPermissionExplicitlyDenied = false,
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
            shizukuUid = uid
        )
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
        } catch (_: Throwable) {
            shellService = null
            refreshShizukuStatusPassivelyInternal()
            recomputeActiveBackend()
            Pair(-1, "Shizuku connection lost during execution")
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
