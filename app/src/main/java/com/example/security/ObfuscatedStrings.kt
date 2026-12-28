package com.example.security

/**
 * Lightweight runtime decoder for sensitive Kotlin constants so they do not
 * appear as plaintext string literals inside DEX bytecode under static inspection.
 */
internal object ObfuscatedStrings {
    private fun decode(encoded: IntArray, key: Int): String {
        val out = ByteArray(encoded.size)
        for (i in encoded.indices) {
            val mask = ((key + i * 31) xor ((key * 7 + i * 13) and 0xFF)) and 0xFF
            val add = (i * 17 + (key ushr 1)) and 0xFF
            val v = (encoded[i] - add) and 0xFF
            out[i] = (v xor mask).toByte()
        }
        return String(out, Charsets.UTF_8)
    }

    // Encoded form of internal fallback HMAC domain separator (no plaintext in DEX).
    private val FALLBACK_DOMAIN_BYTES = intArrayOf(
        124, 211, 180, 100, 135, 178, 54, 112, 159, 194, 245, 173,
        174, 155, 96, 84, 115, 151, 251, 27, 95, 160, 152, 99,
        77, 149, 37, 27, 72, 113, 88, 183, 149, 181, 173, 27
    )

    fun fallbackHmacKey(): String = decode(FALLBACK_DOMAIN_BYTES, 0x5A)
}
