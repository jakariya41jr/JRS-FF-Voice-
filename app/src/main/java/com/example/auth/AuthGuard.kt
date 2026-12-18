package com.example.auth

/**
 * Central authorization guard that protects routes, data queries, and core features
 * against direct screen/component bypass when no valid backend session is active.
 */
class AuthGuard(
    private val sessionManager: SessionManager
) {
    fun hasValidAccess(): Boolean {
        return sessionManager.isCurrentlyAuthorized()
    }

    fun currentSessionOrNull(): AuthSession? {
        val active = sessionManager.session.value ?: return null
        if (!active.isValid()) return null
        return active
    }

    fun requireValidAccessOrLock(onLocked: ((String) -> Unit)? = null): Boolean {
        val session = sessionManager.session.value
        val config = sessionManager.runtimeConfig.value
        if (session == null || config == null || !config.validated) {
            sessionManager.clearSession(null)
            return false
        }
        if (!session.isValid()) {
            val expiredMsg = KeyVerifyMessages.EXPIRED_KEY
            sessionManager.clearSession(expiredMsg)
            onLocked?.invoke(expiredMsg)
            return false
        }
        if (config.banned) {
            val bannedMsg = KeyVerifyMessages.DEVICE_BANNED
            sessionManager.clearSession(bannedMsg)
            onLocked?.invoke(bannedMsg)
            return false
        }
        return true
    }
}
