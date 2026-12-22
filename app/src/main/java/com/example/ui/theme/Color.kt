package com.example.ui.theme

import androidx.compose.ui.graphics.Color

// High-Contrast Dark Surfaces (OFF / Blocked / Idle)
val DeepBg = Color(0xFF11151B)
val MutedSurface = Color(0xFF1E242B)
val MutedCard = Color(0xFF262B33)
val MutedBorder = Color(0xFF333B46)
val MutedText = Color(0xFF9AA4B2)

// High-Contrast Light Text
val HighContrastText = Color(0xFFF8FAFC)

// ON / Live Voice State ("My Voice" ON)
val CyanVoice = Color(0xFF00E5FF)
val EmeraldActive = Color(0xFF10B981)

// Playing / Injecting State (Active Sound Clip)
val VioletPlaying = Color(0xFF8B5CF6)
val AmberHighlight = Color(0xFFF59E0B)

// Stop / Alert State
val SoftRedStop = Color(0xFFEF4444)

// Neon Cyberpunk AI Voice & Glassmorphism Accents
val NeonRoseJannat = Color(0xFFFF4D9D)
val GlassSurface = Color(0xCC181E27)
val GlassBorder = Color(0x4D00E5FF)

// Muted Dark-Mode Accents for Sound Cards & Custom Folders
val MutedAccentPalette: List<Color> = listOf(
    Color(0xFF38BDF8), // Sky Teal
    Color(0xFF818CF8), // Soft Indigo
    Color(0xFF34D399), // Muted Emerald
    Color(0xFFFBBF24), // Warm Amber
    Color(0xFFFB7185), // Soft Coral
    Color(0xFF2DD4BF)  // Cool Mint
)

fun folderAccentColor(colorIndex: Int): Color {
    val safe = ((colorIndex % MutedAccentPalette.size) + MutedAccentPalette.size) % MutedAccentPalette.size
    return MutedAccentPalette[safe]
}

fun formatCardAccentColor(format: String, cardId: Long): Color {
    return when (format.trim().uppercase()) {
        "WAV" -> MutedAccentPalette[5]
        "MP3" -> MutedAccentPalette[1]
        "M4A", "AAC" -> MutedAccentPalette[3]
        "OGG", "OPUS" -> MutedAccentPalette[2]
        "MP4", "MKV", "VIDEO" -> MutedAccentPalette[4]
        else -> {
            val idx = ((cardId % MutedAccentPalette.size).toInt() + MutedAccentPalette.size) % MutedAccentPalette.size
            MutedAccentPalette[idx]
        }
    }
}
