package com.example.system

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.JrsVoiceApp
import com.example.MainActivity
import com.example.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lightweight Foreground Keep-Alive service with periodic heartbeat pings and screen unlock
 * recovery hooks so aggressive OEM ROMs (e.g., iQOO/Funtouch OS, MIUI, ColorOS) do not kill
 * voice routing or silently drop Shizuku bindings in the background.
 */
class KeepAliveService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var heartbeatJob: Job? = null
    private var receiverRegistered = false

    private val screenRestoreReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            if (action == Intent.ACTION_SCREEN_ON || action == Intent.ACTION_USER_PRESENT) {
                val label = if (action == Intent.ACTION_USER_PRESENT) "Screen unlocked" else "Screen on"
                DiagnosticLogger.info("KEEPALIVE", "$label — restoring session & audio connection")
                serviceScope.launch {
                    runRecoveryCheck(reason = label, forceShizukuRebind = true)
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        registerScreenReceiver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_KEEPALIVE) {
            DiagnosticLogger.info("KEEPALIVE", "Keep-Alive stopped by user notification action")
            val container = (application as JrsVoiceApp).container
            container.prefs.setKeepAliveEnabled(false)
            stopSelf()
            return START_NOT_STICKY
        }

        val container = (application as JrsVoiceApp).container
        if (container.forceUpdateController.isBlocked() || !container.authGuard.hasValidAccess()) {
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = buildNotification("Protection active")
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (t: Throwable) {
            DiagnosticLogger.error(
                "KEEPALIVE",
                "Failed to promote Keep-Alive foreground service: ${t.message ?: t.javaClass.simpleName}"
            )
            _isRunning.value = false
            stopSelf()
            return START_NOT_STICKY
        }

        _isRunning.value = true
        DiagnosticLogger.ok("KEEPALIVE", "Foreground Keep-Alive service active (interval=${HEARTBEAT_INTERVAL_MS / 1000}s)")
        startHeartbeatLoop()
        return START_STICKY
    }

    private fun startHeartbeatLoop() {
        if (heartbeatJob?.isActive == true) return
        heartbeatJob = serviceScope.launch {
            while (isActive) {
                delay(HEARTBEAT_INTERVAL_MS)
                runRecoveryCheck(reason = "Heartbeat", forceShizukuRebind = false)
            }
        }
    }

    private suspend fun runRecoveryCheck(reason: String, forceShizukuRebind: Boolean) {
        val container = (application as? JrsVoiceApp)?.container ?: return
        if (!container.authGuard.hasValidAccess() || container.forceUpdateController.isBlocked()) {
            DiagnosticLogger.warn("KEEPALIVE", "Session no longer valid — stopping Keep-Alive")
            stopSelf()
            return
        }

        val count = _heartbeatCount.value + 1
        _heartbeatCount.value = count
        val timeText = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        _lastHeartbeatText.value = timeText

        val pref = container.privilegeManager.modePreference.value
        if (pref != PrivilegeModePreference.SHIZUKU && !container.rootChecker.isRootGranted && count == 1L) {
            container.rootChecker.checkRootAccessWithBackoff(reason = "KeepAlive.heartbeat#1")
        }

        val injectorAlive = container.soundEngine.sendHeartbeatCheck()
        if (!injectorAlive || reason == "TaskRemoved" || forceShizukuRebind) {
            container.soundEngine.ensureActiveInjectionAttached("keepalive_$reason")
        }
        val needShizukuCheck = pref == PrivilegeModePreference.SHIZUKU ||
            (pref == PrivilegeModePreference.AUTO && !container.rootChecker.isRootGranted)

        val shizukuStatusText = if (needShizukuCheck) {
            val ok = if (forceShizukuRebind) {
                container.privilegeManager.retryShizukuBindNow()
            } else {
                container.privilegeManager.pingShizukuHeartbeat()
            }
            if (ok) "Shizuku OK" else "Shizuku Rebind"
        } else {
            if (injectorAlive) "Root OK" else "Root Recovering"
        }

        if (count == 1L || count % 12L == 0L || forceShizukuRebind) {
            DiagnosticLogger.info("KEEPALIVE", "$reason ping #$count ($shizukuStatusText)")
        }

        val notifMgr = getSystemService(NotificationManager::class.java)
        runCatching {
            notifMgr?.notify(
                NOTIFICATION_ID,
                buildNotification("$shizukuStatusText • Ping #$count ($timeText)")
            )
        }
    }

    private fun registerScreenReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.registerReceiver(
                    this,
                    screenRestoreReceiver,
                    filter,
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
            } else {
                registerReceiver(screenRestoreReceiver, filter)
            }
            receiverRegistered = true
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.keepalive_notification_channel),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
                description = "Keeps JRS FF Voice audio routing and Shizuku binding active"
            }
            mgr?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(statusLine: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            10,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, KeepAliveService::class.java).apply {
            action = ACTION_STOP_KEEPALIVE
        }
        val stopPending = PendingIntent.getService(
            this,
            11,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.keepalive_notification_title))
            .setContentText(statusLine)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, getString(R.string.action_stop_keepalive), stopPending)
            .build()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Strictly stop Keep-Alive, floating overlay, and Root AudioPolicy/app_process on Recents dismissal.
        DiagnosticLogger.info("KEEPALIVE", "Task removed from Recents — stopping Keep-Alive & invalidating session")
        val container = (application as? JrsVoiceApp)?.container
        container?.invalidateSessionForRecentsDismissal("KeepAliveService.onTaskRemoved")
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        _isRunning.value = false
        heartbeatJob?.cancel()
        heartbeatJob = null
        if (receiverRegistered) {
            runCatching { unregisterReceiver(screenRestoreReceiver) }
            receiverRegistered = false
        }
        serviceScope.cancel()
        DiagnosticLogger.info("KEEPALIVE", "Keep-Alive service stopped")
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "jrs_ff_keepalive_channel"
        private const val NOTIFICATION_ID = 7702
        private const val HEARTBEAT_INTERVAL_MS = 15_000L
        const val ACTION_STOP_KEEPALIVE = "com.jrs.ffvoice.ACTION_STOP_KEEPALIVE"

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        private val _heartbeatCount = MutableStateFlow(0L)
        val heartbeatCount: StateFlow<Long> = _heartbeatCount.asStateFlow()

        private val _lastHeartbeatText = MutableStateFlow("Never")
        val lastHeartbeatText: StateFlow<String> = _lastHeartbeatText.asStateFlow()

        fun start(context: Context) {
            runCatching {
                val intent = Intent(context, KeepAliveService::class.java)
                ContextCompat.startForegroundService(context, intent)
            }.onFailure { err ->
                DiagnosticLogger.warn(
                    "KEEPALIVE",
                    "Could not start Keep-Alive service: ${err.message ?: err.javaClass.simpleName}"
                )
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, KeepAliveService::class.java))
            }
        }
    }
}
