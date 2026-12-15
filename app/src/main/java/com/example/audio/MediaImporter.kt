package com.example.audio

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

data class ImportedSound(
    val title: String,
    val filePath: String,
    val format: String,
    val durationMs: Long
)

class MediaImporter(private val context: Context) {
    private val soundsDir: File
        get() = File(context.filesDir, "sounds").apply { mkdirs() }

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
        val outFile = File(soundsDir, "ff_${System.currentTimeMillis()}.$ext")

        val copied = try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(outFile).use { output ->
                    input.copyTo(output)
                }
            } != null
        } catch (_: Throwable) {
            outFile.delete()
            false
        }

        if (!copied || !outFile.exists() || outFile.length() == 0L) {
            return@withContext null
        }

        val durationMs = readDurationMs(outFile)
        ImportedSound(
            title = cleanTitle,
            filePath = outFile.absolutePath,
            format = ext.uppercase(),
            durationMs = durationMs
        )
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

    private fun readDurationMs(file: File): Long {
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
}
