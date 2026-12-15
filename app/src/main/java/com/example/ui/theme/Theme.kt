package com.example.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val JrsDarkColorScheme = darkColorScheme(
    primary = CyanVoice,
    onPrimary = Color(0xFF061318),
    primaryContainer = Color(0xFF0B3A42),
    onPrimaryContainer = CyanVoice,
    secondary = VioletPlaying,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFF2D204B),
    onSecondaryContainer = Color(0xFFEDE9FE),
    tertiary = EmeraldActive,
    onTertiary = Color(0xFF051A12),
    error = SoftRedStop,
    onError = Color.White,
    background = DeepBg,
    onBackground = HighContrastText,
    surface = MutedSurface,
    onSurface = HighContrastText,
    surfaceVariant = MutedCard,
    onSurfaceVariant = MutedText,
    surfaceContainerHigh = MutedCard,
    outline = MutedBorder
)

@Composable
fun JrsFfVoiceTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = JrsDarkColorScheme,
        typography = JrsTypography,
        content = content
    )
}
