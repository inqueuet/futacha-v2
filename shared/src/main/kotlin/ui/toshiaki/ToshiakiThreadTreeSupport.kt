package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.util.postBodyHtmlFor
import com.valoser.futacha.shared.util.PostTextUse
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicQuoteIndex
import com.valoser.futacha.shared.classic.classicQuoteQueryForLine
import com.valoser.futacha.shared.classic.toCompatPlainText
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.QuoteReference
import com.valoser.futacha.shared.ui.board.thread.buildThreadTreeNodes
import kotlinx.coroutines.yield
import com.valoser.futacha.shared.classic.classicPreferenceValue

internal const val TOSHIAKI_THREAD_DISPLAY_MODE_KEY = "threadDisplayMode"

internal fun Map<String, String>.toshiakiThreadTreeEnabled(): Boolean =
    classicPreferenceValue("thread", TOSHIAKI_THREAD_DISPLAY_MODE_KEY) == "tree"

internal data class ToshiakiThreadDisplay(
    val posts: List<ClassicPostSnapshot>,
    val depthByPostNo: Map<String, Int> = emptyMap()
)

/** Order only the filtered presentation; keep original positions and cached snapshots intact. */
internal suspend fun buildCompatThreadDisplay(posts: List<ClassicPostSnapshot>, tree: Boolean): ToshiakiThreadDisplay {
    if (!tree || posts.isEmpty()) return ToshiakiThreadDisplay(posts)
    val postsByNo = posts.associateBy { it.postNo }
    // One lookup table for the whole snapshot instead of a filter/sort/scan of every post per quote line.
    val quoteIndex = ClassicQuoteIndex(posts)
    val nodes = buildThreadTreeNodes(posts.mapIndexed { index, post ->
        if (index % 64 == 0) yield()
        // Older saved snapshots lack parsed references. Resolve their first usable
        // quote through the same resolver as the compatibility quote popup.
        val references = if (post.quoteReferences.isNotEmpty() || post.isContentRedacted) post.quoteReferences else {
            postBodyHtmlFor(post.messageHtml, PostTextUse.ON_SCREEN).toCompatPlainText().lineSequence()
                .mapNotNull(::classicQuoteQueryForLine)
                .mapNotNull { query ->
                    quoteIndex.resolveFirst(post.position, query)
                        ?.let { QuoteReference(query, listOf(it.postNo)) }
                }.firstOrNull()?.let(::listOf).orEmpty()
        }
        // The shared tree builder needs identities and references only. Rows use
        // the original snapshots so media, deletion notices and numbering survive.
        Post(id = post.postNo, author = null, subject = null, timestamp = "",
            messageHtml = "", imageUrl = null, thumbnailUrl = null, quoteReferences = references)
    })
    return ToshiakiThreadDisplay(
        posts = nodes.map { postsByNo.getValue(it.post.id) },
        depthByPostNo = nodes.associate { it.post.id to it.depth }
    )
}

/**
 * Same result as `ui.board.relatedCompatPosts`: the selected post, its direct sources and its
 * direct replies once, in the order of [posts]. The quote resolver index is built once per call.
 */
internal suspend fun relatedCompatPostsIndexed(postNo: String, posts: List<ClassicPostSnapshot>): List<ClassicPostSnapshot> {
    val selected = posts.firstOrNull { it.postNo == postNo } ?: return emptyList()
    val quoteIndex = ClassicQuoteIndex(posts)
    fun targets(post: ClassicPostSnapshot): Set<String> {
        if (post.isContentRedacted) return emptySet()
        if (post.quoteReferences.isNotEmpty()) return post.quoteReferences.flatMap { it.replyTargetPostIds }.toSet()
        return postBodyHtmlFor(post.messageHtml, PostTextUse.ON_SCREEN).toCompatPlainText().lineSequence().mapNotNull(::classicQuoteQueryForLine)
            .flatMap { quoteIndex.resolve(post.position, it).asSequence().map { match -> match.postNo } }.toSet()
    }
    val parents = targets(selected)
    return posts.filterIndexed { index, post ->
        if (index % 64 == 0) yield()
        post.postNo == postNo || post.postNo in parents || postNo in targets(post)
    }.distinctBy { it.postNo }
}
