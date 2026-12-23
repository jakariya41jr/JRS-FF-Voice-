package com.example.auth

import com.example.security.NativeGateStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

enum class SessionExpiryState {
    ACTIVE,
    EXPIRING_SOON,
    EXPIRED,
    FALLBACK
}

data class SessionExpiryDisplay(
    val state: SessionExpiryState,
    val headline: String,
    val detail: String? = null
)

/**
 * Formats Access Key expiry state consistently with SessionManager and the native C++ gate.
 */
object SessionExpiryFormatter {
    private const val MINUTE_MS = 60_000L
    private const val HOUR_MS = 3_600_000L
    private const val DAY_MS = 86_400_000L
    private const val DATE_PATTERN = "dd MMM yyyy, hh:mm a"

    fun format(
        session: AuthSession?,
        gateStatus: NativeGateStatus,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): SessionExpiryDisplay {
        val expiresAt = session?.expiresAtMillis?.takeIf { it > 0L }

        if (gateStatus == NativeGateStatus.EXPIRED || (expiresAt != null && nowMillis >= expiresAt)) {
            val detail = expiresAt?.let { "Expired on ${formatTimestamp(it, timeZone)}" }
            return SessionExpiryDisplay(
                state = SessionExpiryState.EXPIRED,
                headline = "Expired",
                detail = detail
            )
        }

        if (gateStatus == NativeGateStatus.BANNED) {
            return SessionExpiryDisplay(
                state = SessionExpiryState.EXPIRED,
                headline = "Blocked",
                detail = null
            )
        }

        if (gateStatus == NativeGateStatus.TAMPERED) {
            return SessionExpiryDisplay(
                state = SessionExpiryState.EXPIRED,
                headline = "Integrity Failed",
                detail = "Official build required"
            )
        }

        if (gateStatus != NativeGateStatus.GRANTED || session == null) {
            return SessionExpiryDisplay(
                state = SessionExpiryState.FALLBACK,
                headline = "Session unavailable",
                detail = null
            )
        }

        if (expiresAt != null) {
            val remainingMs = (expiresAt - nowMillis).coerceAtLeast(0L)
            val days = remainingMs / DAY_MS
            val hours = (remainingMs % DAY_MS) / HOUR_MS
            val mins = (remainingMs % HOUR_MS) / MINUTE_MS

            val remainingText = when {
                days > 0L && hours > 0L -> "${days}d ${hours}h remaining"
                days > 0L -> "${days}d remaining"
                hours > 0L && mins > 0L -> "${hours}h ${mins}m remaining"
                hours > 0L -> "${hours}h remaining"
                mins > 0L -> "${mins}m remaining"
                else -> "< 1m remaining"
            }

            val state = if (remainingMs <= HOUR_MS) {
                SessionExpiryState.EXPIRING_SOON
            } else {
                SessionExpiryState.ACTIVE
            }

            return SessionExpiryDisplay(
                state = state,
                headline = remainingText,
                detail = "Expires ${formatTimestamp(expiresAt, timeZone)}"
            )
        }

        val durationDetail = session.durationHours
            ?.takeIf { it > 0 }
            ?.let { "${it}h access plan" }

        return SessionExpiryDisplay(
            state = SessionExpiryState.FALLBACK,
            headline = "Active session",
            detail = durationDetail
        )
    }

    private fun formatTimestamp(epochMillis: Long, timeZone: TimeZone): String {
        val formatter = SimpleDateFormat(DATE_PATTERN, Locale.US)
        formatter.timeZone = timeZone
        return formatter.format(Date(epochMillis))
    }
}
