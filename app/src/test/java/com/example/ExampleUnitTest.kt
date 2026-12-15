package com.example

import com.example.audio.WavSynth
import com.example.system.RootAccessState
import com.example.system.RootChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ExampleUnitTest {
    @Test
    fun `wav synth writes valid riff wave header`() {
        val tempFile = File.createTempFile("jrs_ff_voice_test", ".wav")
        try {
            val dur = WavSynth.writeChimePad(tempFile)
            assertTrue(dur > 0)
            assertTrue(tempFile.length() > 44)
            val bytes = tempFile.readBytes()
            assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
            assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun `root checker starts in checking state without granting prematurely`() {
        val checker = RootChecker()
        assertEquals(RootAccessState.CHECKING, checker.rootState.value)
        assertFalse(checker.isRootGranted)
    }
}
