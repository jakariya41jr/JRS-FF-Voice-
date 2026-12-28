package com.example.audio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

data class ImportedSound(
    val title: String,
    val filePath: String,
    val format: String,
    val durationMs: Long,
    val normalizedGainDb: Float,
    val thumbnailPath: String? = null
)

class MediaImporter(private val context: Context) {
    private val soundsDir: File
        get() = File(context.filesDir, "sounds").apply { mkdirs() }

    private val thumbsDir: File
        get() = File(context.filesDir, "thumbs").apply { mkdirs() }

    private fun uniqueStamp(): String = "${System.currentTimeMillis()}_${fileSequence.incrementAndGet()}"

    companion object {
        private val fileSequence = AtomicInteger(0)
    }

    suspend fun importAudioUri(uri: Uri): ImportedSound? = withContext(Dispatchers.IO) {
        val displayName = queryDisplayName(uri) ?: "clip_${System.currentTimeMillis()}.wav"
        val mimeType = context.contentResolver.getType(uri).orEmpty().lowercase()
        val extFromName = displayName.substringAfterLast('.', "").lowercase()
        val ext = when {
            extFromName in setOf("mp3", "ogg", "wav", "m4a", "aac") -> extFromName
            mimeType.contains("mpeg") -> "mp3"
            mimeType.contains("ogg") -> "ogg"
            mimeType.contains("wav") -> "wav"
            else -> "mp3"
        }

        val cleanTitle = displayName.substringBeforeLast('.').ifBlank { "Audio Clip" }.take(38)
        val outFile = File(soundsDir, "ff_${uniqueStamp()}.$ext")

        val copied = copyUriToFile(uri, outFile)
        if (!copied || !outFile.exists() || outFile.length() == 0L) {
            return@withContext null
        }

        val durationMs = readDurationMs(outFile)
        val gainDb = measureNormalizedGainDb(outFile)
        val thumbnailPath = extractEmbeddedArtworkThumbnail(outFile)
        ImportedSound(
            title = cleanTitle,
            filePath = outFile.absolutePath,
            format = ext.uppercase(),
            durationMs = durationMs,
            normalizedGainDb = gainDb,
            thumbnailPath = thumbnailPath
        )
    }

    suspend fun extractAudioFromVideoUri(uri: Uri): ImportedSound? = withContext(Dispatchers.IO) {
        val displayName = queryDisplayName(uri) ?: "video_${System.currentTimeMillis()}.mp4"
        val cleanTitle = displayName.substringBeforeLast('.').ifBlank { "Video Clip" }.take(38)
        val stamp = uniqueStamp()
        val m4aOut = File(soundsDir, "vid_$stamp.m4a")

        val extracted = remuxAudioTrack(uri, m4aOut)
        val finalFile = if (extracted && m4aOut.exists() && m4aOut.length() > 0L) {
            m4aOut
        } else {
            m4aOut.delete()
            val fallback = File(soundsDir, "vid_$stamp.mp4")
            if (copyUriToFile(uri, fallback)) fallback else return@withContext null
        }

        val durationMs = readDurationMs(finalFile)
        val gainDb = measureNormalizedGainDb(finalFile)
        val thumbnailPath = extractVideoFrameThumbnail(uri, durationMs)
            ?: extractEmbeddedArtworkThumbnail(finalFile)
        ImportedSound(
            title = cleanTitle,
            filePath = finalFile.absolutePath,
            format = finalFile.extension.uppercase().ifBlank { "M4A" },
            durationMs = durationMs,
            normalizedGainDb = gainDb,
            thumbnailPath = thumbnailPath
        )
    }

    suspend fun importThumbnailUri(uri: Uri): String? = withContext(Dispatchers.IO) {
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { input ->
                BitmapFactory.decodeStream(input, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null

            val maxDim = 256
            var sampleSize = 1
            while (bounds.outWidth / sampleSize > maxDim * 2 || bounds.outHeight / sampleSize > maxDim * 2) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val decoded = context.contentResolver.openInputStream(uri)?.use { input ->
                BitmapFactory.decodeStream(input, null, decodeOpts)
            } ?: return@withContext null

            saveScaledThumbnail(decoded, maxDim = 256, prefix = "thumb")
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Extracts embedded cover artwork (e.g., ID3 APIC / MP4 covr) from an audio file
     * and persists a lightweight JPEG thumbnail in app-private storage.
     */
    fun extractEmbeddedArtworkThumbnail(audioFile: File): String? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(audioFile.absolutePath)
            val artBytes = retriever.embeddedPicture ?: return null
            if (artBytes.isEmpty()) return null

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(artBytes, 0, artBytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            val maxDim = 320
            var sampleSize = 1
            while (bounds.outWidth / sampleSize > maxDim * 2 || bounds.outHeight / sampleSize > maxDim * 2) {
                sampleSize *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val decoded = BitmapFactory.decodeByteArray(artBytes, 0, artBytes.size, decodeOpts) ?: return null
            saveScaledThumbnail(decoded, maxDim = maxDim, prefix = "athumb")
        } catch (_: Throwable) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * Captures a lightweight preview frame from a video URI and persists it as a JPEG thumbnail
     * in app-private storage. Samples ~1s into the clip (or mid-point for shorter clips) to avoid
     * black intro frames.
     */
    fun extractVideoFrameThumbnail(videoUri: Uri, durationMs: Long = 0L): String? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, videoUri)
            val effectiveDurationMs = if (durationMs > 0L) {
                durationMs
            } else {
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            }
            val targetTimeUs = when {
                effectiveDurationMs > 2_000L -> 1_000_000L
                effectiveDurationMs > 200L -> effectiveDurationMs * 500L
                else -> 0L
            }
            val maxDim = 320
            val frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(
                    targetTimeUs,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    maxDim,
                    maxDim
                ) ?: retriever.getScaledFrameAtTime(
                    0L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    maxDim,
                    maxDim
                )
            } else {
                retriever.getFrameAtTime(targetTimeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } ?: return null

            saveScaledThumbnail(frame, maxDim = maxDim, prefix = "vthumb")
        } catch (_: Throwable) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Throwable) {
            }
        }
    }

    private fun saveScaledThumbnail(decoded: Bitmap, maxDim: Int, prefix: String): String? {
        return try {
            val scale = minOf(
                maxDim.toFloat() / decoded.width.toFloat(),
                maxDim.toFloat() / decoded.height.toFloat(),
                1f
            )
            val targetW = (decoded.width * scale).toInt().coerceAtLeast(1)
            val targetH = (decoded.height * scale).toInt().coerceAtLeast(1)
            val finalBitmap = if (scale < 1f) {
                Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }

            val outFile = File(thumbsDir, "${prefix}_${uniqueStamp()}.jpg")
            FileOutputStream(outFile).use { fos ->
                finalBitmap.compress(Bitmap.CompressFormat.JPEG, 84, fos)
            }
            finalBitmap.recycle()
            if (outFile.exists() && outFile.length() > 0L) outFile.absolutePath else null
        } catch (_: Throwable) {
            null
        }
    }

    private fun remuxAudioTrack(uri: Uri, outFile: File): Boolean {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        return try {
            extractor.setDataSource(context, uri, null)
            var audioTrackIndex = -1
            var audioFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    audioFormat = format
                    break
                }
            }
            if (audioTrackIndex == -1 || audioFormat == null) return false

            extractor.selectTrack(audioTrackIndex)
            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val muxTrack = muxer.addTrack(audioFormat)
            muxer.start()

            val buffer = ByteBuffer.allocate(512 * 1024)
            val info = MediaCodec.BufferInfo()
            while (true) {
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                info.offset = 0
                info.size = size
                info.presentationTimeUs = extractor.sampleTime
                info.flags = extractor.sampleFlags
                muxer.writeSampleData(muxTrack, buffer, info)
                extractor.advance()
            }
            true
        } catch (_: Throwable) {
            outFile.delete()
            false
        } finally {
            try {
                muxer?.stop()
                muxer?.release()
            } catch (_: Throwable) {
            }
            try {
                extractor.release()
            } catch (_: Throwable) {
            }
        }
    }

    private fun copyUriToFile(uri: Uri, target: File): Boolean {
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(target).use { output ->
                    input.copyTo(output)
                }
            } != null
        } catch (_: Throwable) {
            target.delete()
            false
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) cursor.getString(idx) else null
                    } else null
                }
        } catch (_: Throwable) {
            null
        }
    }

    fun readDurationMs(file: File): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Throwable) {
            0L
        } finally {
            try {
                retriever.release()
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * Measures RMS loudness & peak level (sampling up to ~120 decoded frames) and computes a
     * steady target gain in dB (-14 dBFS RMS target, capped so peaks remain below -1 dBFS).
     */
    fun measureNormalizedGainDb(file: File): Float {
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
            if (audioIdx == -1 || format == null) return 0f

            val mime = format.getString(MediaFormat.KEY_MIME) ?: return 0f
            extractor.selectTrack(audioIdx)
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                format.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(0L)
            } else 0L
            val samplePointsUs = if (durationUs > 15_000_000L) {
                longArrayOf(0L, durationUs / 4L, durationUs / 2L, (durationUs * 3L) / 4L)
            } else {
                longArrayOf(0L)
            }
            val framesPerWindow = if (samplePointsUs.size > 1) 45 else 120

            val info = MediaCodec.BufferInfo()
            var sumSq = 0.0
            var sampleCount = 0L
            var peakNorm = 0.0

            for (seekUs in samplePointsUs) {
                if (seekUs > 0L) {
                    runCatching {
                        extractor.seekTo(seekUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                        codec.flush()
                    }
                }
                var sawInputEos = false
                var sawOutputEos = false
                var decodedFrames = 0
                var loopIterations = 0

                while (!sawOutputEos && decodedFrames < framesPerWindow && loopIterations < 160) {
                    loopIterations++
                    if (!sawInputEos) {
                        val inIdx = codec.dequeueInputBuffer(5000)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)
                            if (inBuf != null) {
                                val size = extractor.readSampleData(inBuf, 0)
                                if (size < 0) {
                                    codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    sawInputEos = true
                                } else {
                                    codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                                    extractor.advance()
                                }
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(info, 5000)
                    if (outIdx >= 0) {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val shorts = outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            while (shorts.hasRemaining()) {
                                val s = shorts.get().toDouble() / 32768.0
                                sumSq += s * s
                                sampleCount++
                                peakNorm = max(peakNorm, abs(s))
                            }
                            decodedFrames++
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            sawOutputEos = true
                        }
                    } else if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER && sawInputEos) {
                        break
                    }
                }
            }

            if (sampleCount == 0L || sumSq <= 1e-9) return 0f
            val rms = sqrt(sumSq / sampleCount)
            val rmsDb = (20.0 * log10(rms.coerceAtLeast(1e-5))).toFloat()
            val peakDb = (20.0 * log10(peakNorm.coerceAtLeast(1e-5))).toFloat()

            val targetRmsDb = -16.0f
            val desiredGain = targetRmsDb - rmsDb
            // Keep peak safely at or below -1.5 dBFS so clips never clip or trigger VoIP AGC pumping
            val maxSafeGain = -1.5f - peakDb
            minOf(desiredGain, maxSafeGain).coerceIn(-9.0f, 6.0f)
        } catch (_: Throwable) {
            0f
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
