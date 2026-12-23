package com.example.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

/**
 * Maximum font scale allowed inside compact controls (chips, action buttons, header pills)
 * so extreme system font scales do not force vertical wrapping or clip labels on 320dp–360dp screens.
 */
const val MAX_COMPACT_CONTROL_FONT_SCALE = 1.15f

fun clampCompactFontScale(
    currentFontScale: Float,
    maxScale: Float = MAX_COMPACT_CONTROL_FONT_SCALE
): Float {
    val safeMax = maxScale.coerceAtLeast(1.0f)
    if (!currentFontScale.isFinite() || currentFontScale <= 0f) return 1.0f
    return currentFontScale.coerceIn(0.85f, safeMax)
}

@Composable
fun ClampedFontScale(
    maxFontScale: Float = MAX_COMPACT_CONTROL_FONT_SCALE,
    content: @Composable () -> Unit
) {
    val currentDensity = LocalDensity.current
    val clampedScale = clampCompactFontScale(currentDensity.fontScale, maxFontScale)
    if (clampedScale == currentDensity.fontScale) {
        content()
    } else {
        CompositionLocalProvider(
            LocalDensity provides Density(
                density = currentDensity.density,
                fontScale = clampedScale
            ),
            content = content
        )
    }
}
