package com.example.backup

import android.content.Context
import android.net.Uri
import com.example.audio.MediaImporter
import com.example.data.db.SoundCardEntity
import com.example.data.db.SoundCardFolderCrossRef
import com.example.data.db.SoundFolderEntity
import com.example.data.repository.FolderTabOrderHelper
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
    val thumbEntryName: String?,
    val audioSha256: String? = null,
    val byteSize: Long = 0L,
    val folderKeys: List<String> = emptyList(),
    val folderNames: List<String> = emptyList(),
    val matchedExistingCardId: Long? = null
) {
    val isDuplicateInLibrary: Boolean get() = matchedExistingCardId != null
}

data class ParsedVoicePack(
    val sourceUri: Uri,
    val cachedArchivePath: String?,
    val ownsCachedFile: Boolean,
    val items: List<ParsedPackItem>,
    val folders: List<PackFolderSpec> = emptyList(),
    val newCount: Int = items.size,
    val duplicateCount: Int = 0
)

sealed class PackInspectResult {
    data class Success(val pack: ParsedVoicePack) : PackInspectResult()
    data class Error(val reason: String) : PackInspectResult()
}

data class PreparedImportCard(
    val item: ParsedPackItem,
    val card: SoundCardEntity
)

class VoicePackManager(
    private val context: Context,
    private val mediaImporter: MediaImporter
) {

    private val soundsDir: File
        get() = File(context.filesDir, "sounds").apply { mkdirs() }

    private val thumbsDir: File
        get() = File(context.filesDir, "thumbs").apply { mkdirs() }

    suspend fun exportPack(
        targetUri: Uri,
        cards: List<SoundCardEntity>,
        folders: List<SoundFolderEntity> = emptyList(),
        crossRefs: List<SoundCardFolderCrossRef> = emptyList(),
        storedTabOrder: List<String> = emptyList()
    ): Int = withContext(Dispatchers.IO) {
        try {
            val orderedKeys = FolderTabOrderHelper.resolveOrderedKeys(storedTabOrder, folders)
            val folderSortMap = HashMap<Long, Int>(folders.size)
            orderedKeys.forEachIndexed { idx, key ->
                FolderTabOrderHelper.parseFolderId(key)?.let { fId ->
                    folderSortMap[fId] = idx
                }
            }

            val sortedFolders = folders.sortedWith(
                compareBy<SoundFolderEntity> { folderSortMap[it.id] ?: Int.MAX_VALUE }
                    .thenBy { it.createdAt }
                    .thenBy { it.id }
            )

            val folderKeyById = HashMap<Long, String>(sortedFolders.size)
            val folderNameById = HashMap<Long, String>(sortedFolders.size)
            val foldersArray = JSONArray()
            sortedFolders.forEachIndexed { orderIdx, folder ->
                val exportKey = VoicePackManifestHelper.folderExportKey(
                    name = folder.name,
                    colorIndex = folder.colorIndex,
                    fallbackId = folder.id
                )
                folderKeyById[folder.id] = exportKey
                folderNameById[folder.id] = folder.name
                foldersArray.put(
                    JSONObject().apply {
                        put("key", exportKey)
                        put("name", folder.name)
                        put("colorIndex", folder.colorIndex)
                        put("sortOrder", orderIdx)
                    }
                )
            }

            val cardToFolderIds = HashMap<Long, MutableSet<Long>>()
            crossRefs.forEach { ref ->
                cardToFolderIds.getOrPut(ref.cardId) { LinkedHashSet() }.add(ref.folderId)
            }

            val itemsArray = JSONArray()
            val audioToWrite = mutableListOf<Pair<String, File>>()
            val thumbsToWrite = mutableListOf<Pair<String, File>>()

            cards.forEachIndexed { index, card ->
                val audioFile = File(card.filePath)
                if (!audioFile.exists() || audioFile.length() == 0L) return@forEachIndexed

                val safeAudioExt = audioFile.extension.ifBlank { card.format.lowercase() }.ifBlank { "wav" }
                val audioEntry = "audio/${index}_clip.$safeAudioExt"
                audioToWrite.add(audioEntry to audioFile)

                val sha256 = VoicePackManifestHelper.computeSha256(audioFile)
                val byteSize = audioFile.length()

                var thumbEntry: String? = null
                val thumbPath = card.thumbnailPath
                if (!thumbPath.isNullOrBlank()) {
                    val thumbFile = File(thumbPath)
                    if (thumbFile.exists() && thumbFile.length() > 0L) {
                        val tExt = safeThumbExtension(thumbFile.extension)
                        thumbEntry = "thumbs/${index}_cover.$tExt"
                        thumbsToWrite.add(thumbEntry to thumbFile)
                    }
                }

                val assignedFolderIds = cardToFolderIds[card.id].orEmpty()
                val fKeys = JSONArray()
                val fNames = JSONArray()
                assignedFolderIds.forEach { fId ->
                    folderKeyById[fId]?.let { fKeys.put(it) }
                    folderNameById[fId]?.let { fNames.put(it) }
                }

                val itemObj = JSONObject().apply {
                    put("title", card.title)
                    put("format", card.format)
                    put("durationMs", card.durationMs)
                    put("normalizedGainDb", card.normalizedGainDb.toDouble())
                    put("isPinned", card.isPinned)
                    put("audioEntry", audioEntry)
                    put("byteSize", byteSize)
                    if (!sha256.isNullOrBlank()) {
                        put("audioSha256", sha256)
                    }
                    if (fKeys.length() > 0) {
                        put("folderKeys", fKeys)
                        put("folderNames", fNames)
                    }
                    if (thumbEntry != null) {
                        put("thumbEntry", thumbEntry)
                    }
                }
                itemsArray.put(itemObj)
            }

            if (itemsArray.length() == 0) return@withContext 0

            val rootJson = JSONObject().apply {
                put("version", 2)
                put("app", "JRS FF Voice")
                put("exportedAt", System.currentTimeMillis())
                put("folders", foldersArray)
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

    suspend fun inspectPack(
        sourceUri: Uri,
        existingCards: List<SoundCardEntity> = emptyList()
    ): PackInspectResult = withContext(Dispatchers.IO) {
        val displayName = resolveDisplayName(sourceUri)
        if (!isSupportedJrsffName(displayName)) {
            return@withContext PackInspectResult.Error(
                "Only .jrsff voice pack files are supported. Please select a valid .jrsff file."
            )
        }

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
                "Could not open the selected file as a .jrsff voice pack."
            )
        }

        if (archiveRead.entryNames.isEmpty()) {
            if (ownsCachedFile) archiveFile?.delete()
            return@withContext PackInspectResult.Error(
                "Voice pack opened (archive error: ${archiveRead.diagnosticNote ?: "none"}), but 0 entries were found inside."
            )
        }

        val index = ArchiveEntryIndex(archiveRead.entryNames)
        val manifestRawName = index.findManifestEntry()
        val manifestText = manifestRawName?.let { archiveRead.manifestContents[it] }

        val parsedFolders = mutableListOf<PackFolderSpec>()
        val rawParsedItems = mutableListOf<ParsedPackItem>()
        if (!manifestText.isNullOrBlank()) {
            parsedFolders.addAll(parseManifestFolders(manifestText))
            rawParsedItems.addAll(parseManifestItems(manifestText, index))
        }

        // Fallback: scan all audio files inside the archive when manifest is absent or has unexpected schema
        if (rawParsedItems.isEmpty()) {
            val audioEntries = index.collectAudioEntries()
            audioEntries.forEach { rawAudioName ->
                val ext = VoicePackPathHelper.extensionOf(rawAudioName).uppercase().ifBlank { "WAV" }
                val matchedImage = index.findMatchingImageForAudio(rawAudioName)
                rawParsedItems.add(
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

        if (rawParsedItems.isEmpty()) {
            if (ownsCachedFile) archiveFile?.delete()
            val audioCount = index.collectAudioEntries().size
            val manifestState = if (manifestRawName != null) "found ($manifestRawName)" else "missing"
            return@withContext PackInspectResult.Error(
                "ZIP opened (${archiveRead.entryNames.size} files, manifest: $manifestState, audio files: $audioCount), but no supported audio clips were found."
            )
        }

        // Fill missing SHA-256 / byteSize from archive entries so even legacy packs deduplicate accurately
        val entryStats: Map<String, Pair<String, Long>> = if (
            archiveFile != null && rawParsedItems.any { it.audioSha256.isNullOrBlank() || it.byteSize <= 0L }
        ) {
            computeArchiveAudioStats(archiveFile, rawParsedItems.map { it.audioEntryName }.toSet())
        } else {
            emptyMap()
        }

        // Build lookup maps for existing library cards
        val existingBySha = HashMap<String, Long>(existingCards.size)
        val existingByFallback = HashMap<String, Long>(existingCards.size)
        existingCards.forEach { card ->
            val file = File(card.filePath)
            val byteSize = if (file.exists()) file.length() else 0L
            VoicePackManifestHelper.computeSha256(file)?.let { sha ->
                existingBySha.putIfAbsent(sha.lowercase(), card.id)
            }
            val fb = VoicePackManifestHelper.fallbackFingerprint(
                title = card.title,
                durationMs = card.durationMs,
                byteSize = byteSize
            )
            existingByFallback.putIfAbsent(fb, card.id)
        }

        var newCount = 0
        var duplicateCount = 0
        val annotatedItems = rawParsedItems.map { item ->
            val stats = entryStats[item.audioEntryName]
            val finalSha = item.audioSha256?.takeIf { it.isNotBlank() }?.lowercase() ?: stats?.first
            val finalSize = if (item.byteSize > 0L) item.byteSize else (stats?.second ?: 0L)
            val matchedId = VoicePackManifestHelper.findMatchingCardId(
                audioSha256 = finalSha,
                title = item.title,
                durationMs = item.durationMs,
                byteSize = finalSize,
                existingBySha = existingBySha,
                existingByFallback = existingByFallback
            )
            if (matchedId != null) duplicateCount++ else newCount++
            item.copy(
                audioSha256 = finalSha,
                byteSize = finalSize,
                matchedExistingCardId = matchedId
            )
        }

        PackInspectResult.Success(
            ParsedVoicePack(
                sourceUri = sourceUri,
                cachedArchivePath = archiveFile?.absolutePath,
                ownsCachedFile = ownsCachedFile,
                items = annotatedItems,
                folders = parsedFolders,
                newCount = newCount,
                duplicateCount = duplicateCount
            )
        )
    }

    /**
     * Extracts audio/thumbnail files ONLY for [itemsToExtract], leaving skipped duplicates untouched.
     * Note: caller is responsible for calling [cleanupCachedPack] when finished.
     */
    suspend fun extractItemsForImport(
        parsed: ParsedVoicePack,
        itemsToExtract: List<ParsedPackItem>
    ): List<PreparedImportCard> = withContext(Dispatchers.IO) {
        if (itemsToExtract.isEmpty()) return@withContext emptyList()

        val expectedAudio = itemsToExtract.map { it.audioEntryName }.toSet()
        val expectedThumbs = itemsToExtract.mapNotNull { it.thumbEntryName }.toSet()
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

            itemsToExtract.mapIndexedNotNull { index, item ->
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

                PreparedImportCard(
                    item = item,
                    card = SoundCardEntity(
                        title = item.title,
                        filePath = audioPath,
                        format = item.format,
                        durationMs = finalDuration,
                        thumbnailPath = thumbPath,
                        normalizedGainDb = finalGainDb,
                        isPinned = item.isPinned
                    )
                )
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun computeArchiveAudioStats(
        zipFile: File,
        targetEntries: Set<String>
    ): Map<String, Pair<String, Long>> {
        if (targetEntries.isEmpty()) return emptyMap()
        val stats = HashMap<String, Pair<String, Long>>(targetEntries.size)
        runCatching {
            ZipFile(zipFile).use { zip ->
                val enumeration = zip.entries()
                while (enumeration.hasMoreElements()) {
                    val entry = enumeration.nextElement()
                    val name = entry.name
                    if (!entry.isDirectory && name in targetEntries) {
                        zip.getInputStream(entry).use { entryIn ->
                            val digest = java.security.MessageDigest.getInstance("SHA-256")
                            val buf = ByteArray(16 * 1024)
                            var total = 0L
                            while (true) {
                                val r = entryIn.read(buf)
                                if (r <= 0) break
                                digest.update(buf, 0, r)
                                total += r
                            }
                            val hex = digest.digest().joinToString("") { "%02x".format(it) }
                            stats[name] = hex to total
                        }
                    }
                }
            }
        }
        return stats
    }

    private fun parseManifestFolders(rawManifestText: String): List<PackFolderSpec> {
        val cleanText = VoicePackPathHelper.stripUtf8Bom(rawManifestText)
        if (cleanText.isBlank() || cleanText.startsWith("[")) return emptyList()
        return runCatching {
            val root = JSONObject(cleanText)
            val arr = root.optJSONArray("folders")
                ?: root.optJSONObject("pack")?.optJSONArray("folders")
                ?: root.optJSONObject("data")?.optJSONArray("folders")
                ?: return@runCatching emptyList()

            val result = mutableListOf<PackFolderSpec>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val name = firstNonBlankString(obj, "name", "title", "label")?.take(28) ?: continue
                val colorIdx = obj.optInt("colorIndex", obj.optInt("color", i % 6)).coerceIn(0, 5)
                val sortOrder = obj.optInt("sortOrder", obj.optInt("order", i))
                val key = firstNonBlankString(obj, "key", "id")
                    ?: VoicePackManifestHelper.folderExportKey(name, colorIdx)
                result.add(PackFolderSpec(key = key, name = name, colorIndex = colorIdx, sortOrder = sortOrder))
            }
            result.sortedBy { it.sortOrder }
        }.getOrDefault(emptyList())
    }

    private fun parseStringArray(obj: JSONObject, vararg keys: String): List<String> {
        for (key in keys) {
            val arr = obj.optJSONArray(key) ?: continue
            val list = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val value = arr.optString(i, "").trim()
                if (value.isNotEmpty() && value != "null") {
                    list.add(value)
                }
            }
            if (list.isNotEmpty()) return list
        }
        return emptyList()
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

            val audioSha = firstNonBlankString(obj, "audioSha256", "sha256", "audioHash", "hash")
            val byteSize = obj.optLong("byteSize", obj.optLong("size", 0L)).coerceAtLeast(0L)
            val folderKeys = parseStringArray(obj, "folderKeys", "folder_keys")
            val folderNames = parseStringArray(obj, "folderNames", "folder_names", "folders")

            result.add(
                ParsedPackItem(
                    title = title,
                    format = format,
                    durationMs = durationMs,
                    normalizedGainDb = gainDb,
                    isPinned = isPinned,
                    audioEntryName = resolvedAudio,
                    thumbEntryName = resolvedThumb,
                    audioSha256 = audioSha,
                    byteSize = byteSize,
                    folderKeys = folderKeys,
                    folderNames = folderNames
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
            val soundsCanonical = soundsDir.canonicalPath + File.separator
            val thumbsCanonical = thumbsDir.canonicalPath + File.separator
            ZipInputStream(BufferedInputStream(input)).use { zip ->
                var entry: ZipEntry? = zip.nextEntry
                while (entry != null) {
                    val name = entry.name
                    if (!entry.isDirectory && isSafeArchiveEntryName(name)) {
                        if (name in expectedAudio) {
                            val cleanExt = safeAudioExtension(VoicePackPathHelper.extensionOf(name))
                            val dest = File(soundsDir, "pack_${stamp}_${counter++}.$cleanExt")
                            if (dest.canonicalPath.startsWith(soundsCanonical)) {
                                FileOutputStream(dest).use { fos -> zip.copyTo(fos) }
                                extractedAudio[name] = dest.absolutePath
                            }
                        } else if (name in expectedThumbs) {
                            val cleanExt = safeThumbExtension(VoicePackPathHelper.extensionOf(name))
                            val dest = File(thumbsDir, "pack_thumb_${stamp}_${counter++}.$cleanExt")
                            if (dest.canonicalPath.startsWith(thumbsCanonical)) {
                                FileOutputStream(dest).use { fos -> zip.copyTo(fos) }
                                extractedThumbs[name] = dest.absolutePath
                            }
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
            val soundsCanonical = soundsDir.canonicalPath + File.separator
            val thumbsCanonical = thumbsDir.canonicalPath + File.separator
            ZipFile(zipFile).use { zip ->
                var counter = 0
                val enumeration = zip.entries()
                while (enumeration.hasMoreElements()) {
                    val entry = enumeration.nextElement()
                    val name = entry.name
                    if (!entry.isDirectory && isSafeArchiveEntryName(name)) {
                        if (name in expectedAudio) {
                            val cleanExt = safeAudioExtension(VoicePackPathHelper.extensionOf(name))
                            val dest = File(soundsDir, "pack_${stamp}_${counter++}.$cleanExt")
                            if (dest.canonicalPath.startsWith(soundsCanonical)) {
                                zip.getInputStream(entry).use { entryIn ->
                                    FileOutputStream(dest).use { fos -> entryIn.copyTo(fos) }
                                }
                                extractedAudio[name] = dest.absolutePath
                            }
                        } else if (name in expectedThumbs) {
                            val cleanExt = safeThumbExtension(VoicePackPathHelper.extensionOf(name))
                            val dest = File(thumbsDir, "pack_thumb_${stamp}_${counter++}.$cleanExt")
                            if (dest.canonicalPath.startsWith(thumbsCanonical)) {
                                zip.getInputStream(entry).use { entryIn ->
                                    FileOutputStream(dest).use { fos -> entryIn.copyTo(fos) }
                                }
                                extractedThumbs[name] = dest.absolutePath
                            }
                        }
                    }
                }
            }
            extractedAudio.isNotEmpty()
        } catch (_: Throwable) {
            false
        }
    }

    private fun isSafeArchiveEntryName(name: String): Boolean {
        if (name.isBlank() || name.startsWith("/") || name.startsWith("\\")) return false
        return !name.contains("..") && !name.contains('\u0000')
    }

    private fun safeAudioExtension(rawExt: String): String {
        val clean = rawExt.trim().lowercase()
        return if (clean in ALLOWED_AUDIO_EXTENSIONS) clean else "wav"
    }

    private fun safeThumbExtension(rawExt: String): String {
        val clean = rawExt.trim().lowercase()
        return if (clean in ALLOWED_THUMB_EXTENSIONS) clean else "jpg"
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

    private fun resolveDisplayName(uri: Uri): String? {
        val directPathName = resolveDirectFile(uri)?.name
        if (!directPathName.isNullOrBlank()) return directPathName

        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = cursor.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        }
        return uri.lastPathSegment
    }

    companion object {
        const val VOICE_PACK_EXTENSION = "jrsff"
        private val ALLOWED_AUDIO_EXTENSIONS = setOf("wav", "mp3", "ogg", "m4a", "aac", "mp4")
        private val ALLOWED_THUMB_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")

        fun isSupportedJrsffName(rawName: String?): Boolean {
            if (rawName.isNullOrBlank()) return false
            val cleaned = rawName.trim().substringBefore('?').substringBefore('#').lowercase()
            return cleaned.endsWith(".$VOICE_PACK_EXTENSION")
        }
    }
}
