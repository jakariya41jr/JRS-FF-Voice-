package com.example.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.tanh

/**
 * Pure-Kotlin protocol helper for isolated Shizuku file-based command IPC (`cmd.tmp -> cmd`).
 * Completely separate from Root's stdin/stdout binary pipe.
 */
sealed class ShizukuIpcCommand {
    data class Config(val myVoiceEnabled: Boolean) : ShizukuIpcCommand()
    data class PlayWav(val myVoiceEnabled: Boolean, val wavPath: String) : ShizukuIpcCommand()
    data class StopClip(val myVoiceEnabled: Boolean) : ShizukuIpcCommand()
    data class Ping(val myVoiceEnabled: Boolean) : ShizukuIpcCommand()
    data object Shutdown : ShizukuIpcCommand()
}

object ShizukuCommandProtocol {
    const val CMD_FILE_NAME = "cmd"
    const val CMD_TMP_FILE_NAME = "cmd.tmp"
    const val PID_FILE_NAME = "shizuku_injector.pid"
    const val LOG_FILE_NAME = "shizuku_inject.log"

    fun formatCommand(cmd: ShizukuIpcCommand): String {
        return when (cmd) {
            is ShizukuIpcCommand.Config -> "CONFIG ${if (cmd.myVoiceEnabled) 1 else 0}"
            is ShizukuIpcCommand.PlayWav -> "PLAY_WAV ${if (cmd.myVoiceEnabled) 1 else 0} ${cmd.wavPath}"
            is ShizukuIpcCommand.StopClip -> "STOP_CLIP ${if (cmd.myVoiceEnabled) 1 else 0}"
            is ShizukuIpcCommand.Ping -> "PING ${if (cmd.myVoiceEnabled) 1 else 0}"
            ShizukuIpcCommand.Shutdown -> "SHUTDOWN"
        }
    }

    fun parseCommandLine(raw: String?): ShizukuIpcCommand? {
        val line = raw?.trim().orEmpty()
        if (line.isEmpty()) return null
        val firstSpace = line.indexOf(' ')
        val verb = if (firstSpace < 0) line else line.substring(0, firstSpace)
        val rest = if (firstSpace < 0) "" else line.substring(firstSpace + 1).trim()

        return when (verb.uppercase(Locale.US)) {
            "CONFIG" -> ShizukuIpcCommand.Config(rest == "1" || rest.equals("true", ignoreCase = true))
            "STOP_CLIP" -> ShizukuIpcCommand.StopClip(rest == "1" || rest.equals("true", ignoreCase = true))
            "PING" -> ShizukuIpcCommand.Ping(rest == "1" || rest.equals("true", ignoreCase = true))
            "SHUTDOWN" -> ShizukuIpcCommand.Shutdown
            "PLAY_WAV" -> {
                val argSplit = rest.indexOf(' ')
                if (argSplit <= 0) return null
                val voiceFlag = rest.substring(0, argSplit)
                val path = rest.substring(argSplit + 1).trim()
                if (path.isEmpty() || path.contains('\n') || path.contains('\r')) return null
                ShizukuIpcCommand.PlayWav(
                    myVoiceEnabled = voiceFlag == "1" || voiceFlag.equals("true", ignoreCase = true),
                    wavPath = path
                )
            }
            else -> null
        }
    }

    fun isValidPid(raw: String?): Int? {
        val pid = raw?.trim()?.toIntOrNull() ?: return null
        return if (pid > 1) pid else null
    }
}

/**
 * Pure-Kotlin formatter for structured diagnostics written to `shizuku_inject.log`.
 */
object ShizukuDiagFormatter {
    fun describeRegisterPolicyStatus(status: Int): String = when (status) {
        0 -> "SUCCESS(0)"
        -1 -> "ERROR(-1)"
        -2 -> "BAD_VALUE(-2)"
        -3 -> "INVALID_OPERATION(-3)"
        -4 -> "DEAD_OBJECT(-4)"
        else -> "STATUS($status)"
    }

    fun formatPolicyAttemptSummary(sdkInt: Int, uid: Int, rateHz: Int, status: Int): String {
        return "SDK=$sdkInt uid=$uid rate=${rateHz}Hz policyStatus=${describeRegisterPolicyStatus(status)}"
    }

    fun formatExceptionSummary(t: Throwable, maxStackLines: Int = 4): String {
        val exClass = t.javaClass.name
        val exMsg = (t.message ?: "no message").replace('\r', ' ').replace('\n', ' ').trim()
        val frames = t.stackTrace
            .take(maxStackLines.coerceAtLeast(1))
            .joinToString(" <- ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
        return if (frames.isNotEmpty()) {
            "$exClass: $exMsg | stack=[$frames]"
        } else {
            "$exClass: $exMsg"
        }
    }
}

/**
 * Isolated shell-side process launched via `Shizuku.newProcess` (`app_process`, uid=2000).
 *
 * Uses standard, un-spoofed Android Context lookup without altering `mOpPackageName` or
 * `AttributionSource`. If the OS denies `registerAudioPolicy()` to the shell UID, the
 * exception is logged cleanly to `shizuku_inject.log`, `FAILED:SECURITY:...` is reported,
 * and the process exits cleanly so the app falls back to Speaker mode without crashes.
 */
object ShizukuAudioPolicyProcess {
    private val running = AtomicBoolean(true)

    @Volatile
    private var myVoiceEnabled: Boolean = false

    @Volatile
    private var pendingWavPath: String? = null

    private var logFile: File? = null
    private var pidFile: File? = null

    private data class ScopedContextInfo(
        val context: Context,
        val source: String,
        val opPackageReadOnly: String,
        val attributionTag: String?
    )

    private class ShizukuMicRingBuffer(private val capacity: Int) {
        private val buffer = ShortArray(capacity)
        private var head = 0
        private var tail = 0
        private var count = 0

        @Synchronized
        fun push(samples: ShortArray, sampleCount: Int) {
            for (i in 0 until sampleCount) {
                if (count == capacity) {
                    head = (head + 1) % capacity
                    count--
                }
                buffer[tail] = samples[i]
                tail = (tail + 1) % capacity
                count++
            }
        }

        @Synchronized
        fun popInto(dest: ShortArray, requested: Int): Int {
            val toRead = minOf(requested, count)
            for (i in 0 until toRead) {
                dest[i] = buffer[head]
                head = (head + 1) % capacity
            }
            count -= toRead
            return toRead
        }

        @Synchronized
        fun available(): Int = count

        @Synchronized
        fun clear() {
            head = 0
            tail = 0
            count = 0
        }
    }

    private data class ShizukuPolicySession(
        val audioManager: AudioManager,
        val policy: Any,
        val virtualMicTrack: AudioTrack,
        val sampleRate: Int,
        val excludeUidApplied: Boolean,
        val handlerThread: HandlerThread?
    )

    @JvmStatic
    fun main(args: Array<String>) {
        val preferredRate = args.getOrNull(0)?.toIntOrNull()?.coerceIn(16000, 48000) ?: 48000
        val appPackage = args.getOrNull(1)?.takeIf { it != "-" }.orEmpty()
        val ipcDirPath = args.getOrNull(2)?.takeIf { it != "-" }.orEmpty()
        val logFilePath = args.getOrNull(3)?.takeIf { it != "-" }.orEmpty()

        val ipcDir = if (ipcDirPath.isNotEmpty()) File(ipcDirPath).apply { mkdirs() } else null
        logFile = if (logFilePath.isNotEmpty()) {
            File(logFilePath).also { it.parentFile?.mkdirs() }
        } else {
            ipcDir?.let { File(it, ShizukuCommandProtocol.LOG_FILE_NAME) }
        }
        pidFile = ipcDir?.let { File(it, ShizukuCommandProtocol.PID_FILE_NAME) }

        val myPid = Process.myPid()
        val myUid = Process.myUid()
        val sdkInt = Build.VERSION.SDK_INT
        val androidRelease = Build.VERSION.RELEASE.orEmpty().ifBlank { "?" }
        writeLog(
            "INFO",
            "ShizukuAudioPolicyProcess starting (pid=$myPid, uid=$myUid, SDK=$sdkInt/$androidRelease, rate=${preferredRate}Hz)"
        )

        // Record exact numeric PID for isolated cleanup (never broad pkill).
        runCatching { pidFile?.writeText(myPid.toString(), Charsets.UTF_8) }

        val preparedLooper = prepareWorkerLooper()
        var session: ShizukuPolicySession? = null

        try {
            val scoped = resolveScopedContextForSdk(appPackage)
            if (scoped == null) {
                val msg = "No usable standard Context available (SDK=$sdkInt, uid=$myUid)"
                writeLog("ERROR", msg)
                emitLine("FAILED:$msg")
                return
            }

            writeLog(
                "INFO",
                "Context scoped (source=${scoped.source}, SDK=$sdkInt, uid=$myUid, " +
                    "opPkg=${scoped.opPackageReadOnly}, attrTag=${scoped.attributionTag ?: "none"})"
            )

            session = tryRegisterAudioPolicy(scoped.context, preferredRate, preparedLooper, myUid)
            if (session == null) {
                return
            }

            emitLine("READY:SHIZUKU:${session.sampleRate}:$myPid")
            writeLog(
                "OK",
                "Shizuku AudioPolicy READY (pid=$myPid, uid=$myUid, SDK=$sdkInt, rate=${session.sampleRate}Hz, exclUid=${session.excludeUidApplied})"
            )

            if (ipcDir != null) {
                runCommandLoop(ipcDir, session)
            } else {
                writeLog("WARN", "IPC dir not provided; shutting down Shizuku AudioPolicy process cleanly.")
            }
        } catch (se: SecurityException) {
            val summary = ShizukuDiagFormatter.formatExceptionSummary(se)
            val msg = "SecurityException in Shizuku process (SDK=$sdkInt, uid=$myUid): $summary"
            writeLog("ERROR", msg)
            emitLine("FAILED:SECURITY:$msg")
        } catch (t: Throwable) {
            val summary = ShizukuDiagFormatter.formatExceptionSummary(t)
            val msg = "Unhandled error (SDK=$sdkInt, uid=$myUid): $summary"
            writeLog("ERROR", msg)
            emitLine("FAILED:$msg")
        } finally {
            running.set(false)
            releaseSession(session)
            runCatching { preparedLooper?.quitSafely() }
            runCatching {
                val pf = pidFile
                if (pf != null && pf.exists() && pf.readText().trim() == myPid.toString()) {
                    pf.delete()
                }
            }
            emitLine("STOPPED")
            writeLog("INFO", "ShizukuAudioPolicyProcess stopped (pid=$myPid, uid=$myUid)")
        }
    }

    private fun prepareWorkerLooper(): HandlerThread? {
        runCatching {
            if (Looper.getMainLooper() == null) {
                @Suppress("DEPRECATION")
                Looper.prepareMainLooper()
            }
        }
        return runCatching {
            HandlerThread("JrsShizukuAudioPolicyLooper", Process.THREAD_PRIORITY_AUDIO).apply {
                start()
            }
        }.onFailure {
            writeLog("WARN", "HandlerThread looper fallback skipped: ${it.javaClass.simpleName}")
        }.getOrNull()
    }

    /**
     * Resolves a standard Android Context and applies official API-level attribution tagging
     * (API 30+ `createAttributionContext`) without mutating caller identity fields.
     */
    private fun resolveScopedContextForSdk(appPackage: String): ScopedContextInfo? {
        val basePair = resolveStandardContextWithSource(appPackage) ?: return null
        val baseCtx = basePair.first
        val source = basePair.second

        val scopedCtx: Context = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                baseCtx.createAttributionContext("shizuku_audio_policy")
            }.onFailure {
                writeLog("WARN", "createAttributionContext skipped: ${ShizukuDiagFormatter.formatExceptionSummary(it, 2)}")
            }.getOrDefault(baseCtx)
        } else {
            baseCtx
        }

        val opPkgReadOnly = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { scopedCtx.opPackageName.orEmpty() }.getOrDefault("unknown")
        } else {
            runCatching { scopedCtx.packageName.orEmpty() }.getOrDefault("unknown")
        }.ifBlank { "unknown" }

        val attrTag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { scopedCtx.attributionTag }.getOrNull()
        } else {
            null
        }

        return ScopedContextInfo(
            context = scopedCtx,
            source = source,
            opPackageReadOnly = opPkgReadOnly,
            attributionTag = attrTag
        )
    }

    private fun resolveStandardContextWithSource(appPackage: String): Pair<Context, String>? {
        val activityThreadClass = runCatching { Class.forName("android.app.ActivityThread") }
            .getOrElse {
                writeLog("ERROR", "ActivityThread unavailable: ${ShizukuDiagFormatter.formatExceptionSummary(it, 2)}")
                return null
            }

        runCatching {
            val app = activityThreadClass.getMethod("currentApplication").invoke(null) as? Context
            if (app != null) {
                return app to "currentApplication"
            }
        }

        val currentAt = runCatching {
            activityThreadClass.getMethod("currentActivityThread").invoke(null)
        }.getOrNull()

        if (currentAt != null) {
            runCatching {
                val sysCtx = activityThreadClass.getMethod("getSystemContext").invoke(currentAt) as? Context
                if (sysCtx != null) {
                    return sysCtx to "currentActivityThread.getSystemContext"
                }
            }
        }

        val systemAt = runCatching {
            activityThreadClass.getMethod("systemMain").invoke(null)
        }.onFailure {
            writeLog("WARN", "systemMain() failed: ${ShizukuDiagFormatter.formatExceptionSummary(it, 3)}")
        }.getOrNull()

        val systemContext = if (systemAt != null) {
            runCatching {
                activityThreadClass.getMethod("getSystemContext").invoke(systemAt) as? Context
            }.onFailure {
                writeLog("WARN", "getSystemContext() failed: ${ShizukuDiagFormatter.formatExceptionSummary(it, 3)}")
            }.getOrNull()
        } else {
            null
        }

        if (systemContext != null) {
            if (appPackage.isNotBlank()) {
                runCatching {
                    val pkgCtx = systemContext.createPackageContext(appPackage, 0)
                    if (pkgCtx != null) {
                        return pkgCtx to "createPackageContext($appPackage)"
                    }
                }.onFailure {
                    writeLog("WARN", "createPackageContext failed: ${ShizukuDiagFormatter.formatExceptionSummary(it, 2)}")
                }
            }
            return systemContext to "systemMain.getSystemContext"
        }

        return null
    }

    private fun tryRegisterAudioPolicy(
        context: Context,
        preferredRate: Int,
        handlerThread: HandlerThread?,
        uid: Int
    ): ShizukuPolicySession? {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: run {
                emitLine("FAILED:AudioManager service unavailable")
                writeLog("ERROR", "AudioManager service unavailable")
                return null
            }

        val ratesToTry = linkedSetOf(preferredRate, 48000, 44100, 16000)
        val channelMasks = listOf(AudioFormat.CHANNEL_IN_MONO, AudioFormat.CHANNEL_OUT_MONO)
        val presets = AudioCapturePresetPolicy.primaryPolicyPresets()
        var lastError: String = "AudioPolicy registration unsupported"

        for (rate in ratesToTry) {
            for (chMask in channelMasks) {
                try {
                    val mixingRuleClass = Class.forName("android.media.audiopolicy.AudioMixingRule")
                    val mixingRuleBuilderClass = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
                    val audioMixClass = Class.forName("android.media.audiopolicy.AudioMix")
                    val audioMixBuilderClass = Class.forName("android.media.audiopolicy.AudioMix\$Builder")
                    val audioPolicyClass = Class.forName("android.media.audiopolicy.AudioPolicy")
                    val audioPolicyBuilderClass = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")

                    val ruleMatchCapturePreset = mixingRuleClass.getField("RULE_MATCH_ATTRIBUTE_CAPTURE_PRESET").getInt(null)
                    val ruleExcludeUid = runCatching {
                        mixingRuleClass.getField("RULE_EXCLUDE_UID").getInt(null)
                    }.getOrDefault(0x8004)
                    val routeFlagLoopback = audioMixClass.getField("ROUTE_FLAG_LOOP_BACK").getInt(null)

                    val ruleBuilder = mixingRuleBuilderClass.getConstructor().newInstance()
                    val addRuleMethod = mixingRuleBuilderClass.getMethod(
                        "addRule",
                        AudioAttributes::class.java,
                        Int::class.javaPrimitiveType
                    )
                    val setCapturePresetMethod = AudioAttributes.Builder::class.java
                        .getMethod("setCapturePreset", Int::class.javaPrimitiveType)
                    for (preset in presets) {
                        val attrBuilder = AudioAttributes.Builder()
                        setCapturePresetMethod.invoke(attrBuilder, preset)
                        addRuleMethod.invoke(ruleBuilder, attrBuilder.build(), ruleMatchCapturePreset)
                    }

                    // Exclude shell UID when supported so Shizuku live mic passthrough never loops back.
                    var excludeUidApplied = false
                    runCatching {
                        val addMixRuleMethod = mixingRuleBuilderClass.getMethod(
                            "addMixRule",
                            Int::class.javaPrimitiveType,
                            Any::class.java
                        )
                        addMixRuleMethod.invoke(ruleBuilder, ruleExcludeUid, Integer.valueOf(uid))
                        excludeUidApplied = true
                    }

                    val mixingRule = mixingRuleBuilderClass.getMethod("build").invoke(ruleBuilder)

                    val mixFormat = AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate)
                        .setChannelMask(chMask)
                        .build()

                    val mixBuilder = audioMixBuilderClass.getConstructor(mixingRuleClass).newInstance(mixingRule)
                    audioMixBuilderClass.getMethod("setFormat", AudioFormat::class.java).invoke(mixBuilder, mixFormat)
                    audioMixBuilderClass.getMethod("setRouteFlags", Int::class.javaPrimitiveType).invoke(mixBuilder, routeFlagLoopback)
                    val audioMix = audioMixBuilderClass.getMethod("build").invoke(mixBuilder)

                    val policyBuilder = audioPolicyBuilderClass.getConstructor(Context::class.java).newInstance(context)
                    audioPolicyBuilderClass.getMethod("addMix", audioMixClass).invoke(policyBuilder, audioMix)

                    val targetLooper = handlerThread?.looper ?: Looper.getMainLooper()
                    if (targetLooper != null) {
                        runCatching {
                            audioPolicyBuilderClass.getMethod("setLooper", Looper::class.java)
                                .invoke(policyBuilder, targetLooper)
                        }
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        runCatching {
                            val handler = if (targetLooper != null) Handler(targetLooper) else null
                            if (handler != null) {
                                audioPolicyBuilderClass.getMethod("setIsAudioFocusPolicy", Boolean::class.javaPrimitiveType)
                                    .invoke(policyBuilder, false)
                            }
                        }
                    }

                    val policy = audioPolicyBuilderClass.getMethod("build").invoke(policyBuilder)
                    val regStatus = AudioManager::class.java
                        .getMethod("registerAudioPolicy", audioPolicyClass)
                        .invoke(audioManager, policy) as? Int ?: -1

                    val presetSummary = AudioCapturePresetPolicy.formatPresetsSummary(presets)
                    val chLabel = if (chMask == AudioFormat.CHANNEL_IN_MONO) "IN_MONO" else "OUT_MONO"
                    val attemptSummary = ShizukuDiagFormatter.formatPolicyAttemptSummary(
                        sdkInt = Build.VERSION.SDK_INT,
                        uid = uid,
                        rateHz = rate,
                        status = regStatus
                    ) + " ch=$chLabel presets=$presetSummary exclUid=$excludeUidApplied"
                    writeLog("INFO", "AudioPolicy register attempt: $attemptSummary")

                    if (regStatus != 0) {
                        lastError = "registerAudioPolicy failed ($attemptSummary)"
                        writeLog("WARN", lastError)
                        continue
                    }

                    val track = runCatching {
                        audioPolicyClass.getMethod("createAudioTrackSource", audioMixClass)
                            .invoke(policy, audioMix) as? AudioTrack
                    }.onFailure {
                        writeLog("WARN", "createAudioTrackSource error: ${ShizukuDiagFormatter.formatExceptionSummary(it, 3)}")
                    }.getOrNull()

                    if (track == null || track.state != AudioTrack.STATE_INITIALIZED) {
                        runCatching {
                            AudioManager::class.java
                                .getMethod("unregisterAudioPolicy", audioPolicyClass)
                                .invoke(audioManager, policy)
                        }
                        lastError = "createAudioTrackSource returned uninitialized track ($attemptSummary)"
                        writeLog("WARN", lastError)
                        continue
                    }

                    return ShizukuPolicySession(
                        audioManager = audioManager,
                        policy = policy,
                        virtualMicTrack = track,
                        sampleRate = rate,
                        excludeUidApplied = excludeUidApplied,
                        handlerThread = handlerThread
                    )
                } catch (ite: java.lang.reflect.InvocationTargetException) {
                    val cause = ite.targetException ?: ite
                    val summary = ShizukuDiagFormatter.formatExceptionSummary(cause)
                    if (cause is SecurityException) {
                        val msg = "OS denied registerAudioPolicy (SDK=${Build.VERSION.SDK_INT}, uid=$uid): $summary"
                        writeLog("ERROR", msg)
                        emitLine("FAILED:SECURITY:$msg")
                        return null
                    }
                    lastError = "SDK=${Build.VERSION.SDK_INT} uid=$uid rate=${rate}Hz $summary"
                    writeLog("WARN", "AudioPolicy attempt failed: $lastError")
                } catch (se: SecurityException) {
                    val summary = ShizukuDiagFormatter.formatExceptionSummary(se)
                    val msg = "OS denied registerAudioPolicy (SDK=${Build.VERSION.SDK_INT}, uid=$uid): $summary"
                    writeLog("ERROR", msg)
                    emitLine("FAILED:SECURITY:$msg")
                    return null
                } catch (t: Throwable) {
                    val summary = ShizukuDiagFormatter.formatExceptionSummary(t)
                    lastError = "SDK=${Build.VERSION.SDK_INT} uid=$uid rate=${rate}Hz $summary"
                    writeLog("WARN", "AudioPolicy attempt failed: $lastError")
                }
            }
        }

        writeLog("ERROR", lastError)
        emitLine("FAILED:$lastError")
        return null
    }

    private fun runCommandLoop(ipcDir: File, session: ShizukuPolicySession) {
        val cmdFile = File(ipcDir, ShizukuCommandProtocol.CMD_FILE_NAME)
        val track = session.virtualMicTrack
        runCatching { track.play() }

        val frameSamples = (session.sampleRate / 50).coerceAtLeast(320) // 20ms mono PCM16
        val frameBytes = frameSamples * 2
        val micRingBuffer = ShizukuMicRingBuffer((session.sampleRate / 2).coerceAtLeast(8000))
        val micCaptureThread = Thread {
            runShizukuMicCaptureLoop(session, micRingBuffer)
        }.apply {
            name = "JrsShizukuMicCapture"
            isDaemon = true
            start()
        }

        var activeWavBytes: ByteArray? = null
        var wavOffset = 0
        val clipSamplesBuf = ShortArray(frameSamples)
        val micSamplesBuf = ShortArray(frameSamples)
        val mixSamplesBuf = ShortArray(frameSamples)
        val outFrameBytes = ByteArray(frameBytes)
        val silenceChunk = ByteArray(frameBytes)
        val micGuardrail = UnderrunGuardrail(sampleRate = session.sampleRate, channels = 1)
        var tailBytesRemaining = 0
        val tailPaddingBytes = (session.sampleRate * 2 * 260L / 1000L).toInt().let { it - (it % 2) } // 260ms tail drain
        var clipStartHeadFrames = 0L
        var clipBytesWritten = 0L

        fun pollCommandIfPresent(): ShizukuIpcCommand? {
            if (!cmdFile.exists()) return null
            val raw = runCatching {
                val text = cmdFile.readText(Charsets.UTF_8)
                cmdFile.delete()
                text
            }.getOrNull()
            return ShizukuCommandProtocol.parseCommandLine(raw)
        }

        fun applyCommand(parsed: ShizukuIpcCommand?): Boolean {
            when (parsed) {
                is ShizukuIpcCommand.Config -> {
                    myVoiceEnabled = parsed.myVoiceEnabled
                    writeLog("INFO", "CMD CONFIG myVoice=$myVoiceEnabled micRingAvail=${micRingBuffer.available()}")
                }
                is ShizukuIpcCommand.StopClip -> {
                    myVoiceEnabled = parsed.myVoiceEnabled
                    val hadActive = activeWavBytes != null && wavOffset > 0 && wavOffset < (activeWavBytes?.size ?: 0)
                    if (hadActive) {
                        val src = activeWavBytes!!
                        val fadeBytes = min(frameBytes, src.size - wavOffset).let { it - (it % 2) }
                        if (fadeBytes >= 4) {
                            val fadeChunk = ByteArray(fadeBytes)
                            val fadeShorts = fadeBytes / 2
                            val srcBuf = ByteBuffer.wrap(src, wavOffset, fadeBytes).order(ByteOrder.LITTLE_ENDIAN)
                            val dstBuf = ByteBuffer.wrap(fadeChunk).order(ByteOrder.LITTLE_ENDIAN)
                            for (i in 0 until fadeShorts) {
                                val gain = 1f - ((i + 1).toFloat() / fadeShorts.toFloat())
                                val s = (srcBuf.short.toFloat() * gain).toInt().coerceIn(-32768, 32767).toShort()
                                dstBuf.putShort(s)
                            }
                            writeAllBytesBlocking(track, fadeChunk, 0, fadeBytes)
                        }
                    }
                    pendingWavPath = null
                    activeWavBytes = null
                    wavOffset = 0
                    tailBytesRemaining = 0
                    runCatching { track.flush() }
                    writeLog("INFO", "CMD STOP_CLIP myVoice=$myVoiceEnabled")
                    return true
                }
                is ShizukuIpcCommand.Ping -> {
                    myVoiceEnabled = parsed.myVoiceEnabled
                    emitLine("PONG")
                }
                is ShizukuIpcCommand.PlayWav -> {
                    myVoiceEnabled = parsed.myVoiceEnabled
                    pendingWavPath = parsed.wavPath
                    writeLog("INFO", "CMD PLAY_WAV ${parsed.wavPath}")
                    return true
                }
                ShizukuIpcCommand.Shutdown -> {
                    writeLog("INFO", "CMD SHUTDOWN received")
                    running.set(false)
                    return true
                }
                null -> Unit
            }
            return false
        }

        val micPrebufferTarget = frameSamples * 2 // 40ms live mic jitter cushion
        var micStreamActive = false
        var micPrebufferWaitStartMs = 0L
        var dryMicFrames = 0

        fun popMicFrameIfEnabled(): Int {
            if (!myVoiceEnabled) {
                micStreamActive = false
                micPrebufferWaitStartMs = 0L
                dryMicFrames = 0
                micGuardrail.reset()
                return 0
            }
            val avail = micRingBuffer.available()
            if (!micStreamActive) {
                if (avail > 0) {
                    val now = System.currentTimeMillis()
                    if (micPrebufferWaitStartMs == 0L) micPrebufferWaitStartMs = now
                    if (avail >= micPrebufferTarget || (now - micPrebufferWaitStartMs) >= 60L) {
                        micStreamActive = true
                        micPrebufferWaitStartMs = 0L
                        dryMicFrames = 0
                    }
                } else {
                    micPrebufferWaitStartMs = 0L
                    return 0
                }
            }
            if (!micStreamActive) return 0
            val popped = micRingBuffer.popInto(micSamplesBuf, frameSamples)
            return if (popped > 0) {
                dryMicFrames = 0
                if (popped < frameSamples) {
                    micGuardrail.fillUnderrunFade(micSamplesBuf, popped, frameSamples, countAsUnderrun = false)
                } else {
                    micGuardrail.onValidSamples(micSamplesBuf, popped)
                }
                frameSamples
            } else {
                micGuardrail.fillUnderrunFade(micSamplesBuf, 0, frameSamples, countAsUnderrun = false)
                if (micSamplesBuf.any { it != 0.toShort() }) {
                    dryMicFrames = 0
                    frameSamples
                } else {
                    dryMicFrames++
                    if (dryMicFrames >= 4) {
                        micStreamActive = false
                        dryMicFrames = 0
                        micPrebufferWaitStartMs = 0L
                    }
                    0
                }
            }
        }

        fun encodeShortsToBytes(src: ShortArray, sampleCount: Int, dst: ByteArray): Int {
            val byteLen = sampleCount * 2
            val bb = ByteBuffer.wrap(dst, 0, byteLen).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until sampleCount) {
                bb.putShort(src[i])
            }
            return byteLen
        }

        try {
            while (running.get()) {
                // 1. Poll isolated atomic command file (written as cmd.tmp -> cmd).
                applyCommand(pollCommandIfPresent())
                if (!running.get()) break

                // 2. Load pending WAV clip if requested.
                val nextWav = pendingWavPath
                if (nextWav != null) {
                    pendingWavPath = null
                    activeWavBytes = readWavPcmData(File(nextWav))
                    wavOffset = 0
                    tailBytesRemaining = if (activeWavBytes != null) tailPaddingBytes else 0
                    clipStartHeadFrames = runCatching { track.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(0L)
                    clipBytesWritten = 0L
                    runCatching {
                        if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                            track.play()
                        }
                    }
                }

                val micCount = popMicFrameIfEnabled()
                val wav = activeWavBytes
                if (wav != null && wavOffset < wav.size) {
                    val rawLen = min(frameBytes, wav.size - wavOffset)
                    val len = rawLen - (rawLen % 2)
                    if (len <= 0) {
                        wavOffset = wav.size
                    } else {
                        val written = if (micCount > 0) {
                            // Mix WAV clip with live "My Voice" using soft tanh limiting so neither drops out.
                            val clipShorts = len / 2
                            val srcBb = ByteBuffer.wrap(wav, wavOffset, len).order(ByteOrder.LITTLE_ENDIAN)
                            for (i in 0 until clipShorts) {
                                clipSamplesBuf[i] = srcBb.short
                            }
                            for (i in clipShorts until frameSamples) {
                                clipSamplesBuf[i] = 0
                            }
                            for (i in 0 until clipShorts) {
                                val c = clipSamplesBuf[i].toFloat() / 32768f
                                val m = micSamplesBuf[i].toFloat() / 32768f
                                val sum = c + m
                                val limited = if (abs(sum) <= 0.85f) {
                                    sum
                                } else {
                                    val sign = if (sum >= 0f) 1f else -1f
                                    val excess = (abs(sum) - 0.85f) / 0.15f
                                    sign * (0.85f + 0.15f * tanh(excess.toDouble()).toFloat())
                                }
                                mixSamplesBuf[i] = (limited * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                            }
                            val mixByteLen = encodeShortsToBytes(mixSamplesBuf, clipShorts, outFrameBytes)
                            writeAllBytesBlocking(track, outFrameBytes, 0, mixByteLen)
                        } else {
                            writeAllBytesBlocking(track, wav, wavOffset, len)
                        }
                        if (written <= 0) {
                            writeLog("WARN", "Shizuku virtualMic write stalled/failed during clip playback")
                            if (!running.get()) break
                        } else {
                            wavOffset += written
                            clipBytesWritten += written
                        }
                    }
                } else if (tailBytesRemaining > 0) {
                    val len = min(frameBytes, tailBytesRemaining).let { it - (it % 2) }
                    val written = if (micCount > 0) {
                        val byteLen = encodeShortsToBytes(micSamplesBuf, len / 2, outFrameBytes)
                        writeAllBytesBlocking(track, outFrameBytes, 0, byteLen)
                    } else {
                        writeAllBytesBlocking(track, silenceChunk, 0, len)
                    }
                    if (written > 0) {
                        tailBytesRemaining -= written
                        clipBytesWritten += written
                    } else if (!running.get()) {
                        break
                    }
                    if (tailBytesRemaining <= 0) {
                        // Drain remaining buffer; allow CONFIG/PING toggles inline without truncating the tail.
                        val expectedFrames = clipBytesWritten / 2L
                        val drainDeadlineMs = System.currentTimeMillis() + 500L
                        while (running.get() && System.currentTimeMillis() < drainDeadlineMs) {
                            if (applyCommand(pollCommandIfPresent())) {
                                break
                            }
                            val currentHead = runCatching { track.playbackHeadPosition.toLong() and 0xFFFFFFFFL }
                                .getOrDefault(clipStartHeadFrames + expectedFrames)
                            val played = (currentHead - clipStartHeadFrames).coerceAtLeast(0L)
                            if (played >= expectedFrames) break
                            try {
                                Thread.sleep(15L)
                            } catch (_: InterruptedException) {
                                break
                            }
                        }
                        activeWavBytes = null
                        wavOffset = 0
                    }
                } else if (micCount > 0) {
                    val byteLen = encodeShortsToBytes(micSamplesBuf, micCount, outFrameBytes)
                    writeAllBytesBlocking(track, outFrameBytes, 0, byteLen)
                } else {
                    val written = runCatching {
                        track.write(silenceChunk, 0, silenceChunk.size, AudioTrack.WRITE_NON_BLOCKING)
                    }.getOrDefault(0)
                    if (written == AudioTrack.ERROR_DEAD_OBJECT) {
                        writeLog("ERROR", "Shizuku virtualMic AudioTrack DEAD_OBJECT in idle loop")
                        running.set(false)
                        break
                    }
                    try {
                        Thread.sleep(20L)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            }
        } finally {
            runCatching { micCaptureThread.interrupt() }
            runCatching { micCaptureThread.join(400L) }
            micRingBuffer.clear()
        }
    }

    private fun runShizukuMicCaptureLoop(
        session: ShizukuPolicySession,
        micRingBuffer: ShizukuMicRingBuffer
    ) {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
        val frameSamples = (session.sampleRate / 50).coerceAtLeast(320)
        val micBuf = ShortArray(frameSamples)
        var micRecord: AudioRecord? = null
        var micOffSinceMs = 0L
        var consecutiveZeroReads = 0
        var openFailCount = 0

        try {
            while (running.get()) {
                if (!myVoiceEnabled) {
                    if (micRecord != null) {
                        val now = System.currentTimeMillis()
                        if (micOffSinceMs == 0L) micOffSinceMs = now
                        // Debounce close for 200ms so rapid toggles never starve or churn AudioRecord.
                        if (now - micOffSinceMs >= AudioCaptureAttachmentPolicy.MIC_CLOSE_DEBOUNCE_MS) {
                            closeShizukuMicRecorder(micRecord)
                            micRecord = null
                            micRingBuffer.clear()
                            micOffSinceMs = 0L
                        }
                    } else {
                        micOffSinceMs = 0L
                    }
                    consecutiveZeroReads = 0
                    openFailCount = 0
                    try {
                        Thread.sleep(15L)
                    } catch (_: InterruptedException) {
                        break
                    }
                    continue
                }
                micOffSinceMs = 0L

                if (micRecord == null) {
                    micRecord = openShizukuMicRecorder(session.sampleRate, frameSamples, session.excludeUidApplied)
                    consecutiveZeroReads = 0
                    if (micRecord == null) {
                        openFailCount++
                        if (openFailCount == 1 || openFailCount % 10 == 0) {
                            writeLog("WARN", "Shizuku MicCapture unavailable (retry=$openFailCount, exclUid=${session.excludeUidApplied})")
                        }
                        val waitMs = when {
                            openFailCount <= 2 -> 80L
                            openFailCount <= 6 -> 160L
                            else -> 300L
                        }
                        try {
                            Thread.sleep(waitMs)
                        } catch (_: InterruptedException) {
                            break
                        }
                        continue
                    }
                    openFailCount = 0
                }

                val read = runCatching {
                    micRecord.read(micBuf, 0, frameSamples, AudioRecord.READ_BLOCKING)
                }.getOrDefault(-1)

                when {
                    read > 0 && myVoiceEnabled -> {
                        consecutiveZeroReads = 0
                        micRingBuffer.push(micBuf, read)
                    }
                    read == 0 -> {
                        consecutiveZeroReads++
                        if (consecutiveZeroReads >= 50) {
                            writeLog("WARN", "Shizuku MicCapture stalled ($consecutiveZeroReads zero reads); reopening")
                            closeShizukuMicRecorder(micRecord)
                            micRecord = null
                            consecutiveZeroReads = 0
                            try {
                                Thread.sleep(80L)
                            } catch (_: InterruptedException) {
                                break
                            }
                        } else {
                            try {
                                Thread.sleep(10L)
                            } catch (_: InterruptedException) {
                                break
                            }
                        }
                    }
                    read < 0 -> {
                        openFailCount++
                        if (openFailCount == 1 || openFailCount % 10 == 0) {
                            writeLog("WARN", "Shizuku MicCapture read error=$read (retry=$openFailCount); reopening")
                        }
                        closeShizukuMicRecorder(micRecord)
                        micRecord = null
                        consecutiveZeroReads = 0
                        val waitMs = when {
                            openFailCount <= 2 -> 80L
                            openFailCount <= 6 -> 160L
                            else -> 300L
                        }
                        try {
                            Thread.sleep(waitMs)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                }
            }
        } finally {
            closeShizukuMicRecorder(micRecord)
            micRingBuffer.clear()
        }
    }

    private fun openShizukuMicRecorder(
        sampleRate: Int,
        frameSamples: Int,
        excludeUidApplied: Boolean
    ): AudioRecord? {
        val sources = AudioCapturePresetPolicy.buildMicCaptureFallbackOrder(
            apiLevel = Build.VERSION.SDK_INT,
            excludeUidApplied = excludeUidApplied
        )
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(frameSamples * 4)

        for (src in sources) {
            try {
                val rec = AudioRecord(
                    src,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
                if (rec.state == AudioRecord.STATE_INITIALIZED) {
                    rec.startRecording()
                    if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        writeLog(
                            "INFO",
                            "Shizuku MicCapture source=${AudioCapturePresetPolicy.sourceName(src)} rate=${sampleRate}Hz exclUid=$excludeUidApplied"
                        )
                        return rec
                    }
                }
                rec.release()
            } catch (_: Throwable) {
            }
        }
        return null
    }

    private fun closeShizukuMicRecorder(rec: AudioRecord?) {
        if (rec == null) return
        runCatching {
            if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                rec.stop()
            }
        }
        runCatching { rec.release() }
    }

    private fun writeAllBytesBlocking(
        track: AudioTrack,
        data: ByteArray,
        startOffset: Int,
        length: Int
    ): Int {
        var writtenTotal = 0
        var consecutiveZeros = 0
        var consecutiveErrors = 0
        while (writtenTotal < length && running.get()) {
            val res = runCatching {
                track.write(data, startOffset + writtenTotal, length - writtenTotal, AudioTrack.WRITE_BLOCKING)
            }.getOrDefault(AudioTrack.ERROR_INVALID_OPERATION)
            if (res > 0) {
                consecutiveZeros = 0
                consecutiveErrors = 0
                writtenTotal += res
            } else if (res == 0) {
                consecutiveZeros++
                if (consecutiveZeros >= 40) {
                    writeLog("WARN", "Shizuku virtualMic write code=0 stalled=$consecutiveZeros")
                    break
                }
                try {
                    Thread.sleep(4L)
                } catch (_: InterruptedException) {
                    break
                }
            } else {
                consecutiveZeros = 0
                consecutiveErrors++
                if (consecutiveErrors == 1) {
                    writeLog("WARN", "Shizuku virtualMic write error code=$res playState=${runCatching { track.playState }.getOrDefault(-1)}")
                }
                if ((res == AudioTrack.ERROR_DEAD_OBJECT && consecutiveErrors >= 3) || consecutiveErrors >= 20) {
                    writeLog("ERROR", "Shizuku virtualMic fatal write code=$res streak=$consecutiveErrors")
                    running.set(false)
                    break
                }
                if (res != AudioTrack.ERROR_DEAD_OBJECT) {
                    runCatching {
                        if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                            track.play()
                        }
                    }
                }
                try {
                    Thread.sleep(10L)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
        return writtenTotal
    }

    private fun readWavPcmData(file: File): ByteArray? {
        if (!file.exists() || !file.canRead()) return null
        return runCatching {
            val all = file.readBytes()
            if (all.size <= 44) return null
            // Skip standard 44-byte RIFF/WAVE header if present and keep 16-bit frame alignment.
            val raw = if (all[0] == 'R'.code.toByte() && all[1] == 'I'.code.toByte() &&
                all[2] == 'F'.code.toByte() && all[3] == 'F'.code.toByte()
            ) {
                val dataOffset = findWavDataOffset(all) ?: 44
                val dataLen = all.size - dataOffset
                if (dataLen <= 0) return null
                all.copyOfRange(dataOffset, all.size)
            } else {
                all
            }
            val alignedLen = raw.size - (raw.size % 2)
            if (alignedLen <= 0) null else if (alignedLen == raw.size) raw else raw.copyOf(alignedLen)
        }.getOrNull()
    }

    private fun findWavDataOffset(bytes: ByteArray): Int? {
        var pos = 12
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        while (pos + 8 <= bytes.size) {
            val isData = bytes[pos] == 'd'.code.toByte() &&
                bytes[pos + 1] == 'a'.code.toByte() &&
                bytes[pos + 2] == 't'.code.toByte() &&
                bytes[pos + 3] == 'a'.code.toByte()
            val chunkSize = bb.getInt(pos + 4)
            if (isData) return pos + 8
            if (chunkSize < 0) return null
            pos += 8 + chunkSize
        }
        return null
    }

    private fun releaseSession(session: ShizukuPolicySession?) {
        if (session == null) return
        runCatching {
            session.virtualMicTrack.pause()
            session.virtualMicTrack.flush()
            session.virtualMicTrack.stop()
            session.virtualMicTrack.release()
        }
        runCatching {
            val audioPolicyClass = Class.forName("android.media.audiopolicy.AudioPolicy")
            AudioManager::class.java
                .getMethod("unregisterAudioPolicy", audioPolicyClass)
                .invoke(session.audioManager, session.policy)
        }
    }

    private fun emitLine(line: String) {
        runCatching {
            println(line)
            System.out.flush()
        }
    }

    private fun writeLog(level: String, message: String) {
        emitLine("LOG:[$level] $message")
        val target = logFile ?: return
        runCatching {
            val parent = target.parentFile
            if (parent != null && (parent.exists() || parent.mkdirs()) && parent.canWrite()) {
                val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
                target.appendText("[$stamp] [$level] $message\n", Charsets.UTF_8)
            }
        }
    }
}
