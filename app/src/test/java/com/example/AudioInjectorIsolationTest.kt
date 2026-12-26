package com.example

import com.example.audio.AudioBackendType
import com.example.audio.AudioEngineStartConfig
import com.example.audio.AudioEngineStartResult
import com.example.audio.RootAudioInjectorClient
import com.example.audio.RootAudioInjectorEngine
import com.example.audio.ShizukuCommandProtocol
import com.example.audio.ShizukuDiagFormatter
import com.example.audio.ShizukuIpcCommand
import com.example.audio.SpeakerAudioInjectorEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioInjectorIsolationTest {

    @Test
    fun speakerEngineStartsAndStopsWithoutPermissions() {
        val speaker = SpeakerAudioInjectorEngine()
        assertEquals(AudioBackendType.SPEAKER, speaker.backendType)
        assertFalse(speaker.isRunning)

        val result = speaker.start(AudioEngineStartConfig(apkPath = "", preferredSampleRate = 48000))
        assertTrue(result is AudioEngineStartResult.Ready)
        val ready = result as AudioEngineStartResult.Ready
        assertEquals(AudioBackendType.SPEAKER, ready.backend)
        assertEquals(48000, ready.sampleRate)
        assertTrue(speaker.isRunning)
        assertTrue(speaker.sendPing(false))
        assertNull(speaker.lastError)

        speaker.stop()
        assertFalse(speaker.isRunning)
        assertFalse(speaker.sendPing(false))
    }

    @Test
    fun rootEnginePreservesBackendTypeAndSafeReset() {
        val client = RootAudioInjectorClient()
        val rootEngine = RootAudioInjectorEngine(client)
        assertEquals(AudioBackendType.ROOT, rootEngine.backendType)
        assertFalse(rootEngine.isRunning)

        // Starting with blank APK path fails closed inside Root backend without crashing.
        val fail = rootEngine.start(AudioEngineStartConfig(apkPath = "", suBinary = "su"))
        assertTrue(fail is AudioEngineStartResult.Failed)
        assertEquals(AudioBackendType.ROOT, (fail as AudioEngineStartResult.Failed).backend)
        assertNotNull(rootEngine.lastError)

        rootEngine.resetStaleState()
        assertNull(rootEngine.lastError)
    }

    @Test
    fun shizukuCommandProtocolRoundTripsAllCommands() {
        val config = ShizukuCommandProtocol.formatCommand(ShizukuIpcCommand.Config(true))
        assertEquals("CONFIG 1", config)
        assertEquals(ShizukuIpcCommand.Config(true), ShizukuCommandProtocol.parseCommandLine(config))

        val stopClip = ShizukuCommandProtocol.formatCommand(ShizukuIpcCommand.StopClip(false))
        assertEquals("STOP_CLIP 0", stopClip)
        assertEquals(ShizukuIpcCommand.StopClip(false), ShizukuCommandProtocol.parseCommandLine(stopClip))

        val ping = ShizukuCommandProtocol.formatCommand(ShizukuIpcCommand.Ping(true))
        assertEquals("PING 1", ping)
        assertEquals(ShizukuIpcCommand.Ping(true), ShizukuCommandProtocol.parseCommandLine(ping))

        val play = ShizukuCommandProtocol.formatCommand(ShizukuIpcCommand.PlayWav(true, "/tmp/test clip.wav"))
        assertEquals("PLAY_WAV 1 /tmp/test clip.wav", play)
        assertEquals(
            ShizukuIpcCommand.PlayWav(true, "/tmp/test clip.wav"),
            ShizukuCommandProtocol.parseCommandLine(play)
        )

        val shutdown = ShizukuCommandProtocol.formatCommand(ShizukuIpcCommand.Shutdown)
        assertEquals("SHUTDOWN", shutdown)
        assertEquals(ShizukuIpcCommand.Shutdown, ShizukuCommandProtocol.parseCommandLine(shutdown))
    }

    @Test
    fun shizukuCommandProtocolRejectsInvalidInputsAndPids() {
        assertNull(ShizukuCommandProtocol.parseCommandLine(""))
        assertNull(ShizukuCommandProtocol.parseCommandLine("UNKNOWN 1"))
        assertNull(ShizukuCommandProtocol.parseCommandLine("PLAY_WAV 1"))
        assertNull(ShizukuCommandProtocol.parseCommandLine("PLAY_WAV 1 /tmp/a\nb.wav"))

        assertNull(ShizukuCommandProtocol.isValidPid(null))
        assertNull(ShizukuCommandProtocol.isValidPid(""))
        assertNull(ShizukuCommandProtocol.isValidPid("0"))
        assertNull(ShizukuCommandProtocol.isValidPid("1"))
        assertNull(ShizukuCommandProtocol.isValidPid("not-a-pid"))
        assertEquals(12345, ShizukuCommandProtocol.isValidPid("12345\n"))
    }

    @Test
    fun shizukuDiagFormatterProducesStructuredSummaries() {
        assertEquals("SUCCESS(0)", ShizukuDiagFormatter.describeRegisterPolicyStatus(0))
        assertEquals("ERROR(-1)", ShizukuDiagFormatter.describeRegisterPolicyStatus(-1))
        assertEquals("BAD_VALUE(-2)", ShizukuDiagFormatter.describeRegisterPolicyStatus(-2))
        assertEquals("INVALID_OPERATION(-3)", ShizukuDiagFormatter.describeRegisterPolicyStatus(-3))
        assertEquals("DEAD_OBJECT(-4)", ShizukuDiagFormatter.describeRegisterPolicyStatus(-4))
        assertEquals("STATUS(42)", ShizukuDiagFormatter.describeRegisterPolicyStatus(42))

        val attempt = ShizukuDiagFormatter.formatPolicyAttemptSummary(
            sdkInt = 35,
            uid = 2000,
            rateHz = 48000,
            status = -1
        )
        assertEquals("SDK=35 uid=2000 rate=48000Hz policyStatus=ERROR(-1)", attempt)

        val ex = SecurityException("MODIFY_AUDIO_ROUTING denied\nfor shell")
        val summary = ShizukuDiagFormatter.formatExceptionSummary(ex, maxStackLines = 2)
        assertTrue(summary.startsWith("java.lang.SecurityException: MODIFY_AUDIO_ROUTING denied for shell"))
        assertTrue(summary.contains("stack=["))
    }
}
