package com.example.auth

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import java.security.MessageDigest

/**
 * Computes a deterministic hardware fingerprint (SHA-256) that persists across
 * Clear Data and app uninstall/reinstall on the same device.
 *
 * Security rule: NEVER display this hash in UI, Toasts, Snackbars, or Logcat.
 */
object DeviceFingerprint {
    fun computeHardwareHash(
        board: String?,
        brand: String?,
        device: String?,
        hardware: String?,
        model: String?,
        manufacturer: String?,
        androidId: String?
    ): String {
        val rawFingerprint = listOf(
            board.normalizeSegment("board"),
            brand.normalizeSegment("brand"),
            device.normalizeSegment("device"),
            hardware.normalizeSegment("hardware"),
            model.normalizeSegment("model"),
            manufacturer.normalizeSegment("manufacturer"),
            androidId.normalizeSegment("android_id")
        ).joinToString(separator = "|")

        val digest = MessageDigest.getInstance("SHA-256")
            .digest(rawFingerprint.toByteArray(Charsets.UTF_8))

        return buildString(digest.size * 2) {
            for (byte in digest) {
                val hex = (byte.toInt() and 0xFF).toString(16)
                if (hex.length == 1) append('0')
                append(hex)
            }
        }
    }

    @SuppressLint("HardwareIds")
    fun getPersistentDeviceHash(context: Context): String {
        val androidId = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull()

        return computeHardwareHash(
            board = Build.BOARD,
            brand = Build.BRAND,
            device = Build.DEVICE,
            hardware = Build.HARDWARE,
            model = Build.MODEL,
            manufacturer = Build.MANUFACTURER,
            androidId = androidId
        )
    }

    private fun String?.normalizeSegment(fallbackLabel: String): String {
        val cleaned = this?.trim()?.lowercase().orEmpty()
        return if (cleaned.isNotEmpty() && cleaned != "unknown") cleaned else "unknown_$fallbackLabel"
    }
}
