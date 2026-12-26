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
    val isCompactPortrait: Boolean = false,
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
        val isCompactPortrait = !isLandscape && !isUltraCompactLandscape
        val isCompactHeight = isUltraCompactLandscape || isCompactPortrait || safeHeightDp < 620
        val edgeMarginPx = when {
            isUltraCompactLandscape -> (4f * safeDensity).roundToInt()
            isCompactPortrait -> (6f * safeDensity).roundToInt()
            isCompactHeight || safeWidthDp <= 340 -> (6f * safeDensity).roundToInt()
            else -> (10f * safeDensity).roundToInt()
        }

        // Landscape/game mode stays unchanged; portrait/outside-game apps stay compact and unobtrusive.
        val widthFraction = when {
            isLargeLandscape -> 0.44f
            isUltraCompactLandscape -> 0.48f
            safeWidthDp <= 320 -> 0.80f
            safeWidthDp <= 360 -> 0.78f
            else -> 0.75f
        }
        val maxWidthDp = when {
            isLargeLandscape -> 440f
            isUltraCompactLandscape -> 368f
            else -> 316f
        }
        val minWidthDp = when {
            isUltraCompactLandscape -> 292f
            safeWidthDp <= 320 -> 244f
            else -> 264f
        }
        val rawWidthPx = (safeWidthPx * widthFraction).roundToInt()
        val maxAllowedWidthPx = (safeWidthPx - edgeMarginPx * 2).coerceAtLeast((200f * safeDensity).roundToInt())
        val panelWidthPx = rawWidthPx
            .coerceIn((minWidthDp * safeDensity).roundToInt(), (maxWidthDp * safeDensity).roundToInt())
            .coerceAtMost(maxAllowedWidthPx)

        val heightFraction = when {
            isUltraCompactLandscape -> 0.88f
            isLargeLandscape -> 0.78f
            safeHeightDp < 620 -> 0.47f
            safeHeightDp < 740 -> 0.46f
            else -> 0.42f
        }
        val maxHeightDp = when {
            isUltraCompactLandscape -> safeHeightDp * 0.90f
            isLargeLandscape -> (safeHeightDp * 0.80f).coerceAtMost(680f)
            else -> (safeHeightDp * 0.48f).coerceAtMost(392f)
        }
        val minHeightDp = when {
            isUltraCompactLandscape -> 240f
            isCompactPortrait -> 248f
            else -> 280f
        }
        val maxAllowedHeightPx = (safeHeightPx - edgeMarginPx * 2).coerceAtLeast((180f * safeDensity).roundToInt())
        val rawHeightPx = (safeHeightPx * heightFraction)
            .roundToInt()
            .coerceIn((minHeightDp * safeDensity).roundToInt(), (maxHeightDp * safeDensity).roundToInt())
            .coerceAtMost(maxAllowedHeightPx)

        // Clamp portrait aspect ratio (height / width) so tall 20:9 phones and narrow screens stay compact.
        val panelHeightPx = if (isCompactPortrait) {
            val minAspectH = (panelWidthPx * 0.88f).roundToInt()
            val maxAspectH = (panelWidthPx * 1.38f).roundToInt()
            val upperBound = minOf((maxHeightDp * safeDensity).roundToInt(), maxAllowedHeightPx, maxAspectH)
            val lowerBound = minOf((minHeightDp * safeDensity).roundToInt(), minAspectH, upperBound)
            rawHeightPx.coerceIn(lowerBound, upperBound)
        } else {
            rawHeightPx
        }

        val useCompactChrome = isUltraCompactLandscape || isCompactPortrait
        val isShortPortrait = isCompactPortrait && safeHeightDp < 600

        val panelPaddingDp = when {
            useCompactChrome -> 4
            safeWidthDp <= 340 -> 6
            else -> 8
        }
        val columnGapDp = when {
            useCompactChrome -> 4
            safeWidthDp <= 340 -> 4
            else -> 6
        }
        val rowGapDp = when {
            isShortPortrait -> 2
            useCompactChrome -> 3
            safeHeightDp < 620 -> 4
            else -> 6
        }
        val cardTitleHeightDp = when {
            isShortPortrait -> 26
            isCompactPortrait -> 28
            isUltraCompactLandscape -> 29
            safeWidthDp <= 340 -> 30
            else -> 33
        }

        // Merged control row + collapsed Instant Voice bar leaves maximum grid room in both compact landscape and portrait.
        val estimatedChromeHeightDp = when {
            isShortPortrait -> 106
            useCompactChrome -> 109
            safeHeightDp < 620 -> 212
            else -> 240
        }
        val estimatedGridHeightPx = (panelHeightPx - (estimatedChromeHeightDp * safeDensity).roundToInt())
            .coerceAtLeast(0)
        val availableGridHeightDp = estimatedGridHeightPx / safeDensity

        // Adaptively size card art so >= 3 full rows fit cleanly on low DPI, while expanding on higher DPI/larger screens.
        val minArtDp = when {
            isShortPortrait -> 25
            isUltraCompactLandscape || isCompactPortrait -> 28
            else -> 32
        }
        val maxArtDp = when {
            isUltraCompactLandscape || isCompactPortrait -> 42
            isLargeLandscape -> 50
            safeHeightDp >= 820 -> 50
            else -> 48
        }
        val perRowBudgetDp = (availableGridHeightDp - rowGapDp * MIN_VISIBLE_ROWS_LOW_DPI) / MIN_VISIBLE_ROWS_LOW_DPI
        val rawArtHeightDp = perRowBudgetDp - cardTitleHeightDp
        val artHeightDp = (if (isCompactPortrait) kotlin.math.floor(rawArtHeightDp).toInt() else rawArtHeightDp.roundToInt())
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
            isCompactPortrait = isCompactPortrait,
            useSingleCompactControlRow = useCompactChrome,
            collapseMiniTtsByDefault = useCompactChrome,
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
