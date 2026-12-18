package com.example.data.prefs

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * Non-auth local user preferences (device ID, audio volume, normalization, HAL guard).
 * Authentication tokens and sessions are never persisted on disk so every launch requires fresh login.
 */
class AppPreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("jrs_ff_voice_prefs", Context.MODE_PRIVATE)

    init {
        // Ensure no legacy persistent auto-login flags or tokens remain stored
        prefs.edit()
            .remove(LEGACY_IS_AUTHENTICATED)
            .remove(LEGACY_SAVED_PASSWORD)
            .remove(LEGACY_SAVED_ACCESS_KEY)
            .remove(LEGACY_SESSION_TOKEN)
            .remove(LEGACY_LAST_AUTH_NOTICE)
            .remove(LEGACY_LAST_AUTH_SYSTEM_OFF)
            .apply()
    }

    val deviceUserId: String = loadOrCreateDeviceUserId()

    private val _volume = MutableStateFlow(prefs.getFloat(KEY_VOLUME, 0.85f).coerceIn(0f, 1f))
    val volume: StateFlow<Float> = _volume.asStateFlow()

    private val _normalizeVolume = MutableStateFlow(prefs.getBoolean(KEY_NORMALIZE_VOLUME, true))
    val normalizeVolume: StateFlow<Boolean> = _normalizeVolume.asStateFlow()

    private val _rootHalGuard = MutableStateFlow(prefs.getBoolean(KEY_ROOT_HAL_GUARD, true))
    val rootHalGuard: StateFlow<Boolean> = _rootHalGuard.asStateFlow()

    var hasSeededStarter: Boolean
        get() = prefs.getBoolean(KEY_SEEDED_STARTER, false)
        set(value) {
            prefs.edit().putBoolean(KEY_SEEDED_STARTER, value).apply()
        }

    private fun loadOrCreateDeviceUserId(): String {
        val existing = prefs.getString(KEY_DEVICE_USER_ID, null)
        if (!existing.isNullOrBlank()) return existing
        val created = UUID.randomUUID().toString()
        prefs.edit().putString(KEY_DEVICE_USER_ID, created).apply()
        return created
    }

    fun setVolume(vol: Float) {
        val clamped = vol.coerceIn(0f, 1f)
        prefs.edit().putFloat(KEY_VOLUME, clamped).apply()
        _volume.value = clamped
    }

    fun setNormalizeVolume(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_NORMALIZE_VOLUME, enabled).apply()
        _normalizeVolume.value = enabled
    }

    fun setRootHalGuard(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ROOT_HAL_GUARD, enabled).apply()
        _rootHalGuard.value = enabled
    }

    companion object {
        private const val KEY_DEVICE_USER_ID = "persistent_device_user_id"
        private const val KEY_VOLUME = "soundboard_volume"
        private const val KEY_NORMALIZE_VOLUME = "normalize_volume_enabled"
        private const val KEY_ROOT_HAL_GUARD = "root_hal_guard_enabled"
        private const val KEY_SEEDED_STARTER = "seeded_starter_clips_v3"

        private const val LEGACY_IS_AUTHENTICATED = "remote_auth_verified"
        private const val LEGACY_SAVED_PASSWORD = "saved_login_password"
        private const val LEGACY_SAVED_ACCESS_KEY = "saved_license_access_key"
        private const val LEGACY_SESSION_TOKEN = "remote_auth_session_token"
        private const val LEGACY_LAST_AUTH_NOTICE = "remote_auth_last_notice"
        private const val LEGACY_LAST_AUTH_SYSTEM_OFF = "remote_auth_system_off"
    }
}
