package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.util.cutText


data class WatchAlertNotificationLedgerEntry(
    val key: String,
    val notifiedAtEpochMillis: Long
)

object WatchAlertNotificationLedger {
    const val DEFAULT_MAX_ENTRIES: Int = 5_000
    private const val MAX_PARSED_ENTRIES: Int = 20_000
    private const val MAX_SERIALIZED_CHARS: Int = 2 * 1024 * 1024
    private const val MAX_KEY_CHARS: Int = 8_192

    fun filterNewMatches(
        serializedEntries: String?,
        legacyKeys: Set<String> = emptySet(),
        matches: List<CatalogWatchAlertMatch>
    ): List<CatalogWatchAlertMatch> {
        if (matches.isEmpty()) return emptyList()
        val notifiedKeys = readEntries(serializedEntries, legacyKeys).mapTo(mutableSetOf()) { it.key }
        return matches.filterNot { match -> match.identityKey in notifiedKeys }
    }

    fun markMatches(
        serializedEntries: String?,
        legacyKeys: Set<String> = emptySet(),
        matches: List<CatalogWatchAlertMatch>,
        nowMillis: Long,
        maxEntries: Int = DEFAULT_MAX_ENTRIES
    ): String {
        if (matches.isEmpty()) {
            return serialize(readEntries(serializedEntries, legacyKeys))
        }
        val orderedEntries = readEntries(serializedEntries, legacyKeys).toMutableList()
        val existingKeys = orderedEntries.mapTo(mutableSetOf()) { it.key }
        matches.forEach { match ->
            if (existingKeys.add(match.identityKey)) {
                orderedEntries += WatchAlertNotificationLedgerEntry(match.identityKey, nowMillis)
            }
        }
        val preserveKeys = matches.mapTo(mutableSetOf()) { it.identityKey }
        return serialize(capEntries(orderedEntries, preserveKeys, maxEntries))
    }

    fun readEntries(
        serializedEntries: String?,
        legacyKeys: Set<String> = emptySet()
    ): List<WatchAlertNotificationLedgerEntry> {
        if (!serializedEntries.isNullOrBlank()) {
            // Whole lines only: a line cut at the limit would read as a different, shorter key.
            return serializedEntries
                .wholeLinesWithin(MAX_SERIALIZED_CHARS)
                .lineSequence()
                .take(MAX_PARSED_ENTRIES)
                .mapNotNull { line ->
                    val timestamp = line.substringBefore('\t').toLongOrNull() ?: return@mapNotNull null
                    // A key is never cut (a cut one is another alert's key): one over the limit is left out.
                    val key = line.substringAfter('\t', missingDelimiterValue = "")
                        .takeIf { it.isNotBlank() && it.length <= MAX_KEY_CHARS }
                        ?: return@mapNotNull null
                    WatchAlertNotificationLedgerEntry(key, timestamp)
                }
                .distinctBy { it.key }
                .toList()
        }
        return legacyKeys
            .asSequence()
            .take(MAX_PARSED_ENTRIES)
            .filter { it.isNotBlank() && it.length <= MAX_KEY_CHARS }
            .distinct()
            .map { key -> WatchAlertNotificationLedgerEntry(key, 0L) }
            .toList()
    }

    private fun capEntries(
        entries: List<WatchAlertNotificationLedgerEntry>,
        preserveKeys: Set<String>,
        maxEntries: Int
    ): List<WatchAlertNotificationLedgerEntry> {
        val sorted = entries
            .distinctBy { it.key }
            .sortedBy { it.notifiedAtEpochMillis }
        val retained = sorted.takeLast(maxEntries.coerceAtLeast(0)).toMutableList()
        val retainedKeys = retained.mapTo(mutableSetOf()) { it.key }
        sorted
            .asSequence()
            .filter { it.key in preserveKeys && it.key !in retainedKeys }
            .forEach { entry ->
                retained += entry
                retainedKeys += entry.key
            }
        return retained.sortedBy { it.notifiedAtEpochMillis }
    }

    private fun serialize(entries: List<WatchAlertNotificationLedgerEntry>): String {
        var retainedChars = 0
        val retainedNewestFirst = buildList {
            for (entry in entries.asReversed()) {
                if (entry.key.length > MAX_KEY_CHARS) continue // never cut: a cut key is another alert's
                val line = "${entry.notifiedAtEpochMillis}\t${entry.key}"
                val separatorChars = if (isEmpty()) 0 else 1
                if (line.length + separatorChars > MAX_SERIALIZED_CHARS - retainedChars) continue
                add(line)
                retainedChars += line.length + separatorChars
            }
        }
        return retainedNewestFirst.asReversed().joinToString("\n")
    }
}

/** The longest text up to [maxChars] that ends at a line's end (no line is cut). */
private fun String.wholeLinesWithin(maxChars: Int): String {
    if (length <= maxChars) return this
    val end = lastIndexOf('\n', maxChars)
    return if (end < 0) "" else substring(0, end)
}

data class CatalogWatchAlertMatch(
    val threadId: String,
    val boardId: String,
    val boardName: String,
    val boardUrl: String,
    val title: String,
    val titleImageUrl: String,
    val replyCount: Int,
    val detectedAtEpochMillis: Long
) {
    val identityKey: String
        get() = "${boardId.ifBlank { boardUrl }}::$threadId"

    companion object {
        const val THREAD_ID_MAX_CHARS = 128
        const val BOARD_ID_MAX_CHARS = 256
        const val BOARD_NAME_MAX_CHARS = 256
        const val TITLE_MAX_CHARS = 1_000
        const val URL_MAX_CHARS = 8_192

        /**
         * The one way an alert is made from what the phone found. An id or a URL is never cut (2026-12-15: a cut one
         * named another thread or board, and the watch opened it): one over its limit refuses the alert, and an image
         * address over it leaves the image out. Only the title and the board name, shown, are cut (never inside a
         * character).
         */
        fun of(
            threadId: String,
            boardId: String,
            boardName: String,
            boardUrl: String,
            title: String,
            titleImageUrl: String,
            replyCount: Int,
            detectedAtEpochMillis: Long,
        ): CatalogWatchAlertMatch? {
            if (threadId.isBlank() || threadId.length > THREAD_ID_MAX_CHARS) return null
            if (boardId.length > BOARD_ID_MAX_CHARS || boardUrl.length > URL_MAX_CHARS) return null
            return CatalogWatchAlertMatch(
                threadId = threadId,
                boardId = boardId,
                boardName = boardName.cutText(BOARD_NAME_MAX_CHARS),
                boardUrl = boardUrl,
                title = title.cutText(TITLE_MAX_CHARS),
                titleImageUrl = titleImageUrl.takeIf { it.length <= URL_MAX_CHARS }.orEmpty(),
                replyCount = replyCount,
                detectedAtEpochMillis = detectedAtEpochMillis,
            )
        }
    }
}
