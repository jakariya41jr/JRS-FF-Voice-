package com.example.network

import com.example.BuildConfig

/**
 * Centralized backend endpoint configuration sourced from BuildConfig / environment.
 */
object BackendConfig {
    val baseUrl: String = BuildConfig.AUTH_BASE_URL.trimEnd('/')
    val configEndpoint: String = "$baseUrl/config"
    val verifyKeyEndpoint: String = "$baseUrl/api/index"
    val publicConfigEndpoint: String = "$baseUrl/api/index"
    val getKeyPortalUrl: String = baseUrl

    const val CONNECT_TIMEOUT_MS = 10_000
    const val READ_TIMEOUT_MS = 12_000
    const val MAX_RETRY_ATTEMPTS = 2
    const val RETRY_DELAY_MS = 450L
}
