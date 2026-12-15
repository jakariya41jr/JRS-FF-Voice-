package com.example.data.repository

import android.content.Context
import android.net.Uri
import com.example.audio.MediaImporter
import com.example.audio.SoundEngine
import com.example.audio.WavSynth
import com.example.data.db.AppDatabase
import com.example.data.db.SoundCardEntity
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
    private val mediaImporter = MediaImporter(context)

    private val soundsDir: File
        get() = File(context.filesDir, "sounds").apply { mkdirs() }

    val cards: Flow<List<SoundCardEntity>> = soundDao.observeAllCards()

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
                        isPinned = true
                    ),
                    SoundCardEntity(
                        title = "Booyah Drop",
                        filePath = dropFile.absolutePath,
                        format = "WAV",
                        durationMs = dropDur,
                        isPinned = true
                    ),
                    SoundCardEntity(
                        title = "Enemy Ping",
                        filePath = alertFile.absolutePath,
                        format = "WAV",
                        durationMs = alertDur,
                        isPinned = true
                    )
                )
            )
            prefs.hasSeededStarter = true
        }
    }

    suspend fun importAudioUri(uri: Uri): Boolean {
        val imported = mediaImporter.importAudioUri(uri) ?: return false
        soundDao.insertCard(
            SoundCardEntity(
                title = imported.title,
                filePath = imported.filePath,
                format = imported.format,
                durationMs = imported.durationMs,
                isPinned = false
            )
        )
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
        soundDao.deleteCardById(card.id)
    }
}
