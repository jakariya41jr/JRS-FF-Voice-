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
 * Guarantees no auto-login or persistent auth token survives across app launches.
 */
class SessionManager(
    val coreOps: SecurityCoreOps = NativeSecurityBridge
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _session = MutableStateFlow<AuthSession?>(null)
    val session: StateFlow<AuthSession?> = _session.asStateFlow()

    private val _runtimeConfig = MutableStateFlow<RemoteRuntimeConfig?>(null)
    val runtimeConfig: StateFlow<RemoteRuntimeConfig?> = _runtimeConfig.asStateFlow()

    private val _sessionNotice = MutableStateFlow<String?>(null)
    val sessionNotice: StateFlow<String?> = _sessionNotice.asStateFlow()

    val isAuthorizedFlow: StateFlow<Boolean> = combine(_session, _runtimeConfig) { active, cfg ->
        isAuthorizedInternal(active, cfg, System.currentTimeMillis())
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
    }

    fun updateRuntimeConfig(config: RemoteRuntimeConfig) {
        coreOps.updateConfigState(validated = config.validated, banned = config.banned)
        _runtimeConfig.value = config
    }

    fun clearSession(noticeMessage: String? = null) {
        coreOps.clearSession()
        _session.value = null
        _runtimeConfig.value = null
        _sessionNotice.value = noticeMessage
    }

    fun clearNotice() {
        _sessionNotice.value = null
    }

    fun currentTokenOrNull(nowMillis: Long = System.currentTimeMillis()): String? {
        return coreOps.getActiveToken(nowMillis)
    }

    fun checkAccessGate(nowMillis: Long = System.currentTimeMillis()): NativeGateStatus {
        return coreOps.checkAccessGate(nowMillis)
    }

    fun isCurrentlyAuthorized(nowMillis: Long = System.currentTimeMillis()): Boolean {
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
