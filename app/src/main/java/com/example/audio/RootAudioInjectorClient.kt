package com.example.audio

import com.example.system.DiagnosticLogger
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.DataOutputStream
import java.io.InputStreamReader
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * Pure-Kotlin PCM downmixer (stereo/multi-channel -> mono) and linear resampler
 * so clips at any sample rate/channel count feed cleanly into the root AudioPolicy
 * virtual microphone rate without pitch or speed distortion.
 */
object PcmResampler {
    fun toMonoAndResample(
        samples: ShortArray,
        sampleCount: Int,
        srcRate: Int,
        srcChannels: Int,
        dstRate: Int
    ): ShortArray {
        if (sampleCount <= 0 || srcRate <= 0 || dstRate <= 0) return ShortArray(0)
        val channels = srcChannels.coerceAtLeast(1)
        val monoCount = sampleCount / channels
        if (monoCount <= 0) return ShortArray(0)

        if (channels == 1 && srcRate == dstRate) {
            return samples.copyOf(monoCount)
        }

        val mono = if (channels == 1) {
            samples
        } else {
            ShortArray(monoCount).also { out ->
                var idx = 0
                for (i in 0 until monoCount) {
                    var sum = 0
                    for (c in 0 until channels) {
                        sum += samples[idx++].toInt()
                    }
                    out[i] = (sum / channels).coerceIn(-32768, 32767).toShort()
                }
            }
        }

        if (srcRate == dstRate) {
            return if (mono.size == monoCount) mono.copyOf(monoCount) else mono
        }

        val outCount = ((monoCount.toDouble() * dstRate.toDouble()) / srcRate.toDouble())
            .roundToInt()
            .coerceAtLeast(1)
        val out = ShortArray(outCount)
        val ratio = srcRate.toDouble() / dstRate.toDouble()
        val lastIdx = monoCount - 1
        for (i in 0 until outCount) {
            val srcPos = i * ratio
            val idx1 = srcPos.toInt().coerceIn(0, lastIdx)
            val frac = (srcPos - idx1).toFloat()
            val interpolated = if (monoCount < 4 || idx1 == 0 || idx1 >= lastIdx) {
                val s0 = mono[idx1].toFloat()
                val s1 = mono[(idx1 + 1).coerceAtMost(lastIdx)].toFloat()
                s0 + (s1 - s0) * frac
            } else {
                val p0 = mono[idx1 - 1].toFloat()
                val p1 = mono[idx1].toFloat()
                val p2 = mono[idx1 + 1].toFloat()
                val p3 = mono[(idx1 + 2).coerceAtMost(lastIdx)].toFloat()
                cubicCatmullRom(p0, p1, p2, p3, frac)
            }
            out[i] = interpolated.roundToInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    /**
     * 4-point Catmull-Rom cubic interpolation (exact at t=0 -> p1 and t=1 -> p2) to eliminate
     * linear-interpolation aliasing and high-frequency dulling when resampling 44.1kHz -> 48kHz.
     */
    internal fun cubicCatmullRom(p0: Float, p1: Float, p2: Float, p3: Float, t: Float): Float {
        if (t <= 0f) return p1
        if (t >= 1f) return p2
        val t2 = t * t
        val t3 = t2 * t
        val a0 = -0.5f * p0 + 1.5f * p1 - 1.5f * p2 + 0.5f * p3
        val a1 = p0 - 2.5f * p1 + 2.0f * p2 - 0.5f * p3
        val a2 = -0.5f * p0 + 0.5f * p2
        return a0 * t3 + a1 * t2 + a2 * t + p1
    }
}

sealed class InjectorStartResult {
    data class Ready(val sampleRate: Int, val excludeUidApplied: Boolean) : InjectorStartResult()
    data class Failed(val reason: String) : InjectorStartResult()
}

class RootAudioInjectorClient(context: android.content.Context? = null) {
    private val contextRef: WeakReference<android.content.Context>? =
        context?.applicationContext?.let { WeakReference(it) }
    private val writeLock = Any()
    private val running = AtomicBoolean(false)
    private val intentionalStop = AtomicBoolean(false)
    private val dropNotified = AtomicBoolean(false)

    @Volatile
    private var process: Process? = null

    @Volatile
    private var outputStream: DataOutputStream? = null

    @Volatile
    private var readerThread: Thread? = null

    @Volatile
    private var lastPongAtMs: Long = 0L

    private val pcmPayloadBytes = ByteArray(4096 * 2)
    private val pcmPayloadBuffer: ByteBuffer = ByteBuffer.wrap(pcmPayloadBytes).order(ByteOrder.LITTLE_ENDIAN)

    @Volatile
    private var attachLatch: CountDownLatch? = null

    @Volatile
    private var attachVerifyOk: Boolean = false

    @Volatile
    private var lastFailureReason: String? = null

    @Volatile
    var onUnexpectedDrop: ((String) -> Unit)? = null

    @Volatile
    var activeSampleRate: Int = 48000
        private set

    @Volatile
    var excludeUidApplied: Boolean = false
        private set

    data class RemoteBufferSnapshot(
        val reportedSamples: Int,
        val samplesSentSinceReport: Long,
        val lastReportMs: Long
    )

    private val telemetryLock = Any()

    @Volatile
    var remoteBufferSamples: Int = 0
        private set

    @Volatile
    var lastRemoteBufferReportMs: Long = 0L
        private set

    private val samplesSentSinceReport = AtomicLong(0L)

    val isRunning: Boolean
        get() = running.get() && process?.isAlive == true

    val lastHeartbeatPongMs: Long
        get() = lastPongAtMs

    val resolvedAppPackage: String
        get() = contextRef?.get()?.packageName.orEmpty()

    fun getSamplesSentSinceReport(): Long = synchronized(telemetryLock) {
        samplesSentSinceReport.get()
    }

    fun snapshotRemoteBuffer(): RemoteBufferSnapshot = synchronized(telemetryLock) {
        RemoteBufferSnapshot(
            reportedSamples = remoteBufferSamples,
            samplesSentSinceReport = samplesSentSinceReport.get(),
            lastReportMs = lastRemoteBufferReportMs
        )
    }

    /**
     * Clears any stale process, pipe, reader thread, and cached status before a retry/rebind.
     */
    fun resetStaleState() {
        stop()
        lastPongAtMs = 0L
        lastFailureReason = null
        excludeUidApplied = false
        activeSampleRate = 48000
        synchronized(telemetryLock) {
            remoteBufferSamples = 0
            lastRemoteBufferReportMs = 0L
            samplesSentSinceReport.set(0L)
        }
    }

    fun start(
        suBinary: String,
        apkPath: String,
        preferredSampleRate: Int = 48000,
        timeoutMs: Long = 4500L,
        appPackage: String = "",
        modeTag: String = "permanent"
    ): InjectorStartResult {
        resetStaleState()
        intentionalStop.set(false)
        dropNotified.set(false)

        if (apkPath.isBlank()) {
            return InjectorStartResult.Failed("App APK path unavailable for root app_process")
        }

        val safeApk = apkPath.replace("'", "")
        val safePkg = appPackage.replace(Regex("[^a-zA-Z0-9._]"), "")
        val safeMode = modeTag.replace(Regex("[^a-zA-Z0-9_-]"), "").ifEmpty { "permanent" }
        val extraArgs = if (safePkg.isNotEmpty()) " $safePkg $safeMode" else " - $safeMode"
        val shellCmd =
            "export CLASSPATH='$safeApk'; exec app_process /system/bin com.example.audio.RootAudioPolicyProcess $preferredSampleRate$extraArgs"

        val spawned: Process
        try {
            spawned = ProcessBuilder(suBinary, "-c", shellCmd)
                .redirectErrorStream(true)
                .start()
        } catch (t: Throwable) {
            return InjectorStartResult.Failed("Failed to launch su/app_process: ${t.message ?: t.javaClass.simpleName}")
        }

        val readyLatch = CountDownLatch(1)
        var startResult: InjectorStartResult? = null
        val collectedLogs = ArrayList<String>(10)

        val reader = Thread {
            try {
                BufferedReader(InputStreamReader(spawned.inputStream)).use { br ->
                    while (true) {
                        val line = br.readLine() ?: break
                        val trimmed = line.trim()
                        if (trimmed.isEmpty()) continue
                        if (trimmed.startsWith("READY:AUDIOPOLICY:")) {
                            val parts = trimmed.split(':')
                            val rate = parts.getOrNull(2)?.toIntOrNull() ?: preferredSampleRate
                            val excl = parts.getOrNull(3)?.toBooleanStrictOrNull() ?: false
                            activeSampleRate = rate
                            excludeUidApplied = excl
                            startResult = InjectorStartResult.Ready(rate, excl)
                            readyLatch.countDown()
                        } else if (trimmed.startsWith("FAILED:")) {
                            val reason = trimmed.removePrefix("FAILED:").trim().ifEmpty { "Unknown AudioPolicy failure" }
                            startResult = InjectorStartResult.Failed(reason)
                            readyLatch.countDown()
                        } else if (trimmed.startsWith("LOG:")) {
                            val logMsg = trimmed.removePrefix("LOG:").trim()
                            if (collectedLogs.size < 10) {
                                collectedLogs.add(logMsg)
                            }
                            if (shouldForwardDiagLog(logMsg)) {
                                DiagnosticLogger.info("AUDIO", "RootPipe: $logMsg")
                            }
                        } else if (trimmed == "PONG") {
                            lastPongAtMs = System.currentTimeMillis()
                        } else if (trimmed.startsWith("BUF:")) {
                            val avail = trimmed.removePrefix("BUF:").trim().toIntOrNull()
                            if (avail != null) {
                                synchronized(telemetryLock) {
                                    remoteBufferSamples = avail.coerceAtLeast(0)
                                    samplesSentSinceReport.set(0L)
                                    lastRemoteBufferReportMs = System.currentTimeMillis()
                                }
                            }
                        } else if (trimmed.startsWith("ATTACH_OK")) {
                            attachVerifyOk = true
                            attachLatch?.countDown()
                        } else if (trimmed.startsWith("ATTACH_LOST")) {
                            attachVerifyOk = false
                            attachLatch?.countDown()
                            if (collectedLogs.size < 10) {
                                collectedLogs.add(trimmed)
                            }
                            DiagnosticLogger.warn("AUDIO", "RootPipe: $trimmed")
                        } else if (trimmed == "STOPPED") {
                            if (collectedLogs.size < 10) {
                                collectedLogs.add("process reported STOPPED")
                            }
                        } else if (collectedLogs.size < 10) {
                            collectedLogs.add(trimmed)
                        }
                    }
                }
            } catch (_: Throwable) {
            } finally {
                val wasReady = startResult is InjectorStartResult.Ready
                val wasRunning = running.getAndSet(false)
                if (startResult == null) {
                    val detail = if (collectedLogs.isNotEmpty()) {
                        collectedLogs.joinToString(" | ").take(200)
                    } else {
                        "Root AudioPolicy process exited before READY"
                    }
                    startResult = InjectorStartResult.Failed(detail)
                    readyLatch.countDown()
                } else if ((wasRunning || wasReady) && !intentionalStop.get()) {
                    val dropDetail = if (collectedLogs.isNotEmpty()) {
                        collectedLogs.last().take(180)
                    } else {
                        "Root AudioPolicy process terminated unexpectedly"
                    }
                    notifyUnexpectedDropOnce(dropDetail)
                }
            }
        }.apply {
            name = "JrsRootStdoutReader"
            isDaemon = true
            start()
        }

        val signaled = try {
            readyLatch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            false
        }

        val finalResult = if (!signaled) {
            InjectorStartResult.Failed("Timed out waiting for Root AudioPolicy registration")
        } else {
            startResult ?: InjectorStartResult.Failed("Root AudioPolicy failed to initialize")
        }

        if (finalResult is InjectorStartResult.Ready) {
            synchronized(writeLock) {
                process = spawned
                outputStream = DataOutputStream(BufferedOutputStream(spawned.outputStream, 32768))
                readerThread = reader
                running.set(true)
                lastFailureReason = null
            }
            DiagnosticLogger.ok(
                "AUDIO",
                "Root app_process READY (su=$suBinary rate=${finalResult.sampleRate}Hz mode=$safeMode exclUid=${finalResult.excludeUidApplied})"
            )
        } else {
            val failReason = (finalResult as InjectorStartResult.Failed).reason
            lastFailureReason = failReason
            val npeNote = if (LooperFallbackPolicy.isLooperMQueueNpe(failReason)) " [Looper/mQueue guard]" else ""
            DiagnosticLogger.warn(
                "AUDIO",
                "Root app_process failed (su=$suBinary mode=$safeMode)$npeNote: $failReason"
            )
            runCatching { spawned.destroyForcibly() }
            running.set(false)
        }
        return finalResult
    }

    fun updateMyVoice(myVoiceEnabled: Boolean) {
        if (!isRunning) return
        sendControlPacket(RootAudioPolicyProcess.CMD_CONFIG, myVoiceEnabled)
    }

    fun stopClip(myVoiceEnabled: Boolean) {
        synchronized(telemetryLock) {
            remoteBufferSamples = 0
            lastRemoteBufferReportMs = 0L
            samplesSentSinceReport.set(0L)
        }
        if (!isRunning) return
        sendControlPacket(RootAudioPolicyProcess.CMD_STOP_CLIP, myVoiceEnabled)
    }

    fun sendPing(myVoiceEnabled: Boolean): Boolean {
        if (!isRunning) return false
        return sendControlPacket(RootAudioPolicyProcess.CMD_PING, myVoiceEnabled)
    }

    fun resumeUplink(myVoiceEnabled: Boolean): Boolean {
        if (!isRunning) return false
        return sendControlPacket(RootAudioPolicyProcess.CMD_RESUME_UPLINK, myVoiceEnabled)
    }

    fun verifyAttach(myVoiceEnabled: Boolean, timeoutMs: Long = 350L): Boolean {
        if (!isRunning) return false
        val latch = CountDownLatch(1)
        attachVerifyOk = false
        attachLatch = latch
        if (!sendControlPacket(RootAudioPolicyProcess.CMD_VERIFY_ATTACH, myVoiceEnabled)) {
            attachLatch = null
            return false
        }
        val signaled = try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            false
        } finally {
            if (attachLatch === latch) {
                attachLatch = null
            }
        }
        return if (signaled) attachVerifyOk else isRunning
    }

    fun sendPcm(
        samples: ShortArray,
        sampleCount: Int,
        srcSampleRate: Int,
        srcChannels: Int,
        myVoiceEnabled: Boolean,
        volumeGain: Float
    ) {
        if (!isRunning || sampleCount <= 0) return
        val resampled = PcmResampler.toMonoAndResample(
            samples = samples,
            sampleCount = sampleCount,
            srcRate = srcSampleRate,
            srcChannels = srcChannels,
            dstRate = activeSampleRate
        )
        if (resampled.isEmpty()) return
        writePreparedMonoInternal(resampled, resampled.size, myVoiceEnabled, volumeGain)
    }

    /**
     * Sends mono PCM16 frames already matched to [activeSampleRate] directly over the binary pipe,
     * keeping chunks compact so CMD_CONFIG ("My Voice") toggles remain instantaneous.
     */
    fun sendPcmPrepared(
        monoSamples: ShortArray,
        sampleCount: Int,
        myVoiceEnabled: Boolean,
        volumeGain: Float
    ) {
        if (!isRunning || sampleCount <= 0) return
        val safeCount = sampleCount.coerceAtMost(monoSamples.size)
        if (safeCount <= 0) return
        writePreparedMonoInternal(monoSamples, safeCount, myVoiceEnabled, volumeGain)
    }

    private fun writePreparedMonoInternal(
        monoSamples: ShortArray,
        sampleCount: Int,
        myVoiceEnabled: Boolean,
        volumeGain: Float
    ) {
        val clampedGain = volumeGain.coerceIn(0f, 1.5f)
        val maxChunkShorts = 4096
        val voiceByte = if (myVoiceEnabled) 1 else 0
        var offset = 0

        while (offset < sampleCount && running.get()) {
            val chunkCount = minOf(maxChunkShorts, sampleCount - offset)
            val byteLen = chunkCount * 2
            synchronized(writeLock) {
                val out = outputStream ?: return
                if (!running.get()) return
                pcmPayloadBuffer.clear()
                for (i in 0 until chunkCount) {
                    val normalized = (monoSamples[offset + i].toFloat() / 32768f) * clampedGain
                    val limited = PcmLimiterMath.softLimitNormalized(normalized, 0.85f)
                    val scaled = kotlin.math.round(limited * 32767f).toInt().coerceIn(-32768, 32767)
                    pcmPayloadBuffer.putShort(scaled.toShort())
                }
                try {
                    out.writeByte(RootAudioPolicyProcess.CMD_PCM.toInt())
                    out.writeByte(voiceByte)
                    out.writeInt(byteLen)
                    out.write(pcmPayloadBytes, 0, byteLen)
                    synchronized(telemetryLock) {
                        samplesSentSinceReport.addAndGet(chunkCount.toLong())
                    }
                    offset += chunkCount
                    if (offset >= sampleCount) {
                        out.flush()
                    }
                } catch (t: Throwable) {
                    val wasRunning = running.getAndSet(false)
                    if (wasRunning && !intentionalStop.get()) {
                        val reason = "PCM pipe write failed (${t.javaClass.simpleName}: ${t.message ?: "closed"})"
                        DiagnosticLogger.warn("AUDIO", reason)
                        notifyUnexpectedDropOnce(reason)
                    }
                    return
                }
            }
        }
    }

    private fun sendControlPacket(cmd: Byte, myVoiceEnabled: Boolean): Boolean {
        synchronized(writeLock) {
            val out = outputStream ?: return false
            if (!running.get()) return false
            return try {
                out.writeByte(cmd.toInt())
                out.writeByte(if (myVoiceEnabled) 1 else 0)
                out.writeInt(0)
                out.flush()
                true
            } catch (t: Throwable) {
                val wasRunning = running.getAndSet(false)
                if (wasRunning && !intentionalStop.get()) {
                    val reason = "Control pipe cmd=$cmd failed (${t.javaClass.simpleName}: ${t.message ?: "closed"})"
                    DiagnosticLogger.warn("AUDIO", reason)
                    notifyUnexpectedDropOnce(reason)
                }
                false
            }
        }
    }

    private fun shouldForwardDiagLog(msg: String): Boolean {
        return msg.startsWith("PolicyPresets=") ||
            msg.startsWith("BinderStatus") ||
            msg.startsWith("AudioserverVerify") ||
            msg.startsWith("AttachLost") ||
            msg.startsWith("RootCaptureWatch") ||
            msg.startsWith("MicPreferredDevice") ||
            msg.startsWith("MicRoutedDevice") ||
            msg.startsWith("MicFxDisabled") ||
            msg.startsWith("MicCapture") ||
            msg.startsWith("MicWarmupFilled") ||
            msg.startsWith("MicSourceReleased") ||
            msg.startsWith("MicHandoffRecover") ||
            msg.startsWith("ExcludeUid") ||
            msg.startsWith("MixFallback") ||
            msg.startsWith("VirtualMicWrite") ||
            msg.startsWith("StreamState") ||
            msg.startsWith("UnderrunTelemetry") ||
            msg.startsWith("LimiterTelemetry") ||
            msg.startsWith("PcmPumpError") ||
            msg.startsWith("Config ")
    }

    private fun notifyUnexpectedDropOnce(reason: String) {
        if (dropNotified.compareAndSet(false, true)) {
            onUnexpectedDrop?.invoke(reason)
        }
    }

    fun stop() {
        intentionalStop.set(true)
        val procToClose: Process?
        val outToClose: DataOutputStream?
        synchronized(writeLock) {
            running.set(false)
            procToClose = process
            outToClose = outputStream
            process = null
            outputStream = null
            readerThread = null
        }

        if (outToClose != null) {
            runCatching {
                outToClose.writeByte(RootAudioPolicyProcess.CMD_SHUTDOWN.toInt())
                outToClose.writeByte(0)
                outToClose.writeInt(0)
                outToClose.flush()
            }
            runCatching { outToClose.close() }
        }

        if (procToClose != null) {
            val exited = runCatching { procToClose.waitFor(450L, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            if (!exited) {
                runCatching { procToClose.destroyForcibly() }
            }
        }
    }
}
