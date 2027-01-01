package com.example.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * Fixed-capacity, pre-allocated circular PCM16 ring buffer decoupling audio decode/resampling
 * from real-time mixer/uplink injection. Works purely on aligned frames so stereo/mono sample
 * pairs never split or shift channels.
 */
class ReservedPcmRingBuffer(
    requestedCapacitySamples: Int,
    channels: Int = 1
) {
    val safeChannels: Int = channels.coerceIn(1, 2)
    val capacitySamples: Int = requestedCapacitySamples
        .coerceAtLeast(safeChannels * 64)
        .let { it - (it % safeChannels) }

    private val lock = Object()
    private val buffer = ShortArray(capacitySamples)
    private var readPos = 0
    private var writePos = 0
    private var count = 0
    private var eos = false
    private var droppedSamples = 0L

    val availableSamples: Int
        get() = synchronized(lock) { count }

    val freeSamples: Int
        get() = synchronized(lock) { capacitySamples - count }

    val isEndOfStream: Boolean
        get() = synchronized(lock) { eos }

    val droppedSamplesTotal: Long
        get() = synchronized(lock) { droppedSamples }

    /**
     * Writes frame-aligned PCM samples into the reserved ring buffer.
     * When [blockUntilSpaceMs] > 0, applies smooth backpressure until space opens up
     * (so long music files never drop frames or overflow the ring buffer).
     */
    fun write(
        src: ShortArray,
        offset: Int = 0,
        sampleCount: Int = src.size - offset,
        blockUntilSpaceMs: Long = 0L,
        isCancelled: () -> Boolean = { false }
    ): Int {
        val alignedCount = sampleCount
            .coerceIn(0, (src.size - offset).coerceAtLeast(0))
            .let { it - (it % safeChannels) }
        if (alignedCount <= 0) return 0

        var srcIndex = offset
        var remaining = alignedCount
        var writtenTotal = 0
        val deadlineMs = if (blockUntilSpaceMs > 0L) System.currentTimeMillis() + blockUntilSpaceMs else 0L

        synchronized(lock) {
            while (remaining > 0 && !isCancelled()) {
                val space = capacitySamples - count
                if (space < safeChannels) {
                    if (blockUntilSpaceMs <= 0L) {
                        // Non-blocking fallback: drop oldest frames rather than blocking an audio-priority thread.
                        val toDrop = minOf(remaining, count).let { it - (it % safeChannels) }
                        if (toDrop > 0) {
                            readPos = (readPos + toDrop) % capacitySamples
                            count -= toDrop
                            droppedSamples += toDrop
                        }
                        continue
                    }
                    val waitLeft = deadlineMs - System.currentTimeMillis()
                    if (waitLeft <= 0L) {
                        droppedSamples += remaining
                        break
                    }
                    try {
                        lock.wait(minOf(waitLeft, 15L))
                    } catch (_: InterruptedException) {
                        break
                    }
                    continue
                }

                val chunk = minOf(remaining, space).let { it - (it % safeChannels) }
                val firstPart = minOf(chunk, capacitySamples - writePos)
                System.arraycopy(src, srcIndex, buffer, writePos, firstPart)
                val secondPart = chunk - firstPart
                if (secondPart > 0) {
                    System.arraycopy(src, srcIndex + firstPart, buffer, 0, secondPart)
                }
                writePos = (writePos + chunk) % capacitySamples
                count += chunk
                srcIndex += chunk
                remaining -= chunk
                writtenTotal += chunk
                lock.notifyAll()
            }
        }
        return writtenTotal
    }

    /**
     * Reads up to [requested] frame-aligned samples into [dst] starting at [offset].
     * Returns immediately with the number of samples actually read (0 on underrun).
     */
    fun readInto(dst: ShortArray, offset: Int = 0, requested: Int = dst.size - offset): Int {
        val alignedReq = requested
            .coerceIn(0, (dst.size - offset).coerceAtLeast(0))
            .let { it - (it % safeChannels) }
        if (alignedReq <= 0) return 0

        synchronized(lock) {
            val toRead = minOf(alignedReq, count).let { it - (it % safeChannels) }
            if (toRead <= 0) return 0

            val firstPart = minOf(toRead, capacitySamples - readPos)
            System.arraycopy(buffer, readPos, dst, offset, firstPart)
            val secondPart = toRead - firstPart
            if (secondPart > 0) {
                System.arraycopy(buffer, 0, dst, offset + firstPart, secondPart)
            }
            readPos = (readPos + toRead) % capacitySamples
            count -= toRead
            lock.notifyAll()
            return toRead
        }
    }

    /**
     * Blocks the mixer pump briefly before starting playback until either [targetSamples]
     * are buffered, end-of-stream is reached, [timeoutMs] expires, or [isCancelled] returns true.
     */
    fun waitForPrebufferOrEos(
        targetSamples: Int,
        timeoutMs: Long,
        isCancelled: () -> Boolean = { false }
    ): Boolean {
        val target = targetSamples.coerceIn(safeChannels, capacitySamples)
        val deadlineMs = System.currentTimeMillis() + timeoutMs.coerceAtLeast(0L)
        synchronized(lock) {
            while (!isCancelled() && count < target && !eos) {
                val waitLeft = deadlineMs - System.currentTimeMillis()
                if (waitLeft <= 0L) break
                try {
                    lock.wait(minOf(waitLeft, 15L))
                } catch (_: InterruptedException) {
                    return false
                }
            }
            return count > 0 || eos
        }
    }

    fun markEndOfStream() {
        synchronized(lock) {
            eos = true
            lock.notifyAll()
        }
    }

    fun wakeAll() {
        synchronized(lock) {
            lock.notifyAll()
        }
    }

    fun clear() {
        synchronized(lock) {
            readPos = 0
            writePos = 0
            count = 0
            eos = false
            droppedSamples = 0L
            lock.notifyAll()
        }
    }
}

/**
 * Pure-Kotlin underrun recovery and anti-click fade guardrail for outgoing voice/music streams.
 * Instead of hard-stepping to zero (audible pop/dropout in Messenger, VoIP, and game VC),
 * decays smoothly from the last valid sample over ~32ms and applies a brief ~6ms fade-in
 * when stream data resumes.
 */
class UnderrunGuardrail(
    sampleRate: Int,
    channels: Int = 1
) {
    private val safeRate = sampleRate.coerceAtLeast(8000)
    private val safeChannels = channels.coerceIn(1, 2)
    private val fadeOutFrames = (safeRate * 32 / 1000).coerceAtLeast(160)
    private val fadeInFrames = (safeRate * 6 / 1000).coerceAtLeast(48)

    private val lastSamples = FloatArray(safeChannels)
    private val fadeBaseSamples = FloatArray(safeChannels)
    private var fadeOutFramePos = fadeOutFrames
    private var needsFadeIn = false
    private var fadeInFramePos = 0

    var underrunEvents: Long = 0L
        private set

    fun reset() {
        lastSamples.fill(0f)
        fadeBaseSamples.fill(0f)
        fadeOutFramePos = fadeOutFrames
        needsFadeIn = false
        fadeInFramePos = 0
        underrunEvents = 0L
    }

    /**
     * Call after writing [validSamples] of fresh audio into [dst] starting at index 0.
     * Applies a short smooth fade-in ramp if recovering from a previous underrun.
     */
    fun onValidSamples(dst: ShortArray, validSamples: Int) {
        val aligned = validSamples.coerceIn(0, dst.size).let { it - (it % safeChannels) }
        if (aligned <= 0) return

        val frames = aligned / safeChannels
        if (needsFadeIn) {
            var idx = 0
            for (f in 0 until frames) {
                if (fadeInFramePos >= fadeInFrames) {
                    needsFadeIn = false
                    break
                }
                val t = (fadeInFramePos + 1).toFloat() / fadeInFrames.toFloat()
                // Raised-cosine ramp for click-free recovery
                val gain = (0.5 * (1.0 - cos(PI * t))).toFloat()
                for (c in 0 until safeChannels) {
                    dst[idx] = (dst[idx].toFloat() * gain).roundToInt().coerceIn(-32768, 32767).toShort()
                    idx++
                }
                fadeInFramePos++
            }
        }

        val tailStart = aligned - safeChannels
        for (c in 0 until safeChannels) {
            lastSamples[c] = dst[tailStart + c].toFloat()
        }
        fadeOutFramePos = 0
    }

    /**
     * Call when [dst] has only [validSamples] (< [totalSamples]) because of an underrun or tail gap.
     * Smoothly decays from the last output sample down to zero instead of hard-dropping frames.
     */
    fun fillUnderrunFade(
        dst: ShortArray,
        validSamples: Int,
        totalSamples: Int,
        countAsUnderrun: Boolean = true
    ) {
        val start = validSamples.coerceIn(0, totalSamples).let { it - (it % safeChannels) }
        val end = totalSamples.coerceIn(start, dst.size).let { it - (it % safeChannels) }
        if (start >= end) return

        if (start > 0) {
            onValidSamples(dst, start)
        }

        if (countAsUnderrun && fadeOutFramePos == 0) {
            var hasEnergy = false
            for (c in 0 until safeChannels) {
                fadeBaseSamples[c] = lastSamples[c]
                if (lastSamples[c] != 0f) hasEnergy = true
            }
            if (hasEnergy) {
                underrunEvents++
                needsFadeIn = true
                fadeInFramePos = 0
            }
        }

        var idx = start
        while (idx < end) {
            if (fadeOutFramePos < fadeOutFrames) {
                val progress = (fadeOutFramePos + 1).toFloat() / fadeOutFrames.toFloat()
                val gain = (0.5 * (1.0 + cos(PI * progress))).toFloat()
                for (c in 0 until safeChannels) {
                    val sample = (fadeBaseSamples[c] * gain).roundToInt().coerceIn(-32768, 32767).toShort()
                    dst[idx++] = sample
                    lastSamples[c] = sample.toFloat()
                }
                fadeOutFramePos++
            } else {
                for (c in 0 until safeChannels) {
                    dst[idx++] = 0
                    lastSamples[c] = 0f
                }
            }
        }
    }
}

/**
 * Stateful, continuous-phase stereo->mono downmixer and linear resampler for streaming
 * voice clips and long music files without chunk-boundary phase jumps or clicks.
 */
class StreamingLinearResampler(
    private val srcRate: Int,
    private val srcChannels: Int,
    private val dstRate: Int
) {
    private val safeSrcRate = srcRate.coerceAtLeast(8000)
    private val safeDstRate = dstRate.coerceAtLeast(8000)
    private val safeChannels = srcChannels.coerceIn(1, 2)
    private val step = safeSrcRate.toDouble() / safeDstRate.toDouble()

    private var hasPrevSample = false
    private var prevSample = 0f
    private var prevSample2 = 0f
    private var nextSrcPos = 0.0

    fun reset() {
        hasPrevSample = false
        prevSample = 0f
        prevSample2 = 0f
        nextSrcPos = 0.0
    }

    fun processChunk(samples: ShortArray, sampleCount: Int): ShortArray {
        val alignedCount = sampleCount
            .coerceIn(0, samples.size)
            .let { it - (it % safeChannels) }
        val monoFrames = alignedCount / safeChannels
        if (monoFrames <= 0) return ShortArray(0)

        if (safeChannels == 1 && safeSrcRate == safeDstRate) {
            return if (monoFrames == samples.size) samples else samples.copyOf(monoFrames)
        }

        val mono = if (safeChannels == 1) {
            samples
        } else {
            ShortArray(monoFrames).also { out ->
                var srcIdx = 0
                for (i in 0 until monoFrames) {
                    var sum = 0
                    for (c in 0 until safeChannels) {
                        sum += samples[srcIdx++].toInt()
                    }
                    out[i] = (sum / safeChannels).coerceIn(-32768, 32767).toShort()
                }
            }
        }

        if (safeSrcRate == safeDstRate) {
            return if (mono.size == monoFrames) mono else mono.copyOf(monoFrames)
        }

        val estimatedOut = ((monoFrames / step) + 4).roundToInt().coerceAtLeast(1)
        val out = ShortArray(estimatedOut)
        var outCount = 0

        // Treat index -1 as prevSample and -2 as prevSample2 to maintain seamless cubic phase.
        val lastAvailableIndex = (monoFrames - 1).toDouble()
        fun sampleAt(idx: Int): Float = when {
            idx >= monoFrames -> mono[monoFrames - 1].toFloat()
            idx >= 0 -> mono[idx].toFloat()
            idx == -1 -> if (hasPrevSample) prevSample else mono[0].toFloat()
            else -> if (hasPrevSample) prevSample2 else mono[0].toFloat()
        }

        var pos = nextSrcPos
        while (pos <= lastAvailableIndex && outCount < out.size) {
            val idx1 = kotlin.math.floor(pos).toInt()
            val frac = (pos - idx1).toFloat()
            val interpolated = if (monoFrames < 2 || idx1 + 2 >= monoFrames) {
                val s0 = sampleAt(idx1)
                val s1 = sampleAt(idx1 + 1)
                s0 + (s1 - s0) * frac
            } else {
                val p0 = sampleAt(idx1 - 1)
                val p1 = sampleAt(idx1)
                val p2 = sampleAt(idx1 + 1)
                val p3 = sampleAt(idx1 + 2)
                PcmResampler.cubicCatmullRom(p0, p1, p2, p3, frac)
            }
            out[outCount++] = interpolated.roundToInt().coerceIn(-32768, 32767).toShort()
            pos += step
        }

        prevSample2 = if (monoFrames >= 2) {
            mono[monoFrames - 2].toFloat()
        } else if (hasPrevSample) {
            prevSample
        } else {
            mono[0].toFloat()
        }
        prevSample = mono[monoFrames - 1].toFloat()
        hasPrevSample = true
        // Shift fractional position relative to the start of the next chunk.
        nextSrcPos = pos - monoFrames.toDouble()

        return if (outCount == out.size) out else out.copyOf(outCount)
    }
}

/**
 * Shared format matching, soft-edge shaping, and ring buffer sizing policy for voice clips & music.
 */
object ClipPcmFormatter {
    const val FRAME_DURATION_MS: Int = 20
    const val CLIP_LEAD_IN_MS: Long = 25L
    const val CLIP_TAIL_PADDING_MS: Long = 280L
    const val CLIP_FADE_IN_MS: Long = 6L
    const val CLIP_FADE_OUT_MS: Long = 16L
    const val PREBUFFER_DURATION_MS: Long = 320L
    const val STREAM_PREBUFFER_DURATION_MS: Long = 840L
    const val ROOT_PREBUFFER_DURATION_MS: Long = 100L
    const val RING_BUFFER_DURATION_MS: Long = 8000L
    const val MONITOR_RING_BUFFER_DURATION_MS: Long = 10000L
    const val MAX_PREBUFFER_CLIP_SAMPLES: Int = 48000 * 2 * 25 // ~25s stereo / 50s mono

    fun frameSamples(sampleRate: Int, channels: Int, frameMs: Int = FRAME_DURATION_MS): Int {
        val safeRate = sampleRate.coerceAtLeast(8000)
        val safeChannels = channels.coerceIn(1, 2)
        val frames = ((safeRate.toLong() * frameMs.coerceIn(10, 60)) / 1000L).toInt().coerceAtLeast(160)
        return frames * safeChannels
    }

    fun durationSamples(sampleRate: Int, channels: Int, durationMs: Long): Int {
        val safeRate = sampleRate.coerceAtLeast(8000)
        val safeChannels = channels.coerceIn(1, 2)
        val frames = ((safeRate.toLong() * durationMs.coerceAtLeast(0L)) / 1000L).toInt()
        return frames * safeChannels
    }

    fun applySoftEdges(
        samples: ShortArray,
        sampleCount: Int = samples.size,
        sampleRate: Int,
        channels: Int,
        fadeInMs: Long = CLIP_FADE_IN_MS,
        fadeOutMs: Long = CLIP_FADE_OUT_MS
    ) {
        val safeRate = sampleRate.coerceAtLeast(8000)
        val safeChannels = channels.coerceIn(1, 2)
        val alignedCount = sampleCount.coerceIn(0, samples.size).let { it - (it % safeChannels) }
        val totalFrames = alignedCount / safeChannels
        if (totalFrames <= 1) return

        val maxFadeFrames = totalFrames / 2
        val inFrames = ((safeRate.toLong() * fadeInMs.coerceAtLeast(0L)) / 1000L)
            .toInt()
            .coerceIn(0, maxFadeFrames)
        val outFrames = ((safeRate.toLong() * fadeOutMs.coerceAtLeast(0L)) / 1000L)
            .toInt()
            .coerceIn(0, maxFadeFrames)

        for (f in 0 until inFrames) {
            val t = (f + 1).toFloat() / inFrames.toFloat()
            val gain = (0.5 * (1.0 - cos(PI * t))).toFloat()
            val base = f * safeChannels
            for (c in 0 until safeChannels) {
                samples[base + c] = (samples[base + c].toFloat() * gain).roundToInt().toShort()
            }
        }

        for (f in 0 until outFrames) {
            val t = (f + 1).toFloat() / outFrames.toFloat()
            val gain = (0.5 * (1.0 + cos(PI * t))).toFloat()
            val frameIndex = totalFrames - outFrames + f
            val base = frameIndex * safeChannels
            for (c in 0 until safeChannels) {
                samples[base + c] = (samples[base + c].toFloat() * gain).roundToInt().toShort()
            }
        }
    }

    fun applyFadeInOnly(
        samples: ShortArray,
        sampleCount: Int,
        sampleRate: Int,
        channels: Int,
        startOffsetFrames: Int = 0,
        fadeInMs: Long = CLIP_FADE_IN_MS
    ): Int {
        val safeRate = sampleRate.coerceAtLeast(8000)
        val safeChannels = channels.coerceIn(1, 2)
        val fadeFrames = ((safeRate.toLong() * fadeInMs.coerceAtLeast(0L)) / 1000L).toInt()
        if (fadeFrames <= 0 || startOffsetFrames >= fadeFrames) return fadeFrames

        val aligned = sampleCount.coerceIn(0, samples.size).let { it - (it % safeChannels) }
        val chunkFrames = aligned / safeChannels
        var currentFrame = startOffsetFrames
        for (f in 0 until chunkFrames) {
            if (currentFrame >= fadeFrames) break
            val t = (currentFrame + 1).toFloat() / fadeFrames.toFloat()
            val gain = (0.5 * (1.0 - cos(PI * t))).toFloat()
            val base = f * safeChannels
            for (c in 0 until safeChannels) {
                samples[base + c] = (samples[base + c].toFloat() * gain).roundToInt().toShort()
            }
            currentFrame++
        }
        return currentFrame
    }

    fun padLeadAndTail(
        samples: ShortArray,
        sampleCount: Int = samples.size,
        sampleRate: Int,
        channels: Int,
        leadInMs: Long = CLIP_LEAD_IN_MS,
        tailMs: Long = CLIP_TAIL_PADDING_MS
    ): ShortArray {
        val safeRate = sampleRate.coerceAtLeast(8000)
        val safeChannels = channels.coerceIn(1, 2)
        val alignedLen = sampleCount.coerceIn(0, samples.size).let { it - (it % safeChannels) }
        val leadSamples = durationSamples(safeRate, safeChannels, leadInMs)
        val tailSamples = durationSamples(safeRate, safeChannels, tailMs)
        if (leadSamples == 0 && tailSamples == 0 && alignedLen == samples.size) return samples
        val out = ShortArray(leadSamples + alignedLen + tailSamples)
        System.arraycopy(samples, 0, out, leadSamples, alignedLen)
        return out
    }
}

/**
 * Pure-Kotlin flow-control pacing helper locking SoundEngine's mixer pump to RootAudioPolicyProcess's
 * actual AudioTrack hardware drain rate, eliminating clock-drift underruns on long music tracks.
 */
object RootUplinkFlowPolicy {
    const val TARGET_CUSHION_STREAM_MS: Long = 400L
    const val TARGET_CUSHION_CLIP_MS: Long = 400L
    const val STREAM_INITIAL_PRIME_MS: Long = 320L
    const val REPORT_STALE_TIMEOUT_MS: Long = 1_500L

    fun effectiveRemoteBufferMs(
        reportedBufferSamples: Int,
        samplesSentSinceReport: Long,
        sampleRate: Int,
        elapsedSinceReportMs: Long
    ): Long {
        val safeRate = sampleRate.coerceAtLeast(8000)
        val reportedMs = (reportedBufferSamples.coerceAtLeast(0).toLong() * 1000L) / safeRate
        val sentMs = (samplesSentSinceReport.coerceAtLeast(0L) * 1000L) / safeRate
        return (reportedMs + sentMs - elapsedSinceReportMs.coerceAtLeast(0L)).coerceAtLeast(0L)
    }

    /**
     * Computes target sleep duration in milliseconds for the next 20ms frame given the current
     * estimated remote ring-buffer cushion. Uses gentle +/-2..4ms adjustments instead of burst/stall
     * oscillation so local monitor playback and remote AudioTrack stay glitch-free.
     */
    fun computeFrameSleepMs(
        frameMs: Long,
        targetCushionMs: Long,
        hasFreshReport: Boolean,
        effectiveRemoteMs: Long
    ): Long {
        val base = frameMs.coerceIn(10L, 40L)
        if (!hasFreshReport) return base
        val target = targetCushionMs.coerceIn(120L, 1_500L)
        val criticalThresholdMs = maxOf(80L, target - 220L)
        return when {
            effectiveRemoteMs < criticalThresholdMs -> 0L
            effectiveRemoteMs < target - 80L -> (base - 4L).coerceAtLeast(12L)
            effectiveRemoteMs < target - 30L -> (base - 2L).coerceAtLeast(14L)
            effectiveRemoteMs > target + 280L -> base + 4L
            effectiveRemoteMs > target + 140L -> base + 2L
            else -> base
        }
    }
}

/**
 * Pure-Kotlin helper that drains a dedicated [ReservedPcmRingBuffer] frame-by-frame to a blocking
 * local sink (e.g., AudioTrack.write with WRITE_BLOCKING) on an isolated thread.
 *
 * This prevents burst priming, Root BUF: clock-drift pacing, or su/Shizuku pipe stalls from
 * dropping samples via WRITE_NON_BLOCKING or stuttering the local speaker monitor.
 */
class LocalMonitorBufferPump(
    private val sampleRate: Int,
    private val channels: Int,
    private val frameSamples: Int,
    bufferDurationMs: Long = MONITOR_BUFFER_DURATION_MS
) {
    private val safeRate = sampleRate.coerceAtLeast(8000)
    private val safeChannels = channels.coerceIn(1, 2)
    private val safeFrameSamples = frameSamples.coerceAtLeast(safeChannels * 16)
        .let { it - (it % safeChannels) }
    private val ring = ReservedPcmRingBuffer(
        requestedCapacitySamples = ClipPcmFormatter.durationSamples(safeRate, safeChannels, bufferDurationMs),
        channels = safeChannels
    )
    private val totalWrittenFrames = java.util.concurrent.atomic.AtomicLong(0L)
    private val closed = java.util.concurrent.atomic.AtomicBoolean(false)

    @Volatile
    private var workerThread: Thread? = null

    val droppedSamples: Long
        get() = ring.droppedSamplesTotal

    fun writtenFrames(): Long = totalWrittenFrames.get()

    /**
     * Starts the isolated local monitor writer thread.
     * [writeBlockingFrame] must return the number of audio **frames** written (<= 0 stops pump).
     */
    fun start(
        threadName: String = "JrsLocalMonitorWriter",
        prebufferMs: Long = DEFAULT_PREBUFFER_MS,
        onBeforeStart: () -> Unit = {},
        isCancelled: () -> Boolean,
        writeBlockingFrame: (frame: ShortArray, sampleCount: Int, isCancelled: () -> Boolean) -> Int
    ) {
        if (workerThread != null) return
        val prebufferSamples = minOf(
            ring.capacitySamples,
            maxOf(
                safeFrameSamples,
                ClipPcmFormatter.durationSamples(safeRate, safeChannels, prebufferMs)
            )
        )
        val thread = Thread {
            onBeforeStart()
            val frame = ShortArray(safeFrameSamples)
            // Briefly gather initial cushion so burst priming settles cleanly before speaker write begins.
            ring.waitForPrebufferOrEos(prebufferSamples, timeoutMs = 400L, isCancelled = isCancelled)
            while (!isCancelled()) {
                val read = ring.readInto(frame, 0, safeFrameSamples)
                if (read > 0) {
                    val writtenFrames = try {
                        writeBlockingFrame(frame, read, isCancelled)
                    } catch (_: Throwable) {
                        0
                    }
                    if (writtenFrames <= 0) {
                        break
                    }
                    totalWrittenFrames.addAndGet(writtenFrames.toLong())
                    continue
                }
                if (ring.isEndOfStream) {
                    break
                }
                ring.waitForPrebufferOrEos(safeFrameSamples, timeoutMs = 20L, isCancelled = isCancelled)
            }
        }.apply {
            name = threadName
            isDaemon = true
            start()
        }
        workerThread = thread
    }

    /**
     * Non-blocking enqueue into the generous monitor ring buffer so a stalled speaker/BT route
     * can never block Root or Shizuku uplink injection while bursts/jitter drop zero samples.
     */
    fun enqueue(
        samples: ShortArray,
        offset: Int = 0,
        sampleCount: Int = samples.size - offset
    ): Int {
        if (closed.get() || sampleCount <= 0) return 0
        return ring.write(samples, offset, sampleCount, blockUntilSpaceMs = 0L)
    }

    fun finishAndJoin(
        cancelled: Boolean,
        normalTimeoutMs: Long = DEFAULT_DRAIN_JOIN_TIMEOUT_MS,
        cancelTimeoutMs: Long = 250L
    ) {
        closed.set(true)
        ring.markEndOfStream()
        ring.wakeAll()
        val t = workerThread ?: return
        val timeout = if (cancelled) cancelTimeoutMs else normalTimeoutMs
        if (cancelled) {
            t.interrupt()
        }
        try {
            t.join(timeout)
        } catch (_: InterruptedException) {
            t.interrupt()
        }
    }

    companion object {
        const val MONITOR_BUFFER_DURATION_MS: Long = 6_000L
        const val DEFAULT_PREBUFFER_MS: Long = 160L
        const val DEFAULT_DRAIN_JOIN_TIMEOUT_MS: Long = 8_000L
    }
}
