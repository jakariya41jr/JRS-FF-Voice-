package com.example.data.repository

import com.example.data.db.SoundCardEntity
import com.example.data.db.SoundCardFolderCrossRef

object LibraryFilterHelper {
    fun buildCardToFolderMap(refs: List<SoundCardFolderCrossRef>): Map<Long, Set<Long>> {
        if (refs.isEmpty()) return emptyMap()
        val map = LinkedHashMap<Long, MutableSet<Long>>()
        for (ref in refs) {
            map.getOrPut(ref.cardId) { LinkedHashSet() }.add(ref.folderId)
        }
        return map
    }

    fun buildFolderCounts(
        refs: List<SoundCardFolderCrossRef>,
        validCardIds: Set<Long>
    ): Map<Long, Int> {
        if (refs.isEmpty() || validCardIds.isEmpty()) return emptyMap()
        val counts = LinkedHashMap<Long, Int>()
        for (ref in refs) {
            if (ref.cardId in validCardIds) {
                counts[ref.folderId] = (counts[ref.folderId] ?: 0) + 1
            }
        }
        return counts
    }

    fun filterCards(
        cards: List<SoundCardEntity>,
        searchQuery: String,
        pinnedOnly: Boolean,
        selectedFolderId: Long?,
        cardToFolderIds: Map<Long, Set<Long>>
    ): List<SoundCardEntity> {
        val q = searchQuery.trim().lowercase()
        return cards.filter { card ->
            val matchesPin = !pinnedOnly || card.isPinned
            val matchesFolder = selectedFolderId == null ||
                (cardToFolderIds[card.id]?.contains(selectedFolderId) == true)
            val matchesQuery = q.isEmpty() ||
                card.title.lowercase().contains(q) ||
                card.format.lowercase().contains(q)
            matchesPin && matchesFolder && matchesQuery
        }
    }
}
