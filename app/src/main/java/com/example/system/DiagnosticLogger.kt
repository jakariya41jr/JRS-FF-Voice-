package com.example.system

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.example.BuildConfig
import com.example.audio.InjectionStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

enum class DiagnosticLevel(val label: String) {
    INFO("INFO"),
    OK("OK"),
    WARN("WARN"),
    ERROR("ERROR")
}

data class DiagnosticLogEntry(
    val id: Long,
    val timestampMs: Long,
    val formattedTime: String,
    val level: DiagnosticLevel,
    val tag: String,
    val message: String
) {
    fun formatLine(): String = "[$formattedTime] [${level.label}] [$tag] $message"
}

data class DiagnosticDeviceSnapshot(
    val manufacturer: String = Build.MANUFACTURER.orEmpty().ifBlank { "Unknown" },
    val brand: String = Build.BRAND.orEmpty().ifBlank { "Unknown" },
    val model: String = Build.MODEL.orEmpty().ifBlank { "Unknown" },
    val androidRelease: String = Build.VERSION.RELEASE.orEmpty().ifBlank { "?" },
    val sdkInt: Int = Build.VERSION.SDK_INT,
    val buildDisplay: String = Build.DISPLAY.orEmpty().ifBlank { "Unknown" },
    val appVersionName: String = BuildConfig.VERSION_NAME,
    val appVersionCode: Int = BuildConfig.VERSION_CODE,
    val packageName: String = "com.jrs.ffvoice",
    val isAggressiveOemRom: Boolean = DiagnosticLogger.isAggressiveOemRom(
        Build.MANUFACTURER.orEmpty(),
        Build.BRAND.orEmpty(),
        Build.DISPLAY.orEmpty()
    ),
    val overlayGranted: Boolean = false,
    val notificationGranted: Boolean = false,
    val batteryUnrestricted: Boolean = false,
    val modifyAudioSettingsGranted: Boolean = false
) {
    fun shortDeviceLabel(): String = "$manufacturer $model (API $sdkInt)"
}

/**
 * Thread-safe, ring-buffered real-time diagnostic logger with capped on-disk persistence.
 * Never records API keys, license keys, or session tokens.
 */
object DiagnosticLogger {
    private const val MAX_ENTRIES = 400
    private const val MAX_DISK_BYTES = 192L * 1024L
    private const val LOG_DIR_NAME = "logs"
    private const val LOG_FILE_NAME = "jrs_diagnostics.log"
    private const val EXPORT_DIR_NAME = "diag_exports"

    private val lock = ReentrantLock()
    private val buffer = ArrayDeque<DiagnosticLogEntry>(MAX_ENTRIES)
    private var nextId: Long = 1L

    @Volatile
    private var logFile: File? = null

    private val _entries = MutableStateFlow<List<DiagnosticLogEntry>>(emptyList())
    val entries: StateFlow<List<DiagnosticLogEntry>> = _entries.asStateFlow()

    private val timestampFormat = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    }
    private val fileStampFormat = ThreadLocal.withInitial {
        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
    }

    private val secretPatterns = listOf(
        Regex("AIza[0-9A-Za-z_\\-]{12,}"),
        Regex("(?i)(bearer\\s+)[A-Za-z0-9._\\-]{12,}"),
        Regex("(?i)(x-goog-api-key\\s*[:=]\\s*)[^\\s,;]+"),
        Regex("(?i)(x-auth-token\\s*[:=]\\s*)[^\\s,;]+"),
        Regex("(?i)(api[_-]?key\\s*[:=]\\s*)[^\\s,;]+")
    )

    fun init(context: Context) {
        val dir = File(context.filesDir, LOG_DIR_NAME).apply { mkdirs() }
        val file = File(dir, LOG_FILE_NAME)
        lock.withLock {
            logFile = file
            if (buffer.isEmpty()) {
                loadRecentLinesFromDisk(file)
                _entries.value = buffer.toList()
            }
        }
        val snapshot = captureDeviceSnapshot(context)
        info(
            tag = "SYSTEM",
            message = "Diagnostic logger initialized • ${snapshot.manufacturer} ${snapshot.model} " +
                "(Android ${snapshot.androidRelease}, SDK ${snapshot.sdkInt}) • " +
                "v${snapshot.appVersionName} (${snapshot.appVersionCode})" +
                if (snapshot.isAggressiveOemRom) " • OEM aggressive battery policy detected" else ""
        )
    }

    fun info(tag: String, message: String) = log(DiagnosticLevel.INFO, tag, message)
    fun ok(tag: String, message: String) = log(DiagnosticLevel.OK, tag, message)
    fun warn(tag: String, message: String) = log(DiagnosticLevel.WARN, tag, message)
    fun error(tag: String, message: String) = log(DiagnosticLevel.ERROR, tag, message)

    fun log(level: DiagnosticLevel, tag: String, message: String) {
        val safeTag = tag.trim().uppercase(Locale.ROOT).ifEmpty { "APP" }.take(16)
        val safeMsg = sanitize(message).take(600)
        val now = System.currentTimeMillis()
        val formatted = formatTimestamp(now)

        val entry: DiagnosticLogEntry
        val snapshotList: List<DiagnosticLogEntry>
        lock.withLock {
            entry = DiagnosticLogEntry(
                id = nextId++,
                timestampMs = now,
                formattedTime = formatted,
                level = level,
                tag = safeTag,
                message = safeMsg
            )
            if (buffer.size >= MAX_ENTRIES) {
                buffer.removeFirst()
            }
            buffer.addLast(entry)
            snapshotList = buffer.toList()
            appendToDiskLocked(entry.formatLine())
        }
        _entries.value = snapshotList
    }

    fun clear() {
        lock.withLock {
            buffer.clear()
            runCatching {
                logFile?.let { file ->
                    if (file.exists()) file.writeText("")
                }
            }
        }
        _entries.value = emptyList()
        info("SYSTEM", "Diagnostic logs cleared by user.")
    }

    fun sanitize(raw: String): String {
        var out = raw.replace('\r', ' ').replace('\n', ' ').trim()
        secretPatterns.forEachIndexed { index, regex ->
            out = if (index == 0) {
                regex.replace(out, "[REDACTED_KEY]")
            } else {
                regex.replace(out) { m -> "${m.groupValues[1]}[REDACTED]" }
            }
        }
        return out
    }

    fun isAggressiveOemRom(manufacturer: String, brand: String, display: String): Boolean {
        val combined = "$manufacturer $brand $display".lowercase(Locale.ROOT)
        return listOf(
            "iqoo", "vivo", "funtouch", "originos",
            "xiaomi", "redmi", "poco", "miui", "hyperos",
            "oppo", "realme", "oneplus", "coloros",
            "huawei", "honor", "samsung", "tecno", "infinix"
        ).any { combined.contains(it) }
    }

    fun captureDeviceSnapshot(context: Context): DiagnosticDeviceSnapshot {
        val overlayGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
            runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
        val notifGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        val batteryUnrestricted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            runCatching {
                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                pm?.isIgnoringBatteryOptimizations(context.packageName) == true
            }.getOrDefault(false)
        } else {
            true
        }
        val modifyAudio = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.MODIFY_AUDIO_SETTINGS
        ) == PackageManager.PERMISSION_GRANTED

        return DiagnosticDeviceSnapshot(
            packageName = context.packageName,
            overlayGranted = overlayGranted,
            notificationGranted = notifGranted,
            batteryUnrestricted = batteryUnrestricted,
            modifyAudioSettingsGranted = modifyAudio
        )
    }

    fun buildDiagnosticReport(
        snapshot: DiagnosticDeviceSnapshot,
        rootState: RootAccessState,
        activeBackend: ActivePrivilegeBackend,
        privilegeMode: PrivilegeModePreference,
        audioCapabilities: RootAudioCapabilities,
        shizukuStatus: ShizukuServiceStatus,
        shizukuRebindState: String,
        injectionStatus: InjectionStatus,
        isOverlayRunning: Boolean,
        isKeepAliveRunning: Boolean,
        keepAliveHeartbeatCount: Long,
        lastHeartbeatText: String,
        entries: List<DiagnosticLogEntry> = _entries.value
    ): String {
        val sb = StringBuilder(4096)
        sb.appendLine("=== JRS FF Voice Diagnostic Report ===")
        sb.appendLine("Generated: ${formatTimestamp(System.currentTimeMillis())}")
        sb.appendLine("App: JRS FF Voice (${snapshot.packageName}) v${snapshot.appVersionName} (Build ${snapshot.appVersionCode})")
        sb.appendLine()
        sb.appendLine("[Device Info]")
        sb.appendLine("Manufacturer / Brand: ${snapshot.manufacturer} / ${snapshot.brand}")
        sb.appendLine("Model: ${snapshot.model}")
        sb.appendLine("Android: ${snapshot.androidRelease} (SDK ${snapshot.sdkInt})")
        sb.appendLine("Build Display: ${snapshot.buildDisplay}")
        sb.appendLine("OEM Aggressive Battery ROM: ${if (snapshot.isAggressiveOemRom) "YES" else "NO"}")
        sb.appendLine()
        sb.appendLine("[Permissions]")
        sb.appendLine("Overlay (SYSTEM_ALERT_WINDOW): ${if (snapshot.overlayGranted) "GRANTED" else "DENIED"}")
        sb.appendLine("Notifications (POST_NOTIFICATIONS): ${if (snapshot.notificationGranted) "GRANTED" else "DENIED"}")
        sb.appendLine("Battery Optimization Exempt: ${if (snapshot.batteryUnrestricted) "YES (Unrestricted)" else "NO (Optimized)"}")
        sb.appendLine("MODIFY_AUDIO_SETTINGS: ${if (snapshot.modifyAudioSettingsGranted) "GRANTED" else "DENIED"}")
        sb.appendLine("Shizuku Permission: ${shizukuStatus.permissionStatusLabel}")
        sb.appendLine()
        sb.appendLine("[Privilege & Audio Routing]")
        sb.appendLine("Mode Preference: ${privilegeMode.displayLabel}")
        sb.appendLine("Active Backend: ${activeBackend.name}")
        sb.appendLine("Root (su) State: ${rootState.name} (path=${audioCapabilities.suBinaryPath ?: "none"})")
        sb.appendLine("SELinux Mode: ${audioCapabilities.selinuxMode}")
        sb.appendLine("Binder / AudioService: binder=${if (audioCapabilities.binderReady) "OK" else "FAIL"} audio=${if (audioCapabilities.audioServiceReady) "OK" else "FAIL"}")
        sb.appendLine("Route Mode: ${audioCapabilities.summaryLabel} (${audioCapabilities.routeMode.name})")
        sb.appendLine("Loopback Card: ${audioCapabilities.loopbackCardIndex?.toString() ?: "none"} • tinyplay=${audioCapabilities.tinyplayPath ?: "missing"} • tinymix=${audioCapabilities.tinymixPath ?: "missing"}")
        sb.appendLine("Shizuku Service: ${shizukuStatus.serviceStatusLabel} (uid=${shizukuStatus.shizukuUid?.toString() ?: "n/a"})")
        sb.appendLine("Shizuku Auto-Rebind: $shizukuRebindState")
        sb.appendLine("Injection Mode: ${injectionStatus.mode.name} — ${injectionStatus.label}")
        if (!injectionStatus.diagnosticReason.isNullOrBlank()) {
            sb.appendLine("Injection Detail: ${sanitize(injectionStatus.diagnosticReason)}")
        }
        sb.appendLine()
        sb.appendLine("[Background Keep-Alive]")
        sb.appendLine("Keep-Alive Service: ${if (isKeepAliveRunning) "RUNNING" else "STOPPED"}")
        sb.appendLine("Floating Overlay: ${if (isOverlayRunning) "RUNNING" else "STOPPED"}")
        sb.appendLine("Heartbeat Pings: $keepAliveHeartbeatCount (last=$lastHeartbeatText)")
        sb.appendLine()
        sb.appendLine("[Event Log (${entries.size} entries)]")
        if (entries.isEmpty()) {
            sb.appendLine("(no log entries yet)")
        } else {
            entries.forEach { entry ->
                sb.appendLine(entry.formatLine())
            }
        }
        return sb.toString()
    }

    fun buildExportFileName(): String {
        val stamp = fileStampFormat.get()?.format(Date()) ?: System.currentTimeMillis().toString()
        return "jrs_ff_voice_diag_$stamp.txt"
    }

    fun writeExportTxtFile(context: Context, reportText: String): File? {
        return runCatching {
            val dir = File(context.cacheDir, EXPORT_DIR_NAME).apply { mkdirs() }
            // Keep only the 3 most recent exported files to avoid cache buildup
            dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(2)?.forEach {
                runCatching { it.delete() }
            }
            val outFile = File(dir, buildExportFileName())
            outFile.writeText(reportText, Charsets.UTF_8)
            outFile
        }.getOrNull()
    }

    private fun formatTimestamp(ms: Long): String {
        return timestampFormat.get()?.format(Date(ms)) ?: ms.toString()
    }

    private fun appendToDiskLocked(line: String) {
        val file = logFile ?: return
        runCatching {
            if (file.exists() && file.length() > MAX_DISK_BYTES) {
                val kept = file.readLines(Charsets.UTF_8).takeLast(MAX_ENTRIES / 2)
                file.writeText(kept.joinToString("\n") + "\n", Charsets.UTF_8)
            }
            file.appendText(line + "\n", Charsets.UTF_8)
        }
    }

    private fun loadRecentLinesFromDisk(file: File) {
        if (!file.exists()) return
        runCatching {
            val lineRegex = Regex("^\\[([^]]+)] \\[([^]]+)] \\[([^]]+)] (.*)$")
            val lines = file.readLines(Charsets.UTF_8).takeLast(MAX_ENTRIES / 2)
            lines.forEach { raw ->
                val match = lineRegex.find(raw)
                if (match != null) {
                    val timeStr = match.groupValues[1]
                    val level = DiagnosticLevel.entries.firstOrNull { it.label == match.groupValues[2] }
                        ?: DiagnosticLevel.INFO
                    val tag = match.groupValues[3]
                    val msg = match.groupValues[4]
                    buffer.addLast(
                        DiagnosticLogEntry(
                            id = nextId++,
                            timestampMs = System.currentTimeMillis(),
                            formattedTime = timeStr,
                            level = level,
                            tag = tag,
                            message = msg
                        )
                    )
                }
            }
        }
    }
}
