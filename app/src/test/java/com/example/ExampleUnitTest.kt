package com.example

import com.example.audio.WavSynth
import com.example.backup.ArchiveEntryIndex
import com.example.backup.VoicePackPathHelper
import com.example.system.RootAccessState
import com.example.system.RootChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    @Test
    fun `isfile archive index strips bom normalizes paths and resolves root folder prefixes`() {
        val bomJson = "\uFEFF{\"cards\":[{\"name\":\"Rush\",\"audio\":\"./audio\\\\001.wav\"}]}"
        assertTrue(VoicePackPathHelper.stripUtf8Bom(bomJson).startsWith("{"))
        assertEquals("audio/001.wav", VoicePackPathHelper.normalizeArchivePath("./audio\\001.wav"))

        val index = ArchiveEntryIndex(
            listOf(
                "MyPack_v2/manifest.json",
                "MyPack_v2/audio/001.wav",
                "MyPack_v2/audio/002.m4a",
                "MyPack_v2/images/001.jpg"
            )
        )
        assertEquals("MyPack_v2", index.rootPrefix)
        assertEquals("MyPack_v2/manifest.json", index.findManifestEntry())
        assertEquals("MyPack_v2/audio/001.wav", index.resolveEntry("./audio\\001.wav", listOf("audio")))
        assertEquals("MyPack_v2/audio/002.m4a", index.resolveEntry("002.m4a", listOf("audio")))
        assertEquals("MyPack_v2/images/001.jpg", index.resolveEntry("images\\001.jpg", listOf("images")))
        assertNull(index.resolveEntry("images/missing.jpg", listOf("images")))
    }

    @Test
    fun `fallback audio collection and stem image pairing work without manifest`() {
        val index = ArchiveEntryIndex(
            listOf(
                "audio/001_booyah.wav",
                "audio/002_rush.m4a",
                "images/001_booyah.png"
            )
        )
        val audioEntries = index.collectAudioEntries()
        assertEquals(listOf("audio/001_booyah.wav", "audio/002_rush.m4a"), audioEntries)
        assertEquals("images/001_booyah.png", index.findMatchingImageForAudio("audio/001_booyah.wav"))
        assertNull(index.findMatchingImageForAudio("audio/002_rush.m4a"))
        assertEquals("001 booyah", VoicePackPathHelper.titleFromPath("audio/001_booyah.wav"))
    }
}
