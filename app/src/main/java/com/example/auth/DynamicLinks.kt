package com.example.auth

import java.net.URI

/**
 * Holds dynamically synced external links for LoginScreen.
 * Null means the link is unavailable, blank, or failed strict https:// validation,
 * in which case the corresponding UI button is hidden/disabled.
 */
data class DynamicLinks(
    val youtubeUrl: String? = null,
    val telegramUrl: String? = null,
    val websiteUrl: String? = null,
    val getKeyUrl: String? = null
) {
    fun hasAnyChannelLink(): Boolean = !youtubeUrl.isNullOrBlank() || !telegramUrl.isNullOrBlank()
}

object DynamicLinkParser {
    /**
     * Strictly accepts only well-formed https:// URLs with a valid host.
     * Rejects empty values, http://, javascript:, data:, intent:, or malformed URIs.
     */
    fun sanitizeHttpsUrl(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        if (!trimmed.startsWith("https://", ignoreCase = true)) return null

        val normalized = "https://" + trimmed.substring(8)
        if (normalized.any { it.isWhitespace() || it.code < 0x20 }) return null

        return try {
            val uri = URI(normalized)
            val host = uri.host?.trim().orEmpty()
            if (!uri.scheme.equals("https", ignoreCase = true)) return null
            if (host.isEmpty() || !host.contains('.')) return null
            normalized
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Parses dynamic links from either `GET /config` (`youtube_url`, `telegram_url`, `website_url`, `get_key_url`)
     * or `POST /api/index` `get_public_config` (`links.youtubeLink`, `links.telegramLink`, etc.).
     * Pure Kotlin so it runs identically on Android and JVM unit tests.
     */
    fun parseConfigResponse(
        rawJson: String,
        fallbackGetKeyPortalUrl: String
    ): DynamicLinks? {
        val trimmed = rawJson.trim()
        if (!trimmed.startsWith("{")) return null

        val okFlag = extractBooleanField(trimmed, "ok") ?: extractBooleanField(trimmed, "success")
        if (okFlag == false) return null

        val youtubeRaw = firstPresentField(
            trimmed,
            listOf("youtube_url", "youtubeUrl", "youtubeLink", "youtube")
        )
        val telegramRaw = firstPresentField(
            trimmed,
            listOf("telegram_url", "telegramUrl", "telegramLink", "telegram")
        )
        val websiteRaw = firstPresentField(
            trimmed,
            listOf("website_url", "websiteUrl", "websiteLink", "website")
        )
        val getKeyField = findPresentField(
            trimmed,
            listOf("get_key_url", "getKeyUrl", "getKeyLink", "key_url", "keyUrl")
        )

        val resolvedGetKey = if (getKeyField != null) {
            sanitizeHttpsUrl(getKeyField)
        } else {
            sanitizeHttpsUrl(fallbackGetKeyPortalUrl)
        }

        return DynamicLinks(
            youtubeUrl = sanitizeHttpsUrl(youtubeRaw),
            telegramUrl = sanitizeHttpsUrl(telegramRaw),
            websiteUrl = sanitizeHttpsUrl(websiteRaw),
            getKeyUrl = resolvedGetKey
        )
    }

    private fun firstPresentField(json: String, keys: List<String>): String? {
        for (key in keys) {
            val found = extractStringField(json, key)
            if (found != null) return found
        }
        return null
    }

    private fun findPresentField(json: String, keys: List<String>): String? {
        for (key in keys) {
            val regex = Regex(""""${Regex.escape(key)}"\s*:\s*"((?:\\.|[^"\\])*)"""")
            val match = regex.find(json) ?: continue
            val group = match.groups[1]?.value ?: continue
            return unescapeJsonString(group)
        }
        return null
    }

    private fun extractStringField(json: String, key: String): String? {
        val regex = Regex(""""${Regex.escape(key)}"\s*:\s*"((?:\\.|[^"\\])*)"""")
        val raw = regex.find(json)?.groupValues?.getOrNull(1) ?: return null
        return unescapeJsonString(raw)
    }

    private fun extractBooleanField(json: String, key: String): Boolean? {
        val regex = Regex(""""${Regex.escape(key)}"\s*:\s*(true|false|"true"|"false")""", RegexOption.IGNORE_CASE)
        val match = regex.find(json)?.groupValues?.getOrNull(1)?.trim('"')?.lowercase()
        return when (match) {
            "true" -> true
            "false" -> false
            else -> null
        }
    }

    private fun unescapeJsonString(value: String): String {
        val sb = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '\\' && i + 1 < value.length) {
                when (val next = value[i + 1]) {
                    '\\' -> sb.append('\\')
                    '/' -> sb.append('/')
                    '"' -> sb.append('"')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    'u' -> {
                        if (i + 5 < value.length) {
                            val hex = value.substring(i + 2, i + 6).toIntOrNull(16)
                            if (hex != null) {
                                sb.append(hex.toChar())
                                i += 4
                            } else {
                                sb.append("\\u")
                            }
                        } else {
                            sb.append("\\u")
                        }
                    }
                    else -> sb.append(next)
                }
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }
}
