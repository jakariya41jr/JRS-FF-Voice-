package com.example.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SoundFolderDao {
    @Query("SELECT * FROM sound_folders ORDER BY createdAt ASC, id ASC")
    fun observeAllFolders(): Flow<List<SoundFolderEntity>>

    @Query("SELECT * FROM sound_folders ORDER BY createdAt ASC, id ASC")
    suspend fun getAllFoldersOnce(): List<SoundFolderEntity>

    @Query("SELECT * FROM sound_card_folder_cross_ref")
    fun observeAllCrossRefs(): Flow<List<SoundCardFolderCrossRef>>

    @Query("SELECT * FROM sound_card_folder_cross_ref")
    suspend fun getAllCrossRefsOnce(): List<SoundCardFolderCrossRef>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFolder(folder: SoundFolderEntity): Long

    @Query("UPDATE sound_folders SET name = :newName WHERE id = :id")
    suspend fun renameFolder(id: Long, newName: String)

    @Query("DELETE FROM sound_folders WHERE id = :id")
    suspend fun deleteFolderById(id: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCrossRef(ref: SoundCardFolderCrossRef)

    @Query("DELETE FROM sound_card_folder_cross_ref WHERE cardId = :cardId AND folderId = :folderId")
    suspend fun deleteCrossRef(cardId: Long, folderId: Long)
}
