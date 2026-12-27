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
        linearGain: Float
    ) {
        for (i in 0 until sampleCount) {
            val normalized = (samples[i].toFloat() / 32768f) * linearGain
            val limited = softLimitWithCeiling(normalized, threshold = 0.74989f, ceiling = 0.89125f)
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
    const val MIN_NORM_GAIN_DB: Float = -12.0f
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
        val measuredAdjustDb = if (activeRms > 0.001f) {
            (TARGET_RMS_DBFS - inRmsDbfs).coerceIn(MIN_NORM_GAIN_DB, MAX_NORM_GAIN_DB)
        } else {
            0f
        }
        // Prefer pre-computed user card gain if extreme noise floor made measurement empty,
        // otherwise combine gently while keeping peaks safely bounded for soft limiting.
        var targetGainDb = (measuredAdjustDb + (boundedUserDb * 0.35f)).coerceIn(MIN_NORM_GAIN_DB, MAX_NORM_GAIN_DB)
        if (peakLinear > 0.001f) {
            // Allow up to +3 dB soft saturation into the -1.5 dBFS ceiling without slamming the limiter
            val maxPeakSafeDb = (TARGET_PEAK_CEILING_DBFS - inPeakDbfs) + 3.0f
            targetGainDb = minOf(targetGainDb, maxPeakSafeDb).coerceIn(MIN_NORM_GAIN_DB, MAX_NORM_GAIN_DB)
        }

        return LoudnessAnalysis(
            inputRmsDbfs = inRmsDbfs,
            inputPeakDbfs = inPeakDbfs,
            appliedGainDb = targetGainDb,
            linearGain = PcmLimiterMath.dbToLinear(targetGainDb)
        )
    }
}

/**
 * Smooth envelope-following normalizer for streaming long music tracks (>25s) where full-track
 * pre-analysis is not available. Prevents AGC pumping with slow slew rate (<= 6 dB/s).
 */
class StreamingLoudnessNormalizer(
    sampleRate: Int,
    channels: Int,
    userGainDb: Float = 0f,
    private val normalizeEnabled: Boolean = true
) {
    private val safeRate = sampleRate.coerceAtLeast(8000)
    private val safeChannels = channels.coerceIn(1, 2)
    private val baseGainDb = if (normalizeEnabled) (userGainDb * 0.35f).coerceIn(-4f, 4f) else userGainDb.coerceIn(-9f, 9f)
    private var currentGainDb: Float = if (normalizeEnabled) 0f else baseGainDb

    fun applyChunk(samples: ShortArray, sampleCount: Int) {
        val count = sampleCount.coerceIn(0, samples.size)
        if (count <= 0) return

        if (normalizeEnabled) {
            var sqSum = 0.0
            var peak = 0f
            for (i in 0 until count) {
                val f = samples[i].toFloat() / 32768f
                val a = abs(f)
                if (a > peak) peak = a
                sqSum += f * f.toDouble()
            }
            val rms = sqrt((sqSum / count.toDouble()).coerceAtLeast(1e-12)).toFloat()
            if (rms > 0.00251f) {
                val rmsDb = PcmLimiterMath.linearToDbfs(rms)
                val peakDb = PcmLimiterMath.linearToDbfs(peak)
                val maxPeakSafeDb = (PcmLoudnessNormalizer.TARGET_PEAK_CEILING_DBFS - peakDb) + 2.5f
                val desiredDb = minOf(
                    (PcmLoudnessNormalizer.TARGET_RMS_DBFS - rmsDb + baseGainDb)
                        .coerceIn(PcmLoudnessNormalizer.MIN_NORM_GAIN_DB, PcmLoudnessNormalizer.MAX_NORM_GAIN_DB),
                    maxPeakSafeDb
                ).coerceIn(PcmLoudnessNormalizer.MIN_NORM_GAIN_DB, PcmLoudnessNormalizer.MAX_NORM_GAIN_DB)

                val chunkSec = (count / safeChannels).toFloat() / safeRate.toFloat()
                // Fast ducking on loud peaks (up to 18 dB/s down), smooth upward recovery (<= 4.5 dB/s up)
                val maxStep = if (desiredDb < currentGainDb) {
                    (chunkSec * 18.0f).coerceAtLeast(0.15f)
                } else {
                    (chunkSec * 4.5f).coerceAtLeast(0.05f)
                }
                val delta = (desiredDb - currentGainDb).coerceIn(-maxStep, maxStep)
                currentGainDb += delta
            }
        }

        val linearGain = PcmLimiterMath.dbToLinear(currentGainDb)
        PcmLimiterMath.applySteadyGainAndLimit(samples, count, linearGain)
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
            var channelCount = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
            } else 1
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

            while (!sawOutputEos && !isCancelled() && idleLoops < 300) {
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
                            } else {
                                codec.queueInputBuffer(
                                    inIdx,
                                    0,
                                    size,
                                    extractor.sampleTime,
                                    0
                                )
                                extractor.advance()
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
                                channelCount = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
                            }
                            onFormatReady(sampleRate, channelCount, durationMs)
                            formatNotified = true
                        }

                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0 && !isCancelled()) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val shortBuf = outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            val count = shortBuf.remaining()
                            if (count > 0) {
                                val arr = ShortArray(count)
                                shortBuf.get(arr)
                                totalFrames += (count / channelCount.coerceAtLeast(1))
                                val posMs = (info.presentationTimeUs / 1000L).coerceAtLeast(0L)
                                onPcmChunk(arr, count, posMs)
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            sawOutputEos = true
                        }
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = codec.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channelCount = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
                        }
                        if (!formatNotified) {
                            onFormatReady(sampleRate, channelCount, durationMs)
                            formatNotified = true
                        }
                    }
                    else -> {
                        idleLoops++
                    }
                }
            }

            if (!formatNotified) {
                return streamRawPcmWavFallback(file, isCancelled, onFormatReady, onPcmChunk)
            }
            DecodedPcmInfo(sampleRate, channelCount, totalFrames)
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
