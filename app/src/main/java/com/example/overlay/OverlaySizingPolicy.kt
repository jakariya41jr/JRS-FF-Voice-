package com.example.overlay

import com.example.audio.AudioBackendType
import com.example.audio.InjectionMode
import kotlin.math.roundToInt

data class OverlayWindowDimensions(
    val panelWidthPx: Int,
    val panelHeightPx: Int,
    val minGridHeightPx: Int,
    val artHeightPx: Int,
    val edgeMarginPx: Int,
    val isCompactHeight: Boolean,
    val isLandscape: Boolean,
    val isUltraCompactLandscape: Boolean = false,
    val useSingleCompactControlRow: Boolean = false,
    val collapseMiniTtsByDefault: Boolean = false,
    val estimatedChromeHeightDp: Int = 240,
    val estimatedGridHeightPx: Int = 0
)

data class EngineBadgeState(
    val tag: String,
    val colorHex: String,
    val bgColorHex: String
)

/**
 * Pure-Kotlin responsive sizing and runtime engine badge mapping helper
 * (unit-testable on JVM across portrait, landscape, and low-DPI phone profiles).
 */
object OverlaySizingPolicy {

    fun calculateOverlayLayout(
        screenWidthPx: Int,
        screenHeightPx: Int,
        screenWidthDp: Int,
        screenHeightDp: Int,
        density: Float,
        isLandscape: Boolean
    ): OverlayWindowDimensions {
        val safeDensity = density.coerceAtLeast(0.75f)
        val safeWidthPx = screenWidthPx.coerceAtLeast((240f * safeDensity).roundToInt())
        val safeHeightPx = screenHeightPx.coerceAtLeast((240f * safeDensity).roundToInt())
        val safeWidthDp = screenWidthDp.coerceAtLeast(240)
        val safeHeightDp = screenHeightDp.coerceAtLeast(240)

        val isUltraCompactLandscape = isLandscape || safeHeightDp <= 420
        val isCompactHeight = isUltraCompactLandscape || safeHeightDp < 620
        val edgeMarginPx = when {
            isUltraCompactLandscape -> (4f * safeDensity).roundToInt()
            isCompactHeight || safeWidthDp <= 340 -> (6f * safeDensity).roundToInt()
            else -> (10f * safeDensity).roundToInt()
        }

        val widthFraction = when {
            isUltraCompactLandscape -> 0.62f
            safeWidthDp <= 340 -> 0.94f
            safeWidthDp <= 380 -> 0.92f
            else -> 0.88f
        }
        val maxWidthDp = if (isUltraCompactLandscape) 440f else 336f
        val minWidthDp = when {
            isUltraCompactLandscape -> 290f
            safeWidthDp <= 320 -> 256f
            else -> 276f
        }
        val rawWidthPx = (safeWidthPx * widthFraction).roundToInt()
        val maxAllowedWidthPx = (safeWidthPx - edgeMarginPx * 2).coerceAtLeast((200f * safeDensity).roundToInt())
        val panelWidthPx = rawWidthPx
            .coerceIn((minWidthDp * safeDensity).roundToInt(), (maxWidthDp * safeDensity).roundToInt())
            .coerceAtMost(maxAllowedWidthPx)

        val heightFraction = when {
            isUltraCompactLandscape -> 0.88f
            safeHeightDp < 580 -> 0.82f
            safeHeightDp < 700 -> 0.76f
            else -> 0.68f
        }
        val maxHeightDp = when {
            isUltraCompactLandscape -> (safeHeightDp * 0.90f)
            safeHeightDp < 620 -> safeHeightDp * 0.84f
            else -> 540f
        }
        val minHeightDp = if (isUltraCompactLandscape) 240f else 280f
        val maxAllowedHeightPx = (safeHeightPx - edgeMarginPx * 2).coerceAtLeast((180f * safeDensity).roundToInt())
        val panelHeightPx = (safeHeightPx * heightFraction)
            .roundToInt()
            .coerceIn((minHeightDp * safeDensity).roundToInt(), (maxHeightDp * safeDensity).roundToInt())
            .coerceAtMost(maxAllowedHeightPx)

        // Merged single control row + collapsed Instant Voice bar leaves ~170-185dp for the grid on 360dp landscape.
        val estimatedChromeHeightDp = when {
            isUltraCompactLandscape -> 138
            safeHeightDp < 620 -> 228
            else -> 252
        }
        val estimatedGridHeightPx = (panelHeightPx - (estimatedChromeHeightDp * safeDensity).roundToInt())
            .coerceAtLeast(0)

        val minGridHeightPx = when {
            isUltraCompactLandscape -> (128f * safeDensity).roundToInt()
                .coerceAtMost(estimatedGridHeightPx.coerceAtLeast((96f * safeDensity).roundToInt()))
            safeHeightDp < 600 -> (96f * safeDensity).roundToInt()
            else -> (132f * safeDensity).roundToInt()
        }

        val artHeightPx = when {
            isUltraCompactLandscape -> (32f * safeDensity).roundToInt()
            safeWidthDp <= 340 || safeHeightDp < 600 -> (36f * safeDensity).roundToInt()
            safeWidthDp <= 380 -> (40f * safeDensity).roundToInt()
            else -> (46f * safeDensity).roundToInt()
        }

        return OverlayWindowDimensions(
            panelWidthPx = panelWidthPx,
            panelHeightPx = panelHeightPx,
            minGridHeightPx = minGridHeightPx,
            artHeightPx = artHeightPx,
            edgeMarginPx = edgeMarginPx,
            isCompactHeight = isCompactHeight,
            isLandscape = isLandscape,
            isUltraCompactLandscape = isUltraCompactLandscape,
            useSingleCompactControlRow = isUltraCompactLandscape,
            collapseMiniTtsByDefault = isUltraCompactLandscape,
            estimatedChromeHeightDp = estimatedChromeHeightDp,
            estimatedGridHeightPx = estimatedGridHeightPx
        )
    }

    fun clampWindowPosition(
        x: Int,
        y: Int,
        viewWidth: Int,
        viewHeight: Int,
        screenWidthPx: Int,
        screenHeightPx: Int,
        edgeMarginPx: Int
    ): Pair<Int, Int> {
        val maxX = (screenWidthPx - viewWidth - edgeMarginPx).coerceAtLeast(edgeMarginPx)
        val maxY = (screenHeightPx - viewHeight - edgeMarginPx).coerceAtLeast(edgeMarginPx)
        return x.coerceIn(edgeMarginPx, maxX) to y.coerceIn(edgeMarginPx, maxY)
    }

    /**
     * Maps the actual runtime backend and injection mode to the exact status tag shown
     * in the floating overlay header so stale or mismatched labels are impossible.
     */
    fun resolveEngineBadge(
        activeBackendType: AudioBackendType,
        injectionMode: InjectionMode
    ): EngineBadgeState {
        return when {
            activeBackendType == AudioBackendType.ROOT &&
                (injectionMode == InjectionMode.ACTIVE_AUDIOPOLICY || injectionMode == InjectionMode.ACTIVE_ALSA_LOOPBACK) ->
                EngineBadgeState(
                    tag = "RootAudioPolicy",
                    colorHex = "#34D399",
                    bgColorHex = "#1A10B981"
                )
            activeBackendType == AudioBackendType.SHIZUKU &&
                injectionMode == InjectionMode.ACTIVE_AUDIOPOLICY ->
                EngineBadgeState(
                    tag = "ShizukuAudioPolicy",
                    colorHex = "#C084FC",
                    bgColorHex = "#248B5CF6"
                )
            else ->
                EngineBadgeState(
                    tag = "SpeakerFallback",
                    colorHex = "#FBBF24",
                    bgColorHex = "#24F59E0B"
                )
        }
    }
}
