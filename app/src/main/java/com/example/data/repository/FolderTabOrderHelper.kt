package com.example.data.repository

import com.example.data.db.SoundFolderEntity

/**
 * Pure-Kotlin ordering helper for the Sound Library filter bar tabs/chips.
 * Persisted solely in local AppPreferences; never affects FloatingOverlayService.
 */
object FolderTabOrderHelper {
    const val KEY_ALL_SOUNDS = "builtin:all"
    const val KEY_PINNED = "builtin:pinned"
    private const val FOLDER_PREFIX = "folder:"

    fun folderKey(folderId: Long): String = "$FOLDER_PREFIX$folderId"

    fun parseFolderId(key: String): Long? {
        if (!key.startsWith(FOLDER_PREFIX)) return null
        return key.removePrefix(FOLDER_PREFIX).toLongOrNull()
    }

    fun resolveOrderedKeys(
        storedOrder: List<String>,
        folders: List<SoundFolderEntity>
    ): List<String> {
        val validKeys = LinkedHashSet<String>(folders.size + 2)
        validKeys.add(KEY_ALL_SOUNDS)
        validKeys.add(KEY_PINNED)
        folders.forEach { validKeys.add(folderKey(it.id)) }

        val result = ArrayList<String>(validKeys.size)
        val seen = HashSet<String>(validKeys.size)

        storedOrder.forEach { rawKey ->
            val key = rawKey.trim()
            if (key in validKeys && seen.add(key)) {
                result.add(key)
            }
        }
        validKeys.forEach { key ->
            if (seen.add(key)) {
                result.add(key)
            }
        }
        return result
    }

    fun moveItem(order: List<String>, fromIndex: Int, toIndex: Int): List<String> {
        if (fromIndex == toIndex) return order
        if (fromIndex !in order.indices || toIndex !in order.indices) return order
        val mutable = order.toMutableList()
        val item = mutable.removeAt(fromIndex)
        mutable.add(toIndex, item)
        return mutable
    }

    fun serialize(order: List<String>): String {
        return order.map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString(",")
    }

    fun deserialize(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }
}
