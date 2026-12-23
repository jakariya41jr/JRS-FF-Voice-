package com.example.auth

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ForceUpdateInfo(
    val required: Boolean,
    val minVersionCode: Int? = null,
    val minVersionName: String? = null,
    val latestVersionName: String? = null,
    val downloadUrl: String? = null,
    val message: String = DEFAULT_FORCE_UPDATE_MESSAGE
) {
    companion object {
        const val DEFAULT_FORCE_UPDATE_MESSAGE =
            "অ্যাপটির নতুন ভার্সন পাওয়া গেছে। নিরবচ্ছিন্নভাবে ব্যবহার করতে হলে অনুগ্রহ করে এখনই আপডেট করুন।"
    }
}

/**
 * Compares app versions using integer versionCode whenever available (most reliable),
 * with semantic versionName comparison (e.g., 1.1 < 1.2 < 1.10) as fallback.
 */
object AppVersionComparator {
    fun isVersionOutdated(
        currentCode: Int,
        currentName: String,
        minCode: Int? = null,
        minName: String? = null
    ): Boolean {
        if (minCode != null && minCode > 0) {
            return currentCode < minCode
        }
        val cleanMin = minName?.trim().orEmpty()
        if (cleanMin.isEmpty()) return false
        return compareVersionNames(currentName, cleanMin) < 0
    }

    fun compareVersionNames(left: String, right: String): Int {
        val leftParts = parseSegments(left)
        val rightParts = parseSegments(right)
        if (leftParts.isEmpty() || rightParts.isEmpty()) return 0
        val maxLen = maxOf(leftParts.size, rightParts.size)
        for (i in 0 until maxLen) {
            val l = leftParts.getOrElse(i) { 0 }
            val r = rightParts.getOrElse(i) { 0 }
            if (l != r) return l.compareTo(r)
        }
        return 0
    }

    private fun parseSegments(raw: String): List<Int> {
        return raw.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('-')
            .substringBefore('+')
            .split('.')
            .mapNotNull { it.trim().toIntOrNull() }
    }
}

/**
 * Parses Force Update directives from backend responses (`GET /config`, `POST /api/index`,
 * HTTP 426 Upgrade Required, or any JSON response carrying forceUpdate / minVersion fields).
 * Pure Kotlin so it runs identically on Android and JVM unit tests.
 */
object ForceUpdateParser {
    private const val HTTP_UPGRADE_REQUIRED = 426

    fun parseIfRequired(
        httpCode: Int,
        rawJson: String,
        currentVersionCode: Int,
        currentVersionName: String,
        fallbackDownloadUrl: String? = null
    ): ForceUpdateInfo? {
        val trimmed = rawJson.trim()
        val isJson = trimmed.startsWith("{")

        val explicitFlag = if (isJson) {
            firstBooleanField(
                trimmed,
                listOf("forceUpdate", "force_update", "updateRequired", "update_required", "mustUpdate", "must_update")
            )
        } else {
            null
        }

        val minCode = if (isJson) {
            firstIntField(
                trimmed,
                listOf("minVersionCode", "min_version_code", "minimumVersionCode", "minimum_version_code")
            )
        } else {
            null
        }

        val minName = if (isJson) {
            firstStringField(
                trimmed,
                listOf("minVersionName", "min_version_name", "minVersion", "min_version", "minimumVersion", "minimum_version")
            )
        } else {
            null
        }

        val latestName = if (isJson) {
            firstStringField(
                trimmed,
                listOf("latestVersionName", "latest_version_name", "latestVersion", "latest_version")
            )
        } else {
            null
        }

        val downloadRaw = if (isJson) {
            firstStringField(
                trimmed,
                listOf("downloadUrl", "download_url", "updateUrl", "update_url", "apkUrl", "apk_url")
            )
        } else {
            null
        }

        val messageRaw = if (isJson) {
            firstStringField(
                trimmed,
                listOf("updateMessage", "update_message", "forceUpdateMessage", "force_update_message", "message")
            )
        } else {
            null
        }

        val outdatedByComparison = AppVersionComparator.isVersionOutdated(
            currentCode = currentVersionCode,
            currentName = currentVersionName,
            minCode = minCode,
            minName = minName
        )

        val required = httpCode == HTTP_UPGRADE_REQUIRED ||
            explicitFlag == true ||
            outdatedByComparison

        if (!required) return null

        val safeDownloadUrl = DynamicLinkParser.sanitizeHttpsUrl(downloadRaw)
            ?: DynamicLinkParser.sanitizeHttpsUrl(fallbackDownloadUrl)

        val finalMessage = messageRaw?.trim().takeIf { !it.isNullOrEmpty() }
            ?: ForceUpdateInfo.DEFAULT_FORCE_UPDATE_MESSAGE

        return ForceUpdateInfo(
            required = true,
            minVersionCode = minCode,
            minVersionName = minName?.trim().takeIf { !it.isNullOrEmpty() },
            latestVersionName = latestName?.trim().takeIf { !it.isNullOrEmpty() },
            downloadUrl = safeDownloadUrl,
            message = finalMessage
        )
    }

    private fun firstBooleanField(json: String, keys: List<String>): Boolean? {
        for (key in keys) {
            val regex = Regex(""""${Regex.escape(key)}"\s*:\s*(true|false|"true"|"false")""", RegexOption.IGNORE_CASE)
            val raw = regex.find(json)?.groupValues?.getOrNull(1)?.trim('"')?.lowercase()
            if (raw == "true") return true
            if (raw == "false") return false
        }
        return null
    }

    private fun firstIntField(json: String, keys: List<String>): Int? {
        for (key in keys) {
            val regex = Regex(""""${Regex.escape(key)}"\s*:\s*"?(\d+)"?""")
            val parsed = regex.find(json)?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (parsed != null) return parsed
        }
        return null
    }

    private fun firstStringField(json: String, keys: List<String>): String? {
        for (key in keys) {
            val regex = Regex(""""${Regex.escape(key)}"\s*:\s*"((?:\\.|[^"\\])*)"""")
            val match = regex.find(json)?.groupValues?.getOrNull(1)
            if (match != null) return unescapeJson(match)
        }
        return null
    }

    private fun unescapeJson(value: String): String {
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

/**
 * Safely appends current app version metadata to outgoing GET URLs and JSON POST bodies
 * without mutating native C++ request payload builders.
 */
object AppVersionPayloadHelper {
    fun appendVersionQueryParams(url: String, versionCode: Int, versionName: String): String {
        val safeName = versionName.trim().replace(Regex("[^a-zA-Z0-9._-]"), "")
        if (url.contains("versionCode=")) return url
        val separator = if (url.contains('?')) '&' else '?'
        return "${url}${separator}versionCode=$versionCode&versionName=$safeName"
    }

    fun injectVersionIntoJsonBody(
        rawBody: String?,
        versionCode: Int,
        versionName: String,
        packageName: String = ""
    ): String? {
        val trimmed = rawBody?.trim().orEmpty()
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return rawBody

        val safeName = versionName.trim()
            .replace("\\", "")
            .replace("\"", "")
        val safePkg = packageName.trim()
            .replace("\\", "")
            .replace("\"", "")

        val fields = ArrayList<String>(5)
        if (!trimmed.contains("\"versionCode\"")) {
            fields.add("\"versionCode\":$versionCode")
        }
        if (!trimmed.contains("\"versionName\"")) {
            fields.add("\"versionName\":\"$safeName\"")
        }
        if (!trimmed.contains("\"appVersion\"")) {
            fields.add("\"appVersion\":\"$safeName\"")
        }
        if (!trimmed.contains("\"app_version\"")) {
            fields.add("\"app_version\":\"$safeName\"")
        }
        if (safePkg.isNotEmpty() && !trimmed.contains("\"package\"")) {
            fields.add("\"package\":\"$safePkg\"")
        }
        if (fields.isEmpty()) return rawBody

        val versionSnippet = fields.joinToString(",")
        val inner = trimmed.substring(1, trimmed.length - 1).trim()
        return if (inner.isEmpty()) {
            "{$versionSnippet}"
        } else {
            "{$versionSnippet,$inner}"
        }
    }
}

/**
 * In-memory latch ensuring once the server mandates a Force Update, the app stays locked
 * until the user installs the updated APK and relaunches.
 */
class ForceUpdateController {
    private val _forceUpdateState = MutableStateFlow<ForceUpdateInfo?>(null)
    val forceUpdateState: StateFlow<ForceUpdateInfo?> = _forceUpdateState.asStateFlow()

    fun triggerForceUpdate(info: ForceUpdateInfo) {
        if (!info.required) return
        val existing = _forceUpdateState.value
        if (existing == null || (existing.downloadUrl.isNullOrBlank() && !info.downloadUrl.isNullOrBlank())) {
            _forceUpdateState.value = info
        }
    }

    fun isBlocked(): Boolean = _forceUpdateState.value != null
}
