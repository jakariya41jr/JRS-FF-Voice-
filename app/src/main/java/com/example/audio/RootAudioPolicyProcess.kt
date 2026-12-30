package com.example.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Process
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStreamReader
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.tanh

/**
 * Pure-Kotlin Looper initialization strategy helper (unit-testable on JVM).
 * Prevents `Handler.<init>(Looper)` NullPointerException on `Looper.mQueue` when
 * `ActivityThread.systemMain()` runs under `su` + `app_process` on Android 12+ (MIUI/POCO).
 */
enum class LooperInitStrategy {
    REUSE_MAIN_LOOPER,
    PREPARE_MAIN_LOOPER,
    PREPARE_THREAD_LOOPER,
    START_HANDLER_THREAD
}

object LooperFallbackPolicy {
    fun chooseStrategy(hasMainLooper: Boolean, hasThreadLooper: Boolean): LooperInitStrategy {
        return when {
            hasMainLooper && hasThreadLooper -> LooperInitStrategy.REUSE_MAIN_LOOPER
            !hasMainLooper -> LooperInitStrategy.PREPARE_MAIN_LOOPER
            !hasThreadLooper -> LooperInitStrategy.PREPARE_THREAD_LOOPER
            else -> LooperInitStrategy.START_HANDLER_THREAD
        }
    }

    fun isLooperMQueueNpe(detail: String?): Boolean {
        if (detail.isNullOrBlank()) return false
        val lower = detail.lowercase()
        return lower.contains("looper.mqueue") ||
            (lower.contains("nullpointerexception") && lower.contains("handler.<init>")) ||
            lower.contains("systemmain=nullpointerexception")
    }

    fun classifyContextFailure(detail: String?): String {
        val text = detail.orEmpty()
        return when {
            isLooperMQueueNpe(text) -> "ROM/SDK Looper.mQueue uninitialized during systemMain()"
            text.contains("SecurityException", ignoreCase = true) -> "SELinux/binder denied context access"
            text.contains("returned null", ignoreCase = true) -> "ROM returned null system context"
            text.contains("ActivityThread unavailable", ignoreCase = true) -> "Hidden ActivityThread class inaccessible"
            else -> text.ifBlank { "No usable Context available" }
        }
    }
}

/**
 * Executed via `su` + `app_process` as uid=0:
 * Registers a dynamic Android AudioPolicy loopback mix matching MIC & VOICE_COMMUNICATION
 * capture presets and feeds virtual microphone PCM from soundboard + optional live mic.
 */
object RootAudioPolicyProcess {

    const val CMD_CONFIG: Byte = 1
    const val CMD_PCM: Byte = 2
    const val CMD_STOP_CLIP: Byte = 3
    const val CMD_SHUTDOWN: Byte = 4
    const val CMD_PING: Byte = 5
    const val CMD_RESUME_UPLINK: Byte = 6
    const val CMD_VERIFY_ATTACH: Byte = 7

    private class ShortRingBuffer(private val capacity: Int) {
        private val buffer = ShortArray(capacity)
        private var head = 0
        private var tail = 0
        private var count = 0

        @Synchronized
        fun push(samples: ShortArray, sampleCount: Int) {
            val safeCount = sampleCount.coerceIn(0, samples.size)
            if (safeCount <= 0 || capacity <= 0) return
            val srcOffset: Int
            val toWrite: Int
            if (safeCount >= capacity) {
                // Keep only the latest `capacity` samples to bound latency cleanly
                head = 0
                tail = 0
                count = 0
                srcOffset = safeCount - capacity
                toWrite = capacity
            } else {
                srcOffset = 0
                toWrite = safeCount
                val free = capacity - count
                if (toWrite > free) {
                    val drop = toWrite - free
                    head = (head + drop) % capacity
                    count -= drop
                }
            }
            val firstPart = minOf(toWrite, capacity - tail)
            System.arraycopy(samples, srcOffset, buffer, tail, firstPart)
            val secondPart = toWrite - firstPart
            if (secondPart > 0) {
                System.arraycopy(samples, srcOffset + firstPart, buffer, 0, secondPart)
            }
            tail = (tail + toWrite) % capacity
            count += toWrite
        }

        @Synchronized
        fun popInto(dest: ShortArray, requested: Int): Int {
            val safeReq = requested.coerceIn(0, dest.size)
            val toRead = minOf(safeReq, count)
            if (toRead <= 0) return 0
            val firstPart = minOf(toRead, capacity - head)
            System.arraycopy(buffer, head, dest, 0, firstPart)
            val secondPart = toRead - firstPart
            if (secondPart > 0) {
                System.arraycopy(buffer, 0, dest, firstPart, secondPart)
            }
            head = (head + toRead) % capacity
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

    private val systemMainAttempted = AtomicBoolean(false)

    @Volatile
    private var cachedSystemMainFailure: String? = null

    private data class PolicySession(
        val audioManager: AudioManager,
        val policy: Any,
        val virtualMicTrack: AudioTrack,
        val sampleRate: Int,
        val excludeUidApplied: Boolean,
        val presetsSummary: String = AudioCapturePresetPolicy.formatPresetsSummary(
            AudioCapturePresetPolicy.globalRootPolicyPresets()
        ),
        val handlerThread: HandlerThread? = null,
        var captureWatchCallback: AudioManager.AudioRecordingCallback? = null
    )

    data class ResolvedContext(
        val contextRef: WeakReference<Context>?,
        val source: String,
        val errorDetail: String? = null
    ) {
        val context: Context?
            get() = contextRef?.get()
    }

    private data class PreparedLooperHandle(
        val looper: Looper?,
        val handlerThread: HandlerThread?,
        val strategyUsed: String
    )

    /**
     * Safely prepares a usable Main Looper (falling back to a dedicated HandlerThread if needed)
     * so neither `ActivityThread.systemMain()` nor `Handler.<init>(Looper)` ever sees a null Looper.
     */
    private fun ensureSafeMainLooper(): PreparedLooperHandle {
        val initialMain = runCatching { Looper.getMainLooper() }.getOrNull()
        val initialMy = runCatching { Looper.myLooper() }.getOrNull()
        val strategy = LooperFallbackPolicy.chooseStrategy(
            hasMainLooper = initialMain != null,
            hasThreadLooper = initialMy != null
        )

        var strategyLabel = strategy.name
        if (initialMain == null) {
            try {
                @Suppress("DEPRECATION")
                Looper.prepareMainLooper()
                strategyLabel = "PREPARE_MAIN_LOOPER"
            } catch (t: Throwable) {
                emitLine("LOG:prepareMainLooper skipped (${formatThrowable(t)})")
                if (runCatching { Looper.myLooper() }.getOrNull() == null) {
                    runCatching { Looper.prepare() }
                        .onFailure { err -> emitLine("LOG:Looper.prepare skipped (${formatThrowable(err)})") }
                    strategyLabel = "PREPARE_THREAD_LOOPER"
                }
            }
        } else if (initialMy == null) {
            runCatching { Looper.prepare() }
                .onFailure { err -> emitLine("LOG:Looper.prepare skipped (${formatThrowable(err)})") }
            strategyLabel = "PREPARE_THREAD_LOOPER"
        }

        val resolved = runCatching { Looper.myLooper() }.getOrNull()
            ?: runCatching { Looper.getMainLooper() }.getOrNull()

        // On Android 12+ (S+), isolate AudioPolicy callbacks on a dedicated HandlerThread so
        // they never collide with systemMain's Looper on OEM ROMs (MIUI/POCO/HyperOS).
        val preferDedicatedWorker = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        if (resolved != null && !preferDedicatedWorker) {
            return PreparedLooperHandle(
                looper = resolved,
                handlerThread = null,
                strategyUsed = strategyLabel
            )
        }

        // Dedicated HandlerThread with a guaranteed prepared Looper
        return try {
            val ht = HandlerThread("JrsAudioPolicyLooper", Process.THREAD_PRIORITY_AUDIO).apply {
                start()
            }
            val workerLooper = ht.looper
            if (workerLooper != null) {
                PreparedLooperHandle(
                    looper = workerLooper,
                    handlerThread = ht,
                    strategyUsed = "${LooperInitStrategy.START_HANDLER_THREAD.name}_$strategyLabel"
                )
            } else {
                runCatching { ht.quitSafely() }
                PreparedLooperHandle(
                    looper = resolved,
                    handlerThread = null,
                    strategyUsed = strategyLabel
                )
            }
        } catch (t: Throwable) {
            emitLine("LOG:HandlerThread fallback failed (${formatThrowable(t)})")
            PreparedLooperHandle(
                looper = resolved,
                handlerThread = null,
                strategyUsed = if (resolved != null) strategyLabel else "NO_LOOPER"
            )
        }
    }

    /**
     * Never constructs Handler(null) — returns null cleanly when no prepared Looper exists.
     */
    fun createSafeHandler(preferredLooper: Looper? = null): Handler? {
        val looper = preferredLooper
            ?: runCatching { Looper.myLooper() }.getOrNull()
            ?: runCatching { Looper.getMainLooper() }.getOrNull()
            ?: return null
        return runCatching { Handler(looper) }.getOrNull()
    }

    /**
     * Unwraps reflection wrappers like InvocationTargetException (whose outer message is often null)
     * so diagnostic logs always report the real underlying failure cause.
     */
    fun unwrapThrowable(throwable: Throwable): Throwable {
        var current: Throwable = throwable
        var depth = 0
        while (depth < 6) {
            val next = when (current) {
                is java.lang.reflect.InvocationTargetException -> current.targetException ?: current.cause
                else -> current.cause
            }
            if (next == null || next === current) break
            current = next
            depth++
        }
        return current
    }

    fun formatThrowable(throwable: Throwable): String {
        val root = unwrapThrowable(throwable)
        val msg = root.message?.trim().takeIf { !it.isNullOrEmpty() } ?: "no detail"
        return "${root.javaClass.simpleName}: $msg"
    }

    /**
     * Resolves a usable Context without crashing on Android builds or Temp Root / Shizuku contexts
     * where ActivityThread.systemMain().getSystemContext() throws InvocationTargetException(null).
     * Order:
     *   1. ActivityThread.currentApplication()?.applicationContext
     *   2. ActivityThread.currentActivityThread()?.getApplication()?.applicationContext
     *   3. createPackageContext(preferredPackage) on any available base/app context
     *   4. Optional fallback: ActivityThread.systemMain()?.getSystemContext()
     */
    private fun resolveAudioContext(preferredPackage: String?): ResolvedContext {
        val errors = ArrayList<String>(4)
        val atClass = try {
            Class.forName("android.app.ActivityThread")
        } catch (t: Throwable) {
            return ResolvedContext(
                contextRef = null,
                source = "none",
                errorDetail = "ActivityThread unavailable (${formatThrowable(t)})"
            )
        }

        var candidateBase: Context? = null

        // 1. Try currentApplication().applicationContext
        try {
            val app = atClass.getMethod("currentApplication").invoke(null) as? Context
            val appCtx = app?.applicationContext ?: app
            if (appCtx != null) {
                return ResolvedContext(contextRef = WeakReference(appCtx), source = "applicationContext")
            }
        } catch (t: Throwable) {
            val detail = formatThrowable(t)
            errors.add("currentApplication=$detail")
            emitLine("LOG:currentApplication skipped ($detail)")
        }

        // 2. Try currentActivityThread() -> getApplication().applicationContext / getSystemContext()
        try {
            val thread = atClass.getMethod("currentActivityThread").invoke(null)
            if (thread != null) {
                val app = runCatching {
                    atClass.getMethod("getApplication").invoke(thread) as? Context
                }.getOrNull()
                val appCtx = app?.applicationContext ?: app
                if (appCtx != null) {
                    return ResolvedContext(contextRef = WeakReference(appCtx), source = "activityThread.applicationContext")
                }

                val existingSys = runCatching {
                    atClass.getMethod("getSystemContext").invoke(thread) as? Context
                }.getOrNull()
                if (existingSys != null) {
                    candidateBase = existingSys
                }
            }
        } catch (t: Throwable) {
            val detail = formatThrowable(t)
            errors.add("currentActivityThread=$detail")
            emitLine("LOG:currentActivityThread skipped ($detail)")
        }

        // 3. Try creating package context from candidateBase when available
        if (candidateBase != null) {
            if (!preferredPackage.isNullOrBlank()) {
                try {
                    val pkgCtx = candidateBase.createPackageContext(
                        preferredPackage,
                        Context.CONTEXT_IGNORE_SECURITY
                    )
                    val pkgAppCtx = pkgCtx.applicationContext ?: pkgCtx
                    return ResolvedContext(contextRef = WeakReference(pkgAppCtx), source = "packageContext:$preferredPackage")
                } catch (t: Throwable) {
                    val detail = formatThrowable(t)
                    errors.add("createPackageContext=$detail")
                    emitLine("LOG:createPackageContext skipped ($detail)")
                }
            }
            return ResolvedContext(contextRef = WeakReference(candidateBase), source = "existingSystemContext")
        }

        // 4. Optional fallback: ActivityThread.systemMain().getSystemContext()
        // Guarded to run at most once and strictly require a prepared Main Looper so mQueue never NPEs.
        val hasMainLooper = runCatching { Looper.getMainLooper() != null }.getOrDefault(false)
        if (!hasMainLooper) {
            val reason = "systemMain skipped (Main Looper is null)"
            cachedSystemMainFailure = reason
            errors.add(reason)
            emitLine("LOG:$reason")
        } else if (systemMainAttempted.compareAndSet(false, true)) {
            try {
                val systemMain = atClass.getMethod("systemMain").invoke(null)
                if (systemMain == null) {
                    val reason = "systemMain=returned null instance"
                    cachedSystemMainFailure = reason
                    errors.add(reason)
                    emitLine("LOG:$reason")
                } else {
                    val sysCtx = atClass.getMethod("getSystemContext").invoke(systemMain) as? Context
                    if (sysCtx != null) {
                        if (!preferredPackage.isNullOrBlank()) {
                            val pkgCtx = runCatching {
                                sysCtx.createPackageContext(preferredPackage, Context.CONTEXT_IGNORE_SECURITY)
                            }.getOrNull()
                            if (pkgCtx != null) {
                                return ResolvedContext(
                                    contextRef = WeakReference(pkgCtx.applicationContext ?: pkgCtx),
                                    source = "systemMain.packageContext:$preferredPackage"
                                )
                            }
                        }
                        return ResolvedContext(contextRef = WeakReference(sysCtx), source = "systemContext_fallback")
                    }
                    val reason = "systemMain=returned null context"
                    cachedSystemMainFailure = reason
                    errors.add(reason)
                    emitLine("LOG:$reason")
                }
            } catch (t: Throwable) {
                val detail = formatThrowable(t)
                val reason = "systemMain=$detail"
                cachedSystemMainFailure = reason
                errors.add(reason)
                emitLine("LOG:systemContext fallback failed ($detail)")
            }
        } else {
            cachedSystemMainFailure?.let { prev ->
                errors.add(prev)
            }
        }

        val combinedError = errors.joinToString(" | ").ifBlank { "No usable Context available" }
        val classified = LooperFallbackPolicy.classifyContextFailure(combinedError)
        return ResolvedContext(
            contextRef = null,
            source = "none",
            errorDetail = "$classified [$combinedError]"
        )
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val looperHandle = ensureSafeMainLooper()
        val mainLooper = looperHandle.looper

        val preferredRate = args.getOrNull(0)?.toIntOrNull() ?: 48000
        val preferredPackage = args.getOrNull(1)?.trim().takeIf { !it.isNullOrEmpty() }
        val modeTag = args.getOrNull(2)?.trim().orEmpty().ifEmpty { "permanent" }

        emitLine(
            "LOG:Init mode=$modeTag rate=$preferredRate pkg=${preferredPackage ?: "auto"} " +
                "looper=${looperHandle.strategyUsed} mainReady=${runCatching { Looper.getMainLooper() != null }.getOrDefault(false)}"
        )

        val resolved = resolveAudioContext(preferredPackage)
        val context = resolved.context
        if (context == null) {
            emitLine("FAILED:Audio context unavailable (${resolved.errorDetail ?: "unknown error"})")
            runCatching { looperHandle.handlerThread?.quitSafely() }
            System.exit(1)
            return
        }
        emitLine("LOG:Context resolved via ${resolved.source}")

        val audioManager = try {
            context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        } catch (t: Throwable) {
            emitLine("FAILED:AudioManager unavailable (${formatThrowable(t)})")
            runCatching { looperHandle.handlerThread?.quitSafely() }
            System.exit(1)
            return
        }
        if (audioManager == null) {
            emitLine("FAILED:AudioManager returned null (${resolved.source})")
            runCatching { looperHandle.handlerThread?.quitSafely() }
            System.exit(1)
            return
        }

        val sessionResult = createAndRegisterPolicy(
            context = context,
            audioManager = audioManager,
            preferredRate = preferredRate,
            policyLooper = mainLooper,
            handlerThread = looperHandle.handlerThread
        )
        val session = sessionResult.first
        if (session == null) {
            emitLine("FAILED:${sessionResult.second}")
            runCatching { looperHandle.handlerThread?.quitSafely() }
            System.exit(1)
            return
        }

        val running = AtomicBoolean(true)
        val myVoiceEnabled = AtomicBoolean(false)
        val micWakeLock = Object()
        val micRecordLock = Object()
        val activeMicRecordRef = arrayOfNulls<AudioRecord>(1)
        val activeMicSourceRef = IntArray(1) { -1 }
        val clipResetSeq = AtomicInteger(0)
        val ringBuffer = ShortRingBuffer(session.sampleRate.coerceAtLeast(16000) * 4) // 4.0s clip ring buffer
        val micRingBuffer = ShortRingBuffer((session.sampleRate / 2).coerceAtLeast(8000)) // 0.5s live mic ring buffer

        emitLine("READY:AUDIOPOLICY:${session.sampleRate}:${session.excludeUidApplied}")
        emitLine("LOG:PolicyPresets=${session.presetsSummary} rate=${session.sampleRate}Hz exclUid=${session.excludeUidApplied}")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val watchHandler = createSafeHandler(looperHandle.handlerThread?.looper ?: mainLooper)
            if (watchHandler != null) {
                var lastLoggedSources = ""
                val watchCb = object : AudioManager.AudioRecordingCallback() {
                    override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
                        if (!running.get()) return
                        val sourcesText = configs
                            ?.map { cfg -> AudioCapturePresetPolicy.sourceName(cfg.clientAudioSource) }
                            ?.distinct()
                            ?.joinToString(",")
                            ?.ifBlank { "none" }
                            ?: "none"
                        if (sourcesText != lastLoggedSources) {
                            lastLoggedSources = sourcesText
                            emitLine("LOG:RootCaptureWatch sources=[$sourcesText]")
                        }
                        runCatching { session.audioManager.isMicrophoneMute = false }
                        val trackState = runCatching { session.virtualMicTrack.playState }.getOrDefault(-1)
                        if (trackState != AudioTrack.PLAYSTATE_PLAYING) {
                            runCatching { session.virtualMicTrack.play() }
                            val nowState = runCatching { session.virtualMicTrack.playState }.getOrDefault(-1)
                            emitLine("LOG:StreamState component=TRACK event=CAPTURE_WATCH_PLAY prev=$trackState now=$nowState sources=[$sourcesText]")
                        }
                    }
                }
                val regOk = runCatching {
                    session.audioManager.registerAudioRecordingCallback(watchCb, watchHandler)
                    true
                }.getOrDefault(false)
                if (regOk) {
                    session.captureWatchCallback = watchCb
                }
            }
        }

        val readerThread = Thread {
            try {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_MORE_FAVORABLE) }
                val dis = DataInputStream(BufferedInputStream(System.`in`, 32768))
                var pcmReadBytes = ByteArray(8192)
                var pcmReadShorts = ShortArray(4096)
                while (running.get()) {
                    val cmd = dis.readByte()
                    val voiceFlag = dis.readByte()
                    val len = dis.readInt()

                    when (cmd) {
                        CMD_CONFIG -> {
                            val newVoice = voiceFlag.toInt() != 0
                            val changed = myVoiceEnabled.getAndSet(newVoice) != newVoice
                            if (!newVoice) {
                                // Unblock any pending READ_BLOCKING call immediately so VOICE_RECOGNITION releases cleanly.
                                synchronized(micRecordLock) {
                                    runCatching {
                                        val rec = activeMicRecordRef[0]
                                        if (rec != null && rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                                            rec.stop()
                                        }
                                    }
                                }
                            }
                            synchronized(micWakeLock) {
                                micWakeLock.notifyAll()
                            }
                            if (changed) {
                                emitLine("LOG:Config myVoice=$newVoice clipRingAvail=${ringBuffer.available()} micRingAvail=${micRingBuffer.available()}")
                            }
                            if (len > 0 && len <= 1024) {
                                dis.skipBytes(len)
                            }
                        }
                        CMD_PCM -> {
                            // Never let an in-flight CMD_PCM overwrite a rapid My Voice toggle (CMD_CONFIG).
                            if (len in 2..262144) {
                                if (len > pcmReadBytes.size) {
                                    pcmReadBytes = ByteArray(len)
                                }
                                dis.readFully(pcmReadBytes, 0, len)
                                val shortCount = len / 2
                                if (shortCount > pcmReadShorts.size) {
                                    pcmReadShorts = ShortArray(shortCount)
                                }
                                var bIdx = 0
                                for (i in 0 until shortCount) {
                                    val lo = pcmReadBytes[bIdx++].toInt() and 0xFF
                                    val hi = pcmReadBytes[bIdx++].toInt()
                                    pcmReadShorts[i] = ((hi shl 8) or lo).toShort()
                                }
                                ringBuffer.push(pcmReadShorts, shortCount)
                            } else if (len > 0) {
                                dis.skipBytes(len)
                            }
                        }
                        CMD_STOP_CLIP -> {
                            val newVoice = voiceFlag.toInt() != 0
                            myVoiceEnabled.set(newVoice)
                            if (!newVoice) {
                                synchronized(micRecordLock) {
                                    runCatching {
                                        val rec = activeMicRecordRef[0]
                                        if (rec != null && rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                                            rec.stop()
                                        }
                                    }
                                }
                            }
                            synchronized(micWakeLock) { micWakeLock.notifyAll() }
                            ringBuffer.clear()
                            clipResetSeq.incrementAndGet()
                        }
                        CMD_SHUTDOWN -> {
                            running.set(false)
                            break
                        }
                        CMD_PING -> {
                            myVoiceEnabled.set(voiceFlag.toInt() != 0)
                            if (len > 0 && len <= 1024) dis.skipBytes(len)
                            emitLine("PONG")
                        }
                        CMD_RESUME_UPLINK -> {
                            val newVoice = voiceFlag.toInt() != 0
                            myVoiceEnabled.set(newVoice)
                            synchronized(micWakeLock) { micWakeLock.notifyAll() }
                            if (len > 0 && len <= 1024) dis.skipBytes(len)
                            val prevState = runCatching { session.virtualMicTrack.playState }.getOrDefault(-1)
                            if (prevState != AudioTrack.PLAYSTATE_PLAYING) {
                                runCatching {
                                    session.audioManager.isMicrophoneMute = false
                                    session.virtualMicTrack.play()
                                }
                                val nowState = runCatching { session.virtualMicTrack.playState }.getOrDefault(-1)
                                emitLine("LOG:StreamState component=TRACK event=UPLINK_REBIND prevPlayState=$prevState nowPlayState=$nowState myVoice=$newVoice")
                            }
                        }
                        CMD_VERIFY_ATTACH -> {
                            val newVoice = voiceFlag.toInt() != 0
                            myVoiceEnabled.set(newVoice)
                            synchronized(micWakeLock) { micWakeLock.notifyAll() }
                            if (len > 0 && len <= 1024) dis.skipBytes(len)
                            val trackInitialized = runCatching {
                                session.virtualMicTrack.state == AudioTrack.STATE_INITIALIZED
                            }.getOrDefault(false)
                            if (trackInitialized) {
                                runCatching {
                                    if (session.virtualMicTrack.playState != AudioTrack.PLAYSTATE_PLAYING) {
                                        session.virtualMicTrack.play()
                                    }
                                    session.audioManager.isMicrophoneMute = false
                                }
                                val nowState = runCatching { session.virtualMicTrack.playState }.getOrDefault(-1)
                                emitLine("ATTACH_OK:playState=$nowState")
                            } else {
                                emitLine("ATTACH_LOST:trackInit=false")
                            }
                        }
                        else -> {
                            if (len > 0 && len <= 262144) dis.skipBytes(len)
                        }
                    }
                }
            } catch (_: EOFException) {
                running.set(false)
            } catch (_: Throwable) {
                running.set(false)
            } finally {
                running.set(false)
                // Unblock any AudioTrack.WRITE_BLOCKING wait immediately on shutdown/EOF.
                runCatching {
                    if (session.virtualMicTrack.playState == AudioTrack.PLAYSTATE_PLAYING) {
                        session.virtualMicTrack.pause()
                        session.virtualMicTrack.flush()
                        session.virtualMicTrack.stop()
                    }
                }
                mainLooper?.quitSafely()
            }
        }
        readerThread.name = "JrsRootStdinReader"
        readerThread.isDaemon = true
        readerThread.start()

        // Isolate AudioRecord open/read/close off the audio pump so toggling My Voice
        // never stalls, starves, or mutes active clip/music uplink output.
        val micCaptureThread = Thread {
            runMicCaptureLoop(
                session = session,
                running = running,
                myVoiceEnabled = myVoiceEnabled,
                micRingBuffer = micRingBuffer,
                micWakeLock = micWakeLock,
                micRecordLock = micRecordLock,
                activeMicRecordRef = activeMicRecordRef,
                activeMicSourceRef = activeMicSourceRef
            )
        }
        micCaptureThread.name = "JrsRootMicCapture"
        micCaptureThread.isDaemon = true
        micCaptureThread.start()

        val pumpThread = Thread {
            runPcmPump(session, running, myVoiceEnabled, ringBuffer, micRingBuffer, clipResetSeq)
            mainLooper?.quitSafely()
        }
        pumpThread.name = "JrsRootAudioPump"
        pumpThread.start()

        if (mainLooper != null && looperHandle.handlerThread == null) {
            try {
                Looper.loop()
            } catch (_: Throwable) {
            }
        } else {
            // HandlerThread owns its own loop; wait until stdin reader or pump terminates.
            runCatching { readerThread.join() }
        }

        running.set(false)
        try {
            pumpThread.join(600L)
        } catch (_: Throwable) {
        }
        try {
            micCaptureThread.join(400L)
        } catch (_: Throwable) {
        }

        cleanupPolicySession(session)
        emitLine("STOPPED")
        System.exit(0)
    }

    private enum class PumpStreamPhase {
        IDLE,
        PREBUFFER,
        ACTIVE,
        DRAINING
    }

    private fun runMicCaptureLoop(
        session: PolicySession,
        running: AtomicBoolean,
        myVoiceEnabled: AtomicBoolean,
        micRingBuffer: ShortRingBuffer,
        micWakeLock: Object,
        micRecordLock: Object,
        activeMicRecordRef: Array<AudioRecord?>,
        activeMicSourceRef: IntArray
    ) {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
        val frameSamples = (session.sampleRate / 50).coerceAtLeast(320)
        val micBuf = ShortArray(frameSamples)
        var micHandle: MicSessionHandles? = null
        var micSourceUsed = -1
        var consecutiveZeroReads = 0
        var openFailCount = 0

        try {
            while (running.get()) {
                val wantMic = myVoiceEnabled.get()
                if (!wantMic) {
                    if (micHandle != null && AudioCaptureAttachmentPolicy.shouldReleaseRootMicImmediately(wantMic)) {
                        val toClose = micHandle
                        val releasedSrc = micSourceUsed
                        synchronized(micRecordLock) {
                            activeMicRecordRef[0] = null
                            activeMicSourceRef[0] = -1
                        }
                        micHandle = null
                        micSourceUsed = -1
                        closeMicRecorder(toClose)
                        micRingBuffer.clear()
                        val srcLabel = AudioCapturePresetPolicy.sourceName(releasedSrc)
                        emitLine("LOG:MicSourceReleased source=$srcLabel")
                        emitLine("LOG:StreamState component=MIC from=ACTIVE to=RELEASED source=$srcLabel")
                    }
                    consecutiveZeroReads = 0
                    openFailCount = 0
                    synchronized(micWakeLock) {
                        if (!myVoiceEnabled.get() && running.get()) {
                            try {
                                micWakeLock.wait(25L)
                            } catch (_: InterruptedException) {
                                return
                            }
                        }
                    }
                    continue
                }

                if (micHandle == null) {
                    val opened = openMicRecorder(
                        audioManager = session.audioManager,
                        sampleRate = session.sampleRate,
                        frameSamples = frameSamples,
                        excludeUidApplied = session.excludeUidApplied
                    )
                    micHandle = opened
                    micSourceUsed = opened?.source ?: -1
                    synchronized(micRecordLock) {
                        activeMicRecordRef[0] = opened?.record
                        activeMicSourceRef[0] = micSourceUsed
                    }
                    consecutiveZeroReads = 0
                    if (opened == null) {
                        openFailCount++
                        if (openFailCount == 1 || openFailCount % 10 == 0) {
                            emitLine("LOG:MicCaptureUnavailable retry=$openFailCount exclUid=${session.excludeUidApplied}")
                        }
                        val waitMs = when {
                            openFailCount <= 2 -> 40L
                            openFailCount <= 6 -> 100L
                            else -> 200L
                        }
                        try {
                            Thread.sleep(waitMs)
                        } catch (_: InterruptedException) {
                            break
                        }
                        continue
                    }
                    openFailCount = 0
                    emitLine("LOG:StreamState component=MIC from=IDLE to=ACTIVE source=${AudioCapturePresetPolicy.sourceName(micSourceUsed)}")
                }

                val activeRecord = micHandle.record
                val read = runCatching {
                    activeRecord.read(micBuf, 0, frameSamples, AudioRecord.READ_BLOCKING)
                }.getOrDefault(-1)

                when {
                    read > 0 && myVoiceEnabled.get() -> {
                        consecutiveZeroReads = 0
                        micRingBuffer.push(micBuf, read)
                    }
                    !myVoiceEnabled.get() -> {
                        continue
                    }
                    read == 0 -> {
                        consecutiveZeroReads++
                        if (consecutiveZeroReads >= 50) {
                            emitLine("LOG:MicHandoffRecover reason=zero_reads($consecutiveZeroReads)")
                            val toClose = micHandle
                            synchronized(micRecordLock) {
                                activeMicRecordRef[0] = null
                                activeMicSourceRef[0] = -1
                            }
                            micHandle = null
                            micSourceUsed = -1
                            closeMicRecorder(toClose)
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
                            emitLine("LOG:MicHandoffRecover reason=read_error($read) retry=$openFailCount")
                        }
                        val toClose = micHandle
                        synchronized(micRecordLock) {
                            activeMicRecordRef[0] = null
                            activeMicSourceRef[0] = -1
                        }
                        micHandle = null
                        micSourceUsed = -1
                        closeMicRecorder(toClose)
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
            synchronized(micRecordLock) {
                activeMicRecordRef[0] = null
                activeMicSourceRef[0] = -1
            }
            closeMicRecorder(micHandle)
            micRingBuffer.clear()
        }
    }

    private fun runPcmPump(
        session: PolicySession,
        running: AtomicBoolean,
        myVoiceEnabled: AtomicBoolean,
        ringBuffer: ShortRingBuffer,
        micRingBuffer: ShortRingBuffer,
        clipResetSeq: AtomicInteger
    ) {
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        } catch (_: Throwable) {
        }

        val frameSamples = (session.sampleRate / 50).coerceAtLeast(320) // 20ms frame
        val clipFrame = ShortArray(frameSamples)
        val micFrame = ShortArray(frameSamples)
        val mixFrame = ShortArray(frameSamples)
        val zeroFrame = ShortArray(frameSamples)

        var clipPhase = PumpStreamPhase.IDLE
        var micPhase = PumpStreamPhase.IDLE
        var lastSeenResetSeq = clipResetSeq.get()
        var pumpFrameCounter = 0L
        var wasClipGap = true
        var clipHadAudio = false
        var midClipUnderruns = 0L
        var silentFramesAfterClip = 0
        var maxPumpGapMs = 0L
        var lastPumpNs = 0L

        fun transitionClipPhase(next: PumpStreamPhase, @Suppress("UNUSED_PARAMETER") clipAvail: Int) {
            clipPhase = next
        }

        fun transitionMicPhase(next: PumpStreamPhase, @Suppress("UNUSED_PARAMETER") micAvail: Int) {
            micPhase = next
        }

        try {
            session.virtualMicTrack.play()
            emitLine("LOG:StreamState component=TRACK from=CREATED to=PLAYING rate=${session.sampleRate}Hz")

            while (running.get()) {
                pumpFrameCounter++

                val curResetSeq = clipResetSeq.get()
                if (curResetSeq != lastSeenResetSeq) {
                    lastSeenResetSeq = curResetSeq
                    wasClipGap = true
                    clipHadAudio = false
                    silentFramesAfterClip = 0
                    transitionClipPhase(PumpStreamPhase.IDLE, ringBuffer.available())
                }

                // Wait briefly ONLY on fresh clip start (never mid-stream) so the first 4 frames (80ms) settle cleanly.
                if (clipPhase == PumpStreamPhase.IDLE && !clipHadAudio && ringBuffer.available() in 1 until (frameSamples * 4)) {
                    var spins = 0
                    while (running.get() && spins < 4 && ringBuffer.available() < frameSamples * 4) {
                        spins++
                        try {
                            Thread.sleep(5L)
                        } catch (_: InterruptedException) {
                            break
                        }
                    }
                }

                val nowPumpNs = System.nanoTime()
                if (lastPumpNs > 0L && clipHadAudio) {
                    val gapMs = (nowPumpNs - lastPumpNs) / 1_000_000L
                    if (gapMs > maxPumpGapMs) maxPumpGapMs = gapMs
                }
                lastPumpNs = nowPumpNs

                val clipCount = ringBuffer.popInto(clipFrame, frameSamples)
                if (clipCount > 0) {
                    if (wasClipGap) {
                        if (clipHadAudio && silentFramesAfterClip >= 2) {
                            midClipUnderruns++
                        }
                        val fadeInLen = minOf(48, clipCount)
                        for (i in 0 until fadeInLen) {
                            val t = (i + 1).toFloat() / fadeInLen.toFloat()
                            val gain = (0.5 * (1.0 - kotlin.math.cos(kotlin.math.PI * t))).toFloat()
                            clipFrame[i] = (clipFrame[i].toFloat() * gain).roundToInt().toShort()
                        }
                    }
                    clipHadAudio = true
                    silentFramesAfterClip = 0
                    wasClipGap = false
                    val availAfterPop = ringBuffer.available()
                    transitionClipPhase(PumpStreamPhase.ACTIVE, availAfterPop)
                    if (pumpFrameCounter % 2L == 0L) {
                        emitLine("BUF:$availAfterPop")
                    }
                } else {
                    if (clipHadAudio) {
                        silentFramesAfterClip++
                        if (silentFramesAfterClip == 1) {
                            emitLine("BUF:0")
                        }
                        if (silentFramesAfterClip >= 2) {
                            wasClipGap = true
                        }
                        if (silentFramesAfterClip >= 25) {
                            if (midClipUnderruns > 0L || maxPumpGapMs > 45L) {
                                emitLine("LOG:UnderrunTelemetry midClipUnderruns=$midClipUnderruns maxPumpGapMs=$maxPumpGapMs")
                            }
                            clipHadAudio = false
                            midClipUnderruns = 0L
                            maxPumpGapMs = 0L
                            silentFramesAfterClip = 0
                        }
                    } else {
                        wasClipGap = true
                    }
                    transitionClipPhase(PumpStreamPhase.IDLE, 0)
                }

                val wantMic = myVoiceEnabled.get()
                val micCount = if (wantMic) {
                    val popped = micRingBuffer.popInto(micFrame, frameSamples)
                    if (popped > 0) {
                        transitionMicPhase(PumpStreamPhase.ACTIVE, micRingBuffer.available())
                    } else {
                        transitionMicPhase(PumpStreamPhase.IDLE, 0)
                    }
                    popped
                } else {
                    transitionMicPhase(PumpStreamPhase.IDLE, 0)
                    0
                }

                when {
                    clipCount > 0 && micCount > 0 -> {
                        val outCount = maxOf(clipCount, micCount).coerceAtMost(frameSamples)
                        for (i in 0 until outCount) {
                            val c = if (i < clipCount) clipFrame[i].toInt() else 0
                            val m = if (i < micCount) micFrame[i].toInt() else 0
                            val sumNorm = (c + m) / 32768.0f
                            val mag = abs(sumNorm)
                            val limited = if (mag > 0.85f) {
                                val sign = if (sumNorm >= 0f) 1f else -1f
                                val excess = ((mag - 0.85f) / 0.15f).toDouble()
                                sign * (0.85f + 0.15f * tanh(excess).toFloat())
                            } else {
                                sumNorm
                            }
                            mixFrame[i] = (limited * 32767.0f).roundToInt().coerceIn(-32768, 32767).toShort()
                        }
                        for (i in outCount until frameSamples) {
                            mixFrame[i] = 0
                        }
                        writeUplinkFrameBlocking(session.virtualMicTrack, mixFrame, frameSamples, running)
                    }
                    clipCount > 0 -> {
                        if (clipCount < frameSamples) {
                            val tailLen = minOf(32, frameSamples - clipCount)
                            val startSample = clipFrame[clipCount - 1].toFloat()
                            for (i in 0 until tailLen) {
                                val fade = 1f - ((i + 1).toFloat() / tailLen.toFloat())
                                clipFrame[clipCount + i] = (startSample * fade).roundToInt().toShort()
                            }
                            for (i in (clipCount + tailLen) until frameSamples) {
                                clipFrame[i] = 0
                            }
                        }
                        writeUplinkFrameBlocking(session.virtualMicTrack, clipFrame, frameSamples, running)
                    }
                    micCount > 0 -> {
                        writeUplinkFrameBlocking(session.virtualMicTrack, micFrame, micCount, running)
                    }
                    else -> {
                        writeUplinkFrameBlocking(session.virtualMicTrack, zeroFrame, frameSamples, running)
                    }
                }
            }
        } catch (t: Throwable) {
            emitLine("LOG:PcmPumpError ${formatThrowable(t)}")
        }
    }

    private fun writeUplinkFrameBlocking(
        track: AudioTrack,
        samples: ShortArray,
        sampleCount: Int,
        running: AtomicBoolean
    ) {
        var offset = 0
        var consecutiveErrors = 0
        while (offset < sampleCount && running.get()) {
            val curPlayState = runCatching { track.playState }.getOrDefault(AudioTrack.PLAYSTATE_PLAYING)
            if (curPlayState != AudioTrack.PLAYSTATE_PLAYING) {
                runCatching { track.play() }
                emitLine("LOG:StreamState component=TRACK from=$curPlayState to=RESUMED")
            }
            val written = runCatching {
                track.write(samples, offset, sampleCount - offset, AudioTrack.WRITE_BLOCKING)
            }.getOrDefault(AudioTrack.ERROR_INVALID_OPERATION)
            if (written > 0) {
                if (consecutiveErrors > 0) {
                    emitLine("LOG:VirtualMicWriteRecovered afterErrors=$consecutiveErrors")
                }
                consecutiveErrors = 0
                offset += written
            } else if (written == 0) {
                try {
                    Thread.sleep(4L)
                } catch (_: InterruptedException) {
                    break
                }
            } else {
                consecutiveErrors++
                if (consecutiveErrors == 1) {
                    emitLine("LOG:VirtualMicWriteWarn code=$written playState=${runCatching { track.playState }.getOrDefault(-1)}")
                }
                if (RootSessionRecoveryPolicy.shouldTreatWriteErrorAsFatal(consecutiveErrors, written)) {
                    emitLine("LOG:VirtualMicWriteFatal code=$written streak=$consecutiveErrors")
                    running.set(false)
                    break
                }
                if (written != AudioTrack.ERROR_DEAD_OBJECT) {
                    runCatching {
                        if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                            track.play()
                            emitLine("LOG:StreamState component=TRACK event=WRITE_ERROR_RESUME")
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
    }

    private data class MicSessionHandles(
        val record: AudioRecord,
        val source: Int
    )

    private fun findPhysicalBuiltInMic(audioManager: AudioManager): AudioDeviceInfo? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null
        return runCatching {
            val inputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            val nonSubmix = inputs.filter { dev ->
                dev.type != AudioDeviceInfo.TYPE_REMOTE_SUBMIX &&
                    !dev.productName.toString().contains("submix", ignoreCase = true)
            }
            nonSubmix.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
                ?: nonSubmix.firstOrNull()
        }.getOrNull()
    }

    private fun openMicRecorder(
        audioManager: AudioManager,
        sampleRate: Int,
        frameSamples: Int,
        excludeUidApplied: Boolean
    ): MicSessionHandles? {
        val sources = AudioCapturePresetPolicy.buildMicCaptureFallbackOrder(
            apiLevel = Build.VERSION.SDK_INT,
            excludeUidApplied = excludeUidApplied
        )
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(frameSamples * 4)
        val physicalMic = findPhysicalBuiltInMic(audioManager)

        var fallbackSubmixHandle: MicSessionHandles? = null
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
                    if (physicalMic != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        val pinned = runCatching { rec.setPreferredDevice(physicalMic) }.getOrDefault(false)
                        if (pinned) {
                            emitLine(
                                "LOG:MicPreferredDevice id=${physicalMic.id} type=${physicalMic.type} " +
                                    "name=${physicalMic.productName} exclUid=$excludeUidApplied"
                            )
                        }
                    }
                    rec.startRecording()
                    if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        val routedDev = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                            runCatching { rec.routedDevice }.getOrNull()
                        } else null
                        val isSubmixLoop = routedDev?.type == AudioDeviceInfo.TYPE_REMOTE_SUBMIX
                        emitLine(
                            "LOG:MicRoutedDevice source=${AudioCapturePresetPolicy.sourceName(src)} " +
                                "type=${routedDev?.type ?: -1} id=${routedDev?.id ?: -1} submix=$isSubmixLoop"
                        )
                        val handle = MicSessionHandles(
                            record = rec,
                            source = src
                        )
                        if (!isSubmixLoop || excludeUidApplied) {
                            closeMicRecorder(fallbackSubmixHandle)
                            emitLine(
                                "LOG:MicCaptureSource=${AudioCapturePresetPolicy.sourceName(src)} " +
                                    "rate=${sampleRate}Hz exclUid=$excludeUidApplied"
                            )
                            return handle
                        }
                        if (fallbackSubmixHandle == null) {
                            fallbackSubmixHandle = handle
                        } else {
                            closeMicRecorder(handle)
                        }
                        continue
                    }
                }
                rec.release()
            } catch (_: Throwable) {
            }
        }
        if (fallbackSubmixHandle != null) {
            emitLine(
                "LOG:MicCaptureSource=${AudioCapturePresetPolicy.sourceName(fallbackSubmixHandle.source)} " +
                    "rate=${sampleRate}Hz exclUid=$excludeUidApplied note=submix_fallback"
            )
            return fallbackSubmixHandle
        }
        return null
    }

    private fun closeMicRecorder(handle: MicSessionHandles?) {
        if (handle == null) return
        val rec = handle.record
        try {
            if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                rec.stop()
            }
        } catch (_: Throwable) {
        }
        try {
            rec.release()
        } catch (_: Throwable) {
        }
    }

    private data class BinderAttachHealth(
        val healthy: Boolean,
        val summary: String
    )

    private fun probeBinderAndAudioServerStatus(): BinderAttachHealth {
        return try {
            val smClass = Class.forName("android.os.ServiceManager")
            val checkService = smClass.getMethod("checkService", String::class.java)
            val audioBinder = checkService.invoke(null, "audio") as? IBinder
            val policyBinder = checkService.invoke(null, "media.audio_policy") as? IBinder
            val flingerBinder = checkService.invoke(null, "media.audio_flinger") as? IBinder

            val audioAlive = audioBinder?.isBinderAlive == true
            val policyAlive = policyBinder?.isBinderAlive == true
            val flingerAlive = flingerBinder?.isBinderAlive == true

            val checkAfCode = runCatching {
                val asClass = Class.forName("android.media.AudioSystem")
                asClass.getMethod("checkAudioFlinger").invoke(null) as Int
            }.getOrDefault(-19)
            val afDesc = AudioPolicyStatusDecoder.describeBinderStatus(checkAfCode)
            val healthy = policyAlive && flingerAlive && checkAfCode == 0
            val summary = "audio=$audioAlive policy=$policyAlive flinger=$flingerAlive checkAf=$checkAfCode($afDesc)"
            BinderAttachHealth(healthy = healthy, summary = summary)
        } catch (t: Throwable) {
            BinderAttachHealth(healthy = false, summary = "binderProbe=${formatThrowable(t)}")
        }
    }

    private fun runBoundedShell(cmd: String, timeoutMs: Long = 700L): String {
        return try {
            val p = ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start()
            val text = BufferedReader(InputStreamReader(p.inputStream)).use { it.readText() }
            if (!p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                p.destroyForcibly()
            }
            text.take(8192)
        } catch (_: Throwable) {
            ""
        }
    }

    private fun verifyAudioserverAttachSnapshot(): AudioserverAttachSnapshot {
        val pidOut = runBoundedShell("pidof audioserver 2>/dev/null", timeoutMs = 400L)
        val policyOut = runBoundedShell(
            "dumpsys media.audio_policy 2>/dev/null | grep -i -E 'Mix|Loopback|Preset|Submix|Rule' | head -n 45",
            timeoutMs = 700L
        )
        val flingerOut = runBoundedShell(
            "dumpsys media.audio_flinger 2>/dev/null | grep -i -E 'Submix|Loopback|Virtual|Standby|Active|AudioStreamIn' | head -n 45",
            timeoutMs = 700L
        )
        return AudioserverVerifyParser.parseDumpsysAttachSummary(
            audioPolicyDump = policyOut,
            audioFlingerDump = flingerOut,
            pidofAudioserver = pidOut
        )
    }

    private fun createAndRegisterPolicy(
        context: Context,
        audioManager: AudioManager,
        preferredRate: Int,
        policyLooper: Looper?,
        handlerThread: HandlerThread?
    ): Pair<PolicySession?, String> {
        val binderHealth = probeBinderAndAudioServerStatus()
        emitLine("LOG:BinderStatus ${binderHealth.summary} sdk=${Build.VERSION.SDK_INT}")
        if (!binderHealth.healthy) {
            return null to "Binder/HAL unavailable (${binderHealth.summary})"
        }

        val sampleRates = listOf(preferredRate, 48000, 16000).distinct()
        val channelMasks = listOf(AudioFormat.CHANNEL_IN_MONO, AudioFormat.CHANNEL_OUT_MONO)
        var lastError = "AudioPolicy unsupported on this device (${binderHealth.summary})"

        val mixingRuleClass = Class.forName("android.media.audiopolicy.AudioMixingRule")
        val mixingRuleBuilderClass = Class.forName("android.media.audiopolicy.AudioMixingRule\$Builder")
        val audioMixClass = Class.forName("android.media.audiopolicy.AudioMix")
        val audioMixBuilderClass = Class.forName("android.media.audiopolicy.AudioMix\$Builder")
        val audioPolicyClass = Class.forName("android.media.audiopolicy.AudioPolicy")
        val audioPolicyBuilderClass = Class.forName("android.media.audiopolicy.AudioPolicy\$Builder")

        val ruleMatchCapturePreset = runCatching {
            mixingRuleClass.getField("RULE_MATCH_ATTRIBUTE_CAPTURE_PRESET").getInt(null)
        }.getOrDefault(0x2)
        val ruleExcludeUid = runCatching {
            mixingRuleClass.getField("RULE_EXCLUDE_UID").getInt(null)
        }.getOrDefault(0x8004)
        val routeFlagLoopback = runCatching {
            audioMixClass.getField("ROUTE_FLAG_LOOP_BACK").getInt(null)
        }.getOrDefault(0x2)

        val setCapturePresetMethod = AudioAttributes.Builder::class.java.getMethod(
            "setCapturePreset",
            Int::class.javaPrimitiveType
        )
        val addRuleMethod = mixingRuleBuilderClass.getMethod(
            "addRule",
            AudioAttributes::class.java,
            Int::class.javaPrimitiveType
        )

        // Probe whether this ROM accepts UID exclusion in rule construction, and cleanly fall back
        // to the full 5-preset global non-excluded mix (backed by physical-mic preferredDevice pinning)
        // whenever Android 14 AudioPolicyManager rejects UID exclusion.
        val probeUidResult = tryApplyExcludeUidRule(
            mixingRuleClass = mixingRuleClass,
            mixingRuleBuilderClass = mixingRuleBuilderClass,
            ruleBuilder = mixingRuleBuilderClass.getConstructor().newInstance(),
            ruleExcludeUid = ruleExcludeUid,
            uid = Process.myUid()
        )
        if (probeUidResult.applied) {
            emitLine("LOG:ExcludeUidApplied method=${probeUidResult.method} uid=${Process.myUid()}")
        } else {
            val classified = probeUidResult.classifiedReason.ifBlank {
                RootPolicyDiagnostics.classifyExcludeUidFailure(
                    sdkInt = Build.VERSION.SDK_INT,
                    detail = probeUidResult.detail
                )
            }
            emitLine("LOG:ExcludeUidFailed reason=${classified.take(220)}")
            emitLine("LOG:MixFallback action=global_mix_without_uid_excl exclUid=false")
        }
        val mixAttempts = RootPolicyDiagnostics.buildMixRuleAttempts(probeUidResult.applied)
        var loggedRuntimeUidFallback = false

        for (rate in sampleRates) {
            for (chMask in channelMasks) {
                for (attempt in mixAttempts) {
                    val presets = attempt.presets
                    var registeredPolicy: Any? = null
                    var excludeApplied = false
                    try {
                        val ruleBuilder = mixingRuleBuilderClass.getConstructor().newInstance()
                        for (preset in presets) {
                            val attrBuilder = AudioAttributes.Builder()
                            setCapturePresetMethod.invoke(attrBuilder, preset)
                            addRuleMethod.invoke(ruleBuilder, attrBuilder.build(), ruleMatchCapturePreset)
                        }

                        excludeApplied = if (attempt.excludeUid) {
                            tryApplyExcludeUidRule(
                                mixingRuleClass = mixingRuleClass,
                                mixingRuleBuilderClass = mixingRuleBuilderClass,
                                ruleBuilder = ruleBuilder,
                                ruleExcludeUid = ruleExcludeUid,
                                uid = Process.myUid()
                            ).applied
                        } else {
                            false
                        }

                        val mixingRule = mixingRuleBuilderClass.getMethod("build").invoke(ruleBuilder)

                        val audioFormat = AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(chMask)
                            .build()

                        val mixBuilder = audioMixBuilderClass
                            .getConstructor(mixingRuleClass)
                            .newInstance(mixingRule)
                        audioMixBuilderClass.getMethod("setFormat", AudioFormat::class.java)
                            .invoke(mixBuilder, audioFormat)
                        audioMixBuilderClass.getMethod("setRouteFlags", Int::class.javaPrimitiveType)
                            .invoke(mixBuilder, routeFlagLoopback)
                        val audioMix = audioMixBuilderClass.getMethod("build").invoke(mixBuilder)

                        val policyBuilder = audioPolicyBuilderClass
                            .getConstructor(Context::class.java)
                            .newInstance(context)
                        audioPolicyBuilderClass.getMethod("addMix", audioMixClass)
                            .invoke(policyBuilder, audioMix)
                        val safeLooper = policyLooper
                            ?: runCatching { Looper.myLooper() }.getOrNull()
                            ?: runCatching { Looper.getMainLooper() }.getOrNull()
                        if (safeLooper != null) {
                            runCatching {
                                audioPolicyBuilderClass.getMethod("setLooper", Looper::class.java)
                                    .invoke(policyBuilder, safeLooper)
                            }
                        }
                        val policy = audioPolicyBuilderClass.getMethod("build").invoke(policyBuilder)

                        val regCode = AudioManager::class.java
                            .getMethod("registerAudioPolicy", audioPolicyClass)
                            .invoke(audioManager, policy) as Int

                        if (regCode != 0) {
                            val statusLabel = AudioPolicyStatusDecoder.describeBinderStatus(regCode)
                            lastError = "registerAudioPolicy returned $regCode ($statusLabel) at ${rate}Hz"
                            if (excludeApplied && !loggedRuntimeUidFallback) {
                                loggedRuntimeUidFallback = true
                                val classified = RootPolicyDiagnostics.classifyExcludeUidFailure(
                                    sdkInt = Build.VERSION.SDK_INT,
                                    regCode = regCode,
                                    detail = "registerAudioPolicy rejected UID-excluded mix at ${rate}Hz"
                                )
                                emitLine("LOG:ExcludeUidFailed reason=${classified.take(220)}")
                                emitLine(
                                    "LOG:MixFallback action=retry_global_mix exclUid=false binderStatus=$statusLabel " +
                                        "presets=${AudioCapturePresetPolicy.formatPresetsSummary(presets)}"
                                )
                            } else {
                                emitLine(
                                    "LOG:BinderStatus registerAudioPolicy=$regCode($statusLabel) rate=${rate}Hz " +
                                        "exclUid=$excludeApplied presets=${AudioCapturePresetPolicy.formatPresetsSummary(presets)}"
                                )
                            }
                            continue
                        }
                        registeredPolicy = policy

                        val track = audioPolicyClass
                            .getMethod("createAudioTrackSource", audioMixClass)
                            .invoke(policy, audioMix) as AudioTrack

                        if (track.state != AudioTrack.STATE_INITIALIZED) {
                            lastError = "createAudioTrackSource returned uninitialized AudioTrack (state=${track.state}, ${binderHealth.summary})"
                            runCatching {
                                AudioManager::class.java.getMethod("unregisterAudioPolicy", audioPolicyClass)
                                    .invoke(audioManager, policy)
                            }
                            continue
                        }

                        val primeSamples = ShortArray((rate / 50).coerceAtLeast(320))
                        runCatching {
                            track.play()
                            track.write(primeSamples, 0, primeSamples.size, AudioTrack.WRITE_NON_BLOCKING)
                        }

                        val summary = AudioCapturePresetPolicy.formatPresetsSummary(presets)
                        return PolicySession(
                            audioManager = audioManager,
                            policy = policy,
                            virtualMicTrack = track,
                            sampleRate = rate,
                            excludeUidApplied = excludeApplied,
                            presetsSummary = summary,
                            handlerThread = handlerThread
                        ) to "OK"
                    } catch (t: Throwable) {
                        val unwrapped = unwrapThrowable(t)
                        lastError = "${formatThrowable(t)} (${binderHealth.summary})"
                        if (excludeApplied && !loggedRuntimeUidFallback) {
                            loggedRuntimeUidFallback = true
                            val classified = RootPolicyDiagnostics.classifyExcludeUidFailure(
                                sdkInt = Build.VERSION.SDK_INT,
                                throwableName = unwrapped.javaClass.simpleName,
                                detail = unwrapped.message
                            )
                            emitLine("LOG:ExcludeUidFailed reason=${classified.take(220)}")
                            emitLine("LOG:MixFallback action=retry_global_mix exclUid=false presets=${AudioCapturePresetPolicy.formatPresetsSummary(presets)}")
                        }
                        if (registeredPolicy != null) {
                            runCatching {
                                AudioManager::class.java.getMethod("unregisterAudioPolicy", audioPolicyClass)
                                    .invoke(audioManager, registeredPolicy)
                            }
                        }
                    }
                }
            }
        }

        return null to "$lastError | ${binderHealth.summary}"
    }

    private fun cleanupPolicySession(session: PolicySession) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            session.captureWatchCallback?.let { cb ->
                runCatching { session.audioManager.unregisterAudioRecordingCallback(cb) }
            }
            session.captureWatchCallback = null
        }
        try {
            if (session.virtualMicTrack.playState == AudioTrack.PLAYSTATE_PLAYING) {
                session.virtualMicTrack.pause()
                session.virtualMicTrack.flush()
                session.virtualMicTrack.stop()
            }
        } catch (_: Throwable) {
        }
        try {
            session.virtualMicTrack.release()
        } catch (_: Throwable) {
        }
        try {
            val audioPolicyClass = Class.forName("android.media.audiopolicy.AudioPolicy")
            AudioManager::class.java.getMethod("unregisterAudioPolicy", audioPolicyClass)
                .invoke(session.audioManager, session.policy)
        } catch (_: Throwable) {
        }
        try {
            session.handlerThread?.quitSafely()
        } catch (_: Throwable) {
        }
    }

    private data class ExcludeUidResult(
        val applied: Boolean,
        val method: String = "none",
        val detail: String = "",
        val classifiedReason: String = ""
    )

    private fun tryApplyExcludeUidRule(
        mixingRuleClass: Class<*>,
        mixingRuleBuilderClass: Class<*>,
        ruleBuilder: Any,
        ruleExcludeUid: Int,
        uid: Int
    ): ExcludeUidResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            val reason = RootPolicyDiagnostics.classifyExcludeUidFailure(
                sdkInt = Build.VERSION.SDK_INT,
                detail = "AudioMixingRule UID exclusion requires Android 9+ (API 28+)"
            )
            return ExcludeUidResult(
                applied = false,
                detail = reason,
                classifiedReason = reason
            )
        }
        if (uid < 0) {
            val reason = RootPolicyDiagnostics.classifyExcludeUidFailure(
                sdkInt = Build.VERSION.SDK_INT,
                detail = "Invalid process UID=$uid"
            )
            return ExcludeUidResult(
                applied = false,
                detail = reason,
                classifiedReason = reason
            )
        }

        val uidObj = Integer.valueOf(uid)
        val errors = ArrayList<String>(3)
        var lastThrowableName: String? = null

        // 1. Android 13/14+ canonical hidden API: excludeMixRule(RULE_MATCH_UID, uid)
        try {
            val ruleMatchUid = mixingRuleClass.getField("RULE_MATCH_UID").getInt(null)
            val m = mixingRuleBuilderClass.getMethod(
                "excludeMixRule",
                Int::class.javaPrimitiveType,
                Any::class.java
            )
            m.invoke(ruleBuilder, ruleMatchUid, uidObj)
            return ExcludeUidResult(applied = true, method = "excludeMixRule")
        } catch (t: Throwable) {
            lastThrowableName = unwrapThrowable(t).javaClass.simpleName
            errors.add("excludeMixRule:${formatThrowable(t)}")
        }

        // 2. Android 10-14 hidden API: addMixRule(RULE_EXCLUDE_UID, uid)
        try {
            val m = mixingRuleBuilderClass.getMethod(
                "addMixRule",
                Int::class.javaPrimitiveType,
                Any::class.java
            )
            m.invoke(ruleBuilder, ruleExcludeUid, uidObj)
            return ExcludeUidResult(applied = true, method = "addMixRule(RULE_EXCLUDE_UID)")
        } catch (t: Throwable) {
            lastThrowableName = unwrapThrowable(t).javaClass.simpleName
            errors.add("addMixRule:${formatThrowable(t)}")
        }

        // 3. Bitmask fallback: addMixRule(RULE_MATCH_UID | 0x8000, uid)
        try {
            val ruleMatchUid = mixingRuleClass.getField("RULE_MATCH_UID").getInt(null)
            val exclMask = 0x8000
            val m = mixingRuleBuilderClass.getMethod(
                "addMixRule",
                Int::class.javaPrimitiveType,
                Any::class.java
            )
            m.invoke(ruleBuilder, ruleMatchUid or exclMask, uidObj)
            return ExcludeUidResult(applied = true, method = "addMixRule(MASK)")
        } catch (t: Throwable) {
            lastThrowableName = unwrapThrowable(t).javaClass.simpleName
            errors.add("mask:${formatThrowable(t)}")
        }

        val combined = errors.joinToString("|")
        val classified = RootPolicyDiagnostics.classifyExcludeUidFailure(
            sdkInt = Build.VERSION.SDK_INT,
            throwableName = lastThrowableName,
            detail = combined
        )
        return ExcludeUidResult(
            applied = false,
            detail = combined,
            classifiedReason = classified
        )
    }

    private fun emitLine(msg: String) {
        println(msg)
        System.out.flush()
    }
}
