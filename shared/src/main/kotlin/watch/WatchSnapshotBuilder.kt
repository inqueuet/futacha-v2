package com.valoser.futacha.shared.watch

import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.network.BoardsOfRows
import com.valoser.futacha.shared.util.postBodyHtmlFor
import com.valoser.futacha.shared.util.PostTextUse
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.util.replaceHtmlBreakTags
import com.valoser.futacha.shared.util.stripHtmlTagsLinear
import com.valoser.futacha.shared.util.isWithinEpochInterval
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

private const val DEFAULT_MAX_THREADS = WATCH_SNAPSHOT_MAX_THREADS
private const val DEFAULT_MAX_BOARDS = WATCH_SNAPSHOT_MAX_BOARDS
private const val DEFAULT_MAX_WATCH_WORDS = WATCH_SNAPSHOT_MAX_WATCH_WORDS
private const val DEFAULT_MAX_PREVIEW_POSTS = WATCH_SNAPSHOT_MAX_PREVIEW_POSTS_PER_THREAD
private const val DEFAULT_MAX_PREVIEW_TEXT_LENGTH = 140

private val WATCH_WHITESPACE_REGEX = Regex("[${REGEX_SPACE}]+")

class WatchSnapshotBuilder(
    private val maxThreads: Int = DEFAULT_MAX_THREADS,
    private val maxBoards: Int = DEFAULT_MAX_BOARDS,
    private val maxWatchWords: Int = DEFAULT_MAX_WATCH_WORDS,
    private val maxPreviewPosts: Int = DEFAULT_MAX_PREVIEW_POSTS,
    private val maxPreviewTextLength: Int = DEFAULT_MAX_PREVIEW_TEXT_LENGTH,
    private val nowMillis: () -> Long = ::currentEpochMillis
) {
    fun build(
        boards: List<BoardSummary>,
        history: List<ThreadHistoryEntry>,
        watchWords: List<String>,
        threadPages: Map<WatchThreadKey, ThreadPage> = emptyMap(),
        previousReplyCounts: Map<WatchThreadKey, Int> = emptyMap(),
        readAloudStatus: WatchReadAloudStatus? = null
    ): WatchSnapshot {
        val normalizedWatchWords = watchWordsAsThePhoneMatches(watchWords)
        val boardsOfRows = BoardsOfRows(boards)
        val watchBoards = boards
            .sortedWith(compareByDescending<BoardSummary> { it.pinned }.thenBy { it.name })
            .take(maxBoards.coerceAtLeast(0))
            .map { board ->
                WatchBoard(
                    id = board.id,
                    name = board.name,
                    category = board.category,
                    url = board.url,
                    pinned = board.pinned
                )
            }
        val threads = history
            .sortedByDescending { it.lastVisitedEpochMillis }
            .take(maxThreads.coerceAtLeast(0))
            .map { entry ->
                val board = boardsOfRows.of(entry)
                val key = entry.toWatchThreadKey()
                val replyCount = entry.replyCount.coerceAtLeast(0)
                // What the phone read since counts as read too: the watch takes this count as its new baseline when the
                // thread was opened on the phone, and the count it last took (the watch's acknowledgement) was older.
                val readOnPhone = entry.lastViewedSnapshot?.postCount?.coerceIn(0, replyCount)
                val previousReplyCount = previousReplyCounts[key]?.coerceAtLeast(0)?.let { acked -> maxOf(acked, readOnPhone ?: 0) }
                val newReplyCount = previousReplyCount
                    ?.let {
                        (replyCount.toLong() - it.toLong())
                            .coerceIn(0L, Int.MAX_VALUE.toLong())
                            .toInt()
                    }
                    ?: 0
                val previewPosts = threadPages[key]
                    ?.posts
                    ?.toWatchPreviewPosts(
                        maxPosts = maxPreviewPosts,
                        maxTextLength = maxPreviewTextLength
                    )
                    .orEmpty()

                WatchThreadSummary(
                    threadId = entry.threadId,
                    boardId = entry.boardId,
                    boardName = board?.name ?: entry.boardName,
                    boardUrl = board?.url ?: entry.boardUrl,
                    title = entry.title,
                    thumbnailUrl = entry.titleImageUrl.takeIf { it.isNotBlank() },
                    replyCount = replyCount,
                    previousReplyCount = previousReplyCount,
                    newReplyCount = newReplyCount,
                    lastVisitedEpochMillis = entry.lastVisitedEpochMillis,
                    isWatchWordMatch = entry.title.matchesAnyWatchWord(normalizedWatchWords),
                    previewPosts = previewPosts,
                    readAloudStatus = readAloudStatus?.takeIf {
                        it.matches(key) && it.isFreshAt(nowMillis())
                    },
                    // What was read on the phone, on its own: a watch that reads it never takes a received count as read.
                    phoneReadCount = readOnPhone ?: 0,
                )
            }

        return WatchSnapshot(
            generatedAtMillis = nowMillis(),
            boards = watchBoards,
            threads = threads,
            watchWords = carriedWatchWords(normalizedWatchWords, maxWords = maxWatchWords),
            unreadTotal = watchUnreadTotal(threads),
            watchMatchTotal = threads.count { it.isWatchWordMatch }
        )
    }
}

/** The row's thread ([WatchThreadKey.of]): its board in one spelling, whether the row keeps the board's or a thread's address. */
fun ThreadHistoryEntry.toWatchThreadKey(): WatchThreadKey = WatchThreadKey.of(boardId = boardId, boardUrl = boardUrl, threadId = threadId)

internal fun List<Post>.toWatchPreviewPosts(
    maxPosts: Int,
    maxTextLength: Int
): List<WatchPostPreview> {
    if (maxPosts <= 0) return emptyList()
    val previews = ArrayList<WatchPostPreview>(maxPosts)
    for (post in asReversed()) {
        // A deleted or isolated post is not previewed (the screens hide or mark them); hidden text is marked.
        if (post.isDeleted || post.isIsolated) continue
        val text = postBodyHtmlFor(post.messageHtml, PostTextUse.LEAVES_THE_SCREEN).toWatchPlainText(maxTextLength)
        if (text.isBlank()) continue
        previews += WatchPostPreview(
            postId = post.id,
            text = text,
            postedAtText = post.timestamp.takeIf { it.isNotBlank() }
        )
        if (previews.size >= maxPosts) {
            break
        }
    }
    return previews.asReversed()
}

internal fun String.toWatchPlainText(maxLength: Int): String {
    if (maxLength <= 0) return ""
    val maxSourceChars = (maxLength.toLong() * 8L)
        .coerceIn(WATCH_PLAIN_TEXT_MIN_SOURCE_CHARS.toLong(), WATCH_PLAIN_TEXT_MAX_SOURCE_CHARS.toLong())
        .toInt()
    val normalized = stripHtmlTagsLinear(
        replaceHtmlBreakTags(
            cutText(maxSourceChars),
            lineBreakReplacement = " ",
            paragraphReplacement = " "
        )
    )
        .decodeWatchHtmlEntities()
        .replace(WATCH_WHITESPACE_REGEX, " ")
        .trim()
    if (normalized.length <= maxLength) return normalized
    return normalized.cutText(maxLength).trimEnd() + "..."
}

private const val WATCH_PLAIN_TEXT_MIN_SOURCE_CHARS = 4 * 1024
private const val WATCH_PLAIN_TEXT_MAX_SOURCE_CHARS = 12 * 1024

/**
 * The words as the phone matches them everywhere else ([com.valoser.futacha.shared.model.normalizeWatchWords]: NFKC,
 * full-width folding, half-width kana, katakana to hiragana), every one of them, each whole. The watch had its own
 * matching (lowercase only, the first 50 words, each cut to 40 characters): 「がんだむ」 marked 「ガンダム」 on the phone
 * but not on the watch, and a word cut to its start marked titles the phone did not.
 */
private fun watchWordsAsThePhoneMatches(watchWords: List<String>): List<String> =
    com.valoser.futacha.shared.model.normalizeWatchWords(watchWords)

/**
 * The words carried in the snapshot: the watch app reads none of them (the marks are decided here), so they are only
 * kept within the snapshot's limits, [maxWords] words of at most [WATCH_WORD_CARRIED_CHARS] characters each.
 */
private fun carriedWatchWords(words: List<String>, maxWords: Int): List<String> =
    if (maxWords <= 0) emptyList() else words.take(maxWords).map { it.cutText(WATCH_WORD_CARRIED_CHARS) }

private const val WATCH_WORD_CARRIED_CHARS = 40

/** A title matched as the phone matches a catalog title ([com.valoser.futacha.shared.model.normalizeCatalogSearchText]). */
private fun String.matchesAnyWatchWord(normalizedWatchWords: List<String>): Boolean {
    if (normalizedWatchWords.isEmpty()) return false
    val target = com.valoser.futacha.shared.model.normalizeCatalogSearchText(this)
    return normalizedWatchWords.any { target.contains(it) }
}

/** Decoded once by the shared decoder (see [com.valoser.futacha.shared.parser.HtmlEntityDecoder]): "&amp;lt;" stays "&lt;". */
private fun String.decodeWatchHtmlEntities(): String = com.valoser.futacha.shared.parser.HtmlEntityDecoder.decode(this)

@OptIn(ExperimentalTime::class)
private fun currentEpochMillis(): Long = Clock.System.now().toEpochMilliseconds()
