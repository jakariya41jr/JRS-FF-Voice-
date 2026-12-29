package com.example.audio

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tanh

data class DecodedPcmInfo(
    val sampleRate: Int,
    val channelCount: Int,
    val totalFrames: Long
)

data class DecodedPcmBuffer(
    val samples: ShortArray,
    val sampleRate: Int,
    val channelCount: Int,
    val totalFrames: Long,
    val durationMs: Long
)

object PcmLimiterMath {
    /**
     * Converts dB gain into linear amplitude multiplier.
     */
    fun dbToLinear(db: Float): Float = 10f.pow(db / 20f)

    fun linearToDbfs(linear: Float): Float {
        val mag = abs(linear)
        return if (mag <= 1e-6f) -120f else 20f * log10(mag)
    }

    /**
     * Soft peak limiter returning a value in [-1f, 1f] using smooth tanh saturation above [threshold].
     * Preserves full-bandwidth low-frequency music and non-speech audio without hard clipping.
     */
    fun softLimitNormalized(normalized: Float, threshold: Float = 0.85f): Float {
        val safeThresh = threshold.coerceIn(0.5f, 0.98f)
        val headroom = 1f - safeThresh
        val mag = abs(normalized)
        if (mag <= safeThresh) return normalized
        val sign = if (normalized >= 0f) 1f else -1f
        val excess = (mag - safeThresh) / headroom
        return sign * (safeThresh + headroom * tanh(excess.toDouble()).toFloat())
    }

    /**
     * Soft peak limiter with explicit configurable ceiling in linear scale (default -1.0 dBFS = 0.89125f)
     * so HAL / VoIP AGC never observes clipped peaks or pumps down.
     */
    fun softLimitWithCeiling(
        normalized: Float,
        threshold: Float = 0.74989f,
        ceiling: Float = 0.89125f
    ): Float {
        val safeCeiling = ceiling.coerceIn(0.5f, 0.99f)
        val safeThresh = threshold.coerceIn(0.4f, safeCeiling - 0.02f)
        val headroom = safeCeiling - safeThresh
        val mag = abs(normalized)
        if (mag <= safeThresh) return normalized
        val sign = if (normalized >= 0f) 1f else -1f
        val excess = (mag - safeThresh) / headroom
        val limited = safeThresh + headroom * tanh(excess.toDouble()).toFloat()
        return sign * limited.coerceAtMost(safeCeiling)
    }

    /**
     * Soft peak limiter using smooth tanh saturation above -1.5 dBFS (~0.841)
     * so clips stay consistent without harsh digital clipping.
     */
    fun applySteadyGainAndLimit(
        samples: ShortArray,
        sampleCount: Int,
        linearGain: Float,
        threshold: Float = 0.85f
    ) {
        for (i in 0 until sampleCount) {
            val normalized = (samples[i].toFloat() / 32768f) * linearGain
            val limited = softLimitNormalized(normalized, threshold = threshold)
            val scaled = (limited * 32767f).roundToInt().coerceIn(-32768, 32767)
            samples[i] = scaled.toShort()
        }
    }

    fun writeWavHeader(
        out: java.io.OutputStream,
        sampleRate: Int,
        channelCount: Int,
        totalAudioBytes: Int
    ) {
        val byteRate = sampleRate * channelCount * 2
        val blockAlign = channelCount * 2
        val chunkSize = 36 + totalAudioBytes
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(chunkSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1.toShort()) // PCM
            putShort(channelCount.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(16.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(totalAudioBytes)
        }
        out.write(header.array())
    }
}

/**
 * Pure-Kotlin per-clip/track loudness analyzer targeting consistent speech & music loudness
 * (-16 dBFS active RMS, -1.5 dBFS peak ceiling) before mixing to avoid abrupt level jumps
 * or Android/VoIP AGC pumping.
 */
object PcmLoudnessNormalizer {
    const val TARGET_RMS_DBFS: Float = -16.0f
    const val TARGET_PEAK_CEILING_DBFS: Float = -1.5f
    const val MIN_NORM_GAIN_DB: Float = -9.0f
    const val MAX_NORM_GAIN_DB: Float = 12.0f

    data class LoudnessAnalysis(
        val inputRmsDbfs: Float,
        val inputPeakDbfs: Float,
        val appliedGainDb: Float,
        val linearGain: Float
    )

    fun analyzeNormalizedGain(
        samples: ShortArray,
        sampleCount: Int = samples.size,
        sampleRate: Int = 48000,
        channels: Int = 1,
        userGainDb: Float = 0f,
        normalizeEnabled: Boolean = true
    ): LoudnessAnalysis {
        val count = sampleCount.coerceIn(0, samples.size)
        if (count <= 0) {
            val gDb = if (normalizeEnabled) userGainDb.coerceIn(-9f, 9f) else 0f
            return LoudnessAnalysis(-120f, -120f, gDb, PcmLimiterMath.dbToLinear(gDb))
        }

        val safeRate = sampleRate.coerceAtLeast(8000)
        val safeChannels = channels.coerceIn(1, 2)
        val windowSamples = ((safeRate * 20 / 1000).coerceAtLeast(160)) * safeChannels

        var peakLinear = 0f
        var activeEnergySum = 0.0
        var activeSampleTotal = 0L
        var allEnergySum = 0.0

        var idx = 0
        while (idx < count) {
            val end = minOf(idx + windowSamples, count)
            var winSq = 0.0
            for (i in idx until end) {
                val f = samples[i].toFloat() / 32768f
                val a = abs(f)
                if (a > peakLinear) peakLinear = a
                val sq = f * f.toDouble()
                winSq += sq
                allEnergySum += sq
            }
            val winLen = (end - idx).coerceAtLeast(1)
            val winRms = sqrt(winSq / winLen)
            // Gate silence/padding windows below -52 dBFS (~0.00251) so pauses don't skew clip loudness
            if (winRms > 0.00251) {
                activeEnergySum += winSq
                activeSampleTotal += winLen
            }
            idx = end
        }

        val overallRms = sqrt((allEnergySum / count.toDouble()).coerceAtLeast(1e-12)).toFloat()
        val activeRms = if (activeSampleTotal > 0L) {
            sqrt((activeEnergySum / activeSampleTotal.toDouble()).coerceAtLeast(1e-12)).toFloat()
        } else {
            overallRms
        }
        val inRmsDbfs = PcmLimiterMath.linearToDbfs(activeRms)
        val inPeakDbfs = PcmLimiterMath.linearToDbfs(peakLinear)

        if (!normalizeEnabled) {
            val cappedUserDb = userGainDb.coerceIn(-9f, 9f)
            return LoudnessAnalysis(
                inputRmsDbfs = inRmsDbfs,
                inputPeakDbfs = inPeakDbfs,
                appliedGainDb = cappedUserDb,
                linearGain = PcmLimiterMath.dbToLinear(cappedUserDb)
            )
        }

        val boundedUserDb = userGainDb.coerceIn(-9f, 9f)
        // Use a single steady whole-clip gain with clean peak headroom so clips never clip
        // or pump Android/VoIP AGC. Only fall back to stored user gain if measurement is silent.
        var targetGainDb = if (activeRms > 0.001f) {
            (TARGET_RMS_DBFS - inRmsDbfs).coerceIn(MIN_NORM_GAIN_DB, 6.0f)
        } else {
            boundedUserDb.coerceIn(-9f, 6.0f)
        }
        if (peakLinear > 0.001f) {
            val maxPeakSafeDb = TARGET_PEAK_CEILING_DBFS - inPeakDbfs
            targetGainDb = minOf(targetGainDb, maxPeakSafeDb).coerceIn(MIN_NORM_GAIN_DB, 6.0f)
        }

        return LoudnessAnalysis(
            inputRmsDbfs = inRmsDbfs,
            inputPeakDbfs = inPeakDbfs,
            appliedGainDb = targetGainDb,
            linearGain = PcmLimiterMath.dbToLinear(targetGainDb)
        )
    }

    /**
     * Fast multi-window RMS & peak probe for long streaming songs (>18s) so already-imported
     * tracks match short clips at -16 dBFS active RMS / -1.5 dBFS peak ceiling without reading
     * the whole file into memory or relying on a quiet-intro gain value.
     */
    fun analyzeStreamingTrackGain(
        file: File,
        normalizeEnabled: Boolean,
        fallbackGainDb: Float,
        isCancelled: () -> Boolean = { false }
    ): Float {
        if (!normalizeEnabled || isCancelled()) return 0f
        val safeFallback = fallbackGainDb.coerceIn(-9f, 0f)
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            extractor.setDataSource(file.absolutePath)
            var audioIdx = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioIdx = i
                    format = fmt
                    break
                }
            }
            if (audioIdx == -1 || format == null) return safeFallback
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return safeFallback
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                format.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(0L)
            } else 0L

            extractor.selectTrack(audioIdx)
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val points = if (durationUs > 10_000_000L) {
                longArrayOf(
                    durationUs / 10L,
                    (durationUs * 35L) / 100L,
                    (durationUs * 60L) / 100L,
                    (durationUs * 80L) / 100L
                )
            } else {
                longArrayOf(0L)
            }

            val info = MediaCodec.BufferInfo()
            var activeSqSum = 0.0
            var activeSamples = 0L
            var totalSqSum = 0.0
            var totalSamples = 0L
            var peakLinear = 0.0
            val pcm16Encoding = 2
            var outEncoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                format.getInteger(MediaFormat.KEY_PCM_ENCODING)
            } else pcm16Encoding

            for (seekUs in points) {
                if (isCancelled()) return safeFallback
                if (seekUs > 0L) {
                    runCatching {
                        extractor.seekTo(seekUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                        codec.flush()
                    }
                }
                var sawInEos = false
                var sawOutEos = false
                var frames = 0
                var loops = 0
                while (!sawOutEos && frames < 24 && loops < 80 && !isCancelled()) {
                    loops++
                    if (!sawInEos) {
                        val inIdx = codec.dequeueInputBuffer(3000)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)
                            if (inBuf != null) {
                                val size = extractor.readSampleData(inBuf, 0)
                                if (size < 0) {
                                    codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    sawInEos = true
                                } else {
                                    codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime.coerceAtLeast(0L), 0)
                                    extractor.advance()
                                }
                            }
                        }
                    }
                    val outIdx = codec.dequeueOutputBuffer(info, 3000)
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val outFmt = codec.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            outEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                        if (outEncoding != pcm16Encoding) {
                            return safeFallback
                        }
                    } else if (outIdx >= 0) {
                        if (outEncoding != pcm16Encoding) {
                            codec.releaseOutputBuffer(outIdx, false)
                            return safeFallback
                        }
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val sb = outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            var winSq = 0.0
                            val winCount = sb.remaining()
                            while (sb.hasRemaining()) {
                                val s = sb.get().toDouble() / 32768.0
                                val sq = s * s
                                winSq += sq
                                totalSqSum += sq
                                totalSamples++
                                val a = abs(s)
                                if (a > peakLinear) peakLinear = a
                            }
                            if (winCount > 0) {
                                val winRms = sqrt(winSq / winCount)
                                if (winRms > 0.00251) {
                                    activeSqSum += winSq
                                    activeSamples += winCount
                                }
                            }
                            frames++
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            sawOutEos = true
                        }
                    } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER && sawInEos) {
                        break
                    }
                }
            }

            if (totalSamples == 0L || totalSqSum <= 1e-12) return safeFallback
            val rms = if (activeSamples > 0L) {
                sqrt((activeSqSum / activeSamples.toDouble()).coerceAtLeast(1e-12)).toFloat()
            } else {
                sqrt((totalSqSum / totalSamples.toDouble()).coerceAtLeast(1e-12)).toFloat()
            }
            val inRmsDbfs = PcmLimiterMath.linearToDbfs(rms)
            val inPeakDbfs = PcmLimiterMath.linearToDbfs(peakLinear.toFloat())
            var targetGainDb = (TARGET_RMS_DBFS - inRmsDbfs).coerceIn(MIN_NORM_GAIN_DB, 3.0f)
            if (peakLinear > 0.001) {
                val maxPeakSafeDb = TARGET_PEAK_CEILING_DBFS - inPeakDbfs
                targetGainDb = minOf(targetGainDb, maxPeakSafeDb).coerceIn(MIN_NORM_GAIN_DB, 3.0f)
            }
            targetGainDb
        } catch (_: Throwable) {
            safeFallback
        } finally {
            try {
                codec?.stop()
                codec?.release()
            } catch (_: Throwable) {
            }
            try {
                extractor.release()
            } catch (_: Throwable) {
            }
        }
    }
}

/**
 * Steady-gain processor for streaming long music tracks (>18s).
 * Keeps ONE constant linear gain for the entire track (no dynamic per-chunk AGC riding)
 * so songs never fluctuate or pump volume up and down.
 */
class StreamingLoudnessNormalizer(
    sampleRate: Int,
    channels: Int,
    userGainDb: Float = 0f,
    private val normalizeEnabled: Boolean = true,
    private val softKneeThreshold: Float = 0.85f
) {
    private val currentGainDb: Float = if (normalizeEnabled) {
        userGainDb.coerceIn(PcmLoudnessNormalizer.MIN_NORM_GAIN_DB, 6f)
    } else {
        0f
    }
    private val linearGain: Float = PcmLimiterMath.dbToLinear(currentGainDb)

    fun applyChunk(samples: ShortArray, sampleCount: Int) {
        val count = sampleCount.coerceIn(0, samples.size)
        if (count <= 0) return
        if (currentGainDb in -0.05f..0.05f) {
            // Near unity: pass untouched unless sample exceeds soft ceiling so normalized songs stay crisp.
            for (i in 0 until count) {
                val n = samples[i].toFloat() / 32768f
                if (abs(n) > softKneeThreshold) {
                    val limited = PcmLimiterMath.softLimitNormalized(n, softKneeThreshold)
                    samples[i] = (limited * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                }
            }
            return
        }
        PcmLimiterMath.applySteadyGainAndLimit(samples, count, linearGain, threshold = softKneeThreshold)
    }

    fun currentAppliedGainDb(): Float = currentGainDb
}

/**
 * Stateful 48 kHz uplink soft-limiter + peak ceiling guard (-1.0 dBFS ceiling, -2.5 dBFS onset)
 * with exact gain-reduction telemetry in dB for diagnostic logging and AGC protection.
 */
class UplinkLimiterWithTelemetry(
    val thresholdLinear: Float = DEFAULT_THRESHOLD_LINEAR,
    val ceilingLinear: Float = DEFAULT_CEILING_LINEAR
) {
    companion object {
        const val DEFAULT_THRESHOLD_LINEAR: Float = 0.74989f // -2.5 dBFS
        const val DEFAULT_CEILING_LINEAR: Float = 0.89125f   // -1.0 dBFS
        const val DEFAULT_CEILING_DBFS: Float = -1.0f
    }

    data class TelemetrySnapshot(
        val peakGainReductionDb: Float,
        val peakOutputDbfs: Float,
        val limitedSamples: Long,
        val processedSamples: Long
    )

    private var peakGrDb: Float = 0f
    private var peakOutLinear: Float = 0f
    private var limitedSamples: Long = 0L
    private var processedSamples: Long = 0L

    fun limitNormalizedSample(input: Float): Float {
        processedSamples++
        val inMag = abs(input)
        val out = PcmLimiterMath.softLimitWithCeiling(input, thresholdLinear, ceilingLinear)
        val outMag = abs(out)
        if (outMag > peakOutLinear) {
            peakOutLinear = outMag
        }
        if (inMag > thresholdLinear && outMag > 1e-6f && inMag > outMag) {
            val grDb = 20f * log10(inMag / outMag)
            if (grDb > peakGrDb) {
                peakGrDb = grDb
            }
            limitedSamples++
        }
        return out
    }

    fun processSingle(samples: ShortArray, sampleCount: Int) {
        val count = sampleCount.coerceIn(0, samples.size)
        for (i in 0 until count) {
            val limited = limitNormalizedSample(samples[i].toFloat() / 32768f)
            samples[i] = (limited * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
        }
    }

    fun processMix(
        clipSamples: ShortArray,
        micSamples: ShortArray,
        outSamples: ShortArray,
        sampleCount: Int
    ) {
        val count = sampleCount.coerceIn(0, minOf(clipSamples.size, micSamples.size, outSamples.size))
        for (i in 0 until count) {
            val c = clipSamples[i].toFloat() / 32768f
            val m = micSamples[i].toFloat() / 32768f
            val limited = limitNormalizedSample(c + m)
            outSamples[i] = (limited * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
        }
    }

    fun snapshotAndReset(): TelemetrySnapshot {
        val snap = TelemetrySnapshot(
            peakGainReductionDb = peakGrDb,
            peakOutputDbfs = PcmLimiterMath.linearToDbfs(peakOutLinear),
            limitedSamples = limitedSamples,
            processedSamples = processedSamples
        )
        peakGrDb = 0f
        peakOutLinear = 0f
        limitedSamples = 0L
        processedSamples = 0L
        return snap
    }
}


object PcmAudioDecoder {
    private const val PCM_ENC_16BIT = 2
    private const val PCM_ENC_8BIT = 3
    private const val PCM_ENC_FLOAT = 4
    private const val PCM_ENC_24BIT_PACKED = 21
    private const val PCM_ENC_32BIT = 22

    /**
     * Decodes raw MediaCodec PCM output bytes into signed 16-bit interleaved PCM (1 or 2 channels),
     * handling PCM 16-bit, 8-bit, Float, 24-bit packed, 32-bit, and >2 channel surround downmix.
     */
    fun decodeRawPcmBytesToShorts(
        bytes: ByteArray,
        pcmEncoding: Int,
        srcChannels: Int
    ): ShortArray {
        val safeCh = srcChannels.coerceAtLeast(1)
        val rawSamples: ShortArray = when (pcmEncoding) {
            PCM_ENC_FLOAT -> {
                val count = bytes.size / 4
                if (count <= 0) return ShortArray(0)
                val fb = ByteBuffer.wrap(bytes, 0, count * 4).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                ShortArray(count) {
                    val f = fb.get().coerceIn(-1f, 1f)
                    (f * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                }
            }
            PCM_ENC_8BIT -> {
                if (bytes.isEmpty()) return ShortArray(0)
                ShortArray(bytes.size) { i ->
                    val unsigned = bytes[i].toInt() and 0xFF
                    ((unsigned - 128) shl 8).coerceIn(-32768, 32767).toShort()
                }
            }
            PCM_ENC_24BIT_PACKED -> {
                val count = bytes.size / 3
                if (count <= 0) return ShortArray(0)
                ShortArray(count) { i ->
                    val b1 = bytes[i * 3 + 1].toInt() and 0xFF
                    val b2 = bytes[i * 3 + 2].toInt() // sign-extended MSB
                    ((b2 shl 8) or b1).coerceIn(-32768, 32767).toShort()
                }
            }
            PCM_ENC_32BIT -> {
                val count = bytes.size / 4
                if (count <= 0) return ShortArray(0)
                val ib = ByteBuffer.wrap(bytes, 0, count * 4).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer()
                ShortArray(count) {
                    (ib.get() shr 16).coerceIn(-32768, 32767).toShort()
                }
            }
            else -> {
                val count = bytes.size / 2
                if (count <= 0) return ShortArray(0)
                val out = ShortArray(count)
                ByteBuffer.wrap(bytes, 0, count * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(out)
                out
            }
        }
        if (safeCh <= 2) return rawSamples

        // Downmix >2 channel surround (e.g. 4/6/8 ch video-extracted audio) cleanly to mono.
        val frames = rawSamples.size / safeCh
        if (frames <= 0) return ShortArray(0)
        return ShortArray(frames) { f ->
            var sum = 0
            val base = f * safeCh
            for (c in 0 until safeCh) {
                sum += rawSamples[base + c].toInt()
            }
            (sum / safeCh).coerceIn(-32768, 32767).toShort()
        }
    }

    /**
     * Probes decoded stream format (sampleRate, channels) and streams decoded 16-bit PCM chunks
     * to [onPcmChunk]. Returns null if the source cannot be decoded by MediaCodec.
     */
    fun streamDecodedPcm(
        file: File,
        isCancelled: () -> Boolean,
        onFormatReady: (sampleRate: Int, channelCount: Int, durationMs: Long) -> Unit,
        onPcmChunk: (samples: ShortArray, count: Int, currentPositionMs: Long) -> Unit
    ): DecodedPcmInfo? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            extractor.setDataSource(file.absolutePath)
            var audioIdx = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioIdx = i
                    format = fmt
                    break
                }
            }
            if (audioIdx == -1 || format == null) return null

            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            var sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else 44100
            var rawChannelCount = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            } else 1
            var pcmEncoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                format.getInteger(MediaFormat.KEY_PCM_ENCODING)
            } else PCM_ENC_16BIT
            var outChannels = if (rawChannelCount > 2) 1 else rawChannelCount
            val durationMs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                (format.getLong(MediaFormat.KEY_DURATION) / 1000L).coerceAtLeast(0L)
            } else 0L

            extractor.selectTrack(audioIdx)
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            var formatNotified = false
            val info = MediaCodec.BufferInfo()
            var sawInputEos = false
            var sawOutputEos = false
            var totalFrames = 0L
            var idleLoops = 0

            while (!sawOutputEos && !isCancelled() && idleLoops < 600) {
                var queuedInput = false
                if (!sawInputEos) {
                    val inIdx = codec.dequeueInputBuffer(8000)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val size = extractor.readSampleData(inBuf, 0)
                            if (size < 0) {
                                codec.queueInputBuffer(
                                    inIdx,
                                    0,
                                    0,
                                    0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                sawInputEos = true
                                queuedInput = true
                            } else {
                                val pts = extractor.sampleTime.coerceAtLeast(0L)
                                codec.queueInputBuffer(
                                    inIdx,
                                    0,
                                    size,
                                    pts,
                                    0
                                )
                                extractor.advance()
                                queuedInput = true
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 8000)
                when {
                    outIdx >= 0 -> {
                        idleLoops = 0
                        if (!formatNotified) {
                            val outFmt = codec.outputFormat
                            if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            }
                            if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                rawChannelCount = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                            }
                            if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                                pcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            }
                            outChannels = if (rawChannelCount > 2) 1 else rawChannelCount
                            onFormatReady(sampleRate, outChannels, durationMs)
                            formatNotified = true
                        }

                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0 && !isCancelled()) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val arr: ShortArray = if (pcmEncoding == PCM_ENC_16BIT && rawChannelCount <= 2) {
                                val shortBuf = outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                                val count = shortBuf.remaining()
                                if (count > 0) ShortArray(count).also { shortBuf.get(it) } else ShortArray(0)
                            } else {
                                val rawBytes = ByteArray(info.size)
                                outBuf.get(rawBytes)
                                decodeRawPcmBytesToShorts(rawBytes, pcmEncoding, rawChannelCount)
                            }
                            if (arr.isNotEmpty()) {
                                totalFrames += (arr.size / outChannels.coerceAtLeast(1))
                                val posMs = (info.presentationTimeUs / 1000L).coerceAtLeast(0L)
                                onPcmChunk(arr, arr.size, posMs)
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            sawOutputEos = true
                        }
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        idleLoops = 0
                        val outFmt = codec.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            rawChannelCount = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                        outChannels = if (rawChannelCount > 2) 1 else rawChannelCount
                        if (!formatNotified) {
                            onFormatReady(sampleRate, outChannels, durationMs)
                            formatNotified = true
                        }
                    }
                    else -> {
                        if (!queuedInput) {
                            idleLoops++
                        }
                    }
                }
            }

            if (!formatNotified || totalFrames <= 0L) {
                return streamRawPcmWavFallback(file, isCancelled, onFormatReady, onPcmChunk)
            }
            DecodedPcmInfo(sampleRate, outChannels, totalFrames)
        } catch (_: Throwable) {
            streamRawPcmWavFallback(file, isCancelled, onFormatReady, onPcmChunk)
        } finally {
            try {
                codec?.stop()
                codec?.release()
            } catch (_: Throwable) {
            }
            try {
                extractor.release()
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * Pure-Kotlin uncompressed RIFF/WAVE PCM16 fallback parser so TTS utterances and WAV SFX/music
     * decode reliably into the capture pipeline even on OEM devices where MediaExtractor rejects raw WAV.
     */
    fun streamRawPcmWavFallback(
        file: File,
        isCancelled: () -> Boolean,
        onFormatReady: (sampleRate: Int, channelCount: Int, durationMs: Long) -> Unit,
        onPcmChunk: (samples: ShortArray, count: Int, currentPositionMs: Long) -> Unit
    ): DecodedPcmInfo? {
        if (!file.exists() || file.length() < 44L) return null
        return try {
            java.io.RandomAccessFile(file, "r").use { raf ->
                val riff = ByteArray(12)
                raf.readFully(riff)
                if (String(riff, 0, 4, Charsets.US_ASCII) != "RIFF" ||
                    String(riff, 8, 4, Charsets.US_ASCII) != "WAVE"
                ) {
                    return null
                }

                var audioFormat = 0
                var channelCount = 0
                var sampleRate = 0
                var bitsPerSample = 0
                var dataOffset = -1L
                var dataSize = 0L

                val chunkHeader = ByteArray(8)
                while (raf.filePointer + 8 <= raf.length() && !isCancelled()) {
                    raf.readFully(chunkHeader)
                    val id = String(chunkHeader, 0, 4, Charsets.US_ASCII)
                    val size = ByteBuffer.wrap(chunkHeader, 4, 4)
                        .order(ByteOrder.LITTLE_ENDIAN)
                        .int
                        .toLong() and 0xFFFFFFFFL
                    val bodyStart = raf.filePointer
                    if (id == "fmt " && size >= 16L) {
                        val fmtBytes = ByteArray(16)
                        raf.readFully(fmtBytes)
                        val bb = ByteBuffer.wrap(fmtBytes).order(ByteOrder.LITTLE_ENDIAN)
                        audioFormat = bb.short.toInt() and 0xFFFF
                        channelCount = bb.short.toInt() and 0xFFFF
                        sampleRate = bb.int
                        bb.int // byteRate
                        bb.short // blockAlign
                        bitsPerSample = bb.short.toInt() and 0xFFFF
                    } else if (id == "data" && size > 0L) {
                        dataOffset = bodyStart
                        dataSize = minOf(size, raf.length() - bodyStart)
                        break
                    }
                    val nextPos = bodyStart + size + (size and 1L)
                    if (nextPos <= bodyStart || nextPos > raf.length()) break
                    raf.seek(nextPos)
                }

                if (audioFormat != 1 || bitsPerSample != 16 || sampleRate <= 0 ||
                    channelCount !in 1..2 || dataOffset < 0L || dataSize < 2L
                ) {
                    return null
                }

                val bytesPerFrame = channelCount * 2
                val totalDataFrames = dataSize / bytesPerFrame
                if (totalDataFrames <= 0L) return null
                val durMs = ((totalDataFrames * 1000L) / sampleRate.toLong()).coerceAtLeast(1L)

                raf.seek(dataOffset)
                onFormatReady(sampleRate, channelCount, durMs)

                val chunkBytes = ByteArray(4096 * bytesPerFrame)
                var remaining = dataSize
                var framesEmitted = 0L
                while (remaining >= bytesPerFrame && !isCancelled()) {
                    val toRead = minOf(chunkBytes.size.toLong(), remaining).toInt()
                        .let { it - (it % bytesPerFrame) }
                    if (toRead <= 0) break
                    val actual = raf.read(chunkBytes, 0, toRead)
                    if (actual < bytesPerFrame) break
                    val alignedBytes = actual - (actual % bytesPerFrame)
                    val sampleCount = alignedBytes / 2
                    val shorts = ShortArray(sampleCount)
                    ByteBuffer.wrap(chunkBytes, 0, alignedBytes)
                        .order(ByteOrder.LITTLE_ENDIAN)
                        .asShortBuffer()
                        .get(shorts)
                    val posMs = ((framesEmitted * 1000L) / sampleRate.toLong()).coerceAtLeast(0L)
                    onPcmChunk(shorts, sampleCount, posMs)
                    val chunkFrames = sampleCount / channelCount
                    framesEmitted += chunkFrames
                    remaining -= alignedBytes
                }

                if (framesEmitted <= 0L) null else DecodedPcmInfo(sampleRate, channelCount, framesEmitted)
            }
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Renders a normalized 16-bit PCM WAV file for ALSA tinyplay loopback injection.
     */
    fun renderNormalizedWav(
        sourceFile: File,
        destWavFile: File,
        linearGain: Float,
        isCancelled: () -> Boolean
    ): Boolean {
        val pcmBytesStream = java.io.ByteArrayOutputStream()
        var outRate = 44100
        var outChannels = 1
        val info = streamDecodedPcm(
            file = sourceFile,
            isCancelled = isCancelled,
            onFormatReady = { sr, ch, _ ->
                outRate = sr
                outChannels = ch
            },
            onPcmChunk = { samples, count, _ ->
                PcmLimiterMath.applySteadyGainAndLimit(samples, count, linearGain)
                val bb = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until count) {
                    bb.putShort(samples[i])
                }
                pcmBytesStream.write(bb.array())
            }
        ) ?: return false

        if (isCancelled() || info.totalFrames <= 0L) return false
        val pcmBytes = pcmBytesStream.toByteArray()
        return try {
            BufferedOutputStream(FileOutputStream(destWavFile)).use { out ->
                PcmLimiterMath.writeWavHeader(out, outRate, outChannels, pcmBytes.size)
                out.write(pcmBytes)
            }
            true
        } catch (_: Throwable) {
            destWavFile.delete()
            false
        }
    }
    /**
     * Decodes and buffers an entire audio clip into memory before playback/routing starts,
     * guaranteeing zero mid-utterance codec stalls or chunk-boundary resampling artifacts.
     * Returns null if cancelled, undecodable, or exceeding [maxSamples].
     */
    fun decodeAllPcm(
        file: File,
        maxSamples: Int = MAX_BUFFERED_TTS_SAMPLES,
        isCancelled: () -> Boolean
    ): DecodedPcmBuffer? {
        var outRate = 48000
        var outChannels = 1
        var probedDurMs = 0L
        var overflowed = false
        val chunks = ArrayList<ShortArray>()
        var totalSamples = 0

        val info = streamDecodedPcm(
            file = file,
            isCancelled = { isCancelled() || overflowed },
            onFormatReady = { sr, ch, durMs ->
                outRate = sr.coerceAtLeast(8000)
                outChannels = ch.coerceIn(1, 2)
                if (durMs > 0L) probedDurMs = durMs
            },
            onPcmChunk = { samples, count, _ ->
                if (count <= 0) return@streamDecodedPcm
                if (totalSamples + count > maxSamples) {
                    overflowed = true
                    return@streamDecodedPcm
                }
                val copy = if (count == samples.size) samples else samples.copyOf(count)
                chunks.add(copy)
                totalSamples += count
            }
        ) ?: return null

        if (overflowed || isCancelled() || totalSamples <= 0 || info.totalFrames <= 0L) {
            return null
        }

        val merged = ShortArray(totalSamples)
        var offset = 0
        for (chunk in chunks) {
            System.arraycopy(chunk, 0, merged, offset, chunk.size)
            offset += chunk.size
        }

        val frames = (totalSamples / outChannels.coerceAtLeast(1)).toLong()
        val computedDurMs = ((frames * 1000L) / outRate.coerceAtLeast(1)).coerceAtLeast(1L)
        return DecodedPcmBuffer(
            samples = merged,
            sampleRate = outRate,
            channelCount = outChannels,
            totalFrames = frames,
            durationMs = maxOf(computedDurMs, probedDurMs)
        )
    }

    /**
     * Writes an in-memory 16-bit PCM buffer directly to a standard RIFF WAV file and syncs to disk.
     */
    fun writeFullPcmShortsToWav(
        destWavFile: File,
        samples: ShortArray,
        sampleCount: Int = samples.size,
        sampleRate: Int,
        channelCount: Int
    ): Boolean {
        val safeCount = sampleCount.coerceIn(0, samples.size)
        if (safeCount <= 0 || sampleRate <= 0 || channelCount <= 0) return false
        return try {
            destWavFile.parentFile?.mkdirs()
            val dataBytes = safeCount * 2
            FileOutputStream(destWavFile).use { fos ->
                BufferedOutputStream(fos, 16384).use { out ->
                    PcmLimiterMath.writeWavHeader(out, sampleRate, channelCount, dataBytes)
                    val chunkShorts = 4096
                    val bb = ByteBuffer.allocate(chunkShorts * 2).order(ByteOrder.LITTLE_ENDIAN)
                    var offset = 0
                    while (offset < safeCount) {
                        val take = minOf(chunkShorts, safeCount - offset)
                        bb.clear()
                        for (i in 0 until take) {
                            bb.putShort(samples[offset + i])
                        }
                        out.write(bb.array(), 0, take * 2)
                        offset += take
                    }
                    out.flush()
                }
                runCatching { fos.fd.sync() }
            }
            destWavFile.exists() && destWavFile.length() > 44L
        } catch (_: Throwable) {
            runCatching { destWavFile.delete() }
            false
        }
    }

    private const val MAX_BUFFERED_TTS_SAMPLES = 48000 * 2 * 60 // 60s stereo / 120s mono safety cap
}
