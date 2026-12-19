package com.valoser.futacha.shared.classic.futaber

import com.valoser.futacha.shared.model.ThreadHistoryEntry
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * A tab is only a registered (board, thread) key: the title, thumbnail and reply count shown
 * come from the shared history, so no thread data is copied. Tabs exist only when the user
 * adds them; opening a thread never adds one.
 */
internal data class FutaberTabKey(val boardId: String, val threadId: String)

/** A damaged or unknown stored value reads as no tabs rather than failing. */
internal fun decodeFutaberTabs(stored: String?): List<FutaberTabKey> = readFutaberTabs(stored).items

/** The stored tabs and whether every row was kept: a row that does not read or a repeat is not. */
internal fun readFutaberTabs(stored: String?): com.valoser.futacha.shared.classic.StoredListRead<FutaberTabKey> {
    if (stored.isNullOrBlank()) return com.valoser.futacha.shared.classic.StoredListRead.Whole(emptyList())
    val raw = runCatching { Json.decodeFromString(ListSerializer(String.serializer()), stored) }
        .getOrNull() ?: return com.valoser.futacha.shared.classic.StoredListRead.Unreadable
    val decoded = raw.mapNotNull { entry ->
        val parts = entry.split(KEY_SEPARATOR)
        if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank()) null
        else FutaberTabKey(parts[0], parts[1])
    }
    return com.valoser.futacha.shared.classic.storedListRead(raw.size, decoded, decoded.distinct())
}

/**
 * F27: the count the tab strip and the panel's history and tabs show: replies, as futaber (and the catalog) count them.
 * The history keeps the posts including the first (the shared unit, docs/futaber-evolution-data-2026-10-31.md §2.2), so
 * one is taken off for showing only; nothing stored changes.
 */
internal fun futaberShownReplyCount(storedPosts: Int): Int = (storedPosts - 1).coerceAtLeast(0)

/**
 * The history rows of [keys] only (the last row of a key wins, as `associateBy` did). Audit L25: the tab strip and the
 * favourites need a handful of rows, and a table of the whole history (up to 20,000 rows) was built on every history change.
 */
internal fun futaberHistoryRowsFor(keys: Set<FutaberTabKey>, history: List<ThreadHistoryEntry>): Map<FutaberTabKey, ThreadHistoryEntry> {
    if (keys.isEmpty()) return emptyMap()
    val out = HashMap<FutaberTabKey, ThreadHistoryEntry>(keys.size * 2)
    history.forEach { entry ->
        val key = FutaberTabKey(entry.boardId, entry.threadId)
        if (key in keys) out[key] = entry
    }
    return out
}

internal const val KEY_SEPARATOR = '\n'
