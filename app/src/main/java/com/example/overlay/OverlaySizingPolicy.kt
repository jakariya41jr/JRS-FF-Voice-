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
    val estimatedGridHeightPx: Int = 0,
    val gridColumns: Int = OverlaySizingPolicy.GRID_COLUMNS,
    val panelPaddingDp: Int = 6,
    val columnGapDp: Int = 4,
    val rowGapDp: Int = 4,
    val cardWidthPx: Int = 0,
    val cardTitleHeightDp: Int = 31,
    val cardTotalHeightPx: Int = 0,
    val visibleRowsCapacity: Int = OverlaySizingPolicy.MIN_VISIBLE_ROWS_LOW_DPI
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

    const val GRID_COLUMNS = 3
    const val MIN_VISIBLE_ROWS_LOW_DPI = 3

    fun resolveClippedCardWidth(
        innerWidthPx: Int,
        columnGapPx: Int,
        columns: Int = GRID_COLUMNS
    ): Int {
        val safeCols = columns.coerceAtLeast(GRID_COLUMNS)
        val totalGaps = columnGapPx.coerceAtLeast(0) * (safeCols - 1)
        return ((innerWidthPx - totalGaps).coerceAtLeast(safeCols * 36) / safeCols)
    }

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

        val isUltraCompactLandscape = isLandscape && safeHeightDp <= 480 || safeHeightDp <= 420
        val isLargeLandscape = isLandscape && safeHeightDp > 480
        val isCompactHeight = isUltraCompactLandscape || safeHeightDp < 620
        val edgeMarginPx = when {
            isUltraCompactLandscape -> (4f * safeDensity).roundToInt()
            isCompactHeight || safeWidthDp <= 340 -> (6f * safeDensity).roundToInt()
            else -> (10f * safeDensity).roundToInt()
        }

        // Keep phone landscape overlay compact (matches red-box boundary, never sprawls across HUD).
        val widthFraction = when {
            isLargeLandscape -> 0.44f
            isUltraCompactLandscape -> 0.48f
            safeWidthDp <= 340 -> 0.94f
            safeWidthDp <= 380 -> 0.92f
            else -> 0.88f
        }
        val maxWidthDp = when {
            isLargeLandscape -> 440f
            isUltraCompactLandscape -> 368f
            else -> 348f
        }
        val minWidthDp = when {
            isUltraCompactLandscape -> 292f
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
            isLargeLandscape -> 0.78f
            safeHeightDp < 580 -> 0.86f
            safeHeightDp < 700 -> 0.82f
            else -> 0.72f
        }
        val maxHeightDp = when {
            isUltraCompactLandscape -> safeHeightDp * 0.90f
            isLargeLandscape -> (safeHeightDp * 0.80f).coerceAtMost(680f)
            safeHeightDp < 620 -> safeHeightDp * 0.90f
            else -> (safeHeightDp * 0.78f).coerceAtMost(760f)
        }
        val minHeightDp = if (isUltraCompactLandscape) 240f else 280f
        val maxAllowedHeightPx = (safeHeightPx - edgeMarginPx * 2).coerceAtLeast((180f * safeDensity).roundToInt())
        val panelHeightPx = (safeHeightPx * heightFraction)
            .roundToInt()
            .coerceIn((minHeightDp * safeDensity).roundToInt(), (maxHeightDp * safeDensity).roundToInt())
            .coerceAtMost(maxAllowedHeightPx)

        val panelPaddingDp = when {
            isUltraCompactLandscape -> 4
            safeWidthDp <= 340 -> 6
            else -> 8
        }
        val columnGapDp = when {
            isUltraCompactLandscape -> 4
            safeWidthDp <= 340 -> 4
            else -> 6
        }
        val rowGapDp = when {
            isUltraCompactLandscape -> 3
            safeHeightDp < 620 -> 4
            else -> 6
        }
        val cardTitleHeightDp = when {
            isUltraCompactLandscape -> 29
            safeWidthDp <= 340 -> 30
            else -> 33
        }

        // Merged control row + collapsed Instant Voice bar leaves >=200dp for the 3x3 grid on 360dp landscape.
        val estimatedChromeHeightDp = when {
            isUltraCompactLandscape -> 109
            safeHeightDp < 620 -> 212
            else -> 240
        }
        val estimatedGridHeightPx = (panelHeightPx - (estimatedChromeHeightDp * safeDensity).roundToInt())
            .coerceAtLeast(0)
        val availableGridHeightDp = estimatedGridHeightPx / safeDensity

        // Adaptively size card art so >= 3 full rows fit cleanly on low DPI, while expanding on higher DPI/larger screens.
        val minArtDp = if (isUltraCompactLandscape) 28 else 32
        val maxArtDp = when {
            isUltraCompactLandscape -> 42
            isLargeLandscape -> 50
            safeHeightDp >= 820 -> 50
            else -> 48
        }
        val perRowBudgetDp = (availableGridHeightDp - rowGapDp * MIN_VISIBLE_ROWS_LOW_DPI) / MIN_VISIBLE_ROWS_LOW_DPI
        val artHeightDp = (perRowBudgetDp - cardTitleHeightDp)
            .roundToInt()
            .coerceIn(minArtDp, maxArtDp)
        val artHeightPx = (artHeightDp * safeDensity).roundToInt()

        val cardTotalHeightPx = ((artHeightDp + cardTitleHeightDp) * safeDensity).roundToInt()
        val rowStepPx = cardTotalHeightPx + (rowGapDp * safeDensity).roundToInt()
        val visibleRowsCapacity = if (rowStepPx > 0) {
            (estimatedGridHeightPx / rowStepPx).coerceAtLeast(0)
        } else {
            0
        }

        val innerWidthPx = (panelWidthPx - (panelPaddingDp * 2 * safeDensity).roundToInt()).coerceAtLeast(1)
        val colGapPx = (columnGapDp * safeDensity).roundToInt()
        val cardWidthPx = resolveClippedCardWidth(
            innerWidthPx = innerWidthPx,
            columnGapPx = colGapPx,
            columns = GRID_COLUMNS
        )

        val minThreeRowsHeightPx = (rowStepPx * MIN_VISIBLE_ROWS_LOW_DPI)
            .coerceAtMost(estimatedGridHeightPx.coerceAtLeast((120f * safeDensity).roundToInt()))
        val minGridHeightPx = minThreeRowsHeightPx.coerceAtLeast((120f * safeDensity).roundToInt())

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
            estimatedGridHeightPx = estimatedGridHeightPx,
            gridColumns = GRID_COLUMNS,
            panelPaddingDp = panelPaddingDp,
            columnGapDp = columnGapDp,
            rowGapDp = rowGapDp,
            cardWidthPx = cardWidthPx,
            cardTitleHeightDp = cardTitleHeightDp,
            cardTotalHeightPx = cardTotalHeightPx,
            visibleRowsCapacity = visibleRowsCapacity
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
