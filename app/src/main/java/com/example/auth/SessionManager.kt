package com.example.auth

import com.example.security.NativeGateStatus
import com.example.security.NativeSecurityBridge
import com.example.security.SecurityCoreOps
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

data class AuthSession(
    val token: String,
    val credentialCode: String,
    val deviceId: String,
    val issuedAtMillis: Long,
    val expiresAtMillis: Long?,
    val durationHours: Int?,
    val maxDevices: Int?
) {
    fun isValid(nowMillis: Long = System.currentTimeMillis()): Boolean {
        if (token.isBlank() || credentialCode.isBlank()) return false
        return expiresAtMillis == null || nowMillis < expiresAtMillis
    }
}

data class RemoteRuntimeConfig(
    val validated: Boolean,
    val banned: Boolean,
    val durationHours: Int,
    val maxDevices: Int,
    val totalSteps: Int,
    val keyPrefix: String,
    val supportLink: String? = null
)

/**
 * Strictly in-memory session bridge backed by native C++ integrity state (`libjrs_core.so`).
 * Guarantees no auto-login or persistent auth token survives across app launches or Recents dismissal.
 */
class SessionManager(
    val coreOps: SecurityCoreOps = NativeSecurityBridge,
    private val onRequireReauthChanged: ((Boolean) -> Unit)? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _session = MutableStateFlow<AuthSession?>(null)
    val session: StateFlow<AuthSession?> = _session.asStateFlow()

    private val _runtimeConfig = MutableStateFlow<RemoteRuntimeConfig?>(null)
    val runtimeConfig: StateFlow<RemoteRuntimeConfig?> = _runtimeConfig.asStateFlow()

    private val _sessionNotice = MutableStateFlow<String?>(null)
    val sessionNotice: StateFlow<String?> = _sessionNotice.asStateFlow()

    private val _activeSessionVerified = MutableStateFlow(false)
    val activeSessionVerified: StateFlow<Boolean> = _activeSessionVerified.asStateFlow()

    private val _requireReauthOnNextOpen = MutableStateFlow(true)
    val requireReauthOnNextOpen: StateFlow<Boolean> = _requireReauthOnNextOpen.asStateFlow()

    val isAuthorizedFlow: StateFlow<Boolean> = combine(
        _session,
        _runtimeConfig,
        _activeSessionVerified,
        _requireReauthOnNextOpen
    ) { active, cfg, verified, requireReauth ->
        !requireReauth && verified && isAuthorizedInternal(active, cfg, System.currentTimeMillis())
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = false
    )

    fun startSession(session: AuthSession, config: RemoteRuntimeConfig) {
        coreOps.commitSession(
            token = session.token,
            credentialCode = session.credentialCode,
            deviceId = session.deviceId,
            issuedAtMs = session.issuedAtMillis,
            expiresAtMs = session.expiresAtMillis,
            durationHours = session.durationHours,
            maxDevices = session.maxDevices,
            configValidated = config.validated,
            configBanned = config.banned
        )
        _sessionNotice.value = null
        _runtimeConfig.value = config
        _session.value = session
        _activeSessionVerified.value = true
        _requireReauthOnNextOpen.value = false
        onRequireReauthChanged?.invoke(false)
    }

    fun updateRuntimeConfig(config: RemoteRuntimeConfig) {
        coreOps.updateConfigState(validated = config.validated, banned = config.banned)
        _runtimeConfig.value = config
    }

    fun clearSession(noticeMessage: String? = null) {
        coreOps.clearSession()
        _session.value = null
        _runtimeConfig.value = null
        _activeSessionVerified.value = false
        _requireReauthOnNextOpen.value = true
        onRequireReauthChanged?.invoke(true)
        _sessionNotice.value = noticeMessage
    }

    /**
     * Immediately invalidates active auth state when the app is swiped/removed from Recents
     * (even if Background Keep-Alive is enabled), forcing Login on next open without wiping
     * device permissions, saved preferences, or .jrsff voice packs.
     */
    fun invalidateForTaskRemoved(noticeMessage: String? = null) {
        _requireReauthOnNextOpen.value = true
        _activeSessionVerified.value = false
        coreOps.clearSession()
        _session.value = null
        _runtimeConfig.value = null
        onRequireReauthChanged?.invoke(true)
        if (noticeMessage != null) {
            _sessionNotice.value = noticeMessage
        }
    }

    fun clearNotice() {
        _sessionNotice.value = null
    }

    fun currentTokenOrNull(nowMillis: Long = System.currentTimeMillis()): String? {
        if (_requireReauthOnNextOpen.value || !_activeSessionVerified.value) return null
        return coreOps.getActiveToken(nowMillis)
    }

    fun checkAccessGate(nowMillis: Long = System.currentTimeMillis()): NativeGateStatus {
        if (_requireReauthOnNextOpen.value || !_activeSessionVerified.value) {
            return NativeGateStatus.UNAUTHENTICATED
        }
        return coreOps.checkAccessGate(nowMillis)
    }

    fun isCurrentlyAuthorized(nowMillis: Long = System.currentTimeMillis()): Boolean {
        if (_requireReauthOnNextOpen.value || !_activeSessionVerified.value) return false
        return isAuthorizedInternal(_session.value, _runtimeConfig.value, nowMillis)
    }

    private fun isAuthorizedInternal(
        active: AuthSession?,
        cfg: RemoteRuntimeConfig?,
        nowMillis: Long
    ): Boolean {
        if (active == null || cfg == null) return false
        return coreOps.isAuthorized(nowMillis)
    }
}
