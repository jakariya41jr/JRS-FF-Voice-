package com.example

import com.example.audio.AudioBackendType
import com.example.audio.InjectionMode
import com.example.overlay.OverlaySizingPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlaySizingPolicyTest {

    @Test
    fun calculateOverlayLayout_lowDpi320x568Portrait_keeps3x3MinimumInsideBounds() {
        val density = 1.5f
        val widthPx = (320 * density).toInt()
        val heightPx = (568 * density).toInt()

        val layout = OverlaySizingPolicy.calculateOverlayLayout(
            screenWidthPx = widthPx,
            screenHeightPx = heightPx,
            screenWidthDp = 320,
            screenHeightDp = 568,
            density = density,
            isLandscape = false
        )

        assertEquals(OverlaySizingPolicy.GRID_COLUMNS, layout.gridColumns)
        assertTrue(layout.isCompactHeight)
        assertTrue(layout.isCompactPortrait)
        assertTrue(layout.useSingleCompactControlRow)
        assertTrue(layout.collapseMiniTtsByDefault)
        assertFalse(layout.isLandscape)
        assertTrue(layout.panelWidthPx <= widthPx - layout.edgeMarginPx * 2)
        assertTrue(layout.panelHeightPx <= heightPx - layout.edgeMarginPx * 2)
        assertTrue(
            "Expected portrait height <= 48% of screen, got ${layout.panelHeightPx.toFloat() / heightPx}",
            layout.panelHeightPx <= Math.round(heightPx * 0.48f) + 1
        )
        val aspect = layout.panelHeightPx.toFloat() / layout.panelWidthPx.toFloat()
        assertTrue(
            "Expected portrait aspect ratio in 0.88..1.38, got $aspect",
            aspect in 0.88f..1.38f
        )
        assertTrue(
            "Expected >= 3 rows on 320x568 portrait, got ${layout.visibleRowsCapacity}",
            layout.visibleRowsCapacity >= 3
        )
        val innerWidthPx = layout.panelWidthPx - (layout.panelPaddingDp * 2 * density).toInt()
        val colGapPx = (layout.columnGapDp * density).toInt()
        assertTrue(3 * layout.cardWidthPx + 2 * colGapPx <= innerWidthPx)
    }

    @Test
    fun calculateOverlayLayout_compact360x640Portrait_keeps3x3MinimumInsideBounds() {
        val density = 2.0f
        val widthPx = (360 * density).toInt()
        val heightPx = (640 * density).toInt()

        val layout = OverlaySizingPolicy.calculateOverlayLayout(
            screenWidthPx = widthPx,
            screenHeightPx = heightPx,
            screenWidthDp = 360,
            screenHeightDp = 640,
            density = density,
            isLandscape = false
        )

        assertEquals(3, layout.gridColumns)
        assertFalse(layout.isLandscape)
        assertTrue(layout.isCompactPortrait)
        assertTrue(layout.useSingleCompactControlRow)
        assertTrue(layout.collapseMiniTtsByDefault)
        assertTrue(layout.panelWidthPx <= widthPx - layout.edgeMarginPx * 2)
        assertTrue(layout.panelHeightPx <= heightPx - layout.edgeMarginPx * 2)
        assertTrue(
            "Expected portrait height <= 48% of screen, got ${layout.panelHeightPx.toFloat() / heightPx}",
            layout.panelHeightPx <= Math.round(heightPx * 0.48f) + 1
        )
        val aspect = layout.panelHeightPx.toFloat() / layout.panelWidthPx.toFloat()
        assertTrue(
            "Expected portrait aspect ratio in 0.88..1.38, got $aspect",
            aspect in 0.88f..1.38f
        )
        assertTrue(layout.visibleRowsCapacity >= 3)
        val innerWidthPx = layout.panelWidthPx - (layout.panelPaddingDp * 2 * density).toInt()
        val colGapPx = (layout.columnGapDp * density).toInt()
        assertTrue(3 * layout.cardWidthPx + 2 * colGapPx <= innerWidthPx)
    }

    @Test
    fun calculateOverlayLayout_tallPortrait360x800_staysCompactUnder48PercentHeight() {
        val density = 2.0f
        val widthPx = (360 * density).toInt()
        val heightPx = (800 * density).toInt()

        val layout = OverlaySizingPolicy.calculateOverlayLayout(
            screenWidthPx = widthPx,
            screenHeightPx = heightPx,
            screenWidthDp = 360,
            screenHeightDp = 800,
            density = density,
            isLandscape = false
        )

        assertEquals(3, layout.gridColumns)
        assertTrue(layout.isCompactPortrait)
        assertFalse(layout.isUltraCompactLandscape)
        assertTrue(layout.useSingleCompactControlRow)
        assertTrue(layout.collapseMiniTtsByDefault)
        assertTrue(layout.panelWidthPx <= Math.round(316f * density) + 1)
        assertTrue(layout.panelHeightPx <= Math.round(heightPx * 0.48f) + 1)
        assertTrue(layout.panelHeightPx <= Math.round(392f * density) + 1)
        val aspect = layout.panelHeightPx.toFloat() / layout.panelWidthPx.toFloat()
        assertTrue("Expected aspect ratio in 0.88..1.38, got $aspect", aspect in 0.88f..1.38f)
        assertTrue(layout.visibleRowsCapacity >= 3)
    }

    @Test
    fun calculateOverlayLayout_standard412x915PortraitStaysCompactAndTabletLandscapeExpands() {
        val phoneDensity = 2.625f
        val phoneHeightPx = (915 * phoneDensity).toInt()
        val phoneLayout = OverlaySizingPolicy.calculateOverlayLayout(
            screenWidthPx = (412 * phoneDensity).toInt(),
            screenHeightPx = phoneHeightPx,
            screenWidthDp = 412,
            screenHeightDp = 915,
            density = phoneDensity,
            isLandscape = false
        )
        assertEquals(3, phoneLayout.gridColumns)
        assertTrue(phoneLayout.isCompactPortrait)
        assertFalse(phoneLayout.isUltraCompactLandscape)
        assertTrue(phoneLayout.useSingleCompactControlRow)
        assertTrue(phoneLayout.collapseMiniTtsByDefault)
        assertTrue(phoneLayout.panelWidthPx <= Math.round(316f * phoneDensity) + 1)
        assertTrue(phoneLayout.panelHeightPx <= Math.round(phoneHeightPx * 0.48f) + 1)
        assertTrue(phoneLayout.panelHeightPx <= Math.round(392f * phoneDensity) + 1)
        val phoneAspect = phoneLayout.panelHeightPx.toFloat() / phoneLayout.panelWidthPx.toFloat()
        assertTrue("Expected portrait aspect ratio in 0.88..1.38, got $phoneAspect", phoneAspect in 0.88f..1.38f)
        assertTrue(
            "Expected >= 3 visible rows on compact 412x915 portrait, got ${phoneLayout.visibleRowsCapacity}",
            phoneLayout.visibleRowsCapacity >= 3
        )

        val tabletDensity = 2.0f
        val tabletLayout = OverlaySizingPolicy.calculateOverlayLayout(
            screenWidthPx = (1280 * tabletDensity).toInt(),
            screenHeightPx = (800 * tabletDensity).toInt(),
            screenWidthDp = 1280,
            screenHeightDp = 800,
            density = tabletDensity,
            isLandscape = true
        )
        assertEquals(3, tabletLayout.gridColumns)
        assertFalse(tabletLayout.isCompactPortrait)
        assertFalse(tabletLayout.isUltraCompactLandscape)
        assertTrue(
            "Expected > 3 visible rows on tablet landscape, got ${tabletLayout.visibleRowsCapacity}",
            tabletLayout.visibleRowsCapacity > 3
        )
        assertTrue(tabletLayout.artHeightPx > (40f * tabletDensity).toInt())
    }

    @Test
    fun calculateOverlayLayout_landscape800x360_fits3x3CardsStrictlyInsideRedBoxBounds() {
        val density = 2.0f
        val widthPx = (800 * density).toInt()
        val heightPx = (360 * density).toInt()

        val layout = OverlaySizingPolicy.calculateOverlayLayout(
            screenWidthPx = widthPx,
            screenHeightPx = heightPx,
            screenWidthDp = 800,
            screenHeightDp = 360,
            density = density,
            isLandscape = true
        )

        assertEquals(3, layout.gridColumns)
        assertTrue(layout.isLandscape)
        assertTrue(layout.isUltraCompactLandscape)
        assertFalse(layout.isCompactPortrait)
        assertTrue(layout.useSingleCompactControlRow)
        assertTrue(layout.collapseMiniTtsByDefault)
        // Exact landscape/game width & height preserved (368dp x 0.88h)
        assertEquals(Math.round(368f * density), layout.panelWidthPx)
        assertTrue(layout.panelHeightPx <= heightPx - layout.edgeMarginPx * 2)
        assertEquals(Math.round(heightPx * 0.88f), layout.panelHeightPx)
        // Must fit at least 3 full rows (3x3 = 9 cards) without clipping bottom titles
        assertTrue(
            "Expected >= 3 full visible rows on 800x360 landscape, got ${layout.visibleRowsCapacity}",
            layout.visibleRowsCapacity >= 3
        )
        val innerWidthPx = layout.panelWidthPx - (layout.panelPaddingDp * 2 * density).toInt()
        val colGapPx = (layout.columnGapDp * density).toInt()
        assertTrue(
            "3 columns + gaps must fit strictly inside inner panel width",
            3 * layout.cardWidthPx + 2 * colGapPx <= innerWidthPx
        )
        assertTrue(layout.artHeightPx >= (28f * density).toInt())
    }

    @Test
    fun calculateOverlayLayout_landscape720x350_stillFits3x3CardsCleanly() {
        val density = 2.0f
        val layout = OverlaySizingPolicy.calculateOverlayLayout(
            screenWidthPx = (720 * density).toInt(),
            screenHeightPx = (350 * density).toInt(),
            screenWidthDp = 720,
            screenHeightDp = 350,
            density = density,
            isLandscape = true
        )
        assertEquals(3, layout.gridColumns)
        assertTrue(layout.isUltraCompactLandscape)
        assertFalse(layout.isCompactPortrait)
        assertEquals(Math.round(720 * density * 0.48f), layout.panelWidthPx)
        assertEquals(Math.round(350 * density * 0.88f), layout.panelHeightPx)
        assertTrue(layout.visibleRowsCapacity >= 3)
        assertTrue(layout.artHeightPx >= (28f * density).toInt())
    }

    @Test
    fun calculateOverlayLayout_heightAt420dpWithoutLandscapeFlag_stillUsesUltraCompactControls() {
        val density = 2.0f
        val widthPx = (360 * density).toInt()
        val heightPx = (420 * density).toInt()

        val layout = OverlaySizingPolicy.calculateOverlayLayout(
            screenWidthPx = widthPx,
            screenHeightPx = heightPx,
            screenWidthDp = 360,
            screenHeightDp = 420,
            density = density,
            isLandscape = false
        )

        assertEquals(3, layout.gridColumns)
        assertTrue(layout.isUltraCompactLandscape)
        assertTrue(layout.useSingleCompactControlRow)
        assertTrue(layout.collapseMiniTtsByDefault)
        assertTrue(layout.panelHeightPx <= heightPx - layout.edgeMarginPx * 2)
        assertTrue(layout.visibleRowsCapacity >= 3)
    }

    @Test
    fun clampWindowPosition_reclampsOnOrientationRotationBetweenPortraitAndLandscape() {
        val density = 2.0f
        val portraitW = (360 * density).toInt()
        val portraitH = (800 * density).toInt()
        val landscapeW = (800 * density).toInt()
        val landscapeH = (360 * density).toInt()

        val landLayout = OverlaySizingPolicy.calculateOverlayLayout(
            screenWidthPx = landscapeW,
            screenHeightPx = landscapeH,
            screenWidthDp = 800,
            screenHeightDp = 360,
            density = density,
            isLandscape = true
        )
        // Starting from bottom edge in portrait (y = 1000px), rotating to landscape (h = 720px) must re-clamp y inside screen.
        val (clampedLandX, clampedLandY) = OverlaySizingPolicy.clampWindowPosition(
            x = 1200,
            y = 1000,
            viewWidth = landLayout.panelWidthPx,
            viewHeight = landLayout.panelHeightPx,
            screenWidthPx = landscapeW,
            screenHeightPx = landscapeH,
            edgeMarginPx = landLayout.edgeMarginPx
        )
        assertTrue(clampedLandX >= landLayout.edgeMarginPx)
        assertTrue(clampedLandX + landLayout.panelWidthPx <= landscapeW - landLayout.edgeMarginPx)
        assertTrue(clampedLandY >= landLayout.edgeMarginPx)
        assertTrue(clampedLandY + landLayout.panelHeightPx <= landscapeH - landLayout.edgeMarginPx)

        // Rotating back to portrait (w = 720px) must re-clamp x inside portrait width.
        val portLayout = OverlaySizingPolicy.calculateOverlayLayout(
            screenWidthPx = portraitW,
            screenHeightPx = portraitH,
            screenWidthDp = 360,
            screenHeightDp = 800,
            density = density,
            isLandscape = false
        )
        val (clampedPortX, clampedPortY) = OverlaySizingPolicy.clampWindowPosition(
            x = clampedLandX + 400,
            y = clampedLandY,
            viewWidth = portLayout.panelWidthPx,
            viewHeight = portLayout.panelHeightPx,
            screenWidthPx = portraitW,
            screenHeightPx = portraitH,
            edgeMarginPx = portLayout.edgeMarginPx
        )
        assertTrue(clampedPortX >= portLayout.edgeMarginPx)
        assertTrue(clampedPortX + portLayout.panelWidthPx <= portraitW - portLayout.edgeMarginPx)
        assertTrue(clampedPortY >= portLayout.edgeMarginPx)
        assertTrue(clampedPortY + portLayout.panelHeightPx <= portraitH - portLayout.edgeMarginPx)
    }

    @Test
    fun clampWindowPosition_keepsViewStrictlyWithinScreenBounds() {
        val (clampedNegX, clampedNegY) = OverlaySizingPolicy.clampWindowPosition(
            x = -200,
            y = -150,
            viewWidth = 300,
            viewHeight = 400,
            screenWidthPx = 720,
            screenHeightPx = 1280,
            edgeMarginPx = 16
        )
        assertEquals(16, clampedNegX)
        assertEquals(16, clampedNegY)

        val (clampedMaxX, clampedMaxY) = OverlaySizingPolicy.clampWindowPosition(
            x = 1200,
            y = 1800,
            viewWidth = 300,
            viewHeight = 400,
            screenWidthPx = 720,
            screenHeightPx = 1280,
            edgeMarginPx = 16
        )
        assertEquals(720 - 300 - 16, clampedMaxX)
        assertEquals(1280 - 400 - 16, clampedMaxY)
    }

    @Test
    fun resolveEngineBadge_matchesRuntimeBackendAndRejectsMismatchedModes() {
        assertEquals(
            "RootAudioPolicy",
            OverlaySizingPolicy.resolveEngineBadge(AudioBackendType.ROOT, InjectionMode.ACTIVE_AUDIOPOLICY).tag
        )
        assertEquals(
            "RootAudioPolicy",
            OverlaySizingPolicy.resolveEngineBadge(AudioBackendType.ROOT, InjectionMode.ACTIVE_ALSA_LOOPBACK).tag
        )
        assertEquals(
            "ShizukuAudioPolicy",
            OverlaySizingPolicy.resolveEngineBadge(AudioBackendType.SHIZUKU, InjectionMode.ACTIVE_AUDIOPOLICY).tag
        )
        assertEquals(
            "SpeakerFallback",
            OverlaySizingPolicy.resolveEngineBadge(AudioBackendType.SPEAKER, InjectionMode.ACTIVE_AUDIOPOLICY).tag
        )
        assertEquals(
            "SpeakerFallback",
            OverlaySizingPolicy.resolveEngineBadge(AudioBackendType.SHIZUKU, InjectionMode.ACTIVE_ALSA_LOOPBACK).tag
        )
        assertEquals(
            "SpeakerFallback",
            OverlaySizingPolicy.resolveEngineBadge(AudioBackendType.ROOT, InjectionMode.SPEAKER_FALLBACK).tag
        )
        assertEquals(
            "SpeakerFallback",
            OverlaySizingPolicy.resolveEngineBadge(AudioBackendType.ROOT, InjectionMode.OFF).tag
        )
        assertEquals(
            "SpeakerFallback",
            OverlaySizingPolicy.resolveEngineBadge(AudioBackendType.SPEAKER, InjectionMode.FAILED).tag
        )
    }
}
