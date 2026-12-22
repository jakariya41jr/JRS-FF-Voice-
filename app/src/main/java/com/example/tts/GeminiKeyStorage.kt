package com.example.tts

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Stores the user's BYOK Gemini API key strictly on-device inside Android Keystore-backed
 * EncryptedSharedPreferences (AES256_SIV keys / AES256_GCM values).
 *
 * Security guarantee: Never falls back to plaintext SharedPreferences, never logs the key,
 * and never transmits the key to any JRS server.
 */
class GeminiKeyStorage(context: Context) {
    private val appContext = context.applicationContext

    @Volatile
    private var inMemoryOnlyKey: String = ""

    private val encryptedPrefs: SharedPreferences? = createEncryptedPrefsStrictly()

    private val _isKeystoreDegraded = MutableStateFlow(encryptedPrefs == null)
    val isKeystoreDegraded: StateFlow<Boolean> = _isKeystoreDegraded.asStateFlow()

    private val _hasApiKey = MutableStateFlow(readStoredKey().isNotEmpty())
    val hasApiKey: StateFlow<Boolean> = _hasApiKey.asStateFlow()

    private val _maskedKey = MutableStateFlow(maskApiKey(readStoredKey()))
    val maskedKey: StateFlow<String> = _maskedKey.asStateFlow()

    fun getApiKey(): String = readStoredKey()

    fun saveApiKey(rawKey: String): Boolean {
        val cleaned = rawKey.trim()
        if (cleaned.isEmpty()) {
            clearApiKey()
            return false
        }
        val prefs = encryptedPrefs
        if (prefs != null) {
            val saved = runCatching {
                prefs.edit().putString(KEY_GEMINI_API_KEY, cleaned).commit()
            }.getOrDefault(false)
            if (saved) {
                inMemoryOnlyKey = ""
                _hasApiKey.value = true
                _maskedKey.value = maskApiKey(cleaned)
                return true
            }
        }
        // Keystore unavailable on this device: keep strictly in memory for the current process only
        inMemoryOnlyKey = cleaned
        _isKeystoreDegraded.value = true
        _hasApiKey.value = true
        _maskedKey.value = maskApiKey(cleaned)
        return true
    }

    fun clearApiKey() {
        inMemoryOnlyKey = ""
        encryptedPrefs?.let { prefs ->
            runCatching { prefs.edit().remove(KEY_GEMINI_API_KEY).commit() }
        }
        _hasApiKey.value = false
        _maskedKey.value = ""
    }

    private fun readStoredKey(): String {
        val prefs = encryptedPrefs
        if (prefs != null) {
            val stored = runCatching { prefs.getString(KEY_GEMINI_API_KEY, "").orEmpty() }
                .getOrDefault("")
                .trim()
            if (stored.isNotEmpty()) return stored
        }
        return inMemoryOnlyKey.trim()
    }

    @Suppress("DEPRECATION")
    private fun createEncryptedPrefsStrictly(): SharedPreferences? {
        return try {
            buildEncryptedPrefs()
        } catch (_: Throwable) {
            // Recover once if Keystore key was invalidated (e.g. device backup restore)
            runCatching { appContext.deleteSharedPreferences(PREFS_FILE_NAME) }
            try {
                buildEncryptedPrefs()
            } catch (_: Throwable) {
                null
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun buildEncryptedPrefs(): SharedPreferences {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            appContext,
            PREFS_FILE_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    companion object {
        private const val PREFS_FILE_NAME = "jrs_ff_voice_gemini_byok_encrypted"
        private const val KEY_GEMINI_API_KEY = "byok_gemini_api_key_v1"

        fun maskApiKey(rawKey: String): String {
            val clean = rawKey.trim()
            if (clean.isEmpty()) return ""
            if (clean.length <= 8) return "••••••••"
            return "${clean.take(4)}••••••${clean.takeLast(4)}"
        }
    }
}
