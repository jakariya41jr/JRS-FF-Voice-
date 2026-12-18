package com.example.auth

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import com.example.security.NativeSecurityBridge
import com.example.security.SecurityCoreOps

/**
 * Thin Kotlin wrapper that delegates hardware fingerprint normalization and
 * SHA-256 hashing to the native C++ library (`libjrs_core.so`).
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
        androidId: String?,
        ops: SecurityCoreOps = NativeSecurityBridge
    ): String {
        return ops.computeDeviceHash(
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
