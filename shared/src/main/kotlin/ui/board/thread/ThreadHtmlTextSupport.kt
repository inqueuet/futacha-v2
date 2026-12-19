package com.valoser.futacha.shared.ui.board.thread

import com.valoser.futacha.shared.util.postBodyHtmlFor
import com.valoser.futacha.shared.util.PostTextUse
import com.valoser.futacha.shared.model.Post
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.valoser.futacha.shared.parser.messageHtmlToLines

private const val THREAD_POST_TEXT_CACHE_MAX_ENTRIES = 2048
private const val THREAD_POST_TEXT_CACHE_MAX_BYTES = 8 * 1024 * 1024

internal data class ThreadPostTextData(
    val lines: List<String>,
    val plainText: String,
    val lowerText: String,
    val firstLine: String?
)

private data class ThreadPostTextCacheKey(
    val postId: String,
    val messageHtml: String
)

internal class ThreadPostTextCache(
    private val maxEntries: Int = THREAD_POST_TEXT_CACHE_MAX_ENTRIES,
    private val maxBytes: Int = THREAD_POST_TEXT_CACHE_MAX_BYTES
) {
    private val mutex = Mutex()
    // Oversized posts remain usable but are not retained as four separate String/List representations, and push no
    // other post out (SizedLru checks the one item first).
    private val entries = com.valoser.futacha.shared.util.SizedLru<ThreadPostTextCacheKey, ThreadPostTextData>(
        maxEntries, maxBytes.toLong()
    ) { key, value -> estimateThreadPostTextCacheBytes(key, value).toLong() }

    internal val sizeForTest: Int get() = entries.size

    suspend fun get(post: Post): ThreadPostTextData {
        val key = ThreadPostTextCacheKey(
            postId = post.id,
            messageHtml = post.messageHtml
        )
        mutex.withLock {
            entries.get(key)?.let { return it }
        }
        val value = buildThreadPostTextData(post.messageHtml)
        return mutex.withLock {
            entries.get(key) ?: value.also { val _ = entries.put(key, it) } // false: too large to keep, used once
        }
    }
}

private fun estimateThreadPostTextCacheBytes(
    key: ThreadPostTextCacheKey,
    value: ThreadPostTextData
): Int {
    val chars = key.postId.length.toLong() + key.messageHtml.length +
        value.plainText.length + value.lowerText.length +
        value.lines.sumOf(String::length) + (value.firstLine?.length ?: 0)
    return (chars * 2L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}

internal fun buildThreadPostTextData(messageHtml: String): ThreadPostTextData {
    val lines = messageHtmlToLines(postBodyHtmlFor(messageHtml, PostTextUse.ON_SCREEN))
    val plainText = lines
        .joinToString("\n") { it.trimEnd() }
    return ThreadPostTextData(
        lines = lines,
        plainText = plainText,
        lowerText = plainText.lowercase(),
        firstLine = lines.firstOrNull()?.trim()?.takeIf { it.isNotBlank() }
    )
}
