package com.example.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "sound_cards")
data class SoundCardEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val filePath: String,
    val format: String = "WAV", // MP3, OGG, WAV
    val durationMs: Long = 0L,
    val isPinned: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)
