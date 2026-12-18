package com.example.system

import android.os.Process
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Shizuku UserService running in the privileged Shizuku process (UID 2000 ADB or 0 Root).
 * Executes shell commands on behalf of non-root users safely and deterministically.
 */
class ShizukuShellService : IShizukuShellService.Stub() {
    override fun destroy() {
        exitProcess(0)
    }

    override fun exec(command: String?): String {
        val cmd = command?.trim().orEmpty()
        if (cmd.isEmpty()) return "-1\nEmpty command"
        return try {
            val process = ProcessBuilder("sh", "-c", cmd)
                .redirectErrorStream(true)
                .start()
            val output = BufferedReader(InputStreamReader(process.inputStream)).use { it.readText() }
            val completed = process.waitFor(4500L, TimeUnit.MILLISECONDS)
            val exitCode = if (completed) process.exitValue() else {
                process.destroyForcibly()
                -1
            }
            "$exitCode\n${output.take(4096)}"
        } catch (t: Throwable) {
            "-1\n${t.message ?: "shizuku exec failed"}"
        }
    }

    override fun probeUid(): Int = Process.myUid()
}
