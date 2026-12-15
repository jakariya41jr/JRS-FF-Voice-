package com.example.system

import com.example.data.prefs.AppPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader

enum class RootAccessState {
    CHECKING,
    GRANTED,
    DENIED
}

class RootChecker(private val prefs: AppPreferences? = null) {
    private val _rootState = MutableStateFlow(RootAccessState.CHECKING)
    val rootState: StateFlow<RootAccessState> = _rootState.asStateFlow()

    val isRootGranted: Boolean
        get() = _rootState.value == RootAccessState.GRANTED

    suspend fun checkRootAccess(): RootAccessState = withContext(Dispatchers.IO) {
        _rootState.value = RootAccessState.CHECKING
        val result = executeSuCommand("id")
        val granted = result.first == 0 && result.second.contains("uid=0")
        val state = if (granted) RootAccessState.GRANTED else RootAccessState.DENIED
        _rootState.value = state
        state
    }

    suspend fun applyMicBlockState(blockMic: Boolean) = withContext(Dispatchers.IO) {
        if (!isRootGranted || prefs?.rootHalGuard?.value == false) return@withContext
        val muteProp = if (blockMic) "1" else "0"
        executeSuCommand(
            "setprop persist.vendor.audio.mic_block $muteProp 2>/dev/null; " +
                "setprop vendor.audio.mic.mute $muteProp 2>/dev/null; true"
        )
    }

    suspend fun applySoundboardInjectionState(injecting: Boolean, keepLiveMicOn: Boolean) =
        withContext(Dispatchers.IO) {
            if (!isRootGranted || prefs?.rootHalGuard?.value == false) return@withContext
            val injectFlag = if (injecting) "1" else "0"
            val micFlag = if (keepLiveMicOn) "0" else "1"
            executeSuCommand(
                "setprop vendor.audio.voice_inject $injectFlag 2>/dev/null; " +
                    "setprop vendor.audio.mic.mute $micFlag 2>/dev/null; true"
            )
        }

    suspend fun resetAudioRoutingCleanly() = withContext(Dispatchers.IO) {
        if (!isRootGranted) return@withContext
        executeSuCommand(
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
            Pair(exitCode, output.take(512))
        } catch (t: Throwable) {
            Pair(-1, t.message ?: "su failed")
        }
    }
}
