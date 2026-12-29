package com.example

import com.example.audio.AudioCaptureAttachmentPolicy
import com.example.audio.AudioCapturePresetPolicy
import com.example.audio.AudioPolicyStatusDecoder
import com.example.audio.AudioserverVerifyParser
import com.example.audio.CallMonitorMode
import com.example.audio.InjectionMode
import com.example.audio.OutputDeviceRoutingPolicy
import com.example.audio.RootSessionRecoveryPolicy
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioRoutingPolicyTest {

    @Test
    fun primaryPolicyPresets_keepsFreeFireAndSimCallHooksIntact() {
        assertArrayEquals(
            intArrayOf(
                AudioCapturePresetPolicy.SOURCE_MIC,
                AudioCapturePresetPolicy.SOURCE_VOICE_COMMUNICATION
            ),
            AudioCapturePresetPolicy.primaryPolicyPresets()
        )
    }

    @Test
    fun extendedPolicyPresets_keepsPrimaryHooksFirstAndAddsCamcorder() {
        assertArrayEquals(
            intArrayOf(
                AudioCapturePresetPolicy.SOURCE_MIC,
                AudioCapturePresetPolicy.SOURCE_VOICE_COMMUNICATION,
                AudioCapturePresetPolicy.SOURCE_CAMCORDER
            ),
            AudioCapturePresetPolicy.extendedPolicyPresets()
        )
    }

    @Test
    fun micCaptureFallbackOrder_gatesUnprocessedByApiAndLoopbackSourcesByExcludeUid() {
        // API < 24 without UID exclusion: only VOICE_RECOGNITION (no feedback sources, no UNPROCESSED)
        assertArrayEquals(
            intArrayOf(AudioCapturePresetPolicy.SOURCE_VOICE_RECOGNITION),
            AudioCapturePresetPolicy.buildMicCaptureFallbackOrder(apiLevel = 23, excludeUidApplied = false)
        )

        // API >= 24 without UID exclusion: VOICE_RECOGNITION first, then UNPROCESSED
        assertArrayEquals(
            intArrayOf(
                AudioCapturePresetPolicy.SOURCE_VOICE_RECOGNITION,
                AudioCapturePresetPolicy.SOURCE_UNPROCESSED
            ),
            AudioCapturePresetPolicy.buildMicCaptureFallbackOrder(apiLevel = 24, excludeUidApplied = false)
        )

        // API < 24 with UID exclusion: VOICE_RECOGNITION then MIC, DEFAULT
        assertArrayEquals(
            intArrayOf(
                AudioCapturePresetPolicy.SOURCE_VOICE_RECOGNITION,
                AudioCapturePresetPolicy.SOURCE_MIC,
                AudioCapturePresetPolicy.SOURCE_DEFAULT
            ),
            AudioCapturePresetPolicy.buildMicCaptureFallbackOrder(apiLevel = 23, excludeUidApplied = true)
        )

        // API >= 24 with UID exclusion: VOICE_RECOGNITION first, then UNPROCESSED, MIC, DEFAULT
        assertArrayEquals(
            intArrayOf(
                AudioCapturePresetPolicy.SOURCE_VOICE_RECOGNITION,
                AudioCapturePresetPolicy.SOURCE_UNPROCESSED,
                AudioCapturePresetPolicy.SOURCE_MIC,
                AudioCapturePresetPolicy.SOURCE_DEFAULT
            ),
            AudioCapturePresetPolicy.buildMicCaptureFallbackOrder(apiLevel = 34, excludeUidApplied = true)
        )
    }

    @Test
    fun sourceNameAndPresetsSummary_formatReadableLabels() {
        assertEquals("DEFAULT", AudioCapturePresetPolicy.sourceName(AudioCapturePresetPolicy.SOURCE_DEFAULT))
        assertEquals("MIC", AudioCapturePresetPolicy.sourceName(AudioCapturePresetPolicy.SOURCE_MIC))
        assertEquals("CAMCORDER", AudioCapturePresetPolicy.sourceName(AudioCapturePresetPolicy.SOURCE_CAMCORDER))
        assertEquals("VOICE_RECOGNITION", AudioCapturePresetPolicy.sourceName(AudioCapturePresetPolicy.SOURCE_VOICE_RECOGNITION))
        assertEquals("VOICE_COMMUNICATION", AudioCapturePresetPolicy.sourceName(AudioCapturePresetPolicy.SOURCE_VOICE_COMMUNICATION))
        assertEquals("UNPROCESSED", AudioCapturePresetPolicy.sourceName(AudioCapturePresetPolicy.SOURCE_UNPROCESSED))
        assertEquals("VOICE_PERFORMANCE", AudioCapturePresetPolicy.sourceName(AudioCapturePresetPolicy.SOURCE_VOICE_PERFORMANCE))
        assertEquals("SOURCE(99)", AudioCapturePresetPolicy.sourceName(99))

        assertEquals(
            "[MIC,VOICE_COMMUNICATION,CAMCORDER]",
            AudioCapturePresetPolicy.formatPresetsSummary(AudioCapturePresetPolicy.extendedPolicyPresets())
        )
    }

    @Test
    fun shouldAttemptAutoRecovery_respectsModeRootAttemptAndManualShutdown() {
        assertTrue(
            RootSessionRecoveryPolicy.shouldAttemptAutoRecovery(
                currentMode = InjectionMode.ACTIVE_AUDIOPOLICY,
                isRootGranted = true,
                attemptNumber = 1,
                isManualShutdown = false
            )
        )
        assertTrue(
            RootSessionRecoveryPolicy.shouldAttemptAutoRecovery(
                currentMode = InjectionMode.STARTING,
                isRootGranted = true,
                attemptNumber = RootSessionRecoveryPolicy.MAX_AUTO_RECOVERY_ATTEMPTS,
                isManualShutdown = false
            )
        )
        assertFalse(
            RootSessionRecoveryPolicy.shouldAttemptAutoRecovery(
                currentMode = InjectionMode.ACTIVE_AUDIOPOLICY,
                isRootGranted = true,
                attemptNumber = RootSessionRecoveryPolicy.MAX_AUTO_RECOVERY_ATTEMPTS + 1,
                isManualShutdown = false
            )
        )
        assertFalse(
            RootSessionRecoveryPolicy.shouldAttemptAutoRecovery(
                currentMode = InjectionMode.ACTIVE_AUDIOPOLICY,
                isRootGranted = true,
                attemptNumber = 0,
                isManualShutdown = false
            )
        )
        assertFalse(
            RootSessionRecoveryPolicy.shouldAttemptAutoRecovery(
                currentMode = InjectionMode.ACTIVE_AUDIOPOLICY,
                isRootGranted = false,
                attemptNumber = 1,
                isManualShutdown = false
            )
        )
        assertFalse(
            RootSessionRecoveryPolicy.shouldAttemptAutoRecovery(
                currentMode = InjectionMode.ACTIVE_AUDIOPOLICY,
                isRootGranted = true,
                attemptNumber = 1,
                isManualShutdown = true
            )
        )
        assertFalse(
            RootSessionRecoveryPolicy.shouldAttemptAutoRecovery(
                currentMode = InjectionMode.SPEAKER_FALLBACK,
                isRootGranted = true,
                attemptNumber = 1,
                isManualShutdown = false
            )
        )
        assertFalse(
            RootSessionRecoveryPolicy.shouldAttemptAutoRecovery(
                currentMode = InjectionMode.OFF,
                isRootGranted = true,
                attemptNumber = 1,
                isManualShutdown = false
            )
        )
    }

    @Test
    fun backoffDelayMs_returnsBoundedProgressiveDelays() {
        assertEquals(250L, RootSessionRecoveryPolicy.backoffDelayMs(0))
        assertEquals(250L, RootSessionRecoveryPolicy.backoffDelayMs(1))
        assertEquals(600L, RootSessionRecoveryPolicy.backoffDelayMs(2))
        assertEquals(1200L, RootSessionRecoveryPolicy.backoffDelayMs(3))
        assertEquals(1200L, RootSessionRecoveryPolicy.backoffDelayMs(99))
    }

    @Test
    fun shouldResetAudioModeToNormal_protectsActiveCallsVoipAndElevatedSessions() {
        assertFalse(
            RootSessionRecoveryPolicy.shouldResetAudioModeToNormal(
                currentAudioMode = RootSessionRecoveryPolicy.AUDIO_MODE_RINGTONE,
                isElevatedSessionActive = false
            )
        )
        assertFalse(
            RootSessionRecoveryPolicy.shouldResetAudioModeToNormal(
                currentAudioMode = RootSessionRecoveryPolicy.AUDIO_MODE_IN_CALL,
                isElevatedSessionActive = false
            )
        )
        assertFalse(
            RootSessionRecoveryPolicy.shouldResetAudioModeToNormal(
                currentAudioMode = RootSessionRecoveryPolicy.AUDIO_MODE_IN_COMMUNICATION,
                isElevatedSessionActive = false
            )
        )
        assertFalse(
            RootSessionRecoveryPolicy.shouldResetAudioModeToNormal(
                currentAudioMode = RootSessionRecoveryPolicy.AUDIO_MODE_NORMAL,
                isElevatedSessionActive = true
            )
        )
        assertTrue(
            RootSessionRecoveryPolicy.shouldResetAudioModeToNormal(
                currentAudioMode = RootSessionRecoveryPolicy.AUDIO_MODE_NORMAL,
                isElevatedSessionActive = false
            )
        )
    }

    @Test
    fun shouldTreatWriteErrorAsFatal_ignoresTransientErrorsAndFlagsSustainedFailures() {
        assertFalse(RootSessionRecoveryPolicy.shouldTreatWriteErrorAsFatal(consecutiveErrors = 0, writeCode = -6))
        assertFalse(RootSessionRecoveryPolicy.shouldTreatWriteErrorAsFatal(consecutiveErrors = 1, writeCode = -6))
        assertFalse(RootSessionRecoveryPolicy.shouldTreatWriteErrorAsFatal(consecutiveErrors = 2, writeCode = -6))
        assertTrue(RootSessionRecoveryPolicy.shouldTreatWriteErrorAsFatal(consecutiveErrors = 3, writeCode = -6))

        assertFalse(RootSessionRecoveryPolicy.shouldTreatWriteErrorAsFatal(consecutiveErrors = 1, writeCode = -3))
        assertFalse(RootSessionRecoveryPolicy.shouldTreatWriteErrorAsFatal(consecutiveErrors = 19, writeCode = -3))
        assertTrue(RootSessionRecoveryPolicy.shouldTreatWriteErrorAsFatal(consecutiveErrors = 20, writeCode = -3))
    }

    @Test
    fun shouldAllowResetInjection_blocksAccidentalDowngradeWhenRootHealthy() {
        assertFalse(
            RootSessionRecoveryPolicy.shouldAllowResetInjection(
                currentMode = InjectionMode.ACTIVE_AUDIOPOLICY,
                isRootActiveAndHealthy = true,
                forceReset = false
            )
        )
        assertTrue(
            RootSessionRecoveryPolicy.shouldAllowResetInjection(
                currentMode = InjectionMode.ACTIVE_AUDIOPOLICY,
                isRootActiveAndHealthy = true,
                forceReset = true
            )
        )
        assertTrue(
            RootSessionRecoveryPolicy.shouldAllowResetInjection(
                currentMode = InjectionMode.ACTIVE_AUDIOPOLICY,
                isRootActiveAndHealthy = false,
                forceReset = false
            )
        )
        assertTrue(
            RootSessionRecoveryPolicy.shouldAllowResetInjection(
                currentMode = InjectionMode.SPEAKER_FALLBACK,
                isRootActiveAndHealthy = false,
                forceReset = false
            )
        )
    }

    @Test
    fun captureAttachmentPolicy_waitsOnlyWhenElevatedAndNoRoutableSourceActive() {
        assertTrue(AudioCaptureAttachmentPolicy.isRoutableCaptureSource(AudioCapturePresetPolicy.SOURCE_MIC))
        assertTrue(AudioCaptureAttachmentPolicy.isRoutableCaptureSource(AudioCapturePresetPolicy.SOURCE_VOICE_COMMUNICATION))
        assertTrue(AudioCaptureAttachmentPolicy.isRoutableCaptureSource(AudioCapturePresetPolicy.SOURCE_CAMCORDER))
        assertTrue(AudioCaptureAttachmentPolicy.isRoutableCaptureSource(AudioCapturePresetPolicy.SOURCE_VOICE_RECOGNITION))
        assertTrue(AudioCaptureAttachmentPolicy.isRoutableCaptureSource(AudioCapturePresetPolicy.SOURCE_UNPROCESSED))
        assertTrue(AudioCaptureAttachmentPolicy.isRoutableCaptureSource(AudioCapturePresetPolicy.SOURCE_VOICE_PERFORMANCE))
        assertFalse(AudioCaptureAttachmentPolicy.isRoutableCaptureSource(AudioCapturePresetPolicy.SOURCE_DEFAULT))

        assertTrue(AudioCaptureAttachmentPolicy.shouldWaitForCaptureSession(isElevatedActive = true, activeSources = intArrayOf()))
        assertFalse(AudioCaptureAttachmentPolicy.shouldWaitForCaptureSession(isElevatedActive = true, activeSources = intArrayOf(AudioCapturePresetPolicy.SOURCE_CAMCORDER)))
        assertFalse(AudioCaptureAttachmentPolicy.shouldWaitForCaptureSession(isElevatedActive = true, activeSources = intArrayOf(AudioCapturePresetPolicy.SOURCE_MIC)))
        assertFalse(AudioCaptureAttachmentPolicy.shouldWaitForCaptureSession(isElevatedActive = true, activeSources = intArrayOf(AudioCapturePresetPolicy.SOURCE_VOICE_COMMUNICATION)))
        assertFalse(AudioCaptureAttachmentPolicy.shouldWaitForCaptureSession(isElevatedActive = true, activeSources = intArrayOf(AudioCapturePresetPolicy.SOURCE_VOICE_RECOGNITION)))
        assertFalse(AudioCaptureAttachmentPolicy.shouldWaitForCaptureSession(isElevatedActive = true, activeSources = intArrayOf(AudioCapturePresetPolicy.SOURCE_UNPROCESSED)))
        assertFalse(AudioCaptureAttachmentPolicy.shouldWaitForCaptureSession(isElevatedActive = true, activeSources = intArrayOf(AudioCapturePresetPolicy.SOURCE_VOICE_PERFORMANCE)))
        assertFalse(AudioCaptureAttachmentPolicy.shouldWaitForCaptureSession(isElevatedActive = false, activeSources = intArrayOf()))
    }

    @Test
    fun shouldAutoAttachOnTrigger_neverAutoStartsWhenInjectionOff() {
        assertFalse(
            RootSessionRecoveryPolicy.shouldAutoAttachOnTrigger(
                userRequestedInjection = false,
                currentMode = InjectionMode.OFF,
                isEngineRunning = false,
                isRecovering = false
            )
        )
        assertFalse(
            RootSessionRecoveryPolicy.shouldAutoAttachOnTrigger(
                userRequestedInjection = false,
                currentMode = InjectionMode.SPEAKER_FALLBACK,
                isEngineRunning = false,
                isRecovering = false
            )
        )
        assertFalse(
            RootSessionRecoveryPolicy.shouldAutoAttachOnTrigger(
                userRequestedInjection = false,
                currentMode = InjectionMode.FAILED,
                isEngineRunning = false,
                isRecovering = false
            )
        )
        assertFalse(
            RootSessionRecoveryPolicy.shouldAutoAttachOnTrigger(
                userRequestedInjection = true,
                currentMode = InjectionMode.ACTIVE_AUDIOPOLICY,
                isEngineRunning = true,
                isRecovering = false
            )
        )
        assertFalse(
            RootSessionRecoveryPolicy.shouldAutoAttachOnTrigger(
                userRequestedInjection = true,
                currentMode = InjectionMode.STARTING,
                isEngineRunning = false,
                isRecovering = false
            )
        )
        assertFalse(
            RootSessionRecoveryPolicy.shouldAutoAttachOnTrigger(
                userRequestedInjection = true,
                currentMode = InjectionMode.OFF,
                isEngineRunning = false,
                isRecovering = true
            )
        )
        assertTrue(
            RootSessionRecoveryPolicy.shouldAutoAttachOnTrigger(
                userRequestedInjection = true,
                currentMode = InjectionMode.OFF,
                isEngineRunning = false,
                isRecovering = false
            )
        )
        assertTrue(
            RootSessionRecoveryPolicy.shouldAutoAttachOnTrigger(
                userRequestedInjection = false,
                currentMode = InjectionMode.ACTIVE_AUDIOPOLICY,
                isEngineRunning = false,
                isRecovering = false
            )
        )
    }

    @Test
    fun normalizeInjectionSampleRate_defaultsElevatedTo48kHz() {
        assertEquals(0, AudioCapturePresetPolicy.normalizeInjectionSampleRate(isElevatedActive = false, engineSampleRate = 48000))
        assertEquals(48000, AudioCapturePresetPolicy.normalizeInjectionSampleRate(isElevatedActive = true, engineSampleRate = 0))
        assertEquals(48000, AudioCapturePresetPolicy.normalizeInjectionSampleRate(isElevatedActive = true, engineSampleRate = 8000))
        assertEquals(48000, AudioCapturePresetPolicy.normalizeInjectionSampleRate(isElevatedActive = true, engineSampleRate = 48000))
        assertEquals(16000, AudioCapturePresetPolicy.normalizeInjectionSampleRate(isElevatedActive = true, engineSampleRate = 16000))
        assertEquals(48000, AudioCapturePresetPolicy.normalizeInjectionSampleRate(isElevatedActive = true, engineSampleRate = 96000))
    }

    @Test
    fun shouldRetryCaptureAttachment_holdsWithinWindowUntilSourceAttaches() {
        assertTrue(
            AudioCaptureAttachmentPolicy.shouldRetryCaptureAttachment(
                isElevatedActive = true,
                elapsedMs = 500L,
                activeSources = intArrayOf()
            )
        )
        assertFalse(
            AudioCaptureAttachmentPolicy.shouldRetryCaptureAttachment(
                isElevatedActive = true,
                elapsedMs = AudioCaptureAttachmentPolicy.CAPTURE_RETRY_MAX_MS,
                activeSources = intArrayOf()
            )
        )
        assertFalse(
            AudioCaptureAttachmentPolicy.shouldRetryCaptureAttachment(
                isElevatedActive = true,
                elapsedMs = 500L,
                activeSources = intArrayOf(AudioCapturePresetPolicy.SOURCE_MIC)
            )
        )
        assertFalse(
            AudioCaptureAttachmentPolicy.shouldRetryCaptureAttachment(
                isElevatedActive = false,
                elapsedMs = 500L,
                activeSources = intArrayOf()
            )
        )
    }

    @Test
    fun rootPolicyPresetAttempts_keepsSafeGlobalPresetsAndExcludesMyVoiceFeedbackSources() {
        assertArrayEquals(
            AudioCapturePresetPolicy.primaryPolicyPresets(),
            AudioCapturePresetPolicy.globalRootPolicyPresets()
        )

        val expectedFallbackPresets = listOf(
            intArrayOf(
                AudioCapturePresetPolicy.SOURCE_MIC,
                AudioCapturePresetPolicy.SOURCE_VOICE_COMMUNICATION,
                AudioCapturePresetPolicy.SOURCE_CAMCORDER
            ),
            intArrayOf(
                AudioCapturePresetPolicy.SOURCE_MIC,
                AudioCapturePresetPolicy.SOURCE_VOICE_COMMUNICATION
            ),
            intArrayOf(
                AudioCapturePresetPolicy.SOURCE_MIC,
                AudioCapturePresetPolicy.SOURCE_VOICE_COMMUNICATION,
                AudioCapturePresetPolicy.SOURCE_DEFAULT
            ),
            intArrayOf(
                AudioCapturePresetPolicy.SOURCE_MIC
            )
        )

        for (excludeUid in listOf(true, false)) {
            val attempts = AudioCapturePresetPolicy.buildRootPolicyPresetAttempts(excludeUidApplied = excludeUid)
            assertEquals(expectedFallbackPresets.size, attempts.size)
            expectedFallbackPresets.forEachIndexed { index, expected ->
                assertArrayEquals(expected, attempts[index])
                assertFalse(attempts[index].contains(AudioCapturePresetPolicy.SOURCE_VOICE_RECOGNITION))
                assertFalse(attempts[index].contains(AudioCapturePresetPolicy.SOURCE_UNPROCESSED))
            }
        }
    }

    @Test
    fun rootPolicyDiagnostics_classifiesSecurityOemAndSdkFailures() {
        val sec = com.example.audio.RootPolicyDiagnostics.classifyExcludeUidFailure(
            sdkInt = 34,
            throwableName = "SecurityException",
            detail = "MODIFY_AUDIO_ROUTING denied"
        )
        assertTrue(sec.startsWith("SecurityException:"))

        val oem = com.example.audio.RootPolicyDiagnostics.classifyExcludeUidFailure(
            sdkInt = 34,
            regCode = -1,
            detail = "registerAudioPolicy rejected UID-excluded mix"
        )
        assertTrue(oem.startsWith("OEM/AudioPolicy rejection (code=-1:INVALID_OPERATION_OR_DENIED):"))

        val sdk = com.example.audio.RootPolicyDiagnostics.classifyExcludeUidFailure(
            sdkInt = 27,
            detail = "AudioMixingRule UID exclusion requires Android 9+"
        )
        assertTrue(sdk.startsWith("SDK check (SDK=27):"))
    }

    @Test
    fun rootPolicyDiagnostics_buildsCompatibleGlobalMixAfterExcludeUid() {
        val plan = com.example.audio.RootPolicyDiagnostics.buildMixRuleAttempts(probeExcludeUidApplied = true)
        assertEquals(8, plan.size)
        assertTrue(plan[0].excludeUid)
        assertTrue(plan[3].excludeUid)
        assertFalse(plan[4].excludeUid)
        assertFalse(plan[7].excludeUid)
        assertTrue(plan[4].presets.contains(AudioCapturePresetPolicy.SOURCE_MIC))
        assertTrue(plan[4].presets.contains(AudioCapturePresetPolicy.SOURCE_VOICE_COMMUNICATION))
        assertFalse(plan[4].presets.contains(AudioCapturePresetPolicy.SOURCE_VOICE_RECOGNITION))
        assertFalse(plan[4].presets.contains(AudioCapturePresetPolicy.SOURCE_UNPROCESSED))
    }

    @Test
    fun audioPolicyStatusDecoder_and_audioserverVerifyParser_reportExactHealth() {
        assertEquals("OK", AudioPolicyStatusDecoder.describeBinderStatus(0))
        assertEquals("BAD_VALUE_POLICY_REJECTED", AudioPolicyStatusDecoder.describeBinderStatus(-22))
        assertEquals("DEAD_OBJECT_AUDIOSERVER_DIED", AudioPolicyStatusDecoder.describeBinderStatus(-32))
        assertEquals("PERMISSION_DENIED_SELINUX", AudioPolicyStatusDecoder.describeBinderStatus(-13))

        val snap = AudioserverVerifyParser.parseDumpsysAttachSummary(
            audioPolicyDump = """
                Mix 0: ROUTE_FLAG_LOOP_BACK
                capturePreset=1, 7, 5, 6, 9
            """.trimIndent(),
            audioFlingerDump = """
                Input thread REMOTE_SUBMIX active
                Standby: no
            """.trimIndent(),
            pidofAudioserver = "1492"
        )
        assertEquals("1492", snap.audioserverPid)
        assertTrue(snap.hasDynamicMixInPolicy)
        assertTrue(snap.hasLoopbackOrSubmixInFlinger)
        assertEquals(2, snap.mixCount)
    }

    @Test
    fun shouldAllowResetInjection_blocksMidStreamResetWhilePlaying() {
        assertFalse(
            RootSessionRecoveryPolicy.shouldAllowResetInjection(
                currentMode = InjectionMode.ACTIVE_AUDIOPOLICY,
                isRootActiveAndHealthy = false,
                forceReset = false,
                isPlaying = true
            )
        )
        assertFalse(
            RootSessionRecoveryPolicy.shouldAllowResetInjection(
                currentMode = InjectionMode.STARTING,
                isRootActiveAndHealthy = false,
                forceReset = false,
                isPlaying = true
            )
        )
        assertTrue(
            RootSessionRecoveryPolicy.shouldAllowResetInjection(
                currentMode = InjectionMode.ACTIVE_AUDIOPOLICY,
                isRootActiveAndHealthy = false,
                forceReset = true,
                isPlaying = true
            )
        )
    }

    @Test
    fun captureAttachmentPolicy_releasesRootMicImmediatelyWhenMyVoiceOff() {
        assertTrue(AudioCaptureAttachmentPolicy.shouldReleaseRootMicImmediately(myVoiceEnabled = false))
        assertFalse(AudioCaptureAttachmentPolicy.shouldReleaseRootMicImmediately(myVoiceEnabled = true))
    }

    @Test
    fun outputDeviceRoutingPolicy_pinsSpeakerOnlyWhenNoHeadsetAndNotInCellularCall() {
        val speakerAndEarpiece = intArrayOf(
            OutputDeviceRoutingPolicy.TYPE_BUILTIN_EARPIECE,
            OutputDeviceRoutingPolicy.TYPE_BUILTIN_SPEAKER
        )
        assertTrue(
            OutputDeviceRoutingPolicy.shouldPinToBuiltInSpeaker(
                audioMode = RootSessionRecoveryPolicy.AUDIO_MODE_NORMAL,
                connectedOutputTypes = speakerAndEarpiece
            )
        )
        assertTrue(
            OutputDeviceRoutingPolicy.shouldPinToBuiltInSpeaker(
                audioMode = RootSessionRecoveryPolicy.AUDIO_MODE_IN_COMMUNICATION,
                connectedOutputTypes = speakerAndEarpiece
            )
        )
        assertFalse(
            OutputDeviceRoutingPolicy.shouldPinToBuiltInSpeaker(
                audioMode = RootSessionRecoveryPolicy.AUDIO_MODE_IN_CALL,
                connectedOutputTypes = speakerAndEarpiece
            )
        )
        assertFalse(
            OutputDeviceRoutingPolicy.shouldPinToBuiltInSpeaker(
                audioMode = RootSessionRecoveryPolicy.AUDIO_MODE_IN_COMMUNICATION,
                connectedOutputTypes = intArrayOf(
                    OutputDeviceRoutingPolicy.TYPE_BUILTIN_SPEAKER,
                    OutputDeviceRoutingPolicy.TYPE_WIRED_HEADSET
                )
            )
        )
        assertFalse(
            OutputDeviceRoutingPolicy.shouldPinToBuiltInSpeaker(
                audioMode = RootSessionRecoveryPolicy.AUDIO_MODE_NORMAL,
                connectedOutputTypes = intArrayOf(
                    OutputDeviceRoutingPolicy.TYPE_BUILTIN_SPEAKER,
                    OutputDeviceRoutingPolicy.TYPE_BLUETOOTH_A2DP
                )
            )
        )
        assertFalse(
            OutputDeviceRoutingPolicy.shouldPinToBuiltInSpeaker(
                audioMode = RootSessionRecoveryPolicy.AUDIO_MODE_NORMAL,
                connectedOutputTypes = intArrayOf(
                    OutputDeviceRoutingPolicy.TYPE_BUILTIN_SPEAKER,
                    OutputDeviceRoutingPolicy.TYPE_USB_HEADSET
                )
            )
        )
        assertTrue(OutputDeviceRoutingPolicy.shouldUseStereoMonitor(1))
        assertFalse(OutputDeviceRoutingPolicy.shouldUseStereoMonitor(2))

        val bufBytes = OutputDeviceRoutingPolicy.monitorBufferBytes(
            minBufferBytes = 4096,
            prebufferFrames = 23040,
            frameCount = 960,
            monitorChannels = 2
        )
        assertTrue(bufBytes >= (23040 + 960 * 4) * 2 * 2)
    }

    @Test
    fun outputDeviceRoutingPolicy_mutesLocalMonitorOnlyInCallsWithElevatedInjection() {
        assertTrue(
            OutputDeviceRoutingPolicy.shouldMuteLocalMonitorInCall(
                audioMode = RootSessionRecoveryPolicy.AUDIO_MODE_IN_COMMUNICATION,
                isElevatedInjectionActive = true,
                muteInCallEnabled = true
            )
        )
        assertTrue(
            OutputDeviceRoutingPolicy.shouldMuteLocalMonitorInCall(
                audioMode = RootSessionRecoveryPolicy.AUDIO_MODE_IN_CALL,
                isElevatedInjectionActive = true,
                muteInCallEnabled = true
            )
        )
        assertFalse(
            OutputDeviceRoutingPolicy.shouldMuteLocalMonitorInCall(
                audioMode = RootSessionRecoveryPolicy.AUDIO_MODE_NORMAL,
                isElevatedInjectionActive = true,
                muteInCallEnabled = true
            )
        )
        assertFalse(
            OutputDeviceRoutingPolicy.shouldMuteLocalMonitorInCall(
                audioMode = RootSessionRecoveryPolicy.AUDIO_MODE_RINGTONE,
                isElevatedInjectionActive = true,
                muteInCallEnabled = true
            )
        )
        assertFalse(
            OutputDeviceRoutingPolicy.shouldMuteLocalMonitorInCall(
                audioMode = RootSessionRecoveryPolicy.AUDIO_MODE_IN_COMMUNICATION,
                isElevatedInjectionActive = false,
                muteInCallEnabled = true
            )
        )
        assertFalse(
            OutputDeviceRoutingPolicy.shouldMuteLocalMonitorInCall(
                audioMode = RootSessionRecoveryPolicy.AUDIO_MODE_IN_COMMUNICATION,
                isElevatedInjectionActive = true,
                muteInCallEnabled = false
            )
        )
    }

    @Test
    fun callMonitorMode_resolvesHeadsetAutoUnmuteSpeakerLevelsAndHeadroom() {
        // Cycles deterministically MUTE -> LOW -> FULL -> MUTE
        assertEquals(CallMonitorMode.LOW, CallMonitorMode.MUTE.next())
        assertEquals(CallMonitorMode.FULL, CallMonitorMode.LOW.next())
        assertEquals(CallMonitorMode.MUTE, CallMonitorMode.FULL.next())
        assertEquals(CallMonitorMode.LOW, CallMonitorMode.fromKey("unknown"))
        assertEquals(CallMonitorMode.LOW, CallMonitorMode.fromKey("low"))

        // Wired/USB/BT headsets always hear at 1.0f even when Call Monitor is MUTE
        assertTrue(
            OutputDeviceRoutingPolicy.hasExternalHeadset(
                intArrayOf(OutputDeviceRoutingPolicy.TYPE_BUILTIN_SPEAKER, OutputDeviceRoutingPolicy.TYPE_WIRED_HEADSET)
            )
        )
        assertFalse(
            OutputDeviceRoutingPolicy.hasExternalHeadset(
                intArrayOf(OutputDeviceRoutingPolicy.TYPE_BUILTIN_SPEAKER, OutputDeviceRoutingPolicy.TYPE_BUILTIN_EARPIECE)
            )
        )
        assertEquals(
            1.0f,
            OutputDeviceRoutingPolicy.resolveCallMonitorGain(
                audioMode = RootSessionRecoveryPolicy.AUDIO_MODE_IN_COMMUNICATION,
                isElevatedInjectionActive = true,
                mode = CallMonitorMode.MUTE,
                hasExternalHeadset = true
            ),
            1e-5f
        )

        // Phone speaker during live VoIP/game call respects MUTE (0f), LOW (0.22f), FULL (1f)
        assertEquals(
            0f,
            OutputDeviceRoutingPolicy.resolveCallMonitorGain(
                audioMode = RootSessionRecoveryPolicy.AUDIO_MODE_IN_COMMUNICATION,
                isElevatedInjectionActive = true,
                mode = CallMonitorMode.MUTE,
                hasExternalHeadset = false
            ),
            1e-5f
        )
        assertEquals(
            0.22f,
            OutputDeviceRoutingPolicy.resolveCallMonitorGain(
                audioMode = RootSessionRecoveryPolicy.AUDIO_MODE_IN_COMMUNICATION,
                isElevatedInjectionActive = true,
                mode = CallMonitorMode.LOW,
                hasExternalHeadset = false
            ),
            1e-5f
        )
        assertEquals(
            1.0f,
            OutputDeviceRoutingPolicy.resolveCallMonitorGain(
                audioMode = RootSessionRecoveryPolicy.AUDIO_MODE_IN_CALL,
                isElevatedInjectionActive = true,
                mode = CallMonitorMode.FULL,
                hasExternalHeadset = false
            ),
            1e-5f
        )

        // Outside calls or in Speaker Mode, always 1.0f
        assertEquals(
            1.0f,
            OutputDeviceRoutingPolicy.resolveCallMonitorGain(
                audioMode = RootSessionRecoveryPolicy.AUDIO_MODE_NORMAL,
                isElevatedInjectionActive = true,
                mode = CallMonitorMode.MUTE,
                hasExternalHeadset = false
            ),
            1e-5f
        )
        assertEquals(
            1.0f,
            OutputDeviceRoutingPolicy.resolveCallMonitorGain(
                audioMode = RootSessionRecoveryPolicy.AUDIO_MODE_IN_COMMUNICATION,
                isElevatedInjectionActive = false,
                mode = CallMonitorMode.MUTE,
                hasExternalHeadset = false
            ),
            1e-5f
        )

        // VoIP/game uplink keeps full 1.0f parity with voice notes across all audio modes
        assertEquals(
            1.0f,
            OutputDeviceRoutingPolicy.voipUplinkHeadroomScalar(
                audioMode = RootSessionRecoveryPolicy.AUDIO_MODE_IN_COMMUNICATION,
                isElevatedActive = true
            ),
            1e-5f
        )
        assertEquals(
            1.0f,
            OutputDeviceRoutingPolicy.voipUplinkHeadroomScalar(
                audioMode = RootSessionRecoveryPolicy.AUDIO_MODE_IN_CALL,
                isElevatedActive = true
            ),
            1e-5f
        )
        assertEquals(
            1.0f,
            OutputDeviceRoutingPolicy.voipUplinkHeadroomScalar(
                audioMode = RootSessionRecoveryPolicy.AUDIO_MODE_NORMAL,
                isElevatedActive = true
            ),
            1e-5f
        )
        assertEquals(
            1.0f,
            OutputDeviceRoutingPolicy.voipUplinkHeadroomScalar(
                audioMode = RootSessionRecoveryPolicy.AUDIO_MODE_IN_COMMUNICATION,
                isElevatedActive = false
            ),
            1e-5f
        )

        assertEquals(0f, OutputDeviceRoutingPolicy.resolveUplinkVolumeScalar(-0.2f), 1e-5f)
        assertEquals(0.85f, OutputDeviceRoutingPolicy.resolveUplinkVolumeScalar(0.85f), 1e-5f)
        assertEquals(1.0f, OutputDeviceRoutingPolicy.resolveUplinkVolumeScalar(1.5f), 1e-5f)
    }
}

