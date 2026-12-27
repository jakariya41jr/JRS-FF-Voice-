package com.example

import com.example.audio.AudioCaptureAttachmentPolicy
import com.example.audio.AudioCapturePresetPolicy
import com.example.audio.InjectionMode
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

        // API < 24 with UID exclusion: VOICE_RECOGNITION then MIC, DEFAULT (no CAMCORDER)
        assertArrayEquals(
            intArrayOf(
                AudioCapturePresetPolicy.SOURCE_VOICE_RECOGNITION,
                AudioCapturePresetPolicy.SOURCE_MIC,
                AudioCapturePresetPolicy.SOURCE_DEFAULT
            ),
            AudioCapturePresetPolicy.buildMicCaptureFallbackOrder(apiLevel = 23, excludeUidApplied = true)
        )

        // API >= 24 with UID exclusion: full safe order without CAMCORDER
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
        assertFalse(AudioCaptureAttachmentPolicy.isRoutableCaptureSource(AudioCapturePresetPolicy.SOURCE_CAMCORDER))
        assertFalse(AudioCaptureAttachmentPolicy.isRoutableCaptureSource(AudioCapturePresetPolicy.SOURCE_DEFAULT))

        assertTrue(AudioCaptureAttachmentPolicy.shouldWaitForCaptureSession(isElevatedActive = true, activeSources = intArrayOf()))
        assertTrue(AudioCaptureAttachmentPolicy.shouldWaitForCaptureSession(isElevatedActive = true, activeSources = intArrayOf(AudioCapturePresetPolicy.SOURCE_CAMCORDER)))
        assertFalse(AudioCaptureAttachmentPolicy.shouldWaitForCaptureSession(isElevatedActive = true, activeSources = intArrayOf(AudioCapturePresetPolicy.SOURCE_MIC)))
        assertFalse(AudioCaptureAttachmentPolicy.shouldWaitForCaptureSession(isElevatedActive = true, activeSources = intArrayOf(AudioCapturePresetPolicy.SOURCE_VOICE_COMMUNICATION)))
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
    fun rootPolicyPresetAttempts_expandsSafelyWithExcludeUidAndOmitsCamcorder() {
        val withExcl = AudioCapturePresetPolicy.buildRootPolicyPresetAttempts(excludeUidApplied = true)
        assertEquals(3, withExcl.size)
        assertArrayEquals(
            intArrayOf(
                AudioCapturePresetPolicy.SOURCE_MIC,
                AudioCapturePresetPolicy.SOURCE_VOICE_COMMUNICATION,
                AudioCapturePresetPolicy.SOURCE_DEFAULT,
                AudioCapturePresetPolicy.SOURCE_VOICE_RECOGNITION,
                AudioCapturePresetPolicy.SOURCE_UNPROCESSED
            ),
            withExcl[0]
        )
        withExcl.forEach { attempt ->
            assertFalse(attempt.contains(AudioCapturePresetPolicy.SOURCE_CAMCORDER))
        }

        val withoutExcl = AudioCapturePresetPolicy.buildRootPolicyPresetAttempts(excludeUidApplied = false)
        assertEquals(2, withoutExcl.size)
        assertArrayEquals(
            intArrayOf(
                AudioCapturePresetPolicy.SOURCE_MIC,
                AudioCapturePresetPolicy.SOURCE_VOICE_COMMUNICATION,
                AudioCapturePresetPolicy.SOURCE_DEFAULT
            ),
            withoutExcl[0]
        )
        withoutExcl.forEach { attempt ->
            assertFalse(attempt.contains(AudioCapturePresetPolicy.SOURCE_VOICE_RECOGNITION))
            assertFalse(attempt.contains(AudioCapturePresetPolicy.SOURCE_UNPROCESSED))
            assertFalse(attempt.contains(AudioCapturePresetPolicy.SOURCE_CAMCORDER))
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
        assertTrue(oem.startsWith("OEM/AudioPolicy rejection (code=-1):"))

        val sdk = com.example.audio.RootPolicyDiagnostics.classifyExcludeUidFailure(
            sdkInt = 27,
            detail = "AudioMixingRule UID exclusion requires Android 9+"
        )
        assertTrue(sdk.startsWith("SDK check (SDK=27):"))
    }

    @Test
    fun rootPolicyDiagnostics_buildsCompatibleFallbackMixAfterExcludeUid() {
        val plan = com.example.audio.RootPolicyDiagnostics.buildMixRuleAttempts(probeExcludeUidApplied = true)
        assertEquals(5, plan.size)
        assertTrue(plan[0].excludeUid)
        assertTrue(plan[1].excludeUid)
        assertTrue(plan[2].excludeUid)
        assertFalse(plan[3].excludeUid)
        assertFalse(plan[4].excludeUid)
        assertFalse(plan[3].presets.contains(AudioCapturePresetPolicy.SOURCE_VOICE_RECOGNITION))
        assertFalse(plan[3].presets.contains(AudioCapturePresetPolicy.SOURCE_UNPROCESSED))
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
}

