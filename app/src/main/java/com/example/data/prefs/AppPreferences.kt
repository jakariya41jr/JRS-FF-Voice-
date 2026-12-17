package com.example.data.prefs

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * Persistent app preferences stored in private SharedPreferences.
 * Preserves existing non-auth user preferences and soundboard data across updates.
 */
class AppPreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("jrs_ff_voice_prefs", Context.MODE_PRIVATE)

    val deviceUserId: String = loadOrCreateDeviceUserId()

    private val _isAuthenticated = MutableStateFlow(prefs.getBoolean(KEY_IS_AUTHENTICATED, false))
    val isAuthenticated: StateFlow<Boolean> = _isAuthenticated.asStateFlow()

    private val _savedAccessKey = MutableStateFlow(prefs.getString(KEY_SAVED_ACCESS_KEY, "").orEmpty())
    val savedAccessKey: StateFlow<String> = _savedAccessKey.asStateFlow()

    private val _lastAuthNotice = MutableStateFlow(prefs.getString(KEY_LAST_AUTH_NOTICE, null))
    val lastAuthNotice: StateFlow<String?> = _lastAuthNotice.asStateFlow()

    var sessionToken: String?
        get() = prefs.getString(KEY_SESSION_TOKEN, null)
        private set(value) {
            prefs.edit().putString(KEY_SESSION_TOKEN, value).apply()
        }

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

    fun saveAuthenticatedSession(token: String?, accessKey: String? = null) {
        val editor = prefs.edit()
            .putBoolean(KEY_IS_AUTHENTICATED, true)
            .putString(KEY_SESSION_TOKEN, token)
            .remove(KEY_LAST_AUTH_NOTICE)

        if (!accessKey.isNullOrEmpty()) {
            editor.putString(KEY_SAVED_ACCESS_KEY, accessKey)
            _savedAccessKey.value = accessKey
        }
        editor.apply()

        _isAuthenticated.value = true
        _lastAuthNotice.value = null
    }

    fun clearAuthenticatedSession(noticeMessage: String? = null) {
        prefs.edit()
            .putBoolean(KEY_IS_AUTHENTICATED, false)
            .remove(KEY_SESSION_TOKEN)
            .apply {
                if (noticeMessage.isNullOrBlank()) {
                    remove(KEY_LAST_AUTH_NOTICE)
                } else {
                    putString(KEY_LAST_AUTH_NOTICE, noticeMessage)
                }
            }
            .apply()
        _isAuthenticated.value = false
        _lastAuthNotice.value = noticeMessage
    }

    fun clearSavedAccessKey() {
        prefs.edit().remove(KEY_SAVED_ACCESS_KEY).apply()
        _savedAccessKey.value = ""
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
        private const val KEY_IS_AUTHENTICATED = "remote_auth_verified"
        private const val KEY_SAVED_ACCESS_KEY = "saved_license_access_key"
        private const val KEY_SESSION_TOKEN = "remote_auth_session_token"
        private const val KEY_LAST_AUTH_NOTICE = "remote_auth_last_notice"
        private const val KEY_VOLUME = "soundboard_volume"
        private const val KEY_NORMALIZE_VOLUME = "normalize_volume_enabled"
        private const val KEY_ROOT_HAL_GUARD = "root_hal_guard_enabled"
        private const val KEY_SEEDED_STARTER = "seeded_starter_clips_v3"
    }
}
