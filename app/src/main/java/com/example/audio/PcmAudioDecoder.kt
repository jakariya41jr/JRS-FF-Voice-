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
import kotlin.math.pow
import kotlin.math.roundToInt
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
            val limited = softLimitNormalized(normalized, threshold = 0.84f)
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

            if (!formatNotified) return null
            DecodedPcmInfo(sampleRate, channelCount, totalFrames)
        } catch (_: Throwable) {
            null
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
