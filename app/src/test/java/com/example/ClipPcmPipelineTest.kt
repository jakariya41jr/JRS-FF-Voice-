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
        assertTrue("Quiet clip should receive steady positive boost (<= +6 dB), got ${quietAnalysis.appliedGainDb} dB", quietAnalysis.appliedGainDb in 5.5f..6.01f)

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
    fun streamingLoudnessNormalizer_keepsConstantSteadyGainWithoutPumping() {
        val rate = 48000
        val normalizer = com.example.audio.StreamingLoudnessNormalizer(
            sampleRate = rate,
            channels = 1,
            userGainDb = 2.0f,
            normalizeEnabled = true
        )
        val initialGain = normalizer.currentAppliedGainDb()
        assertEquals(2.0f, initialGain, 1e-4f)

        val chunkSize = 2048
        // Alternating very quiet and very loud chunks must NOT pump gain up or down
        repeat(6) { idx ->
            val amp = if (idx % 2 == 0) 900.0 else 28000.0
            val chunk = ShortArray(chunkSize) { i ->
                (sin(2.0 * PI * 220.0 * i / rate) * amp).toInt().toShort()
            }
            normalizer.applyChunk(chunk, chunk.size)
            assertEquals(initialGain, normalizer.currentAppliedGainDb(), 1e-5f)
        }
    }

    @Test
    fun pcmAudioDecoder_decodeRawPcmBytesToShorts_handlesFloat8Bit24Bit32BitAndSurround() {
        // Float PCM: [0.0f, 0.5f, -0.5f]
        val floatBuf = java.nio.ByteBuffer.allocate(12).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        floatBuf.putFloat(0.0f).putFloat(0.5f).putFloat(-0.5f)
        val fromFloat = com.example.audio.PcmAudioDecoder.decodeRawPcmBytesToShorts(floatBuf.array(), pcmEncoding = 4, srcChannels = 1)
        assertEquals(3, fromFloat.size)
        assertEquals(0.toShort(), fromFloat[0])
        assertTrue(fromFloat[1] in 16380..16385)
        assertTrue(fromFloat[2] in -16385..-16380)

        // Unsigned 8-bit PCM: [128, 255, 0]
        val from8 = com.example.audio.PcmAudioDecoder.decodeRawPcmBytesToShorts(
            byteArrayOf(128.toByte(), 255.toByte(), 0.toByte()),
            pcmEncoding = 3,
            srcChannels = 1
        )
        assertArrayEquals(shortArrayOf(0, 32512, -32768), from8)

        // 24-bit packed LE PCM: 0x004000 (+16384 in top 16 bits)
        val from24 = com.example.audio.PcmAudioDecoder.decodeRawPcmBytesToShorts(
            byteArrayOf(0x00, 0x00, 0x40),
            pcmEncoding = 21,
            srcChannels = 1
        )
        assertEquals(shortArrayOf(16384).toList(), from24.toList())

        // 32-bit LE PCM: 0x40000000 -> +16384
        val intBuf = java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        intBuf.putInt(0x40000000)
        val from32 = com.example.audio.PcmAudioDecoder.decodeRawPcmBytesToShorts(intBuf.array(), pcmEncoding = 22, srcChannels = 1)
        assertEquals(shortArrayOf(16384).toList(), from32.toList())

        // 6-channel surround downmix -> mono average
        val surround = java.nio.ByteBuffer.allocate(12).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (v in shortArrayOf(6000, 6000, 6000, 6000, 6000, 6000)) {
            surround.putShort(v)
        }
        val from6ch = com.example.audio.PcmAudioDecoder.decodeRawPcmBytesToShorts(surround.array(), pcmEncoding = 2, srcChannels = 6)
        assertArrayEquals(shortArrayOf(6000), from6ch)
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

    @Test
    fun pcmResampler_cubicInterpolationMatchesHighFreqSineAccurately() {
        val srcRate = 44100
        val dstRate = 48000
        val freq = 4000.0
        val srcFrames = 4410
        val src = ShortArray(srcFrames) { i ->
            (sin(2.0 * PI * freq * i / srcRate) * 16000.0).toInt().toShort()
        }
        val resampled = PcmResampler.toMonoAndResample(src, src.size, srcRate, 1, dstRate)
        // Skip small boundary window and verify RMS error against ideal 4kHz sine at 48kHz is tiny
        var errSq = 0.0
        var refSq = 0.0
        for (i in 16 until resampled.size - 16) {
            val expected = sin(2.0 * PI * freq * i / dstRate) * 16000.0
            val diff = resampled[i].toDouble() - expected
            errSq += diff * diff
            refSq += expected * expected
        }
        val snrDb = 10.0 * kotlin.math.log10(refSq / errSq.coerceAtLeast(1e-9))
        assertTrue("Expected cubic resampler SNR > 45 dB at 4kHz (44.1->48kHz), got $snrDb dB", snrDb > 45.0)
    }

    @Test
    fun rootUplinkFlowPolicy_locksPacingToRemoteBufferWithoutClockDrift() {
        // 48kHz: 14,400 samples reported = 300ms; +4800 sent since report (+100ms); -80ms elapsed -> 320ms effective
        val eff = com.example.audio.RootUplinkFlowPolicy.effectiveRemoteBufferMs(
            reportedBufferSamples = 14_400,
            samplesSentSinceReport = 4_800L,
            sampleRate = 48_000,
            elapsedSinceReportMs = 80L
        )
        assertEquals(320L, eff)

        val target = com.example.audio.RootUplinkFlowPolicy.TARGET_CUSHION_STREAM_MS
        assertEquals(400L, target)
        // Critically low cushion (< target - 220ms) triggers instant refill (0ms sleep)
        assertEquals(
            0L,
            com.example.audio.RootUplinkFlowPolicy.computeFrameSleepMs(
                frameMs = 20L,
                targetCushionMs = target,
                hasFreshReport = true,
                effectiveRemoteMs = target - 240L
            )
        )
        // Mildly low cushion uses smooth 16ms / 18ms pacing without zero-sleep bursts
        assertEquals(
            16L,
            com.example.audio.RootUplinkFlowPolicy.computeFrameSleepMs(
                frameMs = 20L,
                targetCushionMs = target,
                hasFreshReport = true,
                effectiveRemoteMs = target - 100L
            )
        )
        assertEquals(
            18L,
            com.example.audio.RootUplinkFlowPolicy.computeFrameSleepMs(
                frameMs = 20L,
                targetCushionMs = target,
                hasFreshReport = true,
                effectiveRemoteMs = target - 50L
            )
        )
        // Healthy cushion paces steadily at nominal 20ms
        assertEquals(
            20L,
            com.example.audio.RootUplinkFlowPolicy.computeFrameSleepMs(
                frameMs = 20L,
                targetCushionMs = target,
                hasFreshReport = true,
                effectiveRemoteMs = target
            )
        )
        // Excess cushion applies gentle 22ms / 24ms drain without starving local AudioTrack
        assertEquals(
            22L,
            com.example.audio.RootUplinkFlowPolicy.computeFrameSleepMs(
                frameMs = 20L,
                targetCushionMs = target,
                hasFreshReport = true,
                effectiveRemoteMs = target + 160L
            )
        )
        assertEquals(
            24L,
            com.example.audio.RootUplinkFlowPolicy.computeFrameSleepMs(
                frameMs = 20L,
                targetCushionMs = target,
                hasFreshReport = true,
                effectiveRemoteMs = target + 300L
            )
        )
        // Missing/stale report falls back to nominal 20ms pacing
        assertEquals(
            20L,
            com.example.audio.RootUplinkFlowPolicy.computeFrameSleepMs(
                frameMs = 20L,
                targetCushionMs = target,
                hasFreshReport = false,
                effectiveRemoteMs = 0L
            )
        )
        // Voice clip cushion matches stream cushion and low/empty remote buffer always fast-refills (0ms sleep)
        assertEquals(320L, ClipPcmFormatter.PREBUFFER_DURATION_MS)
        assertEquals(400L, com.example.audio.RootUplinkFlowPolicy.TARGET_CUSHION_CLIP_MS)
        assertEquals(
            0L,
            com.example.audio.RootUplinkFlowPolicy.computeFrameSleepMs(
                frameMs = 20L,
                targetCushionMs = 220L,
                hasFreshReport = true,
                effectiveRemoteMs = 0L
            )
        )
    }

    @Test
    fun localMonitorBufferPump_preservesAllSamplesAcrossBurstsAndJitter() {
        val sampleRate = 48_000
        val frameSamples = ClipPcmFormatter.frameSamples(sampleRate, 1, 20) // 960 mono samples
        val totalFrames = 30 // 600ms clip: 16 burst frames + 14 jittered frames
        val expected = ShortArray(totalFrames * frameSamples) { idx ->
            ((idx * 31) % 30_000 - 15_000).toShort()
        }
        val received = ArrayList<Short>(expected.size)
        val pump = com.example.audio.LocalMonitorBufferPump(
            sampleRate = sampleRate,
            channels = 1,
            frameSamples = frameSamples,
            bufferDurationMs = 2_000L
        )
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        pump.start(
            threadName = "TestMonitorWriter",
            prebufferMs = 120L,
            isCancelled = { cancelled.get() },
            writeBlockingFrame = { frame, count, _ ->
                // Simulate hardware AudioTrack blocking pace (~5ms per frame for fast test)
                Thread.sleep(5L)
                for (i in 0 until count) {
                    received.add(frame[i])
                }
                count
            }
        )

        // Burst-prime first 16 frames (320ms) with 0ms sleep — previously dropped via WRITE_NON_BLOCKING
        for (f in 0 until 16) {
            pump.enqueue(expected, f * frameSamples, frameSamples)
        }
        // Then push remaining frames with jitter mimicking Root BUF: pacing
        for (f in 16 until totalFrames) {
            if (f % 3 == 0) Thread.sleep(10L)
            pump.enqueue(expected, f * frameSamples, frameSamples)
        }

        pump.finishAndJoin(cancelled = false, normalTimeoutMs = 5_000L)

        assertEquals("Monitor pump must not drop any samples during bursts/jitter", 0L, pump.droppedSamples)
        assertEquals("All pushed frames must be reported as written", expected.size.toLong(), pump.writtenFrames())
        assertArrayEquals(expected, received.toShortArray())
    }

    @Test
    fun localMonitorBufferPump_cancelsPromptly() {
        val sampleRate = 48_000
        val frameSamples = ClipPcmFormatter.frameSamples(sampleRate, 1, 20)
        val pump = com.example.audio.LocalMonitorBufferPump(
            sampleRate = sampleRate,
            channels = 1,
            frameSamples = frameSamples
        )
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        pump.start(
            threadName = "TestMonitorCancel",
            prebufferMs = 160L,
            isCancelled = { cancelled.get() },
            writeBlockingFrame = { _, count, cancelCheck ->
                var waited = 0
                while (!cancelCheck() && waited < 200) {
                    Thread.sleep(5L)
                    waited += 5
                }
                if (cancelCheck()) 0 else count
            }
        )
        pump.enqueue(ShortArray(frameSamples) { 1234 }, 0, frameSamples)
        val startMs = System.currentTimeMillis()
        cancelled.set(true)
        pump.finishAndJoin(cancelled = true, cancelTimeoutMs = 400L)
        val elapsedMs = System.currentTimeMillis() - startMs
        assertTrue("Expected prompt cancel (< 500ms), took ${elapsedMs}ms", elapsedMs < 500L)
    }

    @Test
    fun independentMonitorRing_hasHeadroomOverUplinkAndStaysSmoothDuringUplinkJitter() {
        assertTrue(
            "Monitor ring buffer must have >= uplink ring buffer headroom",
            ClipPcmFormatter.MONITOR_RING_BUFFER_DURATION_MS >= ClipPcmFormatter.RING_BUFFER_DURATION_MS
        )
        val rate = 48_000
        val frameSamples = ClipPcmFormatter.frameSamples(rate, 1, 20) // 960
        val totalFrames = 40 // 800ms
        val expected = ShortArray(totalFrames * frameSamples) { i ->
            ((i * 19) % 24_000 - 12_000).toShort()
        }

        val uplinkRing = ReservedPcmRingBuffer(ClipPcmFormatter.durationSamples(rate, 1, 400L), channels = 1)
        val monitorRing = ReservedPcmRingBuffer(ClipPcmFormatter.durationSamples(rate, 1, 1000L), channels = 1)

        val producer = Thread {
            for (f in 0 until totalFrames) {
                val chunk = expected.copyOfRange(f * frameSamples, (f + 1) * frameSamples)
                monitorRing.write(chunk, 0, frameSamples, blockUntilSpaceMs = 0L)
                uplinkRing.write(chunk, 0, frameSamples, blockUntilSpaceMs = 200L)
            }
            monitorRing.markEndOfStream()
            uplinkRing.markEndOfStream()
        }
        val received = ArrayList<Short>(expected.size)
        val monitorConsumer = Thread {
            val buf = ShortArray(frameSamples)
            monitorRing.waitForPrebufferOrEos(frameSamples * 4, timeoutMs = 400L)
            while (true) {
                val r = monitorRing.readInto(buf, 0, frameSamples)
                if (r > 0) {
                    for (i in 0 until r) received.add(buf[i])
                    Thread.sleep(3L)
                } else if (monitorRing.isEndOfStream) {
                    break
                } else {
                    Thread.sleep(2L)
                }
            }
        }
        val slowUplinkConsumer = Thread {
            val buf = ShortArray(frameSamples)
            while (true) {
                val r = uplinkRing.readInto(buf, 0, frameSamples)
                if (r > 0) {
                    // Simulate Root BUF: slowdown + su pipe stall
                    Thread.sleep(8L)
                } else if (uplinkRing.isEndOfStream) {
                    break
                } else {
                    Thread.sleep(2L)
                }
            }
        }

        producer.start()
        monitorConsumer.start()
        slowUplinkConsumer.start()

        producer.join(5_000L)
        monitorConsumer.join(5_000L)
        slowUplinkConsumer.join(5_000L)

        assertEquals("Independent monitor ring must drop zero samples", 0L, monitorRing.droppedSamplesTotal)
        assertArrayEquals(expected, received.toShortArray())
    }
}


