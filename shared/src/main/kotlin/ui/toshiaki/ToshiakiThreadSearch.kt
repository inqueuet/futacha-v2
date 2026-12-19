package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.util.postBodyHtmlFor
import com.valoser.futacha.shared.util.PostTextUse
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.toCompatPlainText

internal data class ToshiakiSearchTextRange(
    val start: Int,
    val endExclusive: Int
)

internal data class ToshiakiThreadSearchHit(
    val postIndex: Int,
    val textRanges: List<ToshiakiSearchTextRange>
)

private const val TOSHIAKI_THREAD_SEARCH_MAX_RANGES_PER_POST = 64

/**
 * Mirrors the target's post-level search contract. Text ranges may overlap because
 * Android-PullToRefresh's companion utility advances one UTF-16 position per match.
 * A mail-only match still contributes one post hit but has no body highlight range.
 */
internal fun findCompatThreadSearchHits(
    posts: List<ClassicPostSnapshot>,
    query: String
): List<ToshiakiThreadSearchHit> {
    if (query.isEmpty()) return emptyList()
    return posts.mapIndexedNotNull { index, post ->
        val ranges = findCompatOverlappingRanges(postBodyHtmlFor(post.messageHtml, PostTextUse.ON_SCREEN).toCompatPlainText(), query)
        val mailMatches = post.mail.orEmpty().indexOf(query) >= 0
        if (ranges.isEmpty() && !mailMatches) null else ToshiakiThreadSearchHit(index, ranges)
    }
}

internal fun findCompatOverlappingRanges(
    text: String,
    query: String
): List<ToshiakiSearchTextRange> {
    if (query.isEmpty() || text.isEmpty()) return emptyList()
    val ranges = mutableListOf<ToshiakiSearchTextRange>()
    var fromIndex = 0
    while (fromIndex < text.length && ranges.size < TOSHIAKI_THREAD_SEARCH_MAX_RANGES_PER_POST) {
        val start = text.indexOf(query, startIndex = fromIndex)
        if (start < 0) break
        ranges += ToshiakiSearchTextRange(start, start + query.length)
        fromIndex = start + 1
    }
    return ranges
}
