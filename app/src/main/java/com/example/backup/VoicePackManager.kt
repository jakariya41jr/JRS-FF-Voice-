package com.example.backup

import android.content.Context
import android.net.Uri
import com.example.data.db.SoundCardEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class ParsedPackItem(
    val title: String,
    val format: String,
    val durationMs: Long,
    val normalizedGainDb: Float,
    val isPinned: Boolean,
    val audioEntryName: String,
    val thumbEntryName: String?
)

data class ParsedVoicePack(
    val sourceUri: Uri,
    val items: List<ParsedPackItem>
)

class VoicePackManager(private val context: Context) {

    private val soundsDir: File
        get() = File(context.filesDir, "sounds").apply { mkdirs() }

    private val thumbsDir: File
        get() = File(context.filesDir, "thumbs").apply { mkdirs() }

    suspend fun exportPack(targetUri: Uri, cards: List<SoundCardEntity>): Int =
        withContext(Dispatchers.IO) {
            try {
                val itemsArray = JSONArray()
                val audioToWrite = mutableListOf<Pair<String, File>>()
                val thumbsToWrite = mutableListOf<Pair<String, File>>()

                cards.forEachIndexed { index, card ->
                    val audioFile = File(card.filePath)
                    if (!audioFile.exists() || audioFile.length() == 0L) return@forEachIndexed

                    val safeAudioExt = audioFile.extension.ifBlank { card.format.lowercase() }.ifBlank { "wav" }
                    val audioEntry = "audio/${index}_clip.$safeAudioExt"
                    audioToWrite.add(audioEntry to audioFile)

                    var thumbEntry: String? = null
                    val thumbPath = card.thumbnailPath
                    if (!thumbPath.isNullOrBlank()) {
                        val thumbFile = File(thumbPath)
                        if (thumbFile.exists() && thumbFile.length() > 0L) {
                            val tExt = thumbFile.extension.ifBlank { "jpg" }
                            thumbEntry = "thumbs/${index}_cover.$tExt"
                            thumbsToWrite.add(thumbEntry to thumbFile)
                        }
                    }

                    val itemObj = JSONObject().apply {
                        put("title", card.title)
                        put("format", card.format)
                        put("durationMs", card.durationMs)
                        put("normalizedGainDb", card.normalizedGainDb.toDouble())
                        put("isPinned", card.isPinned)
                        put("audioEntry", audioEntry)
                        if (thumbEntry != null) {
                            put("thumbEntry", thumbEntry)
                        }
                    }
                    itemsArray.put(itemObj)
                }

                if (itemsArray.length() == 0) return@withContext 0

                val rootJson = JSONObject().apply {
                    put("version", 1)
                    put("app", "JRS FF Voice")
                    put("exportedAt", System.currentTimeMillis())
                    put("items", itemsArray)
                }

                context.contentResolver.openOutputStream(targetUri)?.use { out ->
                    ZipOutputStream(BufferedOutputStream(out)).use { zip ->
                        zip.putNextEntry(ZipEntry("pack.json"))
                        zip.write(rootJson.toString(2).toByteArray(Charsets.UTF_8))
                        zip.closeEntry()

                        audioToWrite.forEach { (entryName, file) ->
                            zip.putNextEntry(ZipEntry(entryName))
                            FileInputStream(file).use { fis -> fis.copyTo(zip) }
                            zip.closeEntry()
                        }

                        thumbsToWrite.forEach { (entryName, file) ->
                            zip.putNextEntry(ZipEntry(entryName))
                            FileInputStream(file).use { fis -> fis.copyTo(zip) }
                            zip.closeEntry()
                        }
                    }
                } ?: return@withContext -1

                itemsArray.length()
            } catch (_: Throwable) {
                -1
            }
        }

    suspend fun inspectPack(sourceUri: Uri): ParsedVoicePack? = withContext(Dispatchers.IO) {
        try {
            var packJsonText: String? = null
            val entryNames = mutableSetOf<String>()

            context.contentResolver.openInputStream(sourceUri)?.use { input ->
                ZipInputStream(BufferedInputStream(input)).use { zip ->
                    var entry: ZipEntry? = zip.nextEntry
                    while (entry != null) {
                        val name = entry.name
                        if (!entry.isDirectory && !name.contains("..")) {
                            if (name == "pack.json") {
                                packJsonText = zip.readBytes().toString(Charsets.UTF_8)
                            } else {
                                entryNames.add(name)
                            }
                        }
                        zip.closeEntry()
                        entry = zip.nextEntry
                    }
                }
            } ?: return@withContext null

            val jsonText = packJsonText ?: return@withContext null
            val root = JSONObject(jsonText)
            val itemsArray = root.optJSONArray("items") ?: return@withContext null

            val parsedItems = mutableListOf<ParsedPackItem>()
            for (i in 0 until itemsArray.length()) {
                val obj = itemsArray.optJSONObject(i) ?: continue
                val audioEntry = obj.optString("audioEntry", "")
                if (audioEntry.isBlank() || !entryNames.contains(audioEntry)) continue

                val rawThumb = obj.optString("thumbEntry", "")
                val thumbEntry = if (rawThumb.isNotBlank() && entryNames.contains(rawThumb)) rawThumb else null

                parsedItems.add(
                    ParsedPackItem(
                        title = obj.optString("title", "Imported Sound").ifBlank { "Imported Sound" },
                        format = obj.optString("format", "WAV").ifBlank { "WAV" },
                        durationMs = obj.optLong("durationMs", 0L),
                        normalizedGainDb = obj.optDouble("normalizedGainDb", 0.0).toFloat(),
                        isPinned = obj.optBoolean("isPinned", false),
                        audioEntryName = audioEntry,
                        thumbEntryName = thumbEntry
                    )
                )
            }

            ParsedVoicePack(sourceUri = sourceUri, items = parsedItems)
        } catch (_: Throwable) {
            null
        }
    }

    suspend fun importParsedPack(parsed: ParsedVoicePack): List<SoundCardEntity> =
        withContext(Dispatchers.IO) {
            if (parsed.items.isEmpty()) return@withContext emptyList()

            val expectedAudio = parsed.items.map { it.audioEntryName }.toSet()
            val expectedThumbs = parsed.items.mapNotNull { it.thumbEntryName }.toSet()
            val extractedAudio = mutableMapOf<String, String>()
            val extractedThumbs = mutableMapOf<String, String>()
            val stamp = System.currentTimeMillis()

            try {
                context.contentResolver.openInputStream(parsed.sourceUri)?.use { input ->
                    ZipInputStream(BufferedInputStream(input)).use { zip ->
                        var entry: ZipEntry? = zip.nextEntry
                        var counter = 0
                        while (entry != null) {
                            val name = entry.name
                            if (!entry.isDirectory && !name.contains("..")) {
                                if (name in expectedAudio) {
                                    val cleanExt = File(name).extension.ifBlank { "wav" }
                                    val dest = File(soundsDir, "pack_${stamp}_${counter++}.$cleanExt")
                                    FileOutputStream(dest).use { fos -> zip.copyTo(fos) }
                                    extractedAudio[name] = dest.absolutePath
                                } else if (name in expectedThumbs) {
                                    val cleanExt = File(name).extension.ifBlank { "jpg" }
                                    val dest = File(thumbsDir, "pack_thumb_${stamp}_${counter++}.$cleanExt")
                                    FileOutputStream(dest).use { fos -> zip.copyTo(fos) }
                                    extractedThumbs[name] = dest.absolutePath
                                }
                            }
                            zip.closeEntry()
                            entry = zip.nextEntry
                        }
                    }
                } ?: return@withContext emptyList()

                parsed.items.mapNotNull { item ->
                    val audioPath = extractedAudio[item.audioEntryName] ?: return@mapNotNull null
                    val thumbPath = item.thumbEntryName?.let { extractedThumbs[it] }
                    SoundCardEntity(
                        title = item.title,
                        filePath = audioPath,
                        format = item.format,
                        durationMs = item.durationMs,
                        thumbnailPath = thumbPath,
                        normalizedGainDb = item.normalizedGainDb,
                        isPinned = item.isPinned
                    )
                }
            } catch (_: Throwable) {
                emptyList()
            }
        }
}
