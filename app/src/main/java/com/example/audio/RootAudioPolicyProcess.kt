package com.example.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.nio.ByteOrder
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

    private class ShortRingBuffer(private val capacity: Int) {
        private val buffer = ShortArray(capacity)
        private var head = 0
        private var tail = 0
        private var count = 0

        @Synchronized
        fun push(samples: ShortArray, sampleCount: Int) {
            for (i in 0 until sampleCount) {
                if (count == capacity) {
                    // Drop oldest sample to keep latency bounded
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
            AudioCapturePresetPolicy.primaryPolicyPresets()
        ),
        val handlerThread: HandlerThread? = null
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
        val clipResetSeq = AtomicInteger(0)
        val ringBuffer = ShortRingBuffer(session.sampleRate * 4) // 4s lossless reserved ring buffer for clips, music & TTS
        val micRingBuffer = ShortRingBuffer((session.sampleRate / 2).coerceAtLeast(8000)) // 500ms live mic jitter buffer

        emitLine("READY:AUDIOPOLICY:${session.sampleRate}:${session.excludeUidApplied}")
        emitLine("LOG:PolicyPresets=${session.presetsSummary} rate=${session.sampleRate}Hz exclUid=${session.excludeUidApplied}")

        val readerThread = Thread {
            try {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_MORE_FAVORABLE) }
                val dis = DataInputStream(BufferedInputStream(System.`in`, 32768))
                while (running.get()) {
                    val cmd = dis.readByte()
                    val voiceFlag = dis.readByte()
                    val len = dis.readInt()

                    when (cmd) {
                        CMD_CONFIG -> {
                            val newVoice = voiceFlag.toInt() != 0
                            val changed = myVoiceEnabled.getAndSet(newVoice) != newVoice
                            if (newVoice) {
                                synchronized(micWakeLock) {
                                    micWakeLock.notifyAll()
                                }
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
                                val bytes = ByteArray(len)
                                dis.readFully(bytes)
                                val shortCount = len / 2
                                val shorts = ShortArray(shortCount)
                                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                                    .asShortBuffer()
                                    .get(shorts)
                                ringBuffer.push(shorts, shortCount)
                            } else if (len > 0) {
                                dis.skipBytes(len)
                            }
                        }
                        CMD_STOP_CLIP -> {
                            myVoiceEnabled.set(voiceFlag.toInt() != 0)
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
                mainLooper?.quitSafely()
            }
        }
        readerThread.name = "JrsRootStdinReader"
        readerThread.isDaemon = true
        readerThread.start()

        // Isolate AudioRecord open/read/close off the audio pump so toggling My Voice
        // never stalls, starves, or mutes active clip/music uplink output.
        val micCaptureThread = Thread {
            runMicCaptureLoop(session, running, myVoiceEnabled, micRingBuffer, micWakeLock)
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

    private fun runMicCaptureLoop(
        session: PolicySession,
        running: AtomicBoolean,
        myVoiceEnabled: AtomicBoolean,
        micRingBuffer: ShortRingBuffer,
        micWakeLock: Object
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
                val wantMic = myVoiceEnabled.get()
                if (!wantMic) {
                    if (micRecord != null) {
                        val now = System.currentTimeMillis()
                        if (micOffSinceMs == 0L) micOffSinceMs = now
                        // Debounce close for 200ms so rapid my_voice_on/off toggles never starve or churn AudioRecord.
                        if (now - micOffSinceMs >= AudioCaptureAttachmentPolicy.MIC_CLOSE_DEBOUNCE_MS) {
                            closeMicRecorder(micRecord)
                            micRecord = null
                            micRingBuffer.clear()
                            micOffSinceMs = 0L
                        }
                    } else {
                        micOffSinceMs = 0L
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
                micOffSinceMs = 0L

                if (micRecord == null) {
                    micRecord = openMicRecorder(session.sampleRate, frameSamples, session.excludeUidApplied)
                    consecutiveZeroReads = 0
                    if (micRecord == null) {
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
                    // Warm/pre-fill up to 2 frames (40ms) right after open so live voice is not starved at start.
                    var warmedSamples = 0
                    for (warmIdx in 0 until 2) {
                        if (!running.get() || !myVoiceEnabled.get()) break
                        val warmRead = runCatching {
                            micRecord.read(micBuf, 0, frameSamples, AudioRecord.READ_BLOCKING)
                        }.getOrDefault(-1)
                        if (warmRead > 0) {
                            micRingBuffer.push(micBuf, warmRead)
                            warmedSamples += warmRead
                        } else {
                            break
                        }
                    }
                    if (warmedSamples > 0) {
                        emitLine("LOG:MicWarmupFilled samples=$warmedSamples micRingAvail=${micRingBuffer.available()}")
                    }
                }

                val read = runCatching {
                    micRecord.read(micBuf, 0, frameSamples, AudioRecord.READ_BLOCKING)
                }.getOrDefault(-1)

                when {
                    read > 0 && myVoiceEnabled.get() -> {
                        consecutiveZeroReads = 0
                        micRingBuffer.push(micBuf, read)
                    }
                    read == 0 -> {
                        consecutiveZeroReads++
                        // Recover stalled AudioRecord handle after VoIP/voice-note handoffs only after sustained silence (~500ms)
                        // so brief route transitions do not churn the hardware mic.
                        if (consecutiveZeroReads >= 50) {
                            emitLine("LOG:MicHandoffRecover reason=zero_reads($consecutiveZeroReads)")
                            closeMicRecorder(micRecord)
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
                            emitLine("LOG:MicHandoffRecover reason=read_error($read) retry=$openFailCount")
                        }
                        closeMicRecorder(micRecord)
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
            closeMicRecorder(micRecord)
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
        val prebufferTarget = (frameSamples * 3).coerceAtLeast(960) // 60ms smooth-start cushion (fast & stutter-free)
        val micPrebufferTarget = frameSamples * 2 // 40ms low-latency live mic jitter cushion
        val clipFrame = ShortArray(frameSamples)
        val micFrame = ShortArray(frameSamples)
        val mixFrame = ShortArray(frameSamples)
        val zeroFrame = ShortArray(frameSamples)

        val clipGuardrail = UnderrunGuardrail(sampleRate = session.sampleRate, channels = 1)
        val micGuardrail = UnderrunGuardrail(sampleRate = session.sampleRate, channels = 1)
        var clipActive = false
        var micStreamActive = false
        var micPrebufferWaitStartMs = 0L
        var dryFrames = 0
        var dryMicFrames = 0
        var prebufferWaitStartMs = 0L
        var lastSeenResetSeq = clipResetSeq.get()

        try {
            session.virtualMicTrack.play()

            while (running.get()) {
                val curResetSeq = clipResetSeq.get()
                if (curResetSeq != lastSeenResetSeq) {
                    lastSeenResetSeq = curResetSeq
                    clipActive = false
                    dryFrames = 0
                    prebufferWaitStartMs = 0L
                    clipGuardrail.reset()
                }

                // Wait briefly for a 100ms pre-buffer cushion before draining a new clip/music stream
                // (never stalls more than 120ms so ultra-short pings still play immediately).
                val availClip = ringBuffer.available()
                var clipCount = 0
                if (clipActive) {
                    clipCount = ringBuffer.popInto(clipFrame, frameSamples)
                    if (clipCount == 0 && availClip == 0) {
                        clipGuardrail.fillUnderrunFade(
                            dst = clipFrame,
                            validSamples = 0,
                            totalSamples = frameSamples,
                            countAsUnderrun = true
                        )
                        // Exit active clip state only after sustained dry frames (~200ms) so minor jitter
                        // or quiet pauses in music/laughs never trigger repeated prebuffer stalls.
                        val hasTailEnergy = clipFrame.any { it != 0.toShort() }
                        if (!hasTailEnergy) {
                            dryFrames++
                            if (dryFrames >= 10) {
                                clipActive = false
                                dryFrames = 0
                                prebufferWaitStartMs = 0L
                            }
                        } else {
                            dryFrames = 0
                            clipCount = frameSamples
                        }
                    } else if (clipCount < frameSamples) {
                        dryFrames = 0
                        clipGuardrail.fillUnderrunFade(
                            dst = clipFrame,
                            validSamples = clipCount,
                            totalSamples = frameSamples,
                            countAsUnderrun = true
                        )
                        clipCount = frameSamples
                    } else {
                        dryFrames = 0
                        clipGuardrail.onValidSamples(clipFrame, clipCount)
                    }
                } else if (availClip > 0) {
                    val now = System.currentTimeMillis()
                    if (prebufferWaitStartMs == 0L) prebufferWaitStartMs = now
                    if (availClip >= prebufferTarget || (now - prebufferWaitStartMs) >= 120L) {
                        clipActive = true
                        prebufferWaitStartMs = 0L
                        clipCount = ringBuffer.popInto(clipFrame, frameSamples)
                        if (clipCount > 0) {
                            if (clipCount < frameSamples) {
                                clipGuardrail.fillUnderrunFade(
                                    dst = clipFrame,
                                    validSamples = clipCount,
                                    totalSamples = frameSamples,
                                    countAsUnderrun = false
                                )
                                clipCount = frameSamples
                            } else {
                                clipGuardrail.onValidSamples(clipFrame, clipCount)
                            }
                        }
                    }
                }

                // Read live mic from the decoupled mic ring buffer (non-blocking — never stalls clips!).
                val wantMic = myVoiceEnabled.get()
                var micCount = 0
                if (wantMic) {
                    val availMic = micRingBuffer.available()
                    if (!micStreamActive) {
                        if (availMic > 0) {
                            val now = System.currentTimeMillis()
                            if (micPrebufferWaitStartMs == 0L) micPrebufferWaitStartMs = now
                            if (availMic >= micPrebufferTarget || (now - micPrebufferWaitStartMs) >= 60L) {
                                micStreamActive = true
                                micPrebufferWaitStartMs = 0L
                                dryMicFrames = 0
                            }
                        } else {
                            micPrebufferWaitStartMs = 0L
                        }
                    }

                    if (micStreamActive) {
                        val poppedMic = micRingBuffer.popInto(micFrame, frameSamples)
                        if (poppedMic > 0) {
                            dryMicFrames = 0
                            if (poppedMic < frameSamples) {
                                micGuardrail.fillUnderrunFade(
                                    dst = micFrame,
                                    validSamples = poppedMic,
                                    totalSamples = frameSamples,
                                    countAsUnderrun = false
                                )
                            } else {
                                micGuardrail.onValidSamples(micFrame, poppedMic)
                            }
                            micCount = frameSamples
                        } else {
                            micGuardrail.fillUnderrunFade(
                                dst = micFrame,
                                validSamples = 0,
                                totalSamples = frameSamples,
                                countAsUnderrun = false
                            )
                            if (micFrame.any { it != 0.toShort() }) {
                                dryMicFrames = 0
                                micCount = frameSamples
                            } else {
                                dryMicFrames++
                                if (dryMicFrames >= 4) {
                                    micStreamActive = false
                                    dryMicFrames = 0
                                    micPrebufferWaitStartMs = 0L
                                }
                            }
                        }
                    }
                } else {
                    micStreamActive = false
                    micPrebufferWaitStartMs = 0L
                    dryMicFrames = 0
                    micGuardrail.reset()
                }

                // Full-bandwidth 48 kHz output with smooth tanh soft-limiting (zero HPF, noise gate, or VAD muting)
                // so bass-heavy music, enemy laughs, TTS, and live My Voice never clip or drop out.
                when {
                    clipCount > 0 && micCount > 0 -> {
                        for (i in 0 until frameSamples) {
                            val c = clipFrame[i].toFloat() / 32768f
                            val m = micFrame[i].toFloat() / 32768f
                            val limited = PcmLimiterMath.softLimitNormalized(c + m, threshold = 0.85f)
                            mixFrame[i] = (limited * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                        }
                        writeAllBlocking(session.virtualMicTrack, mixFrame, frameSamples, running)
                    }
                    clipCount > 0 -> {
                        for (i in 0 until frameSamples) {
                            val limited = PcmLimiterMath.softLimitNormalized(clipFrame[i].toFloat() / 32768f, threshold = 0.88f)
                            clipFrame[i] = (limited * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                        }
                        writeAllBlocking(session.virtualMicTrack, clipFrame, frameSamples, running)
                    }
                    micCount > 0 -> {
                        for (i in 0 until frameSamples) {
                            val limited = PcmLimiterMath.softLimitNormalized(micFrame[i].toFloat() / 32768f, threshold = 0.88f)
                            micFrame[i] = (limited * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                        }
                        writeAllBlocking(session.virtualMicTrack, micFrame, frameSamples, running)
                    }
                    else -> {
                        writeAllBlocking(session.virtualMicTrack, zeroFrame, frameSamples, running)
                    }
                }
            }
        } catch (t: Throwable) {
            emitLine("LOG:PcmPumpError ${formatThrowable(t)}")
        }
    }

    private fun writeAllBlocking(
        track: AudioTrack,
        samples: ShortArray,
        sampleCount: Int,
        running: AtomicBoolean
    ) {
        var offset = 0
        var consecutiveErrors = 0
        var consecutiveZeros = 0
        while (offset < sampleCount && running.get()) {
            // Proactively resume if an incoming call/focus blip paused the virtual mic track.
            if (runCatching { track.playState }.getOrDefault(AudioTrack.PLAYSTATE_PLAYING) != AudioTrack.PLAYSTATE_PLAYING) {
                runCatching { track.play() }
            }
            val written = runCatching {
                track.write(samples, offset, sampleCount - offset, AudioTrack.WRITE_BLOCKING)
            }.getOrDefault(AudioTrack.ERROR_INVALID_OPERATION)
            if (written > 0) {
                if (consecutiveErrors > 0) {
                    emitLine("LOG:VirtualMicWriteRecovered afterErrors=$consecutiveErrors")
                }
                consecutiveErrors = 0
                consecutiveZeros = 0
                offset += written
            } else if (written == 0) {
                // Buffer momentarily full; yield briefly without treating it as a fatal route error.
                consecutiveZeros++
                if (consecutiveZeros >= 40) {
                    emitLine("LOG:VirtualMicWriteWarn code=0 stalled=$consecutiveZeros")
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
                    emitLine("LOG:VirtualMicWriteWarn code=$written playState=${runCatching { track.playState }.getOrDefault(-1)}")
                }
                if (RootSessionRecoveryPolicy.shouldTreatWriteErrorAsFatal(consecutiveErrors, written)) {
                    emitLine("LOG:VirtualMicWriteFatal code=$written streak=$consecutiveErrors")
                    running.set(false)
                    break
                }
                // Try keeping the virtual mic track alive across transient VoIP/IMO route handoffs.
                if (written != AudioTrack.ERROR_DEAD_OBJECT) {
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
    }

    private fun openMicRecorder(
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
                        emitLine(
                            "LOG:MicCaptureSource=${AudioCapturePresetPolicy.sourceName(src)} " +
                                "rate=${sampleRate}Hz exclUid=$excludeUidApplied"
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

    private fun closeMicRecorder(rec: AudioRecord?) {
        if (rec == null) return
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

    private fun createAndRegisterPolicy(
        context: Context,
        audioManager: AudioManager,
        preferredRate: Int,
        policyLooper: Looper?,
        handlerThread: HandlerThread?
    ): Pair<PolicySession?, String> {
        val sampleRates = listOf(preferredRate, 48000, 16000).distinct()
        val channelMasks = listOf(AudioFormat.CHANNEL_IN_MONO, AudioFormat.CHANNEL_OUT_MONO)
        var lastError = "AudioPolicy unsupported on this device"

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

        // Determine once whether this ROM supports UID exclusion so we pick the widest
        // feedback-safe capture preset list for Free Fire & all mic-using apps.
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
            emitLine("LOG:ExcludeUidSkip ${probeUidResult.detail.take(180)}")
        }
        val presetAttempts = AudioCapturePresetPolicy.buildRootPolicyPresetAttempts(
            excludeUidApplied = probeUidResult.applied
        )

        for (rate in sampleRates) {
            for (chMask in channelMasks) {
                for (presets in presetAttempts) {
                    var registeredPolicy: Any? = null
                    try {
                        val ruleBuilder = mixingRuleBuilderClass.getConstructor().newInstance()
                        for (preset in presets) {
                            val attrBuilder = AudioAttributes.Builder()
                            setCapturePresetMethod.invoke(attrBuilder, preset)
                            addRuleMethod.invoke(ruleBuilder, attrBuilder.build(), ruleMatchCapturePreset)
                        }

                        val excludeApplied = if (probeUidResult.applied) {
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
                            lastError = "registerAudioPolicy returned error code $regCode"
                            continue
                        }
                        registeredPolicy = policy

                        val track = audioPolicyClass
                            .getMethod("createAudioTrackSource", audioMixClass)
                            .invoke(policy, audioMix) as AudioTrack

                        if (track.state != AudioTrack.STATE_INITIALIZED) {
                            lastError = "createAudioTrackSource returned uninitialized AudioTrack"
                            runCatching {
                                AudioManager::class.java.getMethod("unregisterAudioPolicy", audioPolicyClass)
                                    .invoke(audioManager, policy)
                            }
                            continue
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
                        lastError = formatThrowable(t)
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

        return null to lastError
    }

    private fun cleanupPolicySession(session: PolicySession) {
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
        val detail: String = ""
    )

    private fun tryApplyExcludeUidRule(
        mixingRuleClass: Class<*>,
        mixingRuleBuilderClass: Class<*>,
        ruleBuilder: Any,
        ruleExcludeUid: Int,
        uid: Int
    ): ExcludeUidResult {
        val uidObj = Integer.valueOf(uid)
        val errors = ArrayList<String>(3)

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
            errors.add("mask:${formatThrowable(t)}")
        }

        return ExcludeUidResult(applied = false, detail = errors.joinToString("|"))
    }

    private fun emitLine(msg: String) {
        println(msg)
        System.out.flush()
    }
}
