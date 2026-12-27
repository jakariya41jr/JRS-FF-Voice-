package com.example

import com.example.audio.ClipPcmFormatter
import com.example.audio.PcmResampler
import com.example.audio.ReservedPcmRingBuffer
import com.example.audio.StreamingLinearResampler
import com.example.audio.UnderrunGuardrail
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class ClipPcmPipelineTest {

    @Test
    fun reservedRingBuffer_wrapsAroundAndPreservesStereoAlignment() {
        val ring = ReservedPcmRingBuffer(requestedCapacitySamples = 128, channels = 2)
        assertEquals(128, ring.capacitySamples)

        // Write odd count -> aligned down to stereo pair (10 samples)
        val first = ShortArray(11) { (it + 1).toShort() }
        assertEquals(10, ring.write(first, 0, first.size))
        assertEquals(10, ring.availableSamples)

        // Read 6 samples, write 120 to force wrap-around across ring boundary
        val outA = ShortArray(6)
        assertEquals(6, ring.readInto(outA, 0, 6))
        assertArrayEquals(shortArrayOf(1, 2, 3, 4, 5, 6), outA)

        val second = ShortArray(120) { (100 + it).toShort() }
        assertEquals(120, ring.write(second, 0, second.size))
        assertEquals(124, ring.availableSamples)

        val drained = ShortArray(124)
        assertEquals(124, ring.readInto(drained, 0, 124))
        assertArrayEquals(shortArrayOf(7, 8, 9, 10), drained.copyOfRange(0, 4))
        assertArrayEquals(second, drained.copyOfRange(4, 124))
        assertEquals(0, ring.availableSamples)
    }

    @Test
    fun reservedRingBuffer_waitForPrebufferReturnsTrueOnTargetOrEos() {
        val ring = ReservedPcmRingBuffer(requestedCapacitySamples = 9600, channels = 1)
        val writer = Thread {
            Thread.sleep(25L)
            ring.write(ShortArray(1000) { 42 }, 0, 1000)
            ring.markEndOfStream()
        }
        writer.start()

        val ready = ring.waitForPrebufferOrEos(targetSamples = 2000, timeoutMs = 400L)
        writer.join(400L)
        assertTrue(ready)
        assertTrue(ring.isEndOfStream)
        assertEquals(1000, ring.availableSamples)
    }

    @Test
    fun underrunGuardrail_fadesOutSmoothlyAndRampsBackInWithoutHardDrops() {
        val rate = 48000
        val frameSize = ClipPcmFormatter.frameSamples(rate, 1, 20) // 960 samples
        val guardrail = UnderrunGuardrail(sampleRate = rate, channels = 1)

        // Feed a loud valid frame ending at amplitude +16000
        val loud = ShortArray(frameSize) { 16000 }
        guardrail.onValidSamples(loud, frameSize)
        assertEquals(0L, guardrail.underrunEvents)

        // Simulate a brief underrun: first fade frame must taper smoothly from 16000 toward 0 (not jump to 0!)
        val decay1 = ShortArray(frameSize)
        guardrail.fillUnderrunFade(decay1, validSamples = 0, totalSamples = frameSize, countAsUnderrun = true)
        assertEquals(1L, guardrail.underrunEvents)
        assertTrue("Expected non-zero smooth decay head, got ${decay1[0]}", decay1[0] > 14000)
        assertTrue("Expected decay downward across frame", decay1[frameSize - 1] < decay1[0])

        // Second fade frame completes the 32ms decay cleanly to 0
        val decay2 = ShortArray(frameSize)
        guardrail.fillUnderrunFade(decay2, validSamples = 0, totalSamples = frameSize, countAsUnderrun = false)
        assertEquals(0.toShort(), decay2[frameSize - 1])

        // Audio resumes: brief fade-in ramp prevents a pop/click at sample 0
        val resumed = ShortArray(frameSize) { 16000 }
        guardrail.onValidSamples(resumed, frameSize)
        assertTrue("Expected soft fade-in start, got ${resumed[0]}", resumed[0] in 0..2000)
        assertEquals(16000.toShort(), resumed[frameSize - 1])
    }

    @Test
    fun streamingLinearResampler_preservesContinuousPhaseAcrossChunks() {
        val srcRate = 44100
        val dstRate = 48000
        val totalMonoFrames = 4410 // 100ms
        val stereo = ShortArray(totalMonoFrames * 2)
        for (i in 0 until totalMonoFrames) {
            val v = (sin(2.0 * PI * 440.0 * i / srcRate) * 14000.0).toInt().toShort()
            stereo[i * 2] = v
            stereo[i * 2 + 1] = v
        }

        val singlePass = PcmResampler.toMonoAndResample(stereo, stereo.size, srcRate, 2, dstRate)

        val resampler = StreamingLinearResampler(srcRate, 2, dstRate)
        val chunkedOut = ArrayList<Short>()
        val chunkSize = 512 * 2 // 512 stereo frames per chunk
        var offset = 0
        while (offset < stereo.size) {
            val take = minOf(chunkSize, stereo.size - offset)
            val part = stereo.copyOfRange(offset, offset + take)
            val res = resampler.processChunk(part, part.size)
            for (s in res) chunkedOut.add(s)
            offset += take
        }

        assertTrue(
            "Expected matching output length within 4 samples, got ${chunkedOut.size} vs ${singlePass.size}",
            abs(chunkedOut.size - singlePass.size) <= 4
        )
        // Verify smooth continuity across every chunk boundary (no phase-reset spikes)
        var maxStep = 0
        for (i in 1 until chunkedOut.size) {
            val diff = abs(chunkedOut[i].toInt() - chunkedOut[i - 1].toInt())
            if (diff > maxStep) maxStep = diff
        }
        assertTrue("Expected smooth 440Hz waveform without boundary clicks, maxStep=$maxStep", maxStep < 1200)
    }

    @Test
    fun clipPcmFormatter_shapesSoftEdgesAndPadsLeadAndTail() {
        val rate = 48000
        val tone = ShortArray(rate / 10) { 12000 } // 100ms constant level

        ClipPcmFormatter.applySoftEdges(tone, tone.size, rate, channels = 1)
        assertTrue("Expected soft fade-in head, got ${tone[0]}", tone[0] < 1000)
        assertEquals("Expected untouched center peak", 12000.toShort(), tone[tone.size / 2])
        assertTrue("Expected soft fade-out tail, got ${tone.last()}", tone.last() < 1000)

        val padded = ClipPcmFormatter.padLeadAndTail(tone, tone.size, rate, channels = 1)
        val expectedLead = (rate * ClipPcmFormatter.CLIP_LEAD_IN_MS / 1000L).toInt()
        val expectedTail = (rate * ClipPcmFormatter.CLIP_TAIL_PADDING_MS / 1000L).toInt()
        assertEquals(expectedLead + tone.size + expectedTail, padded.size)
        assertEquals(0.toShort(), padded[0])
        assertEquals(0.toShort(), padded[padded.size - 1])
        assertEquals(12000.toShort(), padded[expectedLead + tone.size / 2])
    }

    @Test
    fun softLimitNormalized_passesLinearBelowThresholdAndLimitsPeaksSmoothly() {
        assertEquals(0.4f, com.example.audio.PcmLimiterMath.softLimitNormalized(0.4f, 0.85f), 1e-5f)
        assertEquals(-0.75f, com.example.audio.PcmLimiterMath.softLimitNormalized(-0.75f, 0.85f), 1e-5f)

        val loudPos = com.example.audio.PcmLimiterMath.softLimitNormalized(1.5f, 0.85f)
        val loudNeg = com.example.audio.PcmLimiterMath.softLimitNormalized(-1.5f, 0.85f)
        assertTrue("Expected positive peak smoothly compressed below 1.0, got $loudPos", loudPos > 0.86f && loudPos < 1.0f)
        assertEquals(-loudPos, loudNeg, 1e-5f)
        assertTrue("Expected higher input to stay strictly higher before saturation", com.example.audio.PcmLimiterMath.softLimitNormalized(1.2f, 0.85f) < loudPos)
    }

    @Test
    fun pcmLoudnessNormalizer_balancesQuietAndHotClipsToTargetRms() {
        val rate = 48000
        // Quiet -30 dBFS tone (~1000 amplitude) with leading/trailing silence
        val quietClip = ShortArray(rate / 2)
        for (i in rate / 8 until (rate * 3) / 8) {
            quietClip[i] = (sin(2.0 * PI * 440.0 * i / rate) * 1000.0).toInt().toShort()
        }
        val quietAnalysis = com.example.audio.PcmLoudnessNormalizer.analyzeNormalizedGain(
            samples = quietClip,
            sampleRate = rate,
            channels = 1,
            normalizeEnabled = true
        )
        assertTrue("Quiet clip should receive positive boost, got ${quietAnalysis.appliedGainDb} dB", quietAnalysis.appliedGainDb > 6.0f)

        // Hot clip near 0 dBFS
        val hotClip = ShortArray(rate / 4) { i ->
            (sin(2.0 * PI * 440.0 * i / rate) * 32000.0).toInt().toShort()
        }
        val hotAnalysis = com.example.audio.PcmLoudnessNormalizer.analyzeNormalizedGain(
            samples = hotClip,
            sampleRate = rate,
            channels = 1,
            normalizeEnabled = true
        )
        assertTrue("Hot clip should be attenuated, got ${hotAnalysis.appliedGainDb} dB", hotAnalysis.appliedGainDb < -3.0f)
    }

    @Test
    fun streamingLoudnessNormalizer_smoothlyConvergesWithoutJumping() {
        val rate = 48000
        val normalizer = com.example.audio.StreamingLoudnessNormalizer(sampleRate = rate, channels = 1, normalizeEnabled = true)
        val chunkSize = 2048
        repeat(5) {
            val quietChunk = ShortArray(chunkSize) { i ->
                (sin(2.0 * PI * 220.0 * i / rate) * 1200.0).toInt().toShort()
            }
            val before = normalizer.currentAppliedGainDb()
            normalizer.applyChunk(quietChunk, quietChunk.size)
            val after = normalizer.currentAppliedGainDb()
            assertTrue("Gain should slew smoothly upwards (before=$before, after=$after)", after > before && (after - before) < 1.5f)
        }
    }

    @Test
    fun uplinkLimiterWithTelemetry_capsAtMinus1DbfsAndReportsGainReduction() {
        val limiter = com.example.audio.UplinkLimiterWithTelemetry()
        val count = 960
        val hotClip = ShortArray(count) { 26000 }
        val hotMic = ShortArray(count) { 22000 }
        val mixed = ShortArray(count)

        limiter.processMix(hotClip, hotMic, mixed, count)
        val snap = limiter.snapshotAndReset()
        val maxAbs = mixed.maxOf { abs(it.toInt()) }
        val ceilingShort = (com.example.audio.UplinkLimiterWithTelemetry.DEFAULT_CEILING_LINEAR * 32767f).toInt() + 1

        assertTrue("Expected mixed peak ($maxAbs) <= -1.0 dBFS ceiling ($ceilingShort)", maxAbs <= ceilingShort)
        assertTrue("Expected measurable gain reduction in dB, got ${snap.peakGainReductionDb}", snap.peakGainReductionDb > 2.0f)
        assertEquals(count.toLong(), snap.limitedSamples)
    }

    @Test
    fun streamRawPcmWavFallback_decodesUncompressedWavAccurately() {
        val tempFile = java.nio.file.Files.createTempFile("jrs_wav_fallback_", ".wav").toFile()
        try {
            val sampleRate = 48000
            val channels = 2
            val frameCount = 480
            val srcSamples = ShortArray(frameCount * channels) { idx ->
                val sign = if (idx % 2 == 0) 1 else -1
                (sign * ((idx * 17) % 20000)).toShort()
            }
            val wrote = com.example.audio.PcmAudioDecoder.writeFullPcmShortsToWav(
                destWavFile = tempFile,
                samples = srcSamples,
                sampleCount = srcSamples.size,
                sampleRate = sampleRate,
                channelCount = channels
            )
            assertTrue("Expected WAV write to succeed", wrote)

            var gotRate = 0
            var gotChannels = 0
            var gotDurationMs = 0L
            val decoded = ArrayList<Short>(srcSamples.size)

            val info = com.example.audio.PcmAudioDecoder.streamRawPcmWavFallback(
                file = tempFile,
                isCancelled = { false },
                onFormatReady = { sr, ch, dur ->
                    gotRate = sr
                    gotChannels = ch
                    gotDurationMs = dur
                },
                onPcmChunk = { chunk, count, _ ->
                    for (i in 0 until count) {
                        decoded.add(chunk[i])
                    }
                }
            )

            assertTrue("Expected non-null DecodedPcmInfo", info != null)
            assertEquals(sampleRate, gotRate)
            assertEquals(channels, gotChannels)
            assertEquals(10L, gotDurationMs)
            assertEquals(frameCount.toLong(), info!!.totalFrames)
            assertArrayEquals(srcSamples, decoded.toShortArray())
        } finally {
            tempFile.delete()
        }
    }
}

