package com.example

import com.example.audio.TtsAudioBufferingHelper
import com.example.tts.GeminiTtsClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsBufferingAndDrainTest {

    @Test
    fun padWithLeadAndTailSilence_preservesFullUtteranceAndAddsSilenceMargins() {
        val sampleRate = 24000
        val speech = ShortArray(2400) { idx -> (idx % 1000).toShort() }

        val padded = TtsAudioBufferingHelper.padWithLeadAndTailSilence(
            samples = speech,
            sampleRate = sampleRate,
            channels = 1,
            leadInMs = 40L,
            tailMs = 420L
        )

        val expectedLead = (sampleRate * 40L / 1000L).toInt()
        val expectedTail = (sampleRate * 420L / 1000L).toInt()
        assertEquals(expectedLead + speech.size + expectedTail, padded.size)

        // Lead-in silence is zeroed.
        for (i in 0 until expectedLead) {
            assertEquals(0.toShort(), padded[i])
        }
        // Full utterance copied intact with zero dropped samples.
        for (i in speech.indices) {
            assertEquals(speech[i], padded[expectedLead + i])
        }
        // Tail padding silence is zeroed.
        for (i in (expectedLead + speech.size) until padded.size) {
            assertEquals(0.toShort(), padded[i])
        }
    }

    @Test
    fun computeChunkSamples_returns20msFrameAlignedCounts() {
        assertEquals(960, TtsAudioBufferingHelper.computeChunkSamples(48000, 1, 20))
        assertEquals(1920, TtsAudioBufferingHelper.computeChunkSamples(48000, 2, 20))
        assertEquals(480, TtsAudioBufferingHelper.computeChunkSamples(24000, 1, 20))
        assertEquals(320, TtsAudioBufferingHelper.computeChunkSamples(16000, 1, 20))
    }

    @Test
    fun estimateDrainWaitMs_coversRemainingPlaybackPlusSafetyMargin() {
        val waitForHalfSec = TtsAudioBufferingHelper.estimateDrainWaitMs(
            remainingFrames = 24000L,
            sampleRate = 48000,
            extraSafetyMs = 450L
        )
        assertEquals(950L, waitForHalfSec)

        val waitZero = TtsAudioBufferingHelper.estimateDrainWaitMs(
            remainingFrames = 0L,
            sampleRate = 48000,
            extraSafetyMs = 450L
        )
        assertEquals(450L, waitZero)

        val waitCapped = TtsAudioBufferingHelper.estimateDrainWaitMs(
            remainingFrames = 480000L,
            sampleRate = 48000,
            extraSafetyMs = 450L
        )
        assertTrue(waitCapped <= 4000L)
    }

    @Test
    fun combineAudioParts_concatenatesMultiPartInlineDataWithoutDroppingTail() {
        val part1 = byteArrayOf(1, 2, 3, 4)
        val part2 = byteArrayOf(5, 6, 7)
        val part3 = byteArrayOf(8, 9)

        val merged = GeminiTtsClient.combineAudioParts(listOf(part1, part2, part3))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9), merged)
        assertEquals(0, GeminiTtsClient.combineAudioParts(emptyList()).size)
    }
}
