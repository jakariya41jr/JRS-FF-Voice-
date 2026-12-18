package com.example.data.repository

import com.example.data.db.SoundFolderEntity

/**
 * Pure-Kotlin ordering helper for the Sound Library and Floating Overlay filter tabs/chips.
 * Persisted solely in local AppPreferences so Room schema v4 and MIGRATION_3_4 stay untouched.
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

/**
 * Pure-Kotlin helper for FloatingOverlayService tab ordering, fallback, and clip filtering.
 */
object OverlayTabHelper {
    val FOLDER_ACCENT_HEX: Array<String> = arrayOf(
        "#38BDF8", // Sky Teal
        "#818CF8", // Soft Indigo
        "#34D399", // Muted Emerald
        "#FBBF24", // Warm Amber
        "#FB7185", // Soft Coral
        "#2DD4BF"  // Cool Mint
    )

    fun accentHexFor(colorIndex: Int): String {
        val safe = ((colorIndex % FOLDER_ACCENT_HEX.size) + FOLDER_ACCENT_HEX.size) % FOLDER_ACCENT_HEX.size
        return FOLDER_ACCENT_HEX[safe]
    }

    fun resolveActiveTabKey(
        currentKey: String,
        orderedKeys: List<String>
    ): String {
        if (currentKey in orderedKeys) return currentKey
        return when {
            FolderTabOrderHelper.KEY_PINNED in orderedKeys -> FolderTabOrderHelper.KEY_PINNED
            FolderTabOrderHelper.KEY_ALL_SOUNDS in orderedKeys -> FolderTabOrderHelper.KEY_ALL_SOUNDS
            else -> orderedKeys.firstOrNull() ?: FolderTabOrderHelper.KEY_PINNED
        }
    }

    fun filterForTab(
        cards: List<com.example.data.db.SoundCardEntity>,
        activeTabKey: String,
        cardToFolderIds: Map<Long, Set<Long>>
    ): List<com.example.data.db.SoundCardEntity> {
        return when (activeTabKey) {
            FolderTabOrderHelper.KEY_PINNED -> LibraryFilterHelper.filterCards(
                cards = cards,
                searchQuery = "",
                pinnedOnly = true,
                selectedFolderId = null,
                cardToFolderIds = cardToFolderIds
            )
            FolderTabOrderHelper.KEY_ALL_SOUNDS -> cards
            else -> {
                val folderId = FolderTabOrderHelper.parseFolderId(activeTabKey)
                if (folderId == null) {
                    cards
                } else {
                    LibraryFilterHelper.filterCards(
                        cards = cards,
                        searchQuery = "",
                        pinnedOnly = false,
                        selectedFolderId = folderId,
                        cardToFolderIds = cardToFolderIds
                    )
                }
            }
        }
    }
}
