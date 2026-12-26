package com.example.audio

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.example.system.DiagnosticLogger
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Isolated non-root Shizuku backend implementing [AudioInjectorEngine].
 *
 * Isolation guarantees:
 * - Writes diagnostics strictly to its own `filesDir/logs/shizuku_inject.log`.
 * - Uses atomic `cmd.tmp -> cmd` file IPC inside `filesDir/shizuku_ipc/` (never touches Root pipes).
 * - Tracks and stops only its own exact process handle / numeric PID (never broad `pkill`).
 * - Contains every SecurityException, RemoteException, or binder failure inside Shizuku state
 *   and returns [AudioEngineStartResult.FallbackRequired] so Speaker mode takes over seamlessly.
 */
class ShizukuAudioInjectorEngine(
    context: Context
) : AudioInjectorEngine {

    override val backendType: AudioBackendType = AudioBackendType.SHIZUKU

    private val appContext = context.applicationContext
    private val ipcDir = File(appContext.filesDir, "shizuku_ipc").apply { mkdirs() }
    private val logDir = File(appContext.filesDir, "logs").apply { mkdirs() }
    private val shizukuLogFile = File(logDir, ShizukuCommandProtocol.LOG_FILE_NAME)
    private val pidFile = File(ipcDir, ShizukuCommandProtocol.PID_FILE_NAME)
    private val cmdTmpFile = File(ipcDir, ShizukuCommandProtocol.CMD_TMP_FILE_NAME)
    private val cmdFile = File(ipcDir, ShizukuCommandProtocol.CMD_FILE_NAME)

    private val stateLock = Any()
    private val running = AtomicBoolean(false)
    private val intentionalStop = AtomicBoolean(false)
    private val logLock = Any()

    @Volatile
    private var activeProcess: Process? = null

    @Volatile
    private var trackedPid: Int? = null

    @Volatile
    private var readerThread: Thread? = null

    @Volatile
    private var cachedSampleRate: Int = 48000

    @Volatile
    private var cachedError: String? = null

    @Volatile
    private var lastPongAtMs: Long = 0L

    override var onUnexpectedDrop: ((String) -> Unit)? = null

    override val isRunning: Boolean
        get() = running.get() && runCatching { activeProcess?.isAlive == true }.getOrDefault(false)

    override val activeSampleRate: Int
        get() = cachedSampleRate

    override val lastError: String?
        get() = cachedError

    val lastHeartbeatPongMs: Long
        get() = lastPongAtMs

    override fun getLogFile(): File = shizukuLogFile

    override fun start(config: AudioEngineStartConfig): AudioEngineStartResult {
        resetStaleState()
        intentionalStop.set(false)

        return try {
            val binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
            if (!binderAlive) {
                return failForFallback("Shizuku service is not running (binder unavailable).")
            }

            val permGranted = runCatching {
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            }.getOrDefault(false)
            if (!permGranted) {
                return failForFallback("Shizuku permission has not been granted.")
            }

            if (config.apkPath.isBlank()) {
                return failForFallback("App APK path unavailable for Shizuku shell process.")
            }

            val binderUid = runCatching { Shizuku.getUid() }.getOrNull()
            val sdkInfo = "SDK=${Build.VERSION.SDK_INT}/${Build.VERSION.RELEASE.orEmpty().ifBlank { "?" }}"
            val uidInfo = "binderUid=${binderUid?.toString() ?: "unknown"}"

            ipcDir.mkdirs()
            val safeApk = config.apkPath.replace("'", "")
            val safePkg = config.appPackage.replace(Regex("[^a-zA-Z0-9._]"), "").ifEmpty { "-" }
            val safeIpc = ipcDir.absolutePath.replace("'", "")
            val safeLog = shizukuLogFile.absolutePath.replace("'", "")

            val shellCommand =
                "export CLASSPATH='$safeApk'; exec app_process /system/bin " +
                    "com.example.audio.ShizukuAudioPolicyProcess " +
                    "${config.preferredSampleRate} $safePkg '$safeIpc' '$safeLog'"

            appendLog("INFO", "Launching isolated Shizuku app_process ($sdkInfo, $uidInfo, rate=${config.preferredSampleRate}Hz)")

            val spawned = try {
                launchShizukuShellProcess(shellCommand)
            } catch (se: SecurityException) {
                return failForFallback(
                    "Shizuku denied process launch ($sdkInfo, $uidInfo): ${ShizukuDiagFormatter.formatExceptionSummary(se)}"
                )
            } catch (t: Throwable) {
                return failForFallback(
                    "Shizuku.newProcess unavailable ($sdkInfo, $uidInfo): ${ShizukuDiagFormatter.formatExceptionSummary(t)}"
                )
            }

            if (spawned == null) {
                return failForFallback("Shizuku.newProcess returned null ($sdkInfo, $uidInfo).")
            }

            val readyLatch = CountDownLatch(1)
            var result: AudioEngineStartResult? = null
            val collected = ArrayList<String>(8)

            val reader = Thread {
                try {
                    BufferedReader(InputStreamReader(spawned.inputStream)).use { br ->
                        while (true) {
                            val line = br.readLine() ?: break
                            val trimmed = line.trim()
                            if (trimmed.isEmpty()) continue
                            when {
                                trimmed.startsWith("READY:SHIZUKU:") -> {
                                    val parts = trimmed.split(':')
                                    val rate = parts.getOrNull(2)?.toIntOrNull() ?: config.preferredSampleRate
                                    val pid = ShizukuCommandProtocol.isValidPid(parts.getOrNull(3))
                                    cachedSampleRate = rate
                                    trackedPid = pid
                                    cachedError = null
                                    result = AudioEngineStartResult.Ready(
                                        backend = AudioBackendType.SHIZUKU,
                                        sampleRate = rate,
                                        detail = "Shizuku AudioPolicy active (${rate} Hz, pid=${pid ?: "?"})"
                                    )
                                    readyLatch.countDown()
                                }
                                trimmed.startsWith("FAILED:") -> {
                                    val reason = trimmed.removePrefix("FAILED:")
                                        .removePrefix("SECURITY:")
                                        .trim()
                                        .ifEmpty { "Shizuku AudioPolicy unavailable on this ROM" }
                                    result = AudioEngineStartResult.FallbackRequired(
                                        backend = AudioBackendType.SHIZUKU,
                                        reason = reason
                                    )
                                    readyLatch.countDown()
                                }
                                trimmed == "PONG" -> {
                                    lastPongAtMs = System.currentTimeMillis()
                                }
                                trimmed == "STOPPED" -> {
                                    if (collected.size < 8) {
                                        collected.add("Shizuku process reported STOPPED")
                                    }
                                }
                                trimmed.startsWith("LOG:") -> {
                                    appendLog("PROC", trimmed.removePrefix("LOG:").trim())
                                }
                                collected.size < 8 -> {
                                    collected.add(trimmed.take(200))
                                    appendLog("INFO", "proc: $trimmed")
                                }
                            }
                        }
                    }
                } catch (t: Throwable) {
                    appendLog("WARN", "Shizuku stdout reader error: ${t.javaClass.simpleName}: ${t.message}")
                } finally {
                    val wasReady = result is AudioEngineStartResult.Ready
                    val wasRunning = running.getAndSet(false)
                    if (result == null) {
                        val detail = if (collected.isNotEmpty()) {
                            collected.joinToString(" | ").take(200)
                        } else {
                            "Shizuku AudioPolicy process exited before READY"
                        }
                        result = AudioEngineStartResult.FallbackRequired(
                            backend = AudioBackendType.SHIZUKU,
                            reason = detail
                        )
                        readyLatch.countDown()
                    } else if ((wasRunning || wasReady) && !intentionalStop.get()) {
                        val dropReason = collected.lastOrNull() ?: "Shizuku AudioPolicy process disconnected"
                        cachedError = dropReason
                        appendLog("WARN", "Unexpected Shizuku drop: $dropReason")
                        onUnexpectedDrop?.invoke(dropReason)
                    }
                }
            }.apply {
                name = "JrsShizukuStdoutReader"
                isDaemon = true
                start()
            }

            val signaled = try {
                readyLatch.await(4200L, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                false
            }

            val finalResult = if (!signaled) {
                AudioEngineStartResult.FallbackRequired(
                    backend = AudioBackendType.SHIZUKU,
                    reason = "Timed out waiting for Shizuku AudioPolicy registration"
                )
            } else {
                result ?: AudioEngineStartResult.FallbackRequired(
                    backend = AudioBackendType.SHIZUKU,
                    reason = "Shizuku AudioPolicy failed to initialize"
                )
            }

            if (finalResult is AudioEngineStartResult.Ready) {
                synchronized(stateLock) {
                    activeProcess = spawned
                    readerThread = reader
                    running.set(true)
                    if (trackedPid == null) {
                        trackedPid = readTrackedPidFromDisk()
                    }
                }
                appendLog("OK", "Shizuku engine ready (${finalResult.detail})")
                DiagnosticLogger.ok("SHIZUKU", finalResult.detail)
                finalResult
            } else {
                val reason = (finalResult as AudioEngineStartResult.FallbackRequired).reason
                cachedError = reason
                appendLog("WARN", "Shizuku fallback triggered: $reason")
                DiagnosticLogger.warn("SHIZUKU", "Fallback to Speaker: $reason")
                destroyProcessHandleSafely(spawned, readTrackedPidFromDisk())
                running.set(false)
                finalResult
            }
        } catch (se: SecurityException) {
            failForFallback(
                "Shizuku SecurityException (SDK=${Build.VERSION.SDK_INT}): ${ShizukuDiagFormatter.formatExceptionSummary(se)}"
            )
        } catch (t: Throwable) {
            failForFallback(
                "Shizuku error (SDK=${Build.VERSION.SDK_INT}): ${ShizukuDiagFormatter.formatExceptionSummary(t)}"
            )
        }
    }

    override fun updateMyVoice(myVoiceEnabled: Boolean) {
        if (!isRunning) return
        writeCommandAtomic(ShizukuIpcCommand.Config(myVoiceEnabled))
    }

    override fun sendPcm(
        samples: ShortArray,
        sampleCount: Int,
        srcSampleRate: Int,
        srcChannels: Int,
        myVoiceEnabled: Boolean,
        volumeGain: Float
    ) {
        // Shizuku backend uses isolated cmd.tmp -> cmd file IPC (WAV clips via playClipFile)
        // and never touches Root's stdin/stdout binary PCM pipe.
    }

    override fun playClipFile(wavFile: File, myVoiceEnabled: Boolean): Boolean {
        if (!isRunning || !wavFile.exists()) return false
        return writeCommandAtomic(ShizukuIpcCommand.PlayWav(myVoiceEnabled, wavFile.absolutePath))
    }

    override fun stopClip(myVoiceEnabled: Boolean) {
        if (!isRunning) return
        writeCommandAtomic(ShizukuIpcCommand.StopClip(myVoiceEnabled))
    }

    override fun sendPing(myVoiceEnabled: Boolean): Boolean {
        if (!isRunning) return false
        return writeCommandAtomic(ShizukuIpcCommand.Ping(myVoiceEnabled))
    }

    override fun stop() {
        intentionalStop.set(true)
        val procToClose: Process?
        val pidToClose: Int?
        synchronized(stateLock) {
            running.set(false)
            procToClose = activeProcess
            pidToClose = trackedPid ?: readTrackedPidFromDisk()
            activeProcess = null
            trackedPid = null
            readerThread = null
        }

        if (procToClose != null || pidToClose != null) {
            writeCommandAtomic(ShizukuIpcCommand.Shutdown)
            destroyProcessHandleSafely(procToClose, pidToClose)
        }
        cleanupIpcFiles()
    }

    override fun resetStaleState() {
        stop()
        cachedError = null
        lastPongAtMs = 0L
        cachedSampleRate = 48000
    }

    private fun failForFallback(reason: String): AudioEngineStartResult.FallbackRequired {
        cachedError = reason
        appendLog("WARN", reason)
        DiagnosticLogger.warn("SHIZUKU", reason)
        return AudioEngineStartResult.FallbackRequired(
            backend = AudioBackendType.SHIZUKU,
            reason = reason
        )
    }

    private fun writeCommandAtomic(command: ShizukuIpcCommand): Boolean {
        return try {
            ipcDir.mkdirs()
            val payload = ShizukuCommandProtocol.formatCommand(command)
            cmdTmpFile.writeText(payload, Charsets.UTF_8)
            val renamed = cmdTmpFile.renameTo(cmdFile)
            if (!renamed) {
                cmdFile.writeText(payload, Charsets.UTF_8)
                runCatching { cmdTmpFile.delete() }
            }
            true
        } catch (t: Throwable) {
            appendLog("WARN", "Failed to write Shizuku command: ${t.javaClass.simpleName}: ${t.message}")
            false
        }
    }

    private fun destroyProcessHandleSafely(proc: Process?, exactPid: Int?) {
        if (proc != null) {
            val exited = runCatching { proc.waitFor(450L, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            if (!exited) {
                runCatching { proc.destroyForcibly() }
            }
        }
        // Only terminate the exact numeric PID written by this Shizuku process — never broad pkill.
        if (exactPid != null && exactPid > 1) {
            runCatching {
                if (Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                    val killProc = launchShizukuShellProcess("kill $exactPid 2>/dev/null; true")
                    runCatching { killProc?.waitFor(400L, TimeUnit.MILLISECONDS) }
                    runCatching { killProc?.destroyForcibly() }
                }
            }
        }
    }

    private fun readTrackedPidFromDisk(): Int? {
        return runCatching {
            if (pidFile.exists()) ShizukuCommandProtocol.isValidPid(pidFile.readText(Charsets.UTF_8)) else null
        }.getOrNull()
    }

    private fun cleanupIpcFiles() {
        runCatching { if (cmdTmpFile.exists()) cmdTmpFile.delete() }
        runCatching { if (cmdFile.exists()) cmdFile.delete() }
        runCatching { if (pidFile.exists()) pidFile.delete() }
    }

    private fun launchShizukuShellProcess(shellCommand: String): Process? {
        val method = Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java
        )
        method.isAccessible = true
        return method.invoke(null, arrayOf("sh", "-c", shellCommand), null, null) as? Process
    }

    private fun appendLog(level: String, message: String) {
        val safeMsg = DiagnosticLogger.sanitize(message).take(600)
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
        synchronized(logLock) {
            runCatching {
                logDir.mkdirs()
                if (shizukuLogFile.exists() && shizukuLogFile.length() > MAX_LOG_BYTES) {
                    val kept = shizukuLogFile.readLines(Charsets.UTF_8).takeLast(120)
                    shizukuLogFile.writeText(kept.joinToString("\n") + "\n", Charsets.UTF_8)
                }
                shizukuLogFile.appendText("[$stamp] [$level] $safeMsg\n", Charsets.UTF_8)
            }
        }
    }

    companion object {
        private const val MAX_LOG_BYTES = 128L * 1024L
    }
}
