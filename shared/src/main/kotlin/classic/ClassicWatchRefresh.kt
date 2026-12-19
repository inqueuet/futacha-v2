package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.normalizeWatchWords
import com.valoser.futacha.shared.site.BoardSite
import com.valoser.futacha.shared.site.canonicalizeSiteThreadUrl
import com.valoser.futacha.shared.site.canonicalizeSiteThreadUrlAsLegacy
import com.valoser.futacha.shared.site.siteThreadUrlOf
import com.valoser.futacha.shared.text.normalizeCompatCatalogMatchText

/**
 * One catalog item which matched the compatibility profile's watch words.
 * [isNew] is true only when the item was not already present in compatibility
 * history before this catalog pass.
 *
 * [words] are the watch words it matched, each whole: what a delete compares by. [keyword] is only their text to show
 * (joined, it cannot tell the word "a / b" from the two words "a" and "b").
 */
data class ClassicWatchMatch(
    val history: ClassicHistoryEntry,
    val isNew: Boolean,
    val words: List<String>,
) {
    val keyword: String get() = words.joinToString(CLASSIC_WATCH_KEYWORD_SEPARATOR)
}

/**
 * Parse the legacy setting without changing the stored text.  The target reference app
 * treats one non-empty line as one word and ignores duplicate/blank entries.
 */
fun parseCompatWatchWords(raw: String?): List<String> = normalizeWatchWords(
    raw.orEmpty().lineSequence().toList()
)

/**
 * Convert catalog matches into entries shared by the existing history update
 * and the independent built-in crawl log.
 */
fun collectCompatWatchMatches(
    board: ClassicBoard,
    items: List<CatalogItem>,
    watchWords: List<String>,
    existingHistory: List<ClassicHistoryEntry>,
    nowEpochMillis: Long
): List<ClassicWatchMatch> = collectCompatWatchMatches(
    board, items, watchWords, existingHistory, nowEpochMillis, ::normalizeCompatCatalogMatchText
)

/**
 * [normalize] runs once for each word and once for each title (a catalog of 3,000 threads and 500 words is 3,500
 * conversions, never one per word and title). It is a parameter only so a test can count it.
 */
internal fun collectCompatWatchMatches(
    board: ClassicBoard,
    items: List<CatalogItem>,
    watchWords: List<String>,
    existingHistory: List<ClassicHistoryEntry>,
    nowEpochMillis: Long,
    normalize: (String) -> String
): List<ClassicWatchMatch> {
    // Each word with its normalized form, converted once; a word that normalizes to nothing matches nothing.
    val normalizedWords = watchWords.map { it to normalize(it) }.filter { it.second.isNotBlank() }
    if (normalizedWords.isEmpty()) return emptyList()

    val existingByUrl = existingHistory.associateBy(ClassicHistoryEntry::canonicalUrl)
    val seen = mutableSetOf<String>()
    return items.asSequence()
        .distinctBy { it.id.ifBlank { it.threadUrl } }
        .mapNotNull { item ->
            val normalizedTitle = normalize(item.title.orEmpty())
            val matched = normalizedWords.filter { (_, word) -> normalizedTitle.contains(word) }.map { it.first }
            if (matched.isEmpty()) null else item to matched
        }
        .mapNotNull { (item, matchedWords) ->
            // An あいもげ thread (UUID) too while あいもげ is on; a Futaba thread exactly as before.
            val parsed = canonicalizeSiteThreadUrlAsLegacy(item.threadUrl) ?: return@mapNotNull null
            if (!seen.add(parsed.canonicalUrl)) return@mapNotNull null
            val previous = existingByUrl[parsed.canonicalUrl]
            ClassicWatchMatch(
                history = ClassicHistoryEntry(
                    canonicalUrl = parsed.canonicalUrl,
                    originalUrl = item.threadUrl,
                    boardKey = board.key,
                    boardName = board.name,
                    threadNo = parsed.threadNo,
                    title = item.title.orEmpty().ifBlank { "No.${parsed.threadNo}" },
                    thumbnailUrl = item.thumbnailUrl,
                    replyCount = item.replyCount,
                    contentUpdatedAtEpochMillis = nowEpochMillis,
                    scrollAnchor = previous?.scrollAnchor ?: ScrollAnchor()
                ),
                isNew = previous == null,
                words = matchedWords
            )
        }
        .toList()
}

/**
 * The board address a watch notification keeps for a matched thread's address: the part before `/res/` for Futaba
 * (as before), the canonical board for an あいもげ thread.
 */
fun watchMatchBoardUrlOf(threadUrl: String): String =
    com.valoser.futacha.shared.site.aimogeThreadShapeOf(threadUrl)?.canonicalBoardUrl
        // A Futaba board keeps the form it always had here (no slash at the end).
        ?: com.valoser.futacha.shared.site.canonicalizeThreadUrl(threadUrl)?.canonicalBoardUrl?.removeSuffix("/")
        ?: threadUrl

/** The あいもげ thread a watch notification opens; null for a Futaba board (its own path builds the link). */
fun aimogeWatchThreadUrlOf(boardUrl: String, threadId: String): String? = siteThreadUrlOf(boardUrl, threadId)
