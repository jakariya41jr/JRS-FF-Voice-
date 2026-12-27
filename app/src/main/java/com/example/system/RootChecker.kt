package com.example.system

import android.content.Context
import com.example.data.prefs.AppPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

object SuReadinessBackoffPolicy {
    const val MAX_ATTEMPTS = 3
    private val delaysMs = longArrayOf(250L, 500L, 1_000L)

    fun delayMsForAttempt(attemptOneBased: Int): Long {
        if (attemptOneBased <= 0) return delaysMs.first()
        val idx = (attemptOneBased - 1).coerceIn(0, delaysMs.lastIndex)
        return delaysMs[idx]
    }

    fun shouldRetry(
        attemptIndexZeroBased: Int,
        maxAttempts: Int = MAX_ATTEMPTS,
        granted: Boolean
    ): Boolean {
        if (granted) return false
        return attemptIndexZeroBased >= 0 && attemptIndexZeroBased < maxAttempts - 1
    }
}

enum class RootAccessState {
    CHECKING,
    GRANTED,
    DENIED
}

enum class VoiceChatRouteMode {
    BLOCKED_NO_ROOT,
    ROOT_AUDIOPOLICY,
    ALSA_LOOPBACK,
    SPEAKER_FALLBACK
}

data class TinymixControlInfo(
    val name: String,
    val type: String,
    val currentValue: String
)

data class RootAudioCapabilities(
    val routeMode: VoiceChatRouteMode = VoiceChatRouteMode.BLOCKED_NO_ROOT,
    val suBinaryPath: String? = null,
    val appProcessAvailable: Boolean = false,
    val selinuxMode: String = "Unknown",
    val binderReady: Boolean = false,
    val audioServiceReady: Boolean = false,
    val audioPolicyServiceOk: Boolean = false,
    val audioFlingerOk: Boolean = false,
    val audioServerPid: String? = null,
    val loopbackCardIndex: Int? = null,
    val tinyplayPath: String? = null,
    val tinymixPath: String? = null,
    val halUplinkControlName: String? = null,
    val physicalMicControls: List<TinymixControlInfo> = emptyList(),
    val lastProbeTimestampMs: Long = 0L,
    val summaryLabel: String = "Root Required",
    val diagnosticDetail: String = "Grant root access to enable Root AudioPolicy injection."
)

object RootAudioParser {
    val SU_CANDIDATE_PATHS = listOf(
        "su",
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/data/adb/ksu/bin/su",
        "/data/adb/ap/bin/su",
        "/su/bin/su"
    )

    private val cardLineRegex = Regex("^\\s*(\\d+)\\s+\\[([^\\]]+)]:\\s*(.*)$")

    fun parseLoopbackCardIndex(procAsoundCards: String): Int? {
        procAsoundCards.lineSequence().forEach { line ->
            val match = cardLineRegex.find(line)
            if (match != null) {
                val cardIdx = match.groupValues[1].toIntOrNull()
                val shortName = match.groupValues[2].lowercase()
                val desc = match.groupValues[3].lowercase()
                if (cardIdx != null && (shortName.contains("loopback") || shortName.contains("aloop") || desc.contains("loopback"))) {
                    return cardIdx
                }
            }
        }
        return null
    }

    fun parseIncallOrUplinkControl(tinymixOutput: String): String? {
        val candidates = listOf("incall_music", "incall music", "voip_tx", "voice_inject", "ul_dl_loopback")
        tinymixOutput.lineSequence().forEach { line ->
            val lower = line.lowercase()
            if (candidates.any { lower.contains(it) }) {
                val parts = line.split('\t')
                val controlName = when {
                    parts.size >= 4 -> parts[3].trim()
                    parts.size == 3 -> parts[2].trim()
                    else -> line.trim().replace(Regex("^\\d+\\s+\\S+\\s+\\d+\\s+"), "")
                }
                if (controlName.isNotBlank() && controlName.length < 64) {
                    return controlName
                }
            }
        }
        return null
    }

    /**
     * Identifies hardware physical microphone capture gain/switch controls from `tinymix`
     * while strictly excluding playback/output/speaker/earpiece/headphone controls.
     */
    fun parsePhysicalMicControls(tinymixOutput: String): List<TinymixControlInfo> {
        val micIncludeTokens = listOf(
            "adc1 volume", "adc2 volume", "adc3 volume", "adc4 volume",
            "dec0 volume", "dec1 volume", "dec2 volume", "dec3 volume",
            "tx dec0 volume", "tx dec1 volume", "tx dec2 volume",
            "tx_dec0 volume", "tx_dec1 volume",
            "mic1 volume", "mic2 volume", "main mic", "handset mic", "headset mic",
            "pga1 volume", "pga2 volume", "amic1", "dmic0", "dmic1"
        )
        val outputExcludeTokens = listOf(
            "rx", "dac", "spk", "speaker", "rcv", "ear", "hph", "headphone",
            "playback", "sidetone", "incall", "loopback", "iir"
        )

        val result = mutableListOf<TinymixControlInfo>()
        tinymixOutput.lineSequence().forEach { line ->
            val parts = line.split('\t')
            if (parts.size < 5) return@forEach
            val type = parts[1].trim().uppercase()
            val name = parts[3].trim()
            val value = parts[4].trim()
            val lowerName = name.lowercase()

            if (type !in setOf("INT", "BOOL")) return@forEach
            if (outputExcludeTokens.any { lowerName.contains(it) }) return@forEach
            if (micIncludeTokens.any { lowerName.contains(it) }) {
                result.add(TinymixControlInfo(name = name, type = type, currentValue = value))
            }
        }
        return result.take(8)
    }

    fun parseSelinuxMode(rawOutput: String): String {
        val clean = rawOutput.trim().lowercase()
        return when {
            clean.contains("enforcing") -> "Enforcing"
            clean.contains("permissive") -> "Permissive"
            clean.contains("disabled") -> "Disabled"
            else -> "Unknown"
        }
    }

    fun parseAudioServiceFound(serviceCheckOutput: String): Boolean {
        val lower = serviceCheckOutput.lowercase()
        return lower.contains(": found") && !lower.contains("not found")
    }

    /**
     * Pure-Kotlin route resolution avoiding false-positive ROOT_AUDIOPOLICY or ALSA_LOOPBACK
     * reports when binder, AudioService, APK path, or tinyplay are missing.
     */
    fun resolveRouteMode(
        appProcessReady: Boolean,
        apkPathPresent: Boolean,
        binderReady: Boolean,
        audioServiceReady: Boolean,
        loopbackCardIndex: Int?,
        tinyplayAvailable: Boolean
    ): VoiceChatRouteMode {
        return when {
            appProcessReady && apkPathPresent && binderReady && audioServiceReady ->
                VoiceChatRouteMode.ROOT_AUDIOPOLICY
            loopbackCardIndex != null && tinyplayAvailable ->
                VoiceChatRouteMode.ALSA_LOOPBACK
            else -> VoiceChatRouteMode.SPEAKER_FALLBACK
        }
    }
}

class RootChecker(
    private val prefs: AppPreferences? = null,
    private val context: Context? = null
) {
    private val _rootState = MutableStateFlow(RootAccessState.CHECKING)
    val rootState: StateFlow<RootAccessState> = _rootState.asStateFlow()

    private val _audioCapabilities = MutableStateFlow(RootAudioCapabilities())
    val audioCapabilities: StateFlow<RootAudioCapabilities> = _audioCapabilities.asStateFlow()

    private val _isProbing = MutableStateFlow(false)
    val isProbing: StateFlow<Boolean> = _isProbing.asStateFlow()

    private val savedMicValues = ConcurrentHashMap<String, String>()

    @Volatile
    var resolvedSuPath: String? = null
        private set

    @Volatile
    var lastSuRetryCount: Int = 0
        private set

    val isRootGranted: Boolean
        get() = _rootState.value == RootAccessState.GRANTED

    val hasHardwareMicMuteControls: Boolean
        get() = _audioCapabilities.value.physicalMicControls.isNotEmpty()

    suspend fun checkRootAccess(): RootAccessState =
        checkRootAccessWithBackoff(reason = "direct_check")

    suspend fun checkRootAccessWithBackoff(
        reason: String = "startup",
        maxAttempts: Int = SuReadinessBackoffPolicy.MAX_ATTEMPTS
    ): RootAccessState = withContext(Dispatchers.IO) {
        val clampedMax = maxAttempts.coerceIn(1, SuReadinessBackoffPolicy.MAX_ATTEMPTS)
        if (!isRootGranted) {
            _rootState.value = RootAccessState.CHECKING
        }

        var suBinary: String? = null
        var attemptUsed = 0
        for (attemptIdx in 0 until clampedMax) {
            attemptUsed = attemptIdx + 1
            suBinary = resolveSuBinary()
            if (suBinary != null) {
                break
            }
            if (SuReadinessBackoffPolicy.shouldRetry(attemptIdx, clampedMax, granted = false)) {
                val backoffMs = SuReadinessBackoffPolicy.delayMsForAttempt(attemptUsed)
                DiagnosticLogger.info(
                    "ROOT",
                    "su not ready ($reason) attempt $attemptUsed/$clampedMax — retrying in ${backoffMs}ms"
                )
                delay(backoffMs)
            }
        }

        lastSuRetryCount = attemptUsed
        resolvedSuPath = suBinary
        val granted = suBinary != null
        val state = if (granted) RootAccessState.GRANTED else RootAccessState.DENIED
        _rootState.value = state
        if (granted) {
            DiagnosticLogger.ok(
                "ROOT",
                "Superuser (su) granted via $suBinary (reason=$reason, attempts=$attemptUsed/$clampedMax)"
            )
            probeAudioRoutingCapabilitiesInternal()
        } else {
            val selinuxHint = _audioCapabilities.value.selinuxMode.takeIf { it != "Unknown" }
                ?: "Enforcing/Unknown"
            DiagnosticLogger.warn(
                "ROOT",
                "Superuser (su) unavailable after $attemptUsed/$clampedMax attempts (reason=$reason, selinux=$selinuxHint, fallback=non-latching speaker/retryable)"
            )
            _audioCapabilities.value = RootAudioCapabilities(
                routeMode = VoiceChatRouteMode.BLOCKED_NO_ROOT,
                selinuxMode = selinuxHint,
                lastProbeTimestampMs = System.currentTimeMillis(),
                summaryLabel = "Root Pending / Retryable",
                diagnosticDetail = "su unavailable after $attemptUsed/$clampedMax attempts ($reason). Tap Re-probe or Test Injection to retry."
            )
        }
        state
    }

    fun markCheckingSkippedForNonRoot() {
        if (!isRootGranted) {
            _rootState.value = RootAccessState.DENIED
            _audioCapabilities.value = RootAudioCapabilities(
                routeMode = VoiceChatRouteMode.BLOCKED_NO_ROOT,
                summaryLabel = "Non-Root Mode",
                diagnosticDetail = "Using Non-Root / Shizuku configuration."
            )
        }
    }

    private fun resolveSuBinary(): String? {
        for (candidate in RootAudioParser.SU_CANDIDATE_PATHS) {
            if (candidate != "su" && !File(candidate).exists()) {
                continue
            }
            val res = executeWithBinary(candidate, "id")
            if (res.first == 0 && res.second.contains("uid=0")) {
                return candidate
            }
        }
        return null
    }

    fun getAppApkPath(): String {
        val dir = context?.applicationInfo?.sourceDir
        if (!dir.isNullOrBlank() && File(dir).exists()) {
            return dir
        }
        val pkg = context?.packageName ?: "com.jrs.ffvoice"
        val pmOut = executeSuCommand("pm path $pkg 2>/dev/null").second
        return pmOut.lineSequence()
            .map { it.trim().removePrefix("package:") }
            .firstOrNull { it.endsWith(".apk") }
            .orEmpty()
    }

    suspend fun probeAudioRoutingCapabilities(): RootAudioCapabilities = withContext(Dispatchers.IO) {
        _isProbing.value = true
        try {
            if (!isRootGranted) {
                val state = checkRootAccessWithBackoff(reason = "re-probe")
                if (state != RootAccessState.GRANTED) {
                    val blocked = _audioCapabilities.value
                    DiagnosticLogger.warn(
                        "ROOT",
                        "Re-probe completed without su (attempts=$lastSuRetryCount, selinux=${blocked.selinuxMode})"
                    )
                    return@withContext blocked
                }
            }
            probeAudioRoutingCapabilitiesInternal()
        } finally {
            _isProbing.value = false
        }
    }

    private fun probeAudioRoutingCapabilitiesInternal(): RootAudioCapabilities {
        val suBin = resolvedSuPath ?: resolveSuBinary().also { resolvedSuPath = it } ?: "su"
        val pkg = context?.packageName ?: "com.jrs.ffvoice"
        executeSuCommand(
            "appops set $pkg RECORD_AUDIO allow 2>/dev/null; " +
                "appops set $pkg MODIFY_AUDIO_SETTINGS allow 2>/dev/null; " +
                "appops set $pkg MODIFY_AUDIO_ROUTING allow 2>/dev/null; true"
        )

        // Environment health checks: SELinux, /dev/binder, and AudioService registration
        val selinuxRaw = executeSuCommand("getenforce 2>/dev/null || cat /sys/fs/selinux/enforce 2>/dev/null").second
        val selinuxMode = when (selinuxRaw.trim()) {
            "1" -> "Enforcing"
            "0" -> "Permissive"
            else -> RootAudioParser.parseSelinuxMode(selinuxRaw)
        }
        val binderReady = executeSuCommand("test -c /dev/binder || test -c /dev/vndbinder || test -e /dev/binderfs/binder").first == 0
        val audioServiceOut = executeSuCommand("service check audio 2>/dev/null").second
        val audioPolicyOut = executeSuCommand("service check media.audio_policy 2>/dev/null").second
        val audioFlingerOut = executeSuCommand("service check media.audio_flinger 2>/dev/null").second
        val audioServiceFound = RootAudioParser.parseAudioServiceFound(audioServiceOut)
        val audioPolicyFound = RootAudioParser.parseAudioServiceFound(audioPolicyOut)
        val audioFlingerFound = RootAudioParser.parseAudioServiceFound(audioFlingerOut)
        val audioServerPidRes = executeSuCommand("pidof audioserver 2>/dev/null")
        val audioServerPid = audioServerPidRes.second.trim()
            .split(Regex("\\s+"))
            .firstOrNull { it.isNotEmpty() && it.all(Char::isDigit) }
        val audioServerRunning = audioServerPidRes.first == 0 && audioServerPid != null
        val audioServiceReady = audioServiceFound && audioPolicyFound && audioFlingerFound

        val appProcessCheck = executeSuCommand("test -x /system/bin/app_process || test -x /system/bin/app_process64 || command -v app_process")
        val apkPath = getAppApkPath()
        val appProcessReady = appProcessCheck.first == 0
        val appProcessAvailable = appProcessReady && apkPath.isNotBlank() && binderReady && audioServiceReady

        val isTempRootShizuku = prefs?.privilegeMode?.value == PrivilegeModePreference.SHIZUKU
        var cardsOutput = executeSuCommand("cat /proc/asound/cards 2>/dev/null").second
        var loopbackIdx = RootAudioParser.parseLoopbackCardIndex(cardsOutput)
        if (loopbackIdx == null && !isTempRootShizuku) {
            executeSuCommand("modprobe snd-aloop 2>/dev/null; true")
            cardsOutput = executeSuCommand("cat /proc/asound/cards 2>/dev/null").second
            loopbackIdx = RootAudioParser.parseLoopbackCardIndex(cardsOutput)
        }

        val tinyplayPath = findBinaryPath("tinyplay")
        val tinymixPath = findBinaryPath("tinymix")

        val mixOut = if (tinymixPath != null) {
            executeSuCommand("\"$tinymixPath\" 2>/dev/null | head -n 220").second
        } else {
            ""
        }
        val halUplinkControl = if (mixOut.isNotBlank()) {
            RootAudioParser.parseIncallOrUplinkControl(mixOut)
        } else {
            null
        }
        val micControls = if (mixOut.isNotBlank()) {
            RootAudioParser.parsePhysicalMicControls(mixOut)
        } else {
            emptyList()
        }
        micControls.forEach { ctrl ->
            val cleanVal = ctrl.currentValue.substringBefore('(').trim()
            if (cleanVal.isNotBlank() && cleanVal != "0" && !cleanVal.equals("Off", ignoreCase = true)) {
                savedMicValues.putIfAbsent(ctrl.name, cleanVal)
            }
        }

        val mode = RootAudioParser.resolveRouteMode(
            appProcessReady = appProcessReady,
            apkPathPresent = apkPath.isNotBlank(),
            binderReady = binderReady,
            audioServiceReady = audioServiceReady,
            loopbackCardIndex = loopbackIdx,
            tinyplayAvailable = !tinyplayPath.isNullOrBlank()
        )

        val summary = when (mode) {
            VoiceChatRouteMode.ROOT_AUDIOPOLICY -> "Root AudioPolicy (su + app_process)"
            VoiceChatRouteMode.ALSA_LOOPBACK -> "ALSA Loopback Ready (Card $loopbackIdx)"
            VoiceChatRouteMode.SPEAKER_FALLBACK -> "Speaker Mode Fallback"
            VoiceChatRouteMode.BLOCKED_NO_ROOT -> "Root Required"
        }

        val envWarnings = buildList {
            if (!binderReady) add("binder node missing (/dev/binder)")
            if (!audioServiceFound) {
                add(
                    if (audioServerRunning) {
                        "audio service unregistered (SELinux/binder blocked)"
                    } else {
                        "audioserver not running"
                    }
                )
            }
            if (!audioPolicyFound) add("media.audio_policy binder missing")
            if (!audioFlingerFound) add("media.audio_flinger binder missing")
            if (selinuxMode == "Enforcing") add("SELinux Enforcing (AudioPolicy may be restricted)")
            if (apkPath.isBlank()) add("APK sourceDir unavailable")
            if (loopbackIdx == null) add("ALSA snd-aloop card missing")
            if (tinyplayPath == null) add("tinyplay binary missing")
        }

        val detail = buildString {
            append("su: ").append(suBin)
            append(" • app_process: ").append(if (appProcessAvailable) "Ready" else "Unavailable")
            append("\nSELinux: ").append(selinuxMode)
            append(" • Binder: ").append(if (binderReady) "OK" else "Missing")
            append(" • audioserver: ").append(audioServerPid ?: "Down")
            append("\nAudioPolicy: ").append(if (audioPolicyFound) "OK" else "Missing")
            append(" • AudioFlinger: ").append(if (audioFlingerFound) "OK" else "Missing")
            append("\nLoopback Card: ").append(loopbackIdx?.let { "Card $it" } ?: "Not detected")
            append(" • tinyplay: ").append(tinyplayPath ?: "Missing")
            append(" • tinymix: ").append(tinymixPath ?: "Missing")
            append("\nHW Mic Controls: ").append(
                if (micControls.isNotEmpty()) "${micControls.size} detected" else "Managed via AudioPolicy"
            )
            if (envWarnings.isNotEmpty()) {
                append("\nEnv Notes: ").append(envWarnings.joinToString(", "))
            }
        }

        val now = System.currentTimeMillis()
        val caps = RootAudioCapabilities(
            routeMode = mode,
            suBinaryPath = suBin,
            appProcessAvailable = appProcessAvailable,
            selinuxMode = selinuxMode,
            binderReady = binderReady,
            audioServiceReady = audioServiceReady,
            audioPolicyServiceOk = audioPolicyFound,
            audioFlingerOk = audioFlingerFound,
            audioServerPid = audioServerPid,
            loopbackCardIndex = loopbackIdx,
            tinyplayPath = tinyplayPath,
            tinymixPath = tinymixPath,
            halUplinkControlName = halUplinkControl,
            physicalMicControls = micControls,
            lastProbeTimestampMs = now,
            summaryLabel = summary,
            diagnosticDetail = detail
        )
        _audioCapabilities.value = caps
        DiagnosticLogger.info(
            "ROOT",
            "Probe complete: mode=${mode.name} su=$suBin selinux=$selinuxMode binder=$binderReady " +
                "audioserver=${audioServerPid ?: "none"} audio=$audioServiceFound policy=$audioPolicyFound " +
                "flinger=$audioFlingerFound loopback=${loopbackIdx ?: "none"} tinyplay=${tinyplayPath != null} tinymix=${tinymixPath != null}"
        )
        return caps
    }

    private fun findBinaryPath(binaryName: String): String? {
        val out = executeSuCommand(
            "for p in /vendor/bin/$binaryName /system/bin/$binaryName /system/xbin/$binaryName; do " +
                "if [ -x \"\$p\" ]; then echo \"\$p\"; break; fi; " +
                "done; command -v $binaryName 2>/dev/null"
        ).second
        return out.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("/") && it.endsWith(binaryName) }
    }

    fun startLoopbackPlayback(wavFile: File, caps: RootAudioCapabilities): Process? {
        if (!isRootGranted) return null
        val suBin = resolvedSuPath ?: "su"
        val cardIdx = caps.loopbackCardIndex ?: return null
        val tinyplay = caps.tinyplayPath ?: return null
        val safePath = wavFile.absolutePath.replace("'", "")
        return try {
            ProcessBuilder(suBin, "-c", "\"$tinyplay\" \"$safePath\" -D $cardIdx -d 0")
                .redirectErrorStream(true)
                .start()
        } catch (_: Throwable) {
            null
        }
    }

    fun stopLoopbackPlayback(process: Process?, wavFile: File?) {
        try {
            process?.destroyForcibly()
        } catch (_: Throwable) {
        }
        val name = wavFile?.name
        if (!name.isNullOrBlank() && isRootGranted) {
            val safeName = name.replace("'", "")
            executeSuCommand("pkill -f '$safeName' 2>/dev/null; true")
        }
    }

    private fun buildPhysicalMicMixerCommands(mutePhysicalMic: Boolean): String {
        val caps = _audioCapabilities.value
        val tinymix = caps.tinymixPath ?: return ""
        if (caps.physicalMicControls.isEmpty()) return ""

        val sb = StringBuilder()
        caps.physicalMicControls.forEach { ctrl ->
            val safeName = ctrl.name.replace("\"", "")
            if (mutePhysicalMic) {
                sb.append("\"$tinymix\" \"$safeName\" 0 2>/dev/null; ")
            } else {
                val restoreVal = savedMicValues[ctrl.name]
                    ?: if (ctrl.type == "BOOL") "1" else "84"
                val safeRestore = restoreVal.replace("\"", "")
                sb.append("\"$tinymix\" \"$safeName\" \"$safeRestore\" 2>/dev/null; ")
            }
        }
        return sb.toString()
    }

    suspend fun applyMicBlockState(blockMic: Boolean) = withContext(Dispatchers.IO) {
        if (!isRootGranted || prefs?.rootHalGuard?.value == false) return@withContext
        val micMixerCmd = buildPhysicalMicMixerCommands(mutePhysicalMic = blockMic)
        if (micMixerCmd.isNotBlank()) {
            executeSuCommand("$micMixerCmd true")
        }
    }

    suspend fun applyAlsaUplinkState(injecting: Boolean, keepLiveMicOn: Boolean) =
        withContext(Dispatchers.IO) {
            if (!isRootGranted || prefs?.rootHalGuard?.value == false) return@withContext
            val injectFlag = if (injecting) "1" else "0"
            val caps = _audioCapabilities.value
            val uplinkCmd = if (caps.tinymixPath != null && caps.halUplinkControlName != null) {
                val safeCtrl = caps.halUplinkControlName.replace("\"", "")
                "\"${caps.tinymixPath}\" \"$safeCtrl\" $injectFlag 2>/dev/null; "
            } else {
                ""
            }
            val micMixerCmd = buildPhysicalMicMixerCommands(mutePhysicalMic = !keepLiveMicOn)
            val combined = (uplinkCmd + micMixerCmd).trim()
            if (combined.isNotBlank()) {
                executeSuCommand("$combined true")
            }
        }

    suspend fun restoreHardwareMicCleanly() = withContext(Dispatchers.IO) {
        if (!isRootGranted) return@withContext
        val caps = _audioCapabilities.value
        val uplinkReset = if (caps.tinymixPath != null && caps.halUplinkControlName != null) {
            val safeCtrl = caps.halUplinkControlName.replace("\"", "")
            "\"${caps.tinymixPath}\" \"$safeCtrl\" 0 2>/dev/null; "
        } else {
            ""
        }
        val micRestoreCmd = buildPhysicalMicMixerCommands(mutePhysicalMic = false)
        val combined = (uplinkReset + micRestoreCmd).trim()
        if (combined.isNotBlank()) {
            executeSuCommand("$combined true")
        }
    }

    fun executeSuCommand(command: String): Pair<Int, String> {
        val binary = resolvedSuPath ?: "su"
        return executeWithBinary(binary, command)
    }

    private fun executeWithBinary(suBinary: String, command: String): Pair<Int, String> {
        return try {
            val process = ProcessBuilder(suBinary, "-c", command)
                .redirectErrorStream(true)
                .start()
            val output = BufferedReader(InputStreamReader(process.inputStream)).use { it.readText() }
            val completed = process.waitFor(4500L, TimeUnit.MILLISECONDS)
            val exitCode = if (completed) process.exitValue() else {
                process.destroyForcibly()
                -1
            }
            Pair(exitCode, output.take(4096))
        } catch (t: Throwable) {
            Pair(-1, t.message ?: "su failed")
        }
    }
}
