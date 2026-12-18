package com.example.data.prefs

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * Hardware-backed encrypted store for the user's validated Gate Key.
 * Keeps the Key encrypted at rest and allows auto-fill on next launch until
 * cleared by explicit rejection (expired / wrong device / invalid) or logout.
 */
class SecureKeyStore(context: Context) {
    private val appContext = context.applicationContext
    private val encryptedPrefs: SharedPreferences = createEncryptedPrefsSafely()

    fun getSavedKey(): String {
        return encryptedPrefs.getString(KEY_SAVED_GATE_KEY, "").orEmpty().trim()
    }

    fun saveKey(key: String) {
        val cleaned = key.trim()
        if (cleaned.isEmpty()) return
        encryptedPrefs.edit().putString(KEY_SAVED_GATE_KEY, cleaned).apply()
    }

    fun clearSavedKey() {
        encryptedPrefs.edit().remove(KEY_SAVED_GATE_KEY).apply()
    }

    @Suppress("DEPRECATION")
    private fun createEncryptedPrefsSafely(): SharedPreferences {
        return try {
            buildEncryptedPrefs()
        } catch (_: Throwable) {
            // Recover gracefully if Android Keystore key was invalidated (e.g. backup restore)
            runCatching { appContext.deleteSharedPreferences(PREFS_FILE_NAME) }
            try {
                buildEncryptedPrefs()
            } catch (_: Throwable) {
                appContext.getSharedPreferences(FALLBACK_EMPTY_PREFS, Context.MODE_PRIVATE)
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
        private const val PREFS_FILE_NAME = "jrs_ff_voice_secure_gate_key"
        private const val FALLBACK_EMPTY_PREFS = "jrs_ff_voice_secure_fallback"
        private const val KEY_SAVED_GATE_KEY = "encrypted_gate_key"
    }
}
