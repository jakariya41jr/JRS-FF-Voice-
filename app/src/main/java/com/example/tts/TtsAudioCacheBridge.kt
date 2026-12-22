package com.example.tts

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume

/**
 * Bridges synthesized Gemini audio bytes (or optional offline Android TextToSpeech fallback)
 * into clean temporary WAV files inside `cacheDir/jrs_tts_cache/` so every TTS playback
 * flows through the existing SoundEngine PCM + RootAudioInjectorClient pipeline.
 */
class TtsAudioCacheBridge(context: Context) {
    private val appContext = context.applicationContext
    private val cacheFolder: File
        get() = File(appContext.cacheDir, TTS_CACHE_DIR).apply { mkdirs() }

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var localTts: TextToSpeech? = null

    @Volatile
    private var localTtsReady = false

    fun writeGeminiAudioToWavFile(audioBytes: ByteArray, mimeType: String): File? {
        if (audioBytes.isEmpty()) return null
        pruneOldCacheFiles()
        val wavBytes = if (isAlreadyWavContainer(audioBytes) || isCompressedAudioContainer(audioBytes, mimeType)) {
            audioBytes
        } else {
            val sampleRate = parseSampleRateFromMime(mimeType)
            wrapPcm16MonoToWav(pcmData = audioBytes, sampleRate = sampleRate, channels = 1)
        }
        val ext = when {
            isAlreadyWavContainer(wavBytes) -> "wav"
            mimeType.contains("mpeg", ignoreCase = true) || mimeType.contains("mp3", ignoreCase = true) -> "mp3"
            mimeType.contains("ogg", ignoreCase = true) -> "ogg"
            else -> "wav"
        }
        val outFile = File(cacheFolder, "tts_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.$ext")
        return runCatching {
            FileOutputStream(outFile).use { fos ->
                fos.write(wavBytes)
                fos.flush()
            }
            if (outFile.exists() && outFile.length() > 44L) outFile else null
        }.getOrNull()
    }

    /**
     * Synthesizes text locally using Android's on-device TextToSpeech engine directly to a WAV
     * file so it routes through the exact same SoundEngine root injection & My Voice pipeline.
     * Safe Looper / main-thread guard ensures zero crashes on background calls.
     */
    suspend fun synthesizeWithAndroidFallback(
        text: String,
        profile: TtsVoiceProfile
    ): File? {
        val clean = VerbatimPromptBuilder.sanitizeInputText(text)
        if (clean.isEmpty()) return null
        val tts = ensureLocalTtsInitialized() ?: return null

        pruneOldCacheFiles()
        val targetFile = File(cacheFolder, "fallback_${System.currentTimeMillis()}.wav")
        val utteranceId = "jrs_fb_${UUID.randomUUID()}"

        return suspendCancellableCoroutine { cont ->
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}

                override fun onDone(id: String?) {
                    if (id == utteranceId && cont.isActive) {
                        val valid = targetFile.exists() && targetFile.length() > 44L
                        cont.resume(if (valid) targetFile else null)
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) {
                    if (id == utteranceId && cont.isActive) {
                        runCatching { targetFile.delete() }
                        cont.resume(null)
                    }
                }

                override fun onError(id: String?, errorCode: Int) {
                    if (id == utteranceId && cont.isActive) {
                        runCatching { targetFile.delete() }
                        cont.resume(null)
                    }
                }
            })

            val dispatchBlock = Runnable {
                runCatching {
                    val preferredLocale = selectBestLocale(tts, clean)
                    tts.language = preferredLocale
                    tts.setPitch(profile.androidFallbackPitch)
                    tts.setSpeechRate(profile.androidFallbackRate)
                    runCatching {
                        android.util.Log.d(
                            "JrsGeminiTts",
                            "Offline TTS fallback profile=${profile.displayName} boundVoice=${TtsVoiceProfile.boundVoiceNameFor(profile)} pitch=${profile.androidFallbackPitch} rate=${profile.androidFallbackRate}"
                        )
                    }
                    val params = Bundle().apply {
                        putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, utteranceId)
                    }
                    val res = tts.synthesizeToFile(clean, params, targetFile, utteranceId)
                    if (res != TextToSpeech.SUCCESS && cont.isActive) {
                        runCatching { targetFile.delete() }
                        cont.resume(null)
                    }
                }.onFailure {
                    if (cont.isActive) {
                        runCatching { targetFile.delete() }
                        cont.resume(null)
                    }
                }
            }

            if (Looper.myLooper() == Looper.getMainLooper()) {
                dispatchBlock.run()
            } else {
                mainHandler.post(dispatchBlock)
            }

            cont.invokeOnCancellation {
                runCatching { targetFile.delete() }
            }
        }
    }

    private suspend fun ensureLocalTtsInitialized(): TextToSpeech? {
        localTts?.let { existing ->
            if (localTtsReady) return existing
        }
        return suspendCancellableCoroutine { cont ->
            val initTask = Runnable {
                try {
                    var instance: TextToSpeech? = null
                    instance = TextToSpeech(appContext) { status ->
                        val ok = status == TextToSpeech.SUCCESS
                        localTtsReady = ok
                        if (ok) {
                            localTts = instance
                        } else {
                            runCatching { instance?.shutdown() }
                        }
                        if (cont.isActive) {
                            cont.resume(if (ok) instance else null)
                        }
                    }
                } catch (_: Throwable) {
                    localTtsReady = false
                    if (cont.isActive) cont.resume(null)
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                initTask.run()
            } else {
                mainHandler.post(initTask)
            }
        }
    }

    private fun selectBestLocale(tts: TextToSpeech, text: String): Locale {
        val hasBengali = text.any { ch -> ch in '\u0980'..'\u09FF' }
        val candidates = if (hasBengali) {
            listOf(Locale("bn", "BD"), Locale("bn", "IN"), Locale.US)
        } else {
            listOf(Locale.US, Locale("bn", "BD"))
        }
        for (locale in candidates) {
            val avail = runCatching { tts.isLanguageAvailable(locale) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
            if (avail >= TextToSpeech.LANG_AVAILABLE) {
                return locale
            }
        }
        return Locale.getDefault()
    }

    fun pruneOldCacheFiles() {
        runCatching {
            val files = cacheFolder.listFiles()?.sortedByDescending { it.lastModified() }.orEmpty()
            if (files.size > MAX_CACHE_FILES) {
                files.drop(MAX_CACHE_FILES).forEach { runCatching { it.delete() } }
            }
        }
    }

    fun dispose() {
        runCatching {
            localTts?.stop()
            localTts?.shutdown()
        }
        localTts = null
        localTtsReady = false
    }

    companion object {
        private const val TTS_CACHE_DIR = "jrs_tts_cache"
        private const val MAX_CACHE_FILES = 6
        const val DEFAULT_PCM_SAMPLE_RATE = 24000

        fun parseSampleRateFromMime(mimeType: String?): Int {
            if (mimeType.isNullOrBlank()) return DEFAULT_PCM_SAMPLE_RATE
            val match = Regex("rate\\s*=\\s*(\\d{4,6})", RegexOption.IGNORE_CASE).find(mimeType)
            val parsed = match?.groupValues?.getOrNull(1)?.toIntOrNull() ?: DEFAULT_PCM_SAMPLE_RATE
            return parsed.coerceIn(8000, 96000)
        }

        fun isAlreadyWavContainer(bytes: ByteArray): Boolean {
            if (bytes.size < 12) return false
            val riff = bytes[0] == 'R'.code.toByte() &&
                bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() &&
                bytes[3] == 'F'.code.toByte()
            val wave = bytes[8] == 'W'.code.toByte() &&
                bytes[9] == 'A'.code.toByte() &&
                bytes[10] == 'V'.code.toByte() &&
                bytes[11] == 'E'.code.toByte()
            return riff && wave
        }

        private fun isCompressedAudioContainer(bytes: ByteArray, mimeType: String): Boolean {
            val lower = mimeType.lowercase()
            if (lower.contains("mp3") || lower.contains("mpeg") || lower.contains("ogg") || lower.contains("opus")) {
                return true
            }
            if (bytes.size >= 4) {
                val isOgg = bytes[0] == 'O'.code.toByte() && bytes[1] == 'g'.code.toByte() &&
                    bytes[2] == 'g'.code.toByte() && bytes[3] == 'S'.code.toByte()
                val isId3 = bytes[0] == 'I'.code.toByte() && bytes[1] == 'D'.code.toByte() && bytes[2] == '3'.code.toByte()
                if (isOgg || isId3) return true
            }
            return false
        }

        /**
         * Wraps signed 16-bit little-endian PCM bytes into a standard RIFF WAV container.
         */
        fun wrapPcm16MonoToWav(
            pcmData: ByteArray,
            sampleRate: Int = DEFAULT_PCM_SAMPLE_RATE,
            channels: Int = 1,
            bitsPerSample: Int = 16
        ): ByteArray {
            val safeRate = sampleRate.coerceIn(8000, 96000)
            val alignedSize = pcmData.size - (pcmData.size % 2)
            val byteRate = safeRate * channels * (bitsPerSample / 8)
            val blockAlign = (channels * (bitsPerSample / 8)).toShort()
            val totalDataLen = alignedSize + 36

            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put('R'.code.toByte()); put('I'.code.toByte()); put('F'.code.toByte()); put('F'.code.toByte())
                putInt(totalDataLen)
                put('W'.code.toByte()); put('A'.code.toByte()); put('V'.code.toByte()); put('E'.code.toByte())
                put('f'.code.toByte()); put('m'.code.toByte()); put('t'.code.toByte()); put(' '.code.toByte())
                putInt(16) // PCM chunk size
                putShort(1.toShort()) // Audio format = PCM
                putShort(channels.toShort())
                putInt(safeRate)
                putInt(byteRate)
                putShort(blockAlign)
                putShort(bitsPerSample.toShort())
                put('d'.code.toByte()); put('a'.code.toByte()); put('t'.code.toByte()); put('a'.code.toByte())
                putInt(alignedSize)
            }

            val output = ByteArray(44 + alignedSize)
            System.arraycopy(header.array(), 0, output, 0, 44)
            System.arraycopy(pcmData, 0, output, 44, alignedSize)
            return output
        }
    }
}
