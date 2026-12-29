package com.example.data.prefs

import android.content.Context
import android.content.SharedPreferences
import com.example.audio.CallMonitorMode
import com.example.auth.DynamicLinkParser
import com.example.auth.DynamicLinks
import com.example.data.repository.FolderTabOrderHelper
import com.example.network.BackendConfig
import com.example.system.PrivilegeModePreference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Non-auth local user preferences and offline fallback cache for dynamic links.
 * Never stores auth session tokens or Gate Keys (Keys live solely in SecureKeyStore).
 */
class AppPreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("jrs_ff_voice_prefs", Context.MODE_PRIVATE)

    init {
        // Ensure no legacy plaintext auth flags, passwords, tokens, or random UUIDs remain stored
        prefs.edit()
            .remove(LEGACY_IS_AUTHENTICATED)
            .remove(LEGACY_SAVED_PASSWORD)
            .remove(LEGACY_SAVED_ACCESS_KEY)
            .remove(LEGACY_SESSION_TOKEN)
            .remove(LEGACY_LAST_AUTH_NOTICE)
            .remove(LEGACY_LAST_AUTH_SYSTEM_OFF)
            .remove(LEGACY_DEVICE_USER_ID)
            .apply()
    }

    private val _volume = MutableStateFlow(prefs.getFloat(KEY_VOLUME, 0.85f).coerceIn(0f, 1f))
    val volume: StateFlow<Float> = _volume.asStateFlow()

    private val _normalizeVolume = MutableStateFlow(prefs.getBoolean(KEY_NORMALIZE_VOLUME, true))
    val normalizeVolume: StateFlow<Boolean> = _normalizeVolume.asStateFlow()

    private val _callMonitorMode = MutableStateFlow(loadInitialCallMonitorMode())
    val callMonitorMode: StateFlow<CallMonitorMode> = _callMonitorMode.asStateFlow()

    private val _muteMonitorInCall = MutableStateFlow(_callMonitorMode.value == CallMonitorMode.MUTE)
    val muteMonitorInCall: StateFlow<Boolean> = _muteMonitorInCall.asStateFlow()

    private fun loadInitialCallMonitorMode(): CallMonitorMode {
        val storedMode = prefs.getString(KEY_CALL_MONITOR_MODE, null)
        if (!storedMode.isNullOrBlank()) {
            return CallMonitorMode.fromKey(storedMode)
        }
        val migrated = if (prefs.contains(KEY_MUTE_MONITOR_IN_CALL) &&
            prefs.getBoolean(KEY_MUTE_MONITOR_IN_CALL, false)
        ) {
            CallMonitorMode.MUTE
        } else {
            CallMonitorMode.LOW
        }
        prefs.edit().putString(KEY_CALL_MONITOR_MODE, migrated.storageKey).apply()
        return migrated
    }

    private val _rootHalGuard = MutableStateFlow(prefs.getBoolean(KEY_ROOT_HAL_GUARD, true))
    val rootHalGuard: StateFlow<Boolean> = _rootHalGuard.asStateFlow()

    private val _keepAliveEnabled = MutableStateFlow(prefs.getBoolean(KEY_KEEP_ALIVE_ENABLED, true))
    val keepAliveEnabled: StateFlow<Boolean> = _keepAliveEnabled.asStateFlow()

    private val _privilegeMode = MutableStateFlow(
        PrivilegeModePreference.fromKey(prefs.getString(KEY_PRIVILEGE_MODE, null))
    )
    val privilegeMode: StateFlow<PrivilegeModePreference> = _privilegeMode.asStateFlow()

    private val _filterTabOrder = MutableStateFlow(
        FolderTabOrderHelper.deserialize(prefs.getString(KEY_FILTER_TAB_ORDER, null))
    )
    val filterTabOrder: StateFlow<List<String>> = _filterTabOrder.asStateFlow()

    var hasSavedRootMode: Boolean
        get() = prefs.getBoolean(KEY_HAS_SAVED_ROOT_MODE, false)
        set(value) {
            prefs.edit().putBoolean(KEY_HAS_SAVED_ROOT_MODE, value).apply()
        }

    var requireReauthOnNextOpen: Boolean
        get() = prefs.getBoolean(KEY_REQUIRE_REAUTH_ON_NEXT_OPEN, true)
        set(value) {
            prefs.edit().putBoolean(KEY_REQUIRE_REAUTH_ON_NEXT_OPEN, value).apply()
        }

    fun getCachedDynamicLinks(): DynamicLinks {
        val sanitizedGetKeyStored = DynamicLinkParser.sanitizeHttpsUrl(
            prefs.getString(KEY_CACHED_GET_KEY_URL, null)
        )
        return DynamicLinks(
            youtubeUrl = DynamicLinkParser.sanitizeHttpsUrl(prefs.getString(KEY_CACHED_YOUTUBE_URL, null)),
            telegramUrl = DynamicLinkParser.sanitizeHttpsUrl(prefs.getString(KEY_CACHED_TELEGRAM_URL, null)),
            websiteUrl = DynamicLinkParser.sanitizeHttpsUrl(prefs.getString(KEY_CACHED_WEBSITE_URL, null)),
            getKeyUrl = sanitizedGetKeyStored ?: DynamicLinkParser.sanitizeHttpsUrl(BackendConfig.getKeyPortalUrl)
        )
    }

    /**
     * Updates only cached dynamic links (offline/timeout fallback) without touching
     * any saved Gate Key in SecureKeyStore or any active auth token in SessionManager.
     */
    fun saveCachedDynamicLinks(links: DynamicLinks) {
        prefs.edit()
            .putString(KEY_CACHED_YOUTUBE_URL, links.youtubeUrl.orEmpty())
            .putString(KEY_CACHED_TELEGRAM_URL, links.telegramUrl.orEmpty())
            .putString(KEY_CACHED_WEBSITE_URL, links.websiteUrl.orEmpty())
            .putString(KEY_CACHED_GET_KEY_URL, links.getKeyUrl.orEmpty())
            .apply()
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

    fun setCallMonitorMode(mode: CallMonitorMode) {
        val isMute = mode == CallMonitorMode.MUTE
        prefs.edit()
            .putString(KEY_CALL_MONITOR_MODE, mode.storageKey)
            .putBoolean(KEY_MUTE_MONITOR_IN_CALL, isMute)
            .apply()
        _callMonitorMode.value = mode
        _muteMonitorInCall.value = isMute
    }

    fun cycleCallMonitorMode(): CallMonitorMode {
        val next = _callMonitorMode.value.next()
        setCallMonitorMode(next)
        return next
    }

    fun setMuteMonitorInCall(enabled: Boolean) {
        setCallMonitorMode(if (enabled) CallMonitorMode.MUTE else CallMonitorMode.LOW)
    }

    fun setRootHalGuard(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ROOT_HAL_GUARD, enabled).apply()
        _rootHalGuard.value = enabled
    }

    fun setKeepAliveEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_KEEP_ALIVE_ENABLED, enabled).apply()
        _keepAliveEnabled.value = enabled
    }

    fun setPrivilegeMode(mode: PrivilegeModePreference) {
        prefs.edit().putString(KEY_PRIVILEGE_MODE, mode.storageKey).apply()
        _privilegeMode.value = mode
    }

    private val _ttsVoiceProfileKey = MutableStateFlow(
        prefs.getString(KEY_TTS_VOICE_PROFILE, DEFAULT_TTS_VOICE_PROFILE).orEmpty()
            .ifBlank { DEFAULT_TTS_VOICE_PROFILE }
    )
    val ttsVoiceProfileKey: StateFlow<String> = _ttsVoiceProfileKey.asStateFlow()

    private val _ttsDetectedModel = MutableStateFlow(
        prefs.getString(KEY_TTS_DETECTED_MODEL, "").orEmpty().trim().ifEmpty { null }
    )
    val ttsDetectedModel: StateFlow<String?> = _ttsDetectedModel.asStateFlow()

    private val _ttsDetectedEngineLabel = MutableStateFlow(
        prefs.getString(KEY_TTS_DETECTED_ENGINE_LABEL, "").orEmpty().trim()
    )
    val ttsDetectedEngineLabel: StateFlow<String> = _ttsDetectedEngineLabel.asStateFlow()

    private val _ttsFallbackModels = MutableStateFlow(
        prefs.getString(KEY_TTS_FALLBACK_MODELS, "").orEmpty()
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    )
    val ttsFallbackModels: StateFlow<List<String>> = _ttsFallbackModels.asStateFlow()

    private val _ttsAndroidFallbackEnabled = MutableStateFlow(
        prefs.getBoolean(KEY_TTS_ANDROID_FALLBACK, true)
    )
    val ttsAndroidFallbackEnabled: StateFlow<Boolean> = _ttsAndroidFallbackEnabled.asStateFlow()

    private val _ttsLastVerifiedAtMs = MutableStateFlow(
        prefs.getLong(KEY_TTS_LAST_VERIFIED_MS, 0L)
    )
    val ttsLastVerifiedAtMs: StateFlow<Long> = _ttsLastVerifiedAtMs.asStateFlow()

    fun setTtsVoiceProfileKey(key: String) {
        val clean = key.trim().ifEmpty { DEFAULT_TTS_VOICE_PROFILE }
        prefs.edit().putString(KEY_TTS_VOICE_PROFILE, clean).apply()
        _ttsVoiceProfileKey.value = clean
    }

    fun saveTtsDetectedModelInfo(
        modelId: String?,
        engineLabel: String,
        fallbackModels: List<String>,
        verifiedAtMs: Long
    ) {
        val cleanModel = modelId?.trim()?.ifEmpty { null }
        val cleanFallbacks = fallbackModels.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        prefs.edit()
            .putString(KEY_TTS_DETECTED_MODEL, cleanModel.orEmpty())
            .putString(KEY_TTS_DETECTED_ENGINE_LABEL, engineLabel.trim())
            .putString(KEY_TTS_FALLBACK_MODELS, cleanFallbacks.joinToString(","))
            .putLong(KEY_TTS_LAST_VERIFIED_MS, verifiedAtMs)
            .apply()
        _ttsDetectedModel.value = cleanModel
        _ttsDetectedEngineLabel.value = engineLabel.trim()
        _ttsFallbackModels.value = cleanFallbacks
        _ttsLastVerifiedAtMs.value = verifiedAtMs
    }

    fun clearTtsDetectedModelInfo() {
        prefs.edit()
            .remove(KEY_TTS_DETECTED_MODEL)
            .remove(KEY_TTS_DETECTED_ENGINE_LABEL)
            .remove(KEY_TTS_FALLBACK_MODELS)
            .remove(KEY_TTS_LAST_VERIFIED_MS)
            .apply()
        _ttsDetectedModel.value = null
        _ttsDetectedEngineLabel.value = ""
        _ttsFallbackModels.value = emptyList()
        _ttsLastVerifiedAtMs.value = 0L
    }

    fun setTtsAndroidFallbackEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_TTS_ANDROID_FALLBACK, enabled).apply()
        _ttsAndroidFallbackEnabled.value = enabled
    }

    fun saveFilterTabOrder(order: List<String>) {
        val clean = order.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        prefs.edit().putString(KEY_FILTER_TAB_ORDER, FolderTabOrderHelper.serialize(clean)).apply()
        _filterTabOrder.value = clean
    }

    companion object {
        private const val KEY_VOLUME = "soundboard_volume"
        private const val KEY_NORMALIZE_VOLUME = "normalize_volume_enabled"
        private const val KEY_CALL_MONITOR_MODE = "call_monitor_mode_v1"
        private const val KEY_MUTE_MONITOR_IN_CALL = "mute_monitor_in_call_v1"
        private const val KEY_ROOT_HAL_GUARD = "root_hal_guard_enabled"
        private const val KEY_KEEP_ALIVE_ENABLED = "keep_alive_service_enabled_v1"
        private const val KEY_PRIVILEGE_MODE = "privilege_execution_mode"
        private const val KEY_FILTER_TAB_ORDER = "library_filter_tab_order_v1"
        private const val KEY_HAS_SAVED_ROOT_MODE = "has_saved_root_mode"
        private const val KEY_REQUIRE_REAUTH_ON_NEXT_OPEN = "require_reauth_on_next_open_v1"

        private const val KEY_TTS_VOICE_PROFILE = "tts_voice_profile_key_v1"
        private const val KEY_TTS_DETECTED_MODEL = "tts_detected_gemini_model_v1"
        private const val KEY_TTS_DETECTED_ENGINE_LABEL = "tts_detected_engine_label_v1"
        private const val KEY_TTS_FALLBACK_MODELS = "tts_fallback_gemini_models_v1"
        private const val KEY_TTS_ANDROID_FALLBACK = "tts_android_fallback_enabled_v1"
        private const val KEY_TTS_LAST_VERIFIED_MS = "tts_last_verified_ms_v1"
        private const val DEFAULT_TTS_VOICE_PROFILE = "girl_pori_moni"

        private const val KEY_CACHED_YOUTUBE_URL = "cached_dynamic_youtube_url"
        private const val KEY_CACHED_TELEGRAM_URL = "cached_dynamic_telegram_url"
        private const val KEY_CACHED_WEBSITE_URL = "cached_dynamic_website_url"
        private const val KEY_CACHED_GET_KEY_URL = "cached_dynamic_get_key_url"

        private const val LEGACY_IS_AUTHENTICATED = "remote_auth_verified"
        private const val LEGACY_SAVED_PASSWORD = "saved_login_password"
        private const val LEGACY_SAVED_ACCESS_KEY = "saved_license_access_key"
        private const val LEGACY_SESSION_TOKEN = "remote_auth_session_token"
        private const val LEGACY_LAST_AUTH_NOTICE = "remote_auth_last_notice"
        private const val LEGACY_LAST_AUTH_SYSTEM_OFF = "remote_auth_system_off"
        private const val LEGACY_DEVICE_USER_ID = "persistent_device_user_id"
    }
}
