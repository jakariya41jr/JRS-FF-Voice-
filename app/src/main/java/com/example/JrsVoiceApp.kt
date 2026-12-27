package com.example

import android.app.Application
import android.content.Intent
import com.example.audio.SoundEngine
import com.example.auth.AuthApiClient
import com.example.auth.AuthGuard
import com.example.auth.DeviceFingerprint
import com.example.auth.ForceUpdateController
import com.example.auth.SessionManager
import com.example.data.db.AppDatabase
import com.example.data.prefs.AppPreferences
import com.example.data.prefs.SecureKeyStore
import com.example.data.repository.SoundboardRepository
import com.example.overlay.FloatingOverlayService
import com.example.system.ActivePrivilegeBackend
import com.example.system.DiagnosticLogger
import com.example.system.PrivilegeManager
import com.example.system.RootChecker
import com.example.tts.TtsController

class AppContainer(private val app: Application) {
    val prefs = AppPreferences(app)
    val secureKeyStore = SecureKeyStore(app)
    val deviceHash: String = DeviceFingerprint.getPersistentDeviceHash(app)
    val sessionManager = SessionManager(
        onRequireReauthChanged = { required ->
            prefs.requireReauthOnNextOpen = required
        }
    )
    val authGuard = AuthGuard(sessionManager)
    val rootChecker = RootChecker(prefs, app)
    val database = AppDatabase.getInstance(app)

    // Preserve full login/license gate while keeping BYOK Gemini TTS & .jrsff v2.1.0 upgrades.
    val soundEngine = SoundEngine(
        context = app,
        prefs = prefs,
        rootChecker = rootChecker,
        accessGateCheck = { authGuard.hasValidAccess() }
    )
    val ttsController = TtsController(
        context = app,
        prefs = prefs,
        soundEngine = soundEngine
    )
    val privilegeManager = PrivilegeManager(
        context = app,
        prefs = prefs,
        rootChecker = rootChecker,
        onActiveBackendLostOrChanged = { next ->
            if (next == ActivePrivilegeBackend.NONE) {
                soundEngine.stopInjectionSafelyForPrivilegeLoss()
            }
        }
    )
    val forceUpdateController = ForceUpdateController()
    val authApiClient = AuthApiClient(
        sessionManager = sessionManager,
        onForceUpdateRequired = { info ->
            ttsController.stopSpeaking()
            soundEngine.shutdown()
            forceUpdateController.triggerForceUpdate(info)
        },
        onSessionInvalidated = {
            ttsController.stopSpeaking()
            soundEngine.shutdown()
        }
    )
    val repository = SoundboardRepository(app, database, prefs, soundEngine)

    init {
        // Cold process start must always require fresh Login verification.
        prefs.requireReauthOnNextOpen = true
        sessionManager.invalidateForTaskRemoved()
        soundEngine.attachPrivilegeProvider(
            activeBackendProvider = { privilegeManager.activeBackend.value },
            shizukuStatusProvider = { privilegeManager.checkShizukuStatusSafe() }
        )
    }

    /**
     * Immediately locks session auth state and cleanly stops KeepAliveService, FloatingOverlayService,
     * and Root/Shizuku AudioPolicy processes on Recents dismissal so the app does not linger in the
     * background and reopening always requires a fresh login.
     */
    fun invalidateSessionForRecentsDismissal(source: String) {
        val hadActiveOrRunning = authGuard.hasValidAccess() ||
            !prefs.requireReauthOnNextOpen ||
            soundEngine.activeBackendType != com.example.audio.AudioBackendType.SPEAKER ||
            com.example.system.KeepAliveService.isRunning.value

        prefs.requireReauthOnNextOpen = true
        sessionManager.invalidateForTaskRemoved()
        if (hadActiveOrRunning) {
            DiagnosticLogger.info(
                "AUTH",
                "Recents dismissal detected ($source) — stopping KeepAliveService, overlay, and audio injection; login required on next open."
            )
        }
        ttsController.stopSpeaking()
        soundEngine.shutdown(waitForStopMs = if (hadActiveOrRunning) 900L else 0L)
        com.example.system.KeepAliveService.stop(app)
        runCatching {
            app.stopService(Intent(app, FloatingOverlayService::class.java))
        }
    }
}

class JrsVoiceApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        DiagnosticLogger.init(this)
        container = AppContainer(this)
    }

    override fun onTerminate() {
        if (::container.isInitialized) {
            container.ttsController.dispose()
            container.privilegeManager.dispose()
        }
        super.onTerminate()
    }
}
