package com.example.auth

import com.example.security.NativeGateStatus

/**
 * Central authorization guard backed by the native C++ access gate check.
 * Protects routes, data queries, overlay, and core features when no valid
 * integrity-verified backend session is active.
 */
class AuthGuard(
    private val sessionManager: SessionManager
) {
    fun hasValidAccess(): Boolean {
        return sessionManager.isCurrentlyAuthorized()
    }

    fun currentSessionOrNull(): AuthSession? {
        if (sessionManager.checkAccessGate() != NativeGateStatus.GRANTED) return null
        return sessionManager.session.value
    }

    fun requireValidAccessOrLock(onLocked: ((String) -> Unit)? = null): Boolean {
        return when (sessionManager.checkAccessGate()) {
            NativeGateStatus.GRANTED -> true
            NativeGateStatus.EXPIRED -> {
                val expiredMsg = KeyVerifyMessages.EXPIRED_KEY
                sessionManager.clearSession(expiredMsg)
                onLocked?.invoke(expiredMsg)
                false
            }
            NativeGateStatus.BANNED -> {
                val bannedMsg = KeyVerifyMessages.DEVICE_BANNED
                sessionManager.clearSession(bannedMsg)
                onLocked?.invoke(bannedMsg)
                false
            }
            NativeGateStatus.TAMPERED -> {
                val tamperMsg = KeyVerifyMessages.INTEGRITY_FAILED
                sessionManager.clearSession(tamperMsg)
                onLocked?.invoke(tamperMsg)
                false
            }
            NativeGateStatus.UNAUTHENTICATED -> {
                sessionManager.clearSession(null)
                false
            }
        }
    }
}
