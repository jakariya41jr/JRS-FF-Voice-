package com.example.system

import com.example.data.prefs.AppPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.ConcurrentHashMap

enum class RootAccessState {
    CHECKING,
    GRANTED,
    DENIED
}

enum class VoiceChatRouteMode {
    BLOCKED_NO_ROOT,
    ALSA_LOOPBACK,
    HAL_INCALL_MIX,
    LOCAL_COMM_FALLBACK
}

data class TinymixControlInfo(
    val name: String,
    val type: String,
    val currentValue: String
)

data class RootAudioCapabilities(
    val routeMode: VoiceChatRouteMode = VoiceChatRouteMode.BLOCKED_NO_ROOT,
    val loopbackCardIndex: Int? = null,
    val tinyplayPath: String? = null,
    val tinymixPath: String? = null,
    val incallMusicPropSupported: Boolean = false,
    val halUplinkControlName: String? = null,
    val physicalMicControls: List<TinymixControlInfo> = emptyList(),
    val summaryLabel: String = "Root Required",
    val diagnosticDetail: String = "Grant root access to probe ALSA loopback & HAL uplink routing."
)

object RootAudioParser {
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
}

class RootChecker(private val prefs: AppPreferences? = null) {
    private val _rootState = MutableStateFlow(RootAccessState.CHECKING)
    val rootState: StateFlow<RootAccessState> = _rootState.asStateFlow()

    private val _audioCapabilities = MutableStateFlow(RootAudioCapabilities())
    val audioCapabilities: StateFlow<RootAudioCapabilities> = _audioCapabilities.asStateFlow()

    private val savedMicValues = ConcurrentHashMap<String, String>()

    val isRootGranted: Boolean
        get() = _rootState.value == RootAccessState.GRANTED

    val hasHardwareMicMuteControls: Boolean
        get() = _audioCapabilities.value.physicalMicControls.isNotEmpty()

    suspend fun checkRootAccess(): RootAccessState = withContext(Dispatchers.IO) {
        _rootState.value = RootAccessState.CHECKING
        val result = executeSuCommand("id")
        val granted = result.first == 0 && result.second.contains("uid=0")
        val state = if (granted) RootAccessState.GRANTED else RootAccessState.DENIED
        _rootState.value = state
        if (granted) {
            probeAudioRoutingCapabilitiesInternal()
        } else {
            _audioCapabilities.value = RootAudioCapabilities(
                routeMode = VoiceChatRouteMode.BLOCKED_NO_ROOT,
                summaryLabel = "Root Required",
                diagnosticDetail = "Superuser (su) permission denied or unavailable."
            )
        }
        state
    }

    suspend fun probeAudioRoutingCapabilities(): RootAudioCapabilities = withContext(Dispatchers.IO) {
        if (!isRootGranted) {
            val blocked = RootAudioCapabilities(
                routeMode = VoiceChatRouteMode.BLOCKED_NO_ROOT,
                summaryLabel = "Root Required",
                diagnosticDetail = "Grant root access first."
            )
            _audioCapabilities.value = blocked
            return@withContext blocked
        }
        probeAudioRoutingCapabilitiesInternal()
    }

    private fun probeAudioRoutingCapabilitiesInternal(): RootAudioCapabilities {
        executeSuCommand("appops set com.jrs.ffvoice MODIFY_AUDIO_SETTINGS allow 2>/dev/null; true")

        var cardsOutput = executeSuCommand("cat /proc/asound/cards 2>/dev/null").second
        var loopbackIdx = RootAudioParser.parseLoopbackCardIndex(cardsOutput)
        if (loopbackIdx == null) {
            executeSuCommand("modprobe snd-aloop 2>/dev/null; true")
            cardsOutput = executeSuCommand("cat /proc/asound/cards 2>/dev/null").second
            loopbackIdx = RootAudioParser.parseLoopbackCardIndex(cardsOutput)
        }

        val tinyplayPath = findBinaryPath("tinyplay")
        val tinymixPath = findBinaryPath("tinymix")

        val propsOut = executeSuCommand(
            "getprop vendor.audio.feature.incall_music.enable; " +
                "getprop ro.vendor.audio.incall_music; " +
                "getprop persist.vendor.audio.incall_music"
        ).second.lowercase()
        val incallProp = propsOut.contains("true") || propsOut.contains("1")

        val mixOut = if (tinymixPath != null) {
            executeSuCommand("$tinymixPath 2>/dev/null | head -n 220").second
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

        val mode = when {
            loopbackIdx != null && tinyplayPath != null -> VoiceChatRouteMode.ALSA_LOOPBACK
            incallProp || halUplinkControl != null -> VoiceChatRouteMode.HAL_INCALL_MIX
            else -> VoiceChatRouteMode.LOCAL_COMM_FALLBACK
        }

        val summary = when (mode) {
            VoiceChatRouteMode.ALSA_LOOPBACK -> "ALSA Loopback Ready (Card $loopbackIdx)"
            VoiceChatRouteMode.HAL_INCALL_MIX -> "HAL Uplink Mix Active"
            VoiceChatRouteMode.LOCAL_COMM_FALLBACK -> "Comm Mode Routing (Root Active)"
            VoiceChatRouteMode.BLOCKED_NO_ROOT -> "Root Required"
        }

        val detail = buildString {
            append("Loopback Card: ").append(loopbackIdx?.let { "Card $it" } ?: "Not detected")
            append(" • tinyplay: ").append(tinyplayPath ?: "Missing")
            append(" • tinymix: ").append(tinymixPath ?: "Missing")
            append("\nHW Mic Mute Controls: ").append(
                if (micControls.isNotEmpty()) "${micControls.size} detected" else "None (using AudioFlinger + HAL props)"
            )
            append(" • HAL Uplink: ").append(
                when {
                    halUplinkControl != null -> halUplinkControl
                    incallProp -> "incall_music=true"
                    else -> "incall_music parameter fallback"
                }
            )
        }

        val caps = RootAudioCapabilities(
            routeMode = mode,
            loopbackCardIndex = loopbackIdx,
            tinyplayPath = tinyplayPath,
            tinymixPath = tinymixPath,
            incallMusicPropSupported = incallProp,
            halUplinkControlName = halUplinkControl,
            physicalMicControls = micControls,
            summaryLabel = summary,
            diagnosticDetail = detail
        )
        _audioCapabilities.value = caps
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
        val cardIdx = caps.loopbackCardIndex ?: return null
        val tinyplay = caps.tinyplayPath ?: return null
        val safePath = wavFile.absolutePath.replace("'", "")
        return try {
            ProcessBuilder("su", "-c", "\"$tinyplay\" \"$safePath\" -D $cardIdx -d 0")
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
                val offVal = if (ctrl.type == "BOOL") "0" else "0"
                sb.append("\"$tinymix\" \"$safeName\" $offVal 2>/dev/null; ")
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
        val muteProp = if (blockMic) "1" else "0"
        val micMixerCmd = buildPhysicalMicMixerCommands(mutePhysicalMic = blockMic)
        executeSuCommand(
            micMixerCmd +
                "setprop persist.vendor.audio.mic_block $muteProp 2>/dev/null; " +
                "setprop vendor.audio.mic.mute $muteProp 2>/dev/null; true"
        )
    }

    suspend fun applySoundboardInjectionState(injecting: Boolean, keepLiveMicOn: Boolean) =
        withContext(Dispatchers.IO) {
            if (!isRootGranted || prefs?.rootHalGuard?.value == false) return@withContext
            val injectFlag = if (injecting) "1" else "0"
            val micFlag = if (keepLiveMicOn) "0" else "1"
            val caps = _audioCapabilities.value
            val uplinkCmd = if (caps.tinymixPath != null && caps.halUplinkControlName != null) {
                val safeCtrl = caps.halUplinkControlName.replace("\"", "")
                "\"${caps.tinymixPath}\" \"$safeCtrl\" $injectFlag 2>/dev/null; "
            } else {
                ""
            }
            val micMixerCmd = buildPhysicalMicMixerCommands(mutePhysicalMic = !keepLiveMicOn)
            executeSuCommand(
                uplinkCmd +
                    micMixerCmd +
                    "setprop vendor.audio.voice_inject $injectFlag 2>/dev/null; " +
                    "setprop vendor.audio.mic.mute $micFlag 2>/dev/null; true"
            )
        }

    suspend fun resetAudioRoutingCleanly() = withContext(Dispatchers.IO) {
        if (!isRootGranted) return@withContext
        val caps = _audioCapabilities.value
        val uplinkReset = if (caps.tinymixPath != null && caps.halUplinkControlName != null) {
            val safeCtrl = caps.halUplinkControlName.replace("\"", "")
            "\"${caps.tinymixPath}\" \"$safeCtrl\" 0 2>/dev/null; "
        } else {
            ""
        }
        val micMuteCmd = buildPhysicalMicMixerCommands(mutePhysicalMic = true)
        executeSuCommand(
            uplinkReset +
                micMuteCmd +
                "setprop vendor.audio.voice_inject 0 2>/dev/null; " +
                "setprop vendor.audio.mic.mute 1 2>/dev/null; true"
        )
    }

    private fun executeSuCommand(command: String): Pair<Int, String> {
        return try {
            val process = ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start()
            val output = BufferedReader(InputStreamReader(process.inputStream)).use { it.readText() }
            val exitCode = process.waitFor()
            Pair(exitCode, output.take(4096))
        } catch (t: Throwable) {
            Pair(-1, t.message ?: "su failed")
        }
    }
}
