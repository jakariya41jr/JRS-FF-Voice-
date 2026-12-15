package com.example.backup

object VoicePackPathHelper {
    val AUDIO_EXTENSIONS = setOf("wav", "mp3", "m4a", "aac", "ogg", "opus", "flac", "3gp")
    val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "bmp")

    fun stripUtf8Bom(raw: String): String {
        val noBom = if (raw.startsWith("\uFEFF")) raw.substring(1) else raw
        return noBom.trim()
    }

    fun normalizeArchivePath(raw: String): String {
        var path = raw.trim().replace('\\', '/')
        while (path.contains("//")) {
            path = path.replace("//", "/")
        }
        while (path.startsWith("./")) {
            path = path.removePrefix("./")
        }
        return path.trimStart('/').trimEnd('/')
    }

    fun titleFromPath(path: String): String {
        val norm = normalizeArchivePath(path)
        val fileName = norm.substringAfterLast('/')
        val stem = fileName.substringBeforeLast('.', fileName)
        return stem
            .replace('_', ' ')
            .replace('-', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
            .ifBlank { "Imported Voice" }
            .take(40)
    }

    fun extensionOf(path: String): String {
        val fileName = normalizeArchivePath(path).substringAfterLast('/')
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return if (ext == fileName.lowercase()) "" else ext
    }
}

class ArchiveEntryIndex(rawEntries: List<String>) {
    private data class IndexedEntry(
        val rawName: String,
        val normalized: String,
        val lowerNormalized: String
    )

    private val indexedEntries: List<IndexedEntry> = rawEntries
        .mapNotNull { raw ->
            val norm = VoicePackPathHelper.normalizeArchivePath(raw)
            if (norm.isBlank() || norm.contains("..") || norm.startsWith("__MACOSX/")) {
                null
            } else {
                IndexedEntry(
                    rawName = raw,
                    normalized = norm,
                    lowerNormalized = norm.lowercase()
                )
            }
        }

    val entryCount: Int get() = indexedEntries.size

    val rootPrefix: String? = detectRootPrefix(indexedEntries.map { it.normalized })

    private val exactMap: Map<String, String> = indexedEntries.associate { it.normalized to it.rawName }
    private val lowerMap: Map<String, String> = indexedEntries.associate { it.lowerNormalized to it.rawName }

    private val strippedLowerMap: Map<String, String> = buildMap {
        val prefix = rootPrefix
        if (!prefix.isNullOrBlank()) {
            val prefixSlash = "$prefix/"
            val prefixLower = prefixSlash.lowercase()
            indexedEntries.forEach { item ->
                if (item.lowerNormalized.startsWith(prefixLower)) {
                    putIfAbsent(item.lowerNormalized.removePrefix(prefixLower), item.rawName)
                }
            }
        }
    }

    fun findManifestEntry(): String? {
        val directCandidates = listOf("manifest.json", "pack.json")
        for (candidate in directCandidates) {
            lowerMap[candidate]?.let { return it }
            strippedLowerMap[candidate]?.let { return it }
        }
        // Shallowest manifest.json / pack.json anywhere in archive
        return indexedEntries
            .filter {
                val base = it.lowerNormalized.substringAfterLast('/')
                base == "manifest.json" || base == "pack.json"
            }
            .minByOrNull { it.normalized.count { ch -> ch == '/' } }
            ?.rawName
    }

    fun resolveEntry(rawRef: String?, preferredDirs: List<String> = emptyList()): String? {
        if (rawRef.isNullOrBlank()) return null
        val norm = VoicePackPathHelper.normalizeArchivePath(rawRef)
        if (norm.isBlank()) return null
        val lower = norm.lowercase()

        exactMap[norm]?.let { return it }
        lowerMap[lower]?.let { return it }

        if (!rootPrefix.isNullOrBlank()) {
            val prefixedLower = "${rootPrefix.lowercase()}/$lower"
            lowerMap[prefixedLower]?.let { return it }
        }

        strippedLowerMap[lower]?.let { return it }

        val withoutLeadingSegment = lower.substringAfter('/', "")
        if (withoutLeadingSegment.isNotBlank()) {
            lowerMap[withoutLeadingSegment]?.let { return it }
            strippedLowerMap[withoutLeadingSegment]?.let { return it }
        }

        val fileName = lower.substringAfterLast('/')
        if (fileName.isNotBlank()) {
            for (dir in preferredDirs) {
                val dirLower = dir.lowercase().trim('/')
                lowerMap["$dirLower/$fileName"]?.let { return it }
                strippedLowerMap["$dirLower/$fileName"]?.let { return it }
            }
            // Match any entry ending with /<fileName>
            indexedEntries.firstOrNull {
                it.lowerNormalized == fileName || it.lowerNormalized.endsWith("/$fileName")
            }?.let { return it.rawName }
        }

        return null
    }

    fun collectAudioEntries(): List<String> {
        val allAudio = indexedEntries.filter {
            VoicePackPathHelper.extensionOf(it.normalized) in VoicePackPathHelper.AUDIO_EXTENSIONS
        }
        if (allAudio.isEmpty()) return emptyList()

        val prefixLower = rootPrefix?.lowercase()?.let { "$it/" }
        val inAudioDir = allAudio.filter { entry ->
            val rel = if (prefixLower != null && entry.lowerNormalized.startsWith(prefixLower)) {
                entry.lowerNormalized.removePrefix(prefixLower)
            } else {
                entry.lowerNormalized
            }
            rel.startsWith("audio/") || rel.contains("/audio/")
        }

        val chosen = if (inAudioDir.isNotEmpty()) inAudioDir else allAudio
        return chosen.sortedBy { it.lowerNormalized }.map { it.rawName }
    }

    fun findMatchingImageForAudio(audioRawName: String): String? {
        val audioNorm = VoicePackPathHelper.normalizeArchivePath(audioRawName)
        val audioFileName = audioNorm.substringAfterLast('/')
        val stem = audioFileName.substringBeforeLast('.', audioFileName).lowercase()
        if (stem.isBlank()) return null

        val imageEntries = indexedEntries.filter {
            VoicePackPathHelper.extensionOf(it.normalized) in VoicePackPathHelper.IMAGE_EXTENSIONS
        }
        if (imageEntries.isEmpty()) return null

        // Prefer exact stem match inside images/ or thumbs/, then anywhere
        val exactStemInImageDirs = imageEntries.firstOrNull { entry ->
            val dir = entry.lowerNormalized.substringBeforeLast('/', "")
            val entryStem = entry.lowerNormalized.substringAfterLast('/').substringBeforeLast('.', "")
            (dir == "images" || dir.endsWith("/images") || dir == "thumbs" || dir.endsWith("/thumbs")) &&
                entryStem == stem
        }
        if (exactStemInImageDirs != null) return exactStemInImageDirs.rawName

        val exactStemAnywhere = imageEntries.firstOrNull { entry ->
            val entryStem = entry.lowerNormalized.substringAfterLast('/').substringBeforeLast('.', "")
            entryStem == stem
        }
        if (exactStemAnywhere != null) return exactStemAnywhere.rawName

        // Prefix match (e.g. 001.wav -> 001_cover.jpg)
        return imageEntries.firstOrNull { entry ->
            val entryStem = entry.lowerNormalized.substringAfterLast('/').substringBeforeLast('.', "")
            entryStem.startsWith("${stem}_") || entryStem.startsWith("${stem}-")
        }?.rawName
    }

    private fun detectRootPrefix(normalizedPaths: List<String>): String? {
        if (normalizedPaths.isEmpty()) return null
        // Check if manifest.json or pack.json sits under a single top-level folder
        val manifestPath = normalizedPaths.firstOrNull { path ->
            val lower = path.lowercase()
            lower == "manifest.json" || lower == "pack.json"
        }
        if (manifestPath != null) return null

        val nestedManifest = normalizedPaths
            .filter { path ->
                val base = path.substringAfterLast('/').lowercase()
                (base == "manifest.json" || base == "pack.json") && path.contains('/')
            }
            .minByOrNull { it.count { ch -> ch == '/' } }

        if (nestedManifest != null) {
            return nestedManifest.substringBeforeLast('/')
        }

        // Otherwise check if every entry shares the exact same first path segment
        val firstSegments = normalizedPaths.mapNotNull { path ->
            if (path.contains('/')) path.substringBefore('/') else null
        }.toSet()
        if (firstSegments.size == 1 && normalizedPaths.all { it.contains('/') }) {
            val seg = firstSegments.first()
            if (seg.lowercase() !in setOf("audio", "images", "thumbs")) {
                return seg
            }
        }
        return null
    }
}
