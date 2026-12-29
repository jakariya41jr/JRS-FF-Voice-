package com.example.auth

import android.annotation.SuppressLint
import android.content.Context
import android.media.MediaDrm
import android.os.Build
import android.provider.Settings
import com.example.security.NativeSecurityBridge
import com.example.security.ObfuscatedStrings
import com.example.security.SecurityCoreOps
import java.util.Locale
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Thin Kotlin wrapper that delegates hardware fingerprint normalization and
 * SHA-256 hashing to the native C++ library (`libjrs_core.so`), with a deterministic
 * app-scoped HMAC-SHA256 fallback.
 *
 * Uses Widevine `MediaDrm.PROPERTY_DEVICE_UNIQUE_ID` as the primary per-device token
 * so the hash stays identical across Clear Data, uninstall/reinstall, and APK
 * signing-key changes while still separating two physical phones of the same model.
 * Falls back to `Settings.Secure.ANDROID_ID` only when Widevine ID is unavailable
 * (e.g., stripped custom ROMs or emulators).
 *
 * Security rule: NEVER display this hash in UI, Toasts, Snackbars, or Logcat.
 */
object DeviceFingerprint {
    private const val MIN_WIDEVINE_BYTES = 8
    private const val WIDEVINE_PREFIX = "wdv:"

    // Widevine DRM scheme UUID: edef8ba9-79d6-4ace-a3c8-27dcd51d21ed
    private val WIDEVINE_UUID = UUID(-0x121074568629b532L, -0x5c37d8232ae2de13L)

    internal fun toValidWidevineHex(bytes: ByteArray?): String? {
        if (bytes == null || bytes.size < MIN_WIDEVINE_BYTES) return null
        if (bytes.all { it == 0.toByte() }) return null
        return buildString(bytes.size * 2) {
            for (b in bytes) {
                val hex = (b.toInt() and 0xFF).toString(16)
                if (hex.length == 1) append('0')
                append(hex)
            }
        }
    }

    internal fun resolveStableUniqueToken(
        widevineIdHex: String?,
        androidId: String?
    ): String? {
        val cleanWdv = widevineIdHex?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val isValidWdv = cleanWdv.length >= MIN_WIDEVINE_BYTES * 2 &&
            cleanWdv.all { it in '0'..'9' || it in 'a'..'f' } &&
            cleanWdv.any { it != '0' }
        if (isValidWdv) {
            return "$WIDEVINE_PREFIX$cleanWdv"
        }
        return androidId
    }

    private fun readWidevineDeviceUniqueIdHex(): String? {
        if (!runCatching { MediaDrm.isCryptoSchemeSupported(WIDEVINE_UUID) }.getOrDefault(false)) {
            return null
        }
        var mediaDrm: MediaDrm? = null
        return try {
            mediaDrm = MediaDrm(WIDEVINE_UUID)
            val bytes = mediaDrm.getPropertyByteArray(MediaDrm.PROPERTY_DEVICE_UNIQUE_ID)
            toValidWidevineHex(bytes)
        } catch (_: Throwable) {
            null
        } finally {
            try {
                if (mediaDrm != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        mediaDrm.close()
                    } else {
                        @Suppress("DEPRECATION")
                        mediaDrm.release()
                    }
                }
            } catch (_: Throwable) {
                // Ignore DRM close errors.
            }
        }
    }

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
        val hmacKey = ObfuscatedStrings.fallbackHmacKey().toByteArray(Charsets.UTF_8)
        mac.init(SecretKeySpec(hmacKey, "HmacSHA256"))
        val digest = mac.doFinal(payload.toByteArray(Charsets.UTF_8))
        hmacKey.fill(0)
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
        val widevineHex = readWidevineDeviceUniqueIdHex()
        val androidId = if (widevineHex == null) {
            runCatching {
                Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
            }.getOrNull()
        } else {
            null
        }
        val stableToken = resolveStableUniqueToken(
            widevineIdHex = widevineHex,
            androidId = androidId
        )

        return computeHardwareHash(
            board = Build.BOARD,
            brand = Build.BRAND,
            device = Build.DEVICE,
            hardware = Build.HARDWARE,
            model = Build.MODEL,
            manufacturer = Build.MANUFACTURER,
            androidId = stableToken,
            ops = ops
        )
    }
}
