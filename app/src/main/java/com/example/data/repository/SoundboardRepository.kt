package com.example.data.repository

import android.content.Context
import android.net.Uri
import com.example.audio.MediaImporter
import com.example.audio.SoundEngine
import com.example.audio.WavSynth
import com.example.backup.PackInspectResult
import com.example.backup.ParsedVoicePack
import com.example.backup.VoicePackManager
import com.example.data.db.AppDatabase
import com.example.data.db.SoundCardEntity
import com.example.data.db.SoundCardFolderCrossRef
import com.example.data.db.SoundFolderEntity
import com.example.data.prefs.AppPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.IdentityHashMap

data class BatchImportResult(
    val addedCount: Int,
    val failedCount: Int,
    val totalCount: Int
)

class SoundboardRepository(
    private val context: Context,
    db: AppDatabase,
    private val prefs: AppPreferences,
    private val soundEngine: SoundEngine
) {
    private val soundDao = db.soundDao()
    private val folderDao = db.folderDao()
    private val mediaImporter = MediaImporter(context)
    private val voicePackManager = VoicePackManager(context, mediaImporter)

    private val soundsDir: File
        get() = File(context.filesDir, "sounds").apply { mkdirs() }

    val cards: Flow<List<SoundCardEntity>> = soundDao.observeAllCards()
    val folders: Flow<List<SoundFolderEntity>> = folderDao.observeAllFolders()
    val folderCrossRefs: Flow<List<SoundCardFolderCrossRef>> = folderDao.observeAllCrossRefs()

    suspend fun ensureStarterClipsSeeded() = withContext(Dispatchers.IO) {
        if (!prefs.hasSeededStarter && soundDao.getAllCardsOnce().isEmpty()) {
            val rushFile = File(soundsDir, "ff_rush_signal.wav")
            val dropFile = File(soundsDir, "ff_booyah_drop.wav")
            val alertFile = File(soundsDir, "ff_enemy_ping.wav")

            val rushDur = WavSynth.writeChimePad(rushFile)
            val dropDur = WavSynth.writeBassHitPad(dropFile)
            val alertDur = WavSynth.writePingPad(alertFile)

            soundDao.insertCards(
                listOf(
                    SoundCardEntity(
                        title = "Rush Signal",
                        filePath = rushFile.absolutePath,
                        format = "WAV",
                        durationMs = rushDur,
                        normalizedGainDb = mediaImporter.measureNormalizedGainDb(rushFile),
                        isPinned = true
                    ),
                    SoundCardEntity(
                        title = "Booyah Drop",
                        filePath = dropFile.absolutePath,
                        format = "WAV",
                        durationMs = dropDur,
                        normalizedGainDb = mediaImporter.measureNormalizedGainDb(dropFile),
                        isPinned = true
                    ),
                    SoundCardEntity(
                        title = "Enemy Ping",
                        filePath = alertFile.absolutePath,
                        format = "WAV",
                        durationMs = alertDur,
                        normalizedGainDb = mediaImporter.measureNormalizedGainDb(alertFile),
                        isPinned = true
                    )
                )
            )
            prefs.hasSeededStarter = true
        }
    }

    suspend fun importMultipleAudioUris(
        uris: List<Uri>,
        onProgress: (current: Int, total: Int) -> Unit = { _, _ -> }
    ): BatchImportResult = withContext(Dispatchers.IO) {
        val uniqueUris = uris.distinct()
        if (uniqueUris.isEmpty()) return@withContext BatchImportResult(0, 0, 0)

        val preparedCards = ArrayList<SoundCardEntity>(uniqueUris.size)
        val baseTime = System.currentTimeMillis()
        var failedCount = 0

        uniqueUris.forEachIndexed { index, uri ->
            onProgress(index + 1, uniqueUris.size)
            val imported = runCatching { mediaImporter.importAudioUri(uri) }.getOrNull()
            if (imported != null) {
                preparedCards.add(
                    SoundCardEntity(
                        title = imported.title,
                        filePath = imported.filePath,
                        format = imported.format,
                        durationMs = imported.durationMs,
                        thumbnailPath = imported.thumbnailPath,
                        normalizedGainDb = imported.normalizedGainDb,
                        isPinned = false,
                        createdAt = baseTime + index
                    )
                )
            } else {
                failedCount++
            }
        }

        if (preparedCards.isNotEmpty()) {
            soundDao.insertCards(preparedCards)
        }
        BatchImportResult(
            addedCount = preparedCards.size,
            failedCount = failedCount,
            totalCount = uniqueUris.size
        )
    }

    suspend fun importMultipleVideoUris(
        uris: List<Uri>,
        onProgress: (current: Int, total: Int) -> Unit = { _, _ -> }
    ): BatchImportResult = withContext(Dispatchers.IO) {
        val uniqueUris = uris.distinct()
        if (uniqueUris.isEmpty()) return@withContext BatchImportResult(0, 0, 0)

        val preparedCards = ArrayList<SoundCardEntity>(uniqueUris.size)
        val baseTime = System.currentTimeMillis()
        var failedCount = 0

        uniqueUris.forEachIndexed { index, uri ->
            onProgress(index + 1, uniqueUris.size)
            val imported = runCatching { mediaImporter.extractAudioFromVideoUri(uri) }.getOrNull()
            if (imported != null) {
                preparedCards.add(
                    SoundCardEntity(
                        title = imported.title,
                        filePath = imported.filePath,
                        format = imported.format,
                        durationMs = imported.durationMs,
                        thumbnailPath = imported.thumbnailPath,
                        normalizedGainDb = imported.normalizedGainDb,
                        isPinned = false,
                        createdAt = baseTime + index
                    )
                )
            } else {
                failedCount++
            }
        }

        if (preparedCards.isNotEmpty()) {
            soundDao.insertCards(preparedCards)
        }
        BatchImportResult(
            addedCount = preparedCards.size,
            failedCount = failedCount,
            totalCount = uniqueUris.size
        )
    }

    suspend fun importAudioFromVideoUri(uri: Uri): Boolean {
        return importMultipleVideoUris(listOf(uri)).addedCount > 0
    }

    suspend fun setCardThumbnail(card: SoundCardEntity, imageUri: Uri?): Boolean {
        val newPath = if (imageUri != null) {
            mediaImporter.importThumbnailUri(imageUri) ?: return false
        } else {
            null
        }
        if (!card.thumbnailPath.isNullOrBlank()) {
            try {
                File(card.thumbnailPath).delete()
            } catch (_: Throwable) {
            }
        }
        soundDao.updateThumbnail(card.id, newPath)
        return true
    }

    suspend fun togglePinned(card: SoundCardEntity) {
        soundDao.setPinned(card.id, !card.isPinned)
    }

    suspend fun renameCard(cardId: Long, newTitle: String) {
        val clean = newTitle.trim()
        if (clean.isNotEmpty()) {
            soundDao.renameCard(cardId, clean)
        }
    }

    suspend fun deleteCard(card: SoundCardEntity) = withContext(Dispatchers.IO) {
        if (soundEngine.playingCardId.value == card.id) {
            soundEngine.stopPlaybackOnly()
        }
        try {
            File(card.filePath).delete()
        } catch (_: Throwable) {
        }
        if (!card.thumbnailPath.isNullOrBlank()) {
            try {
                File(card.thumbnailPath).delete()
            } catch (_: Throwable) {
            }
        }
        soundDao.deleteCardById(card.id)
    }

    suspend fun exportVoicePack(targetUri: Uri): Int {
        val allCards = soundDao.getAllCardsOnce()
        val allFolders = folderDao.getAllFoldersOnce()
        val allRefs = folderDao.getAllCrossRefsOnce()
        return voicePackManager.exportPack(
            targetUri = targetUri,
            cards = allCards,
            folders = allFolders,
            crossRefs = allRefs,
            storedTabOrder = prefs.filterTabOrder.value
        )
    }

    suspend fun inspectVoicePack(sourceUri: Uri): PackInspectResult {
        val existingCards = soundDao.getAllCardsOnce()
        return voicePackManager.inspectPack(sourceUri, existingCards)
    }

    private val importMutex = kotlinx.coroutines.sync.Mutex()

    suspend fun mergeVoicePack(
        parsed: ParsedVoicePack,
        duplicateMode: com.example.backup.DuplicateImportMode =
            com.example.backup.DuplicateImportMode.SKIP_DUPLICATES
    ): com.example.backup.PackImportSummary = withContext(Dispatchers.IO) {
        if (!importMutex.tryLock()) {
            return@withContext com.example.backup.PackImportSummary(0, 0, 0, 0, 0, 0)
        }
        try {
            val existingCards = soundDao.getAllCardsOnce()
            val existingCardById = existingCards.associateBy { it.id }

            // Re-index existing library strictly at commit time for race-free dedup
            val existingBySha = HashMap<String, Long>(existingCards.size)
            val existingByFallback = HashMap<String, Long>(existingCards.size)
            existingCards.forEach { card ->
                val f = File(card.filePath)
                val size = if (f.exists()) f.length() else 0L
                com.example.backup.VoicePackManifestHelper.computeSha256(f)?.let { sha ->
                    existingBySha.putIfAbsent(sha.lowercase(), card.id)
                }
                val fb = com.example.backup.VoicePackManifestHelper.fallbackFingerprint(
                    title = card.title,
                    durationMs = card.durationMs,
                    byteSize = size
                )
                existingByFallback.putIfAbsent(fb, card.id)
            }

            // Step 1: Ensure all folders declared in pack manifest (or referenced by items) exist in Room v4
            val existingFolders = folderDao.getAllFoldersOnce()
            val folderIdByNormName = HashMap<String, Long>(existingFolders.size)
            existingFolders.forEach { folder ->
                folderIdByNormName[com.example.backup.VoicePackManifestHelper.normalizeFolderName(folder.name)] =
                    folder.id
            }
            var foldersCreated = 0
            suspend fun ensureFolder(spec: com.example.backup.PackFolderSpec): Long {
                val norm = com.example.backup.VoicePackManifestHelper.normalizeFolderName(spec.name)
                if (norm.isEmpty()) return -1L
                folderIdByNormName[norm]?.let { return it }
                val newId = folderDao.insertFolder(
                    SoundFolderEntity(
                        name = spec.name.trim().take(28),
                        colorIndex = spec.colorIndex.coerceIn(0, 5)
                    )
                )
                if (newId > 0L) {
                    folderIdByNormName[norm] = newId
                    foldersCreated++
                }
                return newId
            }
            parsed.folders.forEach { ensureFolder(it) }

            val existingRefs = folderDao.getAllCrossRefsOnce()
                .mapTo(HashSet()) { it.cardId to it.folderId }
            var folderLinksRestored = 0
            suspend fun attachFolders(cardId: Long, item: com.example.backup.ParsedPackItem) {
                if (cardId <= 0L) return
                val specs = com.example.backup.VoicePackManifestHelper.resolveItemFolders(
                    itemFolderKeys = item.folderKeys,
                    itemFolderNames = item.folderNames,
                    packFolders = parsed.folders
                )
                for (spec in specs) {
                    val fId = ensureFolder(spec)
                    if (fId > 0L && existingRefs.add(cardId to fId)) {
                        folderDao.insertCrossRef(SoundCardFolderCrossRef(cardId = cardId, folderId = fId))
                        folderLinksRestored++
                    }
                }
            }

            // Step 2: Classify items according to duplicateMode (also guards intra-pack duplicates)
            val itemsToExtract = mutableListOf<com.example.backup.ParsedPackItem>()
            var skippedDuplicates = 0
            val skippedTargets = mutableListOf<Pair<Long, com.example.backup.ParsedPackItem>>()
            val replaceTargetByItem = IdentityHashMap<com.example.backup.ParsedPackItem, Long>()
            val seenNewKeys = HashSet<String>()

            for (item in parsed.items) {
                val matchedId = item.matchedExistingCardId
                    ?: com.example.backup.VoicePackManifestHelper.findMatchingCardId(
                        audioSha256 = item.audioSha256,
                        title = item.title,
                        durationMs = item.durationMs,
                        byteSize = item.byteSize,
                        existingBySha = existingBySha,
                        existingByFallback = existingByFallback
                    )

                if (matchedId != null) {
                    when (duplicateMode) {
                        com.example.backup.DuplicateImportMode.SKIP_DUPLICATES -> {
                            skippedDuplicates++
                            skippedTargets.add(matchedId to item)
                        }
                        com.example.backup.DuplicateImportMode.REPLACE_EXISTING -> {
                            replaceTargetByItem[item] = matchedId
                            itemsToExtract.add(item)
                        }
                        com.example.backup.DuplicateImportMode.KEEP_BOTH -> {
                            itemsToExtract.add(item)
                        }
                    }
                } else {
                    val intraKey = item.audioSha256?.takeIf { it.isNotBlank() }?.lowercase()
                        ?: com.example.backup.VoicePackManifestHelper.fallbackFingerprint(
                            item.title, item.durationMs, item.byteSize, item.audioEntryName
                        )
                    if (duplicateMode == com.example.backup.DuplicateImportMode.SKIP_DUPLICATES &&
                        !seenNewKeys.add(intraKey)
                    ) {
                        skippedDuplicates++
                    } else {
                        itemsToExtract.add(item)
                    }
                }
            }

            // Restore folder links for skipped duplicates without altering their Pin or audio!
            skippedTargets.forEach { (cardId, item) ->
                attachFolders(cardId, item)
            }

            // Step 3: Extract & insert/replace required clips
            var addedCount = 0
            var replacedCount = 0
            var failedCount = 0
            if (itemsToExtract.isNotEmpty()) {
                val extracted = voicePackManager.extractItemsForImport(parsed, itemsToExtract)
                failedCount = (itemsToExtract.size - extracted.size).coerceAtLeast(0)
                for (prepared in extracted) {
                    val replaceId = replaceTargetByItem[prepared.item]
                    if (replaceId != null && existingCardById.containsKey(replaceId)) {
                        val oldCard = existingCardById[replaceId]!!
                        soundDao.updateCardMediaPreservingPin(
                            id = replaceId,
                            title = prepared.card.title,
                            filePath = prepared.card.filePath,
                            format = prepared.card.format,
                            durationMs = prepared.card.durationMs,
                            thumbnailPath = prepared.card.thumbnailPath ?: oldCard.thumbnailPath,
                            gainDb = prepared.card.normalizedGainDb
                        )
                        if (oldCard.filePath != prepared.card.filePath) {
                            runCatching { File(oldCard.filePath).delete() }
                        }
                        if (prepared.card.thumbnailPath != null &&
                            !oldCard.thumbnailPath.isNullOrBlank() &&
                            oldCard.thumbnailPath != prepared.card.thumbnailPath
                        ) {
                            runCatching { File(oldCard.thumbnailPath).delete() }
                        }
                        attachFolders(replaceId, prepared.item)
                        replacedCount++
                    } else {
                        val insertedId = soundDao.insertCard(prepared.card)
                        attachFolders(insertedId, prepared.item)
                        addedCount++
                    }
                }
            }

            com.example.backup.PackImportSummary(
                addedCount = addedCount,
                replacedCount = replacedCount,
                skippedDuplicateCount = skippedDuplicates,
                foldersCreatedCount = foldersCreated,
                folderLinksRestoredCount = folderLinksRestored,
                failedCount = failedCount
            )
        } finally {
            voicePackManager.cleanupCachedPack(parsed)
            importMutex.unlock()
        }
    }

    fun cleanupPendingPack(parsed: ParsedVoicePack?) {
        voicePackManager.cleanupCachedPack(parsed)
    }

    suspend fun createFolder(name: String, colorIndex: Int = 0): Long {
        val clean = name.trim().take(28)
        if (clean.isEmpty()) return -1L
        return folderDao.insertFolder(
            SoundFolderEntity(
                name = clean,
                colorIndex = colorIndex.coerceIn(0, 5)
            )
        )
    }

    suspend fun renameFolder(folderId: Long, newName: String) {
        val clean = newName.trim().take(28)
        if (clean.isNotEmpty()) {
            folderDao.renameFolder(folderId, clean)
        }
    }

    suspend fun deleteFolder(folderId: Long) {
        folderDao.deleteFolderById(folderId)
    }

    suspend fun setCardInFolder(cardId: Long, folderId: Long, included: Boolean) {
        if (included) {
            folderDao.insertCrossRef(SoundCardFolderCrossRef(cardId = cardId, folderId = folderId))
        } else {
            folderDao.deleteCrossRef(cardId = cardId, folderId = folderId)
        }
    }
}
