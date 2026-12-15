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
    suspend fun insertCards(cards: List<SoundCardEntity>)

    @Query("UPDATE sound_cards SET title = :newTitle WHERE id = :id")
    suspend fun renameCard(id: Long, newTitle: String)

    @Query("UPDATE sound_cards SET isPinned = :pinned WHERE id = :id")
    suspend fun setPinned(id: Long, pinned: Boolean)

    @Query("UPDATE sound_cards SET thumbnailPath = :thumbnailPath WHERE id = :id")
    suspend fun updateThumbnail(id: Long, thumbnailPath: String?)

    @Query("DELETE FROM sound_cards WHERE id = :id")
    suspend fun deleteCardById(id: Long)
}
