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
    fun calculateOverlayLayout_lowDpi320x568Portrait_fitsViewportAndScalesDown() {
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

        assertTrue(layout.isCompactHeight)
        assertFalse(layout.isLandscape)
        assertTrue(layout.panelWidthPx <= widthPx - layout.edgeMarginPx * 2)
        assertTrue(layout.panelHeightPx <= heightPx - layout.edgeMarginPx * 2)
        assertTrue(layout.minGridHeightPx > 0)
        assertTrue(layout.artHeightPx <= (36f * density).toInt())
    }

    @Test
    fun calculateOverlayLayout_compact360x640Portrait_fitsViewportWithBalancedMargins() {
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

        assertFalse(layout.isCompactHeight)
        assertFalse(layout.isLandscape)
        assertTrue(layout.panelWidthPx <= widthPx - layout.edgeMarginPx * 2)
        assertTrue(layout.panelHeightPx <= heightPx - layout.edgeMarginPx * 2)
        assertTrue(layout.minGridHeightPx > 0)
        assertEquals((40f * density).toInt(), layout.artHeightPx)
    }

    @Test
    fun calculateOverlayLayout_standard412x915Portrait_clampsMaxPanelDimensions() {
        val density = 2.625f
        val widthPx = (412 * density).toInt()
        val heightPx = (915 * density).toInt()

        val layout = OverlaySizingPolicy.calculateOverlayLayout(
            screenWidthPx = widthPx,
            screenHeightPx = heightPx,
            screenWidthDp = 412,
            screenHeightDp = 915,
            density = density,
            isLandscape = false
        )

        assertFalse(layout.isCompactHeight)
        assertFalse(layout.isLandscape)
        assertTrue(layout.panelWidthPx <= (336f * density).toInt() + 1)
        assertTrue(layout.panelHeightPx <= (540f * density).toInt() + 1)
        assertEquals(Math.round(46f * density), layout.artHeightPx)
    }

    @Test
    fun calculateOverlayLayout_landscape800x360_allocatesSufficientGridHeightAndCompactControls() {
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

        assertTrue(layout.isLandscape)
        assertTrue(layout.isCompactHeight)
        assertTrue(layout.isUltraCompactLandscape)
        assertTrue(layout.useSingleCompactControlRow)
        assertTrue(layout.collapseMiniTtsByDefault)
        assertTrue(layout.panelWidthPx <= widthPx - layout.edgeMarginPx * 2)
        assertTrue(layout.panelHeightPx <= heightPx - layout.edgeMarginPx * 2)
        // ~0.88f of 360dp = 316.8dp -> ~634px
        assertEquals(Math.round(heightPx * 0.88f), layout.panelHeightPx)
        // Remaining height for 3-column grid must comfortably clear a thin strip (>= 160dp)
        assertTrue(
            "Expected >= 160dp for landscape grid, got ${layout.estimatedGridHeightPx / density}dp",
            layout.estimatedGridHeightPx >= (160f * density).toInt()
        )
        assertTrue(layout.minGridHeightPx >= (120f * density).toInt())
        assertEquals((32f * density).toInt(), layout.artHeightPx)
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

        assertTrue(layout.isUltraCompactLandscape)
        assertTrue(layout.useSingleCompactControlRow)
        assertTrue(layout.collapseMiniTtsByDefault)
        assertTrue(layout.panelHeightPx <= heightPx - layout.edgeMarginPx * 2)
        assertTrue(layout.estimatedGridHeightPx >= (200f * density).toInt())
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
