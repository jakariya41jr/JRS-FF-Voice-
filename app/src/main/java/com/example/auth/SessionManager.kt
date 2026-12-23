package com.example.auth

import com.example.security.NativeGateStatus
import com.example.security.NativeIntegrityStatus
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
 * Strictly in-memory session bridge backed by native C++ integrity & reauth state (`libjrs_core.so`).
 * All login-gate, reauth-lock, token release, and tamper decisions are evaluated inside C++.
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

    private val _integrityStatus = MutableStateFlow(coreOps.getIntegrityStatus())
    val integrityStatus: StateFlow<NativeIntegrityStatus> = _integrityStatus.asStateFlow()

    // Read-only mirrors updated strictly from native C++ responses (never authoritative on their own)
    private val _activeSessionVerified = MutableStateFlow(false)
    val activeSessionVerified: StateFlow<Boolean> = _activeSessionVerified.asStateFlow()

    private val _requireReauthOnNextOpen = MutableStateFlow(true)
    val requireReauthOnNextOpen: StateFlow<Boolean> = _requireReauthOnNextOpen.asStateFlow()

    val isAuthorizedFlow: StateFlow<Boolean> = combine(
        _session,
        _runtimeConfig,
        _integrityStatus
    ) { active, cfg, _ ->
        syncMirrorsFromNative()
        isAuthorizedInternal(active, cfg, System.currentTimeMillis())
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = false
    )

    fun verifyAppIntegrity(context: Any?, allowDebuggable: Boolean): NativeIntegrityStatus {
        val status = coreOps.verifyAppIdentity(context, allowDebuggable)
        _integrityStatus.value = status
        if (!status.isOk) {
            coreOps.lockForReauth()
            _session.value = null
            _runtimeConfig.value = null
            _sessionNotice.value = KeyVerifyMessages.INTEGRITY_FAILED
            onRequireReauthChanged?.invoke(true)
        }
        syncMirrorsFromNative()
        return status
    }

    fun startSession(
        session: AuthSession,
        config: RemoteRuntimeConfig,
        nowMillis: Long = System.currentTimeMillis()
    ): Boolean {
        val committed = coreOps.commitSession(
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
        if (!committed || !coreOps.isAuthorized(nowMillis)) {
            val gate = coreOps.checkAccessGate(nowMillis)
            _integrityStatus.value = coreOps.getIntegrityStatus()
            _session.value = null
            _runtimeConfig.value = null
            val notice = when {
                gate == NativeGateStatus.TAMPERED || !_integrityStatus.value.isOk ->
                    KeyVerifyMessages.INTEGRITY_FAILED
                gate == NativeGateStatus.BANNED || config.banned ->
                    KeyVerifyMessages.DEVICE_BANNED
                gate == NativeGateStatus.EXPIRED ->
                    KeyVerifyMessages.EXPIRED_KEY
                else ->
                    KeyVerifyMessages.INVALID_KEY
            }
            _sessionNotice.value = notice
            syncMirrorsFromNative(nowMillis)
            onRequireReauthChanged?.invoke(true)
            return false
        }
        _sessionNotice.value = null
        _runtimeConfig.value = config
        _session.value = session
        syncMirrorsFromNative(nowMillis)
        onRequireReauthChanged?.invoke(false)
        return true
    }

    fun updateRuntimeConfig(config: RemoteRuntimeConfig) {
        coreOps.updateConfigState(validated = config.validated, banned = config.banned)
        _runtimeConfig.value = config
        syncMirrorsFromNative()
    }

    fun clearSession(noticeMessage: String? = null) {
        coreOps.clearSession()
        _session.value = null
        _runtimeConfig.value = null
        syncMirrorsFromNative()
        onRequireReauthChanged?.invoke(true)
        _sessionNotice.value = noticeMessage
    }

    /**
     * Immediately locks native C++ auth & reauth state on Recents dismissal (even if Keep-Alive is ON),
     * preserving saved device preferences, permissions, and .jrsff voice packs.
     */
    fun invalidateForTaskRemoved(noticeMessage: String? = null) {
        coreOps.lockForReauth()
        _session.value = null
        _runtimeConfig.value = null
        syncMirrorsFromNative()
        onRequireReauthChanged?.invoke(true)
        if (noticeMessage != null) {
            _sessionNotice.value = noticeMessage
        }
    }

    fun clearNotice() {
        _sessionNotice.value = null
    }

    fun currentTokenOrNull(nowMillis: Long = System.currentTimeMillis()): String? {
        return coreOps.getActiveToken(nowMillis)
    }

    fun checkAccessGate(nowMillis: Long = System.currentTimeMillis()): NativeGateStatus {
        val gate = coreOps.checkAccessGate(nowMillis)
        if (gate == NativeGateStatus.TAMPERED) {
            _integrityStatus.value = coreOps.getIntegrityStatus()
        }
        syncMirrorsFromNative(nowMillis)
        return gate
    }

    fun isCurrentlyAuthorized(nowMillis: Long = System.currentTimeMillis()): Boolean {
        val allowed = isAuthorizedInternal(_session.value, _runtimeConfig.value, nowMillis)
        syncMirrorsFromNative(nowMillis)
        return allowed
    }

    private fun isAuthorizedInternal(
        active: AuthSession?,
        cfg: RemoteRuntimeConfig?,
        nowMillis: Long
    ): Boolean {
        if (active == null || cfg == null) return false
        return coreOps.isAuthorized(nowMillis)
    }

    private fun syncMirrorsFromNative(nowMillis: Long = System.currentTimeMillis()) {
        val authorized = coreOps.isAuthorized(nowMillis)
        val reauthNeeded = coreOps.isReauthRequired()
        _activeSessionVerified.value = authorized
        _requireReauthOnNextOpen.value = reauthNeeded || !authorized
    }
}
