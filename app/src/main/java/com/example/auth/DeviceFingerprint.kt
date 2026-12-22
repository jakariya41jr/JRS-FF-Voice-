package com.example.auth

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import com.example.security.NativeSecurityBridge
import com.example.security.SecurityCoreOps
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Thin Kotlin wrapper that delegates hardware fingerprint normalization and
 * SHA-256 hashing to the native C++ library (`libjrs_core.so`), with a deterministic
 * app-scoped HMAC-SHA256 fallback so a valid key is never rejected after Clear Data.
 *
 * Security rule: NEVER display this hash in UI, Toasts, Snackbars, or Logcat.
 */
object DeviceFingerprint {
    private const val FALLBACK_HMAC_KEY = "com.jrs.ffvoice::stable-device-id-v1"

    fun computeFallbackHmacDeviceId(
        board: String?,
        brand: String?,
        device: String?,
        hardware: String?,
        model: String?,
        manufacturer: String?,
        androidId: String?
    ): String {
        fun norm(raw: String?, label: String): String {
            val clean = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return if (clean.isEmpty() || clean == "unknown") "fallback_$label" else clean
        }
        val payload = listOf(
            norm(board, "board"),
            norm(brand, "brand"),
            norm(device, "device"),
            norm(hardware, "hardware"),
            norm(model, "model"),
            norm(manufacturer, "manufacturer"),
            norm(androidId, "android_id")
        ).joinToString("|")

        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(FALLBACK_HMAC_KEY.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        val digest = mac.doFinal(payload.toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            for (b in digest) {
                val hex = (b.toInt() and 0xFF).toString(16)
                if (hex.length == 1) append('0')
                append(hex)
            }
        }
    }

    fun computeHardwareHash(
        board: String?,
        brand: String?,
        device: String?,
        hardware: String?,
        model: String?,
        manufacturer: String?,
        androidId: String?,
        ops: SecurityCoreOps = NativeSecurityBridge
    ): String {
        val nativeDigest = runCatching {
            ops.computeDeviceHash(
                board = board,
                brand = brand,
                device = device,
                hardware = hardware,
                model = model,
                manufacturer = manufacturer,
                androidId = androidId
            )
        }.getOrDefault("")
        if (nativeDigest.isNotBlank()) return nativeDigest
        return computeFallbackHmacDeviceId(
            board = board,
            brand = brand,
            device = device,
            hardware = hardware,
            model = model,
            manufacturer = manufacturer,
            androidId = androidId
        )
    }

    @SuppressLint("HardwareIds")
    fun getPersistentDeviceHash(
        context: Context,
        ops: SecurityCoreOps = NativeSecurityBridge
    ): String {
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
            androidId = androidId,
            ops = ops
        )
    }
}
