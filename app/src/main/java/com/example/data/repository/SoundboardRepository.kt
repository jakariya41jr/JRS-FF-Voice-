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

    suspend fun importMultipleAudioUris(uris: List<Uri>): Int {
        var addedCount = 0
        uris.forEach { uri ->
            val imported = mediaImporter.importAudioUri(uri)
            if (imported != null) {
                soundDao.insertCard(
                    SoundCardEntity(
                        title = imported.title,
                        filePath = imported.filePath,
                        format = imported.format,
                        durationMs = imported.durationMs,
                        normalizedGainDb = imported.normalizedGainDb,
                        isPinned = false
                    )
                )
                addedCount++
            }
        }
        return addedCount
    }

    suspend fun importAudioFromVideoUri(uri: Uri): Boolean {
        val imported = mediaImporter.extractAudioFromVideoUri(uri) ?: return false
        soundDao.insertCard(
            SoundCardEntity(
                title = imported.title,
                filePath = imported.filePath,
                format = imported.format,
                durationMs = imported.durationMs,
                normalizedGainDb = imported.normalizedGainDb,
                isPinned = false
            )
        )
        return true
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
        return voicePackManager.exportPack(targetUri, allCards)
    }

    suspend fun inspectVoicePack(sourceUri: Uri): PackInspectResult {
        return voicePackManager.inspectPack(sourceUri)
    }

    suspend fun mergeVoicePack(parsed: ParsedVoicePack): Int {
        val entities = voicePackManager.importParsedPack(parsed)
        if (entities.isEmpty()) return 0
        // Insert new rows without clearing existing library items
        soundDao.insertCards(entities)
        return entities.size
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
