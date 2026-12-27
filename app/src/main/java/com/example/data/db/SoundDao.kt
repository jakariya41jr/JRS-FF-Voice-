package com.example.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SoundDao {
    @Query("SELECT * FROM sound_cards ORDER BY isPinned DESC, createdAt DESC")
    fun observeAllCards(): Flow<List<SoundCardEntity>>

    @Query("SELECT * FROM sound_cards ORDER BY isPinned DESC, createdAt DESC")
    suspend fun getAllCardsOnce(): List<SoundCardEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCard(card: SoundCardEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCards(cards: List<SoundCardEntity>): List<Long>

    @Query("UPDATE sound_cards SET title = :newTitle WHERE id = :id")
    suspend fun renameCard(id: Long, newTitle: String)

    @Query("UPDATE sound_cards SET isPinned = :pinned WHERE id = :id")
    suspend fun setPinned(id: Long, pinned: Boolean)

    @Query("UPDATE sound_cards SET thumbnailPath = :thumbnailPath WHERE id = :id")
    suspend fun updateThumbnail(id: Long, thumbnailPath: String?)

    @Query(
        "UPDATE sound_cards SET title = :title, filePath = :filePath, format = :format, " +
            "durationMs = :durationMs, thumbnailPath = :thumbnailPath, normalizedGainDb = :gainDb " +
            "WHERE id = :id"
    )
    suspend fun updateCardMediaPreservingPin(
        id: Long,
        title: String,
        filePath: String,
        format: String,
        durationMs: Long,
        thumbnailPath: String?,
        gainDb: Float
    )

    @Query("DELETE FROM sound_cards WHERE id = :id")
    suspend fun deleteCardById(id: Long)
}
