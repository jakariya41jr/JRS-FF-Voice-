package com.example.backup

import android.content.Context
import android.net.Uri
import com.example.audio.MediaImporter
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
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class ParsedPackItem(
    val title: String,
    val format: String,
    val durationMs: Long,
    val normalizedGainDb: Float?,
    val isPinned: Boolean,
    val audioEntryName: String,
    val thumbEntryName: String?
)

data class ParsedVoicePack(
    val sourceUri: Uri,
    val cachedArchivePath: String?,
    val ownsCachedFile: Boolean,
    val items: List<ParsedPackItem>
)

sealed class PackInspectResult {
    data class Success(val pack: ParsedVoicePack) : PackInspectResult()
    data class Error(val reason: String) : PackInspectResult()
}

class VoicePackManager(
    private val context: Context,
    private val mediaImporter: MediaImporter
) {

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

    fun cleanupCachedPack(pack: ParsedVoicePack?) {
        if (pack != null && pack.ownsCachedFile && !pack.cachedArchivePath.isNullOrBlank()) {
            try {
                File(pack.cachedArchivePath).delete()
            } catch (_: Throwable) {
            }
        }
    }

    suspend fun inspectPack(sourceUri: Uri): PackInspectResult = withContext(Dispatchers.IO) {
        val prepared = prepareArchiveFile(sourceUri)
        val archiveFile = prepared?.first
        val ownsCachedFile = prepared?.second ?: false

        val archiveRead = if (archiveFile != null) {
            readCatalogWithZipFile(archiveFile)
                ?: readCatalogFromFileStream(archiveFile)
        } else {
            try {
                openUriInputStream(sourceUri)?.use { readCatalogFromZipStream(it) }
            } catch (_: Throwable) {
                null
            }
        }

        if (archiveRead == null) {
            if (ownsCachedFile) archiveFile?.delete()
            return@withContext PackInspectResult.Error(
                "Could not open the selected file as a ZIP/.isfile/.jrsff archive."
            )
        }

        if (archiveRead.entryNames.isEmpty()) {
            if (ownsCachedFile) archiveFile?.delete()
            return@withContext PackInspectResult.Error(
                "Archive opened (ZIP error: ${archiveRead.diagnosticNote ?: "none"}), but 0 entries were found inside."
            )
        }

        val index = ArchiveEntryIndex(archiveRead.entryNames)
        val manifestRawName = index.findManifestEntry()
        val manifestText = manifestRawName?.let { archiveRead.manifestContents[it] }

        val parsedItems = mutableListOf<ParsedPackItem>()
        if (!manifestText.isNullOrBlank()) {
            parsedItems.addAll(parseManifestItems(manifestText, index))
        }

        // Fallback: scan all audio files inside the archive when manifest is absent or has unexpected schema
        if (parsedItems.isEmpty()) {
            val audioEntries = index.collectAudioEntries()
            audioEntries.forEach { rawAudioName ->
                val ext = VoicePackPathHelper.extensionOf(rawAudioName).uppercase().ifBlank { "WAV" }
                val matchedImage = index.findMatchingImageForAudio(rawAudioName)
                parsedItems.add(
                    ParsedPackItem(
                        title = VoicePackPathHelper.titleFromPath(rawAudioName),
                        format = ext,
                        durationMs = 0L,
                        normalizedGainDb = null,
                        isPinned = false,
                        audioEntryName = rawAudioName,
                        thumbEntryName = matchedImage
                    )
                )
            }
        }

        if (parsedItems.isEmpty()) {
            if (ownsCachedFile) archiveFile?.delete()
            val audioCount = index.collectAudioEntries().size
            val manifestState = if (manifestRawName != null) "found ($manifestRawName)" else "missing"
            return@withContext PackInspectResult.Error(
                "ZIP opened (${archiveRead.entryNames.size} files, manifest: $manifestState, audio files: $audioCount), but no supported audio clips were found."
            )
        }

        PackInspectResult.Success(
            ParsedVoicePack(
                sourceUri = sourceUri,
                cachedArchivePath = archiveFile?.absolutePath,
                ownsCachedFile = ownsCachedFile,
                items = parsedItems
            )
        )
    }

    suspend fun importParsedPack(parsed: ParsedVoicePack): List<SoundCardEntity> =
        withContext(Dispatchers.IO) {
            if (parsed.items.isEmpty()) {
                cleanupCachedPack(parsed)
                return@withContext emptyList()
            }

            val expectedAudio = parsed.items.map { it.audioEntryName }.toSet()
            val expectedThumbs = parsed.items.mapNotNull { it.thumbEntryName }.toSet()
            val extractedAudio = mutableMapOf<String, String>()
            val extractedThumbs = mutableMapOf<String, String>()
            val stamp = System.currentTimeMillis()

            try {
                extractMatchingEntries(
                    parsed = parsed,
                    expectedAudio = expectedAudio,
                    expectedThumbs = expectedThumbs,
                    stamp = stamp,
                    extractedAudio = extractedAudio,
                    extractedThumbs = extractedThumbs
                )

                val usedAudioPaths = mutableSetOf<String>()
                val usedThumbPaths = mutableSetOf<String>()

                parsed.items.mapIndexedNotNull { index, item ->
                    val baseAudioPath = extractedAudio[item.audioEntryName] ?: return@mapIndexedNotNull null
                    val baseAudioFile = File(baseAudioPath)
                    if (!baseAudioFile.exists() || baseAudioFile.length() == 0L) return@mapIndexedNotNull null

                    val audioPath = if (usedAudioPaths.add(baseAudioPath)) {
                        baseAudioPath
                    } else {
                        val ext = baseAudioFile.extension.ifBlank { "wav" }
                        val copyDest = File(soundsDir, "pack_${stamp}_dup_${index}.$ext")
                        baseAudioFile.copyTo(copyDest, overwrite = true)
                        copyDest.absolutePath
                    }
                    val audioFile = File(audioPath)

                    val baseThumbPath = item.thumbEntryName?.let { extractedThumbs[it] }
                    val thumbPath = if (!baseThumbPath.isNullOrBlank()) {
                        val baseThumbFile = File(baseThumbPath)
                        if (!baseThumbFile.exists() || baseThumbFile.length() == 0L) {
                            null
                        } else if (usedThumbPaths.add(baseThumbPath)) {
                            baseThumbPath
                        } else {
                            val tExt = baseThumbFile.extension.ifBlank { "jpg" }
                            val copyThumb = File(thumbsDir, "pack_thumb_${stamp}_dup_${index}.$tExt")
                            baseThumbFile.copyTo(copyThumb, overwrite = true)
                            copyThumb.absolutePath
                        }
                    } else {
                        null
                    }

                    val finalDuration = if (item.durationMs > 0L) {
                        item.durationMs
                    } else {
                        mediaImporter.readDurationMs(audioFile)
                    }
                    val finalGainDb = item.normalizedGainDb ?: mediaImporter.measureNormalizedGainDb(audioFile)

                    SoundCardEntity(
                        title = item.title,
                        filePath = audioPath,
                        format = item.format,
                        durationMs = finalDuration,
                        thumbnailPath = thumbPath,
                        normalizedGainDb = finalGainDb,
                        isPinned = item.isPinned
                    )
                }
            } catch (_: Throwable) {
                emptyList()
            } finally {
                cleanupCachedPack(parsed)
            }
        }

    private fun parseManifestItems(
        rawManifestText: String,
        index: ArchiveEntryIndex
    ): List<ParsedPackItem> {
        val cleanText = VoicePackPathHelper.stripUtf8Bom(rawManifestText)
        if (cleanText.isBlank()) return emptyList()

        val itemsArray: JSONArray? = try {
            if (cleanText.startsWith("[")) {
                JSONArray(cleanText)
            } else {
                val root = JSONObject(cleanText)
                extractItemsArray(root)
                    ?: listOf("data", "pack", "manifest").firstNotNullOfOrNull { nestedKey ->
                        root.optJSONObject(nestedKey)?.let { extractItemsArray(it) }
                    }
            }
        } catch (_: Throwable) {
            null
        }

        if (itemsArray == null) return emptyList()

        val result = mutableListOf<ParsedPackItem>()
        for (i in 0 until itemsArray.length()) {
            val obj = itemsArray.optJSONObject(i) ?: continue

            val rawAudioRef = firstNonBlankString(
                obj,
                "audio",
                "audioPath",
                "audioFile",
                "audioEntry",
                "audio_path",
                "file",
                "sound",
                "path",
                "src",
                "uri"
            )
            val resolvedAudio = index.resolveEntry(
                rawAudioRef,
                preferredDirs = listOf("audio", "sounds")
            ) ?: continue

            val rawThumbRef = firstNonBlankString(
                obj,
                "image",
                "imagePath",
                "image_path",
                "thumbEntry",
                "thumbnail",
                "thumb",
                "cover",
                "icon"
            )
            val resolvedThumb = if (!rawThumbRef.isNullOrBlank()) {
                index.resolveEntry(rawThumbRef, preferredDirs = listOf("images", "thumbs"))
            } else {
                index.findMatchingImageForAudio(resolvedAudio)
            }

            val rawTitle = firstNonBlankString(obj, "name", "title", "label", "cardName")
            val title = rawTitle?.take(40) ?: VoicePackPathHelper.titleFromPath(resolvedAudio)

            val rawFormat = firstNonBlankString(obj, "format", "ext")
            val format = rawFormat?.uppercase()
                ?: VoicePackPathHelper.extensionOf(resolvedAudio).uppercase().ifBlank { "WAV" }

            val durationMs = when {
                obj.has("durationMs") -> obj.optLong("durationMs", 0L)
                obj.has("duration") -> obj.optLong("duration", 0L)
                else -> 0L
            }.coerceAtLeast(0L)

            val gainDb: Float? = when {
                obj.has("normalizedGainDb") -> obj.optDouble("normalizedGainDb", 0.0).toFloat()
                obj.has("gainDb") -> obj.optDouble("gainDb", 0.0).toFloat()
                else -> null
            }

            val isPinned = when {
                obj.has("isPinned") -> obj.optBoolean("isPinned", false)
                obj.has("pinned") -> obj.optBoolean("pinned", false)
                obj.has("favorite") -> obj.optBoolean("favorite", false)
                obj.has("isFavorite") -> obj.optBoolean("isFavorite", false)
                else -> false
            }

            result.add(
                ParsedPackItem(
                    title = title,
                    format = format,
                    durationMs = durationMs,
                    normalizedGainDb = gainDb,
                    isPinned = isPinned,
                    audioEntryName = resolvedAudio,
                    thumbEntryName = resolvedThumb
                )
            )
        }
        return result
    }

    private fun extractItemsArray(obj: JSONObject): JSONArray? {
        return obj.optJSONArray("cards")
            ?: obj.optJSONArray("items")
            ?: obj.optJSONArray("voices")
            ?: obj.optJSONArray("sounds")
            ?: obj.optJSONArray("tracks")
            ?: obj.optJSONArray("entries")
            ?: obj.optJSONArray("clips")
    }

    private fun firstNonBlankString(obj: JSONObject, vararg keys: String): String? {
        for (key in keys) {
            if (!obj.has(key) || obj.isNull(key)) continue
            val value = obj.optString(key, "").trim()
            if (value.isNotEmpty() && value != "null") {
                return value
            }
        }
        return null
    }

    private data class ArchiveCatalog(
        val entryNames: List<String>,
        val manifestContents: Map<String, String>,
        val diagnosticNote: String? = null
    )

    private fun prepareArchiveFile(sourceUri: Uri): Pair<File, Boolean>? {
        val directFile = resolveDirectFile(sourceUri)
        if (directFile != null && directFile.exists() && directFile.isFile && directFile.canRead()) {
            return directFile to false
        }

        val cacheTarget = File(context.cacheDir, "pending_voice_pack_${System.currentTimeMillis()}.zip")
        return try {
            val copied = openUriInputStream(sourceUri)?.use { input ->
                FileOutputStream(cacheTarget).use { out -> input.copyTo(out) }
                true
            } ?: false
            if (copied && cacheTarget.exists() && cacheTarget.length() > 0L) {
                cacheTarget to true
            } else {
                cacheTarget.delete()
                null
            }
        } catch (_: Throwable) {
            cacheTarget.delete()
            null
        }
    }

    private fun readCatalogWithZipFile(file: File): ArchiveCatalog? {
        return try {
            ZipFile(file).use { zip ->
                val names = mutableListOf<String>()
                val manifests = mutableMapOf<String, String>()
                val enumeration = zip.entries()
                while (enumeration.hasMoreElements()) {
                    val entry = enumeration.nextElement()
                    val name = entry.name
                    if (!entry.isDirectory && !name.contains("..")) {
                        names.add(name)
                        val base = VoicePackPathHelper.normalizeArchivePath(name)
                            .substringAfterLast('/')
                            .lowercase()
                        if (base == "manifest.json" || base == "pack.json") {
                            zip.getInputStream(entry).use { entryStream ->
                                manifests[name] = entryStream.readBytes().toString(Charsets.UTF_8)
                            }
                        }
                    }
                }
                ArchiveCatalog(names, manifests)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun readCatalogFromFileStream(file: File): ArchiveCatalog? {
        return try {
            FileInputStream(file).use { readCatalogFromZipStream(it) }
        } catch (t: Throwable) {
            ArchiveCatalog(emptyList(), emptyMap(), diagnosticNote = t.message)
        }
    }

    private fun readCatalogFromZipStream(input: InputStream): ArchiveCatalog? {
        return try {
            val names = mutableListOf<String>()
            val manifests = mutableMapOf<String, String>()
            ZipInputStream(BufferedInputStream(input)).use { zip ->
                var entry: ZipEntry? = zip.nextEntry
                while (entry != null) {
                    val name = entry.name
                    if (!entry.isDirectory && !name.contains("..")) {
                        names.add(name)
                        val base = VoicePackPathHelper.normalizeArchivePath(name)
                            .substringAfterLast('/')
                            .lowercase()
                        if (base == "manifest.json" || base == "pack.json") {
                            manifests[name] = zip.readBytes().toString(Charsets.UTF_8)
                        }
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
            ArchiveCatalog(names, manifests)
        } catch (t: Throwable) {
            ArchiveCatalog(emptyList(), emptyMap(), diagnosticNote = t.message)
        }
    }

    private fun extractMatchingEntries(
        parsed: ParsedVoicePack,
        expectedAudio: Set<String>,
        expectedThumbs: Set<String>,
        stamp: Long,
        extractedAudio: MutableMap<String, String>,
        extractedThumbs: MutableMap<String, String>
    ) {
        val cachedFile = parsed.cachedArchivePath?.let { File(it) }
        if (cachedFile != null && cachedFile.exists() && cachedFile.isFile) {
            if (extractWithZipFile(cachedFile, expectedAudio, expectedThumbs, stamp, extractedAudio, extractedThumbs)) {
                return
            }
            try {
                FileInputStream(cachedFile).use { input ->
                    if (extractWithZipStream(input, expectedAudio, expectedThumbs, stamp, extractedAudio, extractedThumbs)) {
                        return
                    }
                }
            } catch (_: Throwable) {
            }
        }

        try {
            openUriInputStream(parsed.sourceUri)?.use { input ->
                extractWithZipStream(input, expectedAudio, expectedThumbs, stamp, extractedAudio, extractedThumbs)
            }
        } catch (_: Throwable) {
        }
    }

    private fun extractWithZipStream(
        input: InputStream,
        expectedAudio: Set<String>,
        expectedThumbs: Set<String>,
        stamp: Long,
        extractedAudio: MutableMap<String, String>,
        extractedThumbs: MutableMap<String, String>
    ): Boolean {
        return try {
            var counter = 0
            ZipInputStream(BufferedInputStream(input)).use { zip ->
                var entry: ZipEntry? = zip.nextEntry
                while (entry != null) {
                    val name = entry.name
                    if (!entry.isDirectory && !name.contains("..")) {
                        if (name in expectedAudio) {
                            val cleanExt = VoicePackPathHelper.extensionOf(name).ifBlank { "wav" }
                            val dest = File(soundsDir, "pack_${stamp}_${counter++}.$cleanExt")
                            FileOutputStream(dest).use { fos -> zip.copyTo(fos) }
                            extractedAudio[name] = dest.absolutePath
                        } else if (name in expectedThumbs) {
                            val cleanExt = VoicePackPathHelper.extensionOf(name).ifBlank { "jpg" }
                            val dest = File(thumbsDir, "pack_thumb_${stamp}_${counter++}.$cleanExt")
                            FileOutputStream(dest).use { fos -> zip.copyTo(fos) }
                            extractedThumbs[name] = dest.absolutePath
                        }
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
            extractedAudio.isNotEmpty()
        } catch (_: Throwable) {
            false
        }
    }

    private fun extractWithZipFile(
        zipFile: File,
        expectedAudio: Set<String>,
        expectedThumbs: Set<String>,
        stamp: Long,
        extractedAudio: MutableMap<String, String>,
        extractedThumbs: MutableMap<String, String>
    ): Boolean {
        return try {
            ZipFile(zipFile).use { zip ->
                var counter = 0
                val enumeration = zip.entries()
                while (enumeration.hasMoreElements()) {
                    val entry = enumeration.nextElement()
                    val name = entry.name
                    if (!entry.isDirectory && !name.contains("..")) {
                        if (name in expectedAudio) {
                            val cleanExt = VoicePackPathHelper.extensionOf(name).ifBlank { "wav" }
                            val dest = File(soundsDir, "pack_${stamp}_${counter++}.$cleanExt")
                            zip.getInputStream(entry).use { entryIn ->
                                FileOutputStream(dest).use { fos -> entryIn.copyTo(fos) }
                            }
                            extractedAudio[name] = dest.absolutePath
                        } else if (name in expectedThumbs) {
                            val cleanExt = VoicePackPathHelper.extensionOf(name).ifBlank { "jpg" }
                            val dest = File(thumbsDir, "pack_thumb_${stamp}_${counter++}.$cleanExt")
                            zip.getInputStream(entry).use { entryIn ->
                                FileOutputStream(dest).use { fos -> entryIn.copyTo(fos) }
                            }
                            extractedThumbs[name] = dest.absolutePath
                        }
                    }
                }
            }
            extractedAudio.isNotEmpty()
        } catch (_: Throwable) {
            false
        }
    }

    private fun resolveDirectFile(uri: Uri): File? {
        return when (uri.scheme) {
            "file", null -> uri.path?.let { File(it) }
            else -> null
        }
    }

    private fun openUriInputStream(uri: Uri): InputStream? {
        val direct = resolveDirectFile(uri)
        if (direct != null && direct.exists() && direct.isFile) {
            return FileInputStream(direct)
        }
        return context.contentResolver.openInputStream(uri)
    }
}
