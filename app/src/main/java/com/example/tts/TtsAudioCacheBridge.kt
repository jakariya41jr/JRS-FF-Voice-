package com.example.tts

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.example.system.DiagnosticLogger
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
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

    // Deterministic per-profile + locale voice lock cache so offline fallback never drifts
    private val lockedOfflineVoiceCache = ConcurrentHashMap<String, String>()

    fun writeGeminiAudioToWavFile(
        audioBytes: ByteArray,
        mimeType: String,
        profile: TtsVoiceProfile? = null,
        boundVoiceName: String? = null
    ): File? {
        if (audioBytes.isEmpty()) return null
        if (profile != null && boundVoiceName != null && !TtsVoiceProfile.isVoiceBindingValid(profile, boundVoiceName)) {
            DiagnosticLogger.warn(
                "TTS",
                "Rejected cache write: voice mismatch for profile=${profile.storageKey} expected=${TtsVoiceProfile.boundVoiceNameFor(profile)} got=$boundVoiceName"
            )
            return null
        }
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
        val profileTag = if (profile != null && boundVoiceName != null) {
            "${profile.storageKey}_${boundVoiceName}_"
        } else {
            ""
        }
        val outFile = File(cacheFolder, "tts_${profileTag}${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.$ext")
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
                    runCatching { tts.stop() }
                    val preferredLocale = selectBestLocale(tts, clean)
                    tts.language = preferredLocale
                    val lockedVoice = selectLockedOfflineVoice(tts, preferredLocale, profile)
                    val localeVoicesExist = runCatching {
                        val langLower = preferredLocale.language.lowercase(Locale.ROOT)
                        tts.voices?.any { it.locale?.language.orEmpty().lowercase(Locale.ROOT) == langLower } == true
                    }.getOrDefault(false)
                    if (lockedVoice == null && localeVoicesExist) {
                        DiagnosticLogger.warn(
                            "TTS",
                            "Offline TTS fallback blocked: no non-opposite-gender voice found for profile=${profile.storageKey} (${profile.expectedGender}) in locale=${preferredLocale.toLanguageTag()}"
                        )
                        if (cont.isActive) {
                            runCatching { targetFile.delete() }
                            cont.resume(null)
                        }
                        return@runCatching
                    }
                    if (lockedVoice != null) {
                        runCatching { tts.voice = lockedVoice }
                    }
                    tts.setPitch(profile.androidFallbackPitch)
                    tts.setSpeechRate(profile.androidFallbackRate)
                    DiagnosticLogger.info(
                        "TTS",
                        "Offline TTS fallback profile=${profile.storageKey} gender=${profile.expectedGender} boundVoice=${TtsVoiceProfile.boundVoiceNameFor(profile)} offlineVoice=${lockedVoice?.name ?: "engine_default"} pitch=${profile.androidFallbackPitch} rate=${profile.androidFallbackRate}"
                    )
                    runCatching {
                        android.util.Log.d(
                            "JrsGeminiTts",
                            "Offline TTS fallback profileId=${profile.storageKey} gender=${profile.expectedGender} boundVoice=${TtsVoiceProfile.boundVoiceNameFor(profile)} lockedOfflineVoice=${lockedVoice?.name ?: "default"} pitch=${profile.androidFallbackPitch} rate=${profile.androidFallbackRate}"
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

    private fun selectLockedOfflineVoice(
        tts: TextToSpeech,
        locale: Locale,
        profile: TtsVoiceProfile
    ): Voice? {
        val availableVoices = runCatching { tts.voices?.toList().orEmpty() }.getOrDefault(emptyList())
        if (availableVoices.isEmpty()) return null

        val cacheKey = "${profile.storageKey}:${locale.toLanguageTag()}"
        val cachedName = lockedOfflineVoiceCache[cacheKey]
        if (!cachedName.isNullOrBlank()) {
            availableVoices.firstOrNull { it.name == cachedName }?.let { return it }
        }

        val descriptors = availableVoices.map { voice ->
            OfflineVoiceDescriptor(
                name = voice.name,
                language = voice.locale?.language.orEmpty().lowercase(Locale.ROOT),
                country = voice.locale?.country.orEmpty().uppercase(Locale.ROOT),
                isNetworkRequired = voice.isNetworkConnectionRequired,
                quality = voice.quality,
                features = voice.features?.map { it.lowercase(Locale.ROOT) }?.toSet().orEmpty()
            )
        }
        val chosen = pickLockedOfflineVoiceCandidate(
            candidates = descriptors,
            targetLang = locale.language.lowercase(Locale.ROOT),
            targetCountry = locale.country.uppercase(Locale.ROOT),
            expectedGender = profile.expectedGender,
            variantIndex = profile.offlineMaleVariantIndex
        ) ?: return null

        lockedOfflineVoiceCache[cacheKey] = chosen.name
        return availableVoices.firstOrNull { it.name == chosen.name }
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

    data class OfflineVoiceDescriptor(
        val name: String,
        val language: String,
        val country: String,
        val isNetworkRequired: Boolean,
        val quality: Int,
        val features: Set<String> = emptySet()
    )

    companion object {
        private const val TTS_CACHE_DIR = "jrs_tts_cache"
        private const val MAX_CACHE_FILES = 6
        const val DEFAULT_PCM_SAMPLE_RATE = 24000

        private val FEMALE_NAME_HINTS = listOf("female", "#female", "-f-", "_f_", "sfg", "tpc", "kda", "x-bnc", "x-bnd")
        private val MALE_NAME_HINTS = listOf("male", "#male", "-m-", "_m_", "iob", "iom", "tpd", "x-bnm")

        /**
         * Deterministically picks a single offline Android TTS voice matching [expectedGender]
         * and [targetLang]. Strictly rejects opposite-gender voices (returns null if only
         * opposite-gender voices exist). For male profiles, [variantIndex] picks distinct
         * sorted male voices (0 -> Male A, 1 -> Male B when >= 2 male voices are available).
         */
        fun pickLockedOfflineVoiceCandidate(
            candidates: List<OfflineVoiceDescriptor>,
            targetLang: String,
            targetCountry: String,
            expectedGender: VoiceGender,
            variantIndex: Int = 0
        ): OfflineVoiceDescriptor? {
            if (candidates.isEmpty()) return null
            val langLower = targetLang.lowercase(Locale.ROOT)
            val countryUpper = targetCountry.uppercase(Locale.ROOT)

            val langMatches = candidates.filter { it.language == langLower }
            if (langMatches.isEmpty()) return null

            fun detectGender(v: OfflineVoiceDescriptor): VoiceGender? {
                val lowerName = v.name.lowercase(Locale.ROOT)
                val joined = (v.features + lowerName).joinToString(" ")
                val hasFemaleToken = joined.contains("female") ||
                    FEMALE_NAME_HINTS.any { hint -> lowerName.contains(hint) && !lowerName.contains("male") } ||
                    lowerName.contains("#female")
                val hasMaleToken = (Regex("\\bmale\\b").containsMatchIn(joined) && !joined.contains("female")) ||
                    MALE_NAME_HINTS.any { hint ->
                        hint != "male" && hint != "#male" && lowerName.contains(hint)
                    } ||
                    lowerName.contains("#male")
                return when {
                    hasFemaleToken && !hasMaleToken -> VoiceGender.FEMALE
                    hasMaleToken && !hasFemaleToken -> VoiceGender.MALE
                    else -> null
                }
            }

            // Strictly filter OUT opposite-gender voices so a female voice can NEVER play on a male profile or vice versa.
            val oppositeGender = if (expectedGender == VoiceGender.FEMALE) VoiceGender.MALE else VoiceGender.FEMALE
            val safeMatches = langMatches.filter { detectGender(it) != oppositeGender }
            if (safeMatches.isEmpty()) return null

            fun score(v: OfflineVoiceDescriptor): Int {
                val detected = detectGender(v)
                var s = when (detected) {
                    expectedGender -> 100
                    else -> 10
                }
                if (!v.isNetworkRequired) s += 30
                if (v.country == countryUpper) s += 15
                s += (v.quality / 100).coerceIn(0, 5)
                return s
            }

            val exactGenderMatches = safeMatches
                .filter { detectGender(it) == expectedGender }
                .sortedWith(
                    compareByDescending<OfflineVoiceDescriptor> { score(it) }
                        .thenBy { it.name }
                )

            if (exactGenderMatches.isNotEmpty()) {
                val idx = if (expectedGender == VoiceGender.MALE) {
                    variantIndex.coerceIn(0, exactGenderMatches.lastIndex)
                } else {
                    0
                }
                return exactGenderMatches[idx]
            }

            val neutralSorted = safeMatches.sortedWith(
                compareByDescending<OfflineVoiceDescriptor> { score(it) }
                    .thenBy { it.name }
            )
            val neutralIdx = if (expectedGender == VoiceGender.MALE) {
                variantIndex.coerceIn(0, neutralSorted.lastIndex)
            } else {
                0
            }
            return neutralSorted[neutralIdx]
        }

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
