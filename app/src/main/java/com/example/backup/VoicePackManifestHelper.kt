package com.example.backup

import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest

enum class DuplicateImportMode {
    SKIP_DUPLICATES,
    REPLACE_EXISTING,
    KEEP_BOTH
}

data class PackFolderSpec(
    val key: String,
    val name: String,
    val colorIndex: Int = 0,
    val sortOrder: Int = 0
)

data class PackImportSummary(
    val addedCount: Int,
    val replacedCount: Int,
    val skippedDuplicateCount: Int,
    val foldersCreatedCount: Int,
    val folderLinksRestoredCount: Int,
    val failedCount: Int = 0
) {
    fun toUserMessage(): String {
        if (addedCount == 0 && replacedCount == 0 && skippedDuplicateCount == 0 && failedCount > 0) {
            return "Could not extract valid audio clips from the selected pack."
        }
        val parts = mutableListOf<String>()
        parts.add("New added: $addedCount")
        if (replacedCount > 0) {
            parts.add("Replaced: $replacedCount")
        }
        parts.add("Duplicates skipped: $skippedDuplicateCount")
        if (folderLinksRestoredCount > 0) {
            parts.add("Folder links restored: $folderLinksRestoredCount")
        }
        if (foldersCreatedCount > 0) {
            parts.add("New folders: $foldersCreatedCount")
        }
        return parts.joinToString(" • ")
    }
}

/**
 * Pure-Kotlin helper for clip fingerprinting, folder key normalization, and
 * duplicate detection across `.jrsff` / `.jrsoff` / `.isfile` / `.zip` imports.
 */
object VoicePackManifestHelper {
    fun normalizeTitle(raw: String): String {
        return raw.trim()
            .lowercase()
            .replace(Regex("\\s+"), " ")
    }

    fun normalizeFolderName(raw: String): String {
        return raw.trim()
            .lowercase()
            .replace(Regex("\\s+"), " ")
    }

    fun folderExportKey(name: String, colorIndex: Int, fallbackId: Long = 0L): String {
        val slug = normalizeFolderName(name)
            .replace(Regex("[^a-z0-9\\u0980-\\u09FF]+"), "_")
            .trim('_')
        return if (slug.isNotEmpty()) {
            "f_${slug}_$colorIndex"
        } else {
            "f_id_${fallbackId}_$colorIndex"
        }
    }

    fun computeSha256(file: File): String? {
        if (!file.exists() || !file.isFile || file.length() <= 0L) return null
        return runCatching {
            FileInputStream(file).use { computeSha256(it) }
        }.getOrNull()
    }

    fun computeSha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
        val hash = digest.digest()
        val sb = StringBuilder(hash.size * 2)
        for (b in hash) {
            val v = b.toInt() and 0xFF
            sb.append(HEX_CHARS[v ushr 4])
            sb.append(HEX_CHARS[v and 0x0F])
        }
        return sb.toString()
    }

    fun fallbackFingerprint(
        title: String,
        durationMs: Long,
        byteSize: Long,
        sourceKey: String? = null
    ): String {
        val normTitle = normalizeTitle(title)
        val normSource = sourceKey?.trim()?.lowercase().orEmpty()
        val durBucket = if (durationMs > 0L) durationMs / 100L else 0L
        return if (byteSize > 0L) {
            "meta:$normTitle|$durBucket|$byteSize"
        } else {
            "meta:$normTitle|$durBucket|$normSource"
        }
    }

    /**
     * Resolves an item's candidate folder names/keys against the pack's folder list
     * and returns deduplicated [PackFolderSpec] entries to ensure exist locally.
     */
    fun resolveItemFolders(
        itemFolderKeys: List<String>,
        itemFolderNames: List<String>,
        packFolders: List<PackFolderSpec>
    ): List<PackFolderSpec> {
        if (itemFolderKeys.isEmpty() && itemFolderNames.isEmpty()) return emptyList()
        val byKey = LinkedHashMap<String, PackFolderSpec>()
        val byNormName = LinkedHashMap<String, PackFolderSpec>()
        packFolders.forEach { spec ->
            if (spec.key.isNotBlank()) byKey[spec.key.trim()] = spec
            val norm = normalizeFolderName(spec.name)
            if (norm.isNotEmpty() && norm !in byNormName) byNormName[norm] = spec
        }

        val resolved = LinkedHashMap<String, PackFolderSpec>()
        itemFolderKeys.forEach { rawKey ->
            val key = rawKey.trim()
            val match = byKey[key] ?: byNormName[normalizeFolderName(key)]
            if (match != null) {
                resolved[normalizeFolderName(match.name)] = match
            }
        }
        itemFolderNames.forEach { rawName ->
            val cleanName = rawName.trim().take(28)
            val norm = normalizeFolderName(cleanName)
            if (norm.isNotEmpty()) {
                val match = byNormName[norm]
                if (match != null) {
                    resolved[norm] = match
                } else {
                    resolved.getOrPut(norm) {
                        PackFolderSpec(
                            key = folderExportKey(cleanName, 0),
                            name = cleanName,
                            colorIndex = 0,
                            sortOrder = Int.MAX_VALUE
                        )
                    }
                }
            }
        }
        return resolved.values.toList()
    }

    /**
     * Matches an incoming item against existing library cards by SHA-256 first,
     * falling back to normalized title + duration bucket + byte size (or source key).
     */
    fun findMatchingCardId(
        audioSha256: String?,
        title: String,
        durationMs: Long,
        byteSize: Long,
        existingBySha: Map<String, Long>,
        existingByFallback: Map<String, Long>
    ): Long? {
        if (!audioSha256.isNullOrBlank()) {
            existingBySha[audioSha256.lowercase()]?.let { return it }
        }
        val fb = fallbackFingerprint(title, durationMs, byteSize)
        return existingByFallback[fb]
    }

    private val HEX_CHARS = "0123456789abcdef".toCharArray()
}
