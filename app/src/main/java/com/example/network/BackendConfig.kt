package com.example.network

import com.example.BuildConfig
import com.example.security.NativeSecurityBridge
import com.example.security.SecurityCoreOps

/**
 * Centralized backend endpoint configuration bridged through the native C++ layer
 * so API paths are not stored as plaintext constants in Kotlin/DEX.
 */
object BackendConfig {
    private val ops: SecurityCoreOps get() = NativeSecurityBridge

    val baseUrl: String
        get() = BuildConfig.AUTH_BASE_URL.trimEnd('/')

    val configEndpoint: String
        get() = ops.buildEndpoint(baseUrl, NativeSecurityBridge.ENDPOINT_CONFIG)

    val verifyKeyEndpoint: String
        get() = ops.buildEndpoint(baseUrl, NativeSecurityBridge.ENDPOINT_API_INDEX)

    val publicConfigEndpoint: String
        get() = ops.buildEndpoint(baseUrl, NativeSecurityBridge.ENDPOINT_API_INDEX)

    val getKeyPortalUrl: String
        get() = ops.buildEndpoint(baseUrl, NativeSecurityBridge.ENDPOINT_PORTAL)

    const val CONNECT_TIMEOUT_MS = 10_000
    const val READ_TIMEOUT_MS = 12_000
    const val MAX_RETRY_ATTEMPTS = 2
    const val RETRY_DELAY_MS = 450L
}
