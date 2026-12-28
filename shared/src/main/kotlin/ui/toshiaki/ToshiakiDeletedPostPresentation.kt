package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.util.postBodyHtmlFor
import com.valoser.futacha.shared.util.PostTextUse
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import com.valoser.futacha.shared.classic.toCompatPlainText
import com.valoser.futacha.shared.model.PostDeletionKind
import com.valoser.futacha.shared.model.postDeletionKind
import com.valoser.futacha.shared.model.postDeletionNoticeRanges
import com.valoser.futacha.shared.model.threadDeletionSummary
import com.valoser.futacha.shared.model.threadNoticeWithoutDeletionCount
import com.valoser.futacha.shared.util.AppDispatchers
import kotlinx.coroutines.withContext

internal data class ToshiakiDeletedNoticeRange(
    val start: Int,
    val endExclusive: Int
)

/** The aggregate belongs below the OP; other thread notices keep their own row. */
internal fun toshiakiThreadNoticeForDisplay(notice: String?): String? = threadNoticeWithoutDeletionCount(notice)

internal fun toshiakiThreadDeletionSummary(snapshot: ClassicThreadSnapshot): String? = threadDeletionSummary(
    snapshot.deletedNotice,
    snapshot.posts.drop(1).mapNotNull(::toshiakiPostDeletionKind)
)

/**
 * Same result as [postDeletionKind], but the body is converted to plain text
 * only for a deleted, non-isolated row. [postDeletionKind] ignores the text for
 * every other row, and the HTML conversion runs several regular expressions.
 */
internal fun toshiakiPostDeletionKind(post: ClassicPostSnapshot): PostDeletionKind? = when {
    post.isIsolated -> PostDeletionKind.ISOLATED
    !post.isDeleted -> null
    else -> postDeletionKind(postBodyHtmlFor(post.messageHtml, PostTextUse.ON_SCREEN).toCompatPlainText(), isDeleted = true, isIsolated = false)
}

/**
 * The reference keeps deleted/isolation rows in their original position.
 * With `threadAdminDeleteShow` off it hides the media and replaces the body,
 * rather than dropping the complete response from the thread.
 */
internal fun presentCompatPostsForDeletedVisibility(
    posts: List<ClassicPostSnapshot>,
    showDeletedContent: Boolean,
    hideDeletedRows: Boolean = false
): List<ClassicPostSnapshot> {
    if (hideDeletedRows) return posts.filterNot { it.isDeleted || it.isIsolated }
    if (showDeletedContent) return posts
    // Keep the input instance when nothing is redacted so that callers keyed on
    // the list (and Compose skipping) see an unchanged value.
    if (posts.none { it.isDeleted || it.isIsolated }) return posts
    return posts.map { post ->
        // What the administrator left is no content that was taken away: it stays readable.
        val notice = if (!post.isIsolated && com.valoser.futacha.shared.model.isAdministratorWriting(post.messageHtml)) null else toshiakiPostDeletionKind(post)?.notice
        if (notice == null) post else post.copy(
            messageHtml = notice,
            imageUrl = null,
            thumbnailUrl = null,
            mediaKey = null,
            isContentRedacted = true
        )
    }
}

/**
 * [presentCompatPostsForDeletedVisibility] for effects: a list that needs no
 * redaction returns without a dispatcher hop, and a large list is redacted on
 * the parsing dispatcher instead of the Compose main thread.
 */
internal suspend fun presentCompatPostsForDeletedVisibilityOffMain(
    posts: List<ClassicPostSnapshot>,
    showDeletedContent: Boolean,
    hideDeletedRows: Boolean = false
): List<ClassicPostSnapshot> {
    if ((showDeletedContent && !hideDeletedRows) || posts.none { it.isDeleted || it.isIsolated }) return posts
    if (posts.size <= TOSHIAKI_MAIN_THREAD_ANALYSIS_POST_LIMIT) {
        return presentCompatPostsForDeletedVisibility(posts, showDeletedContent, hideDeletedRows)
    }
    return withContext(AppDispatchers.parsing) {
        presentCompatPostsForDeletedVisibility(posts, showDeletedContent, hideDeletedRows)
    }
}

/**
 * A redacted row consists only of the synthetic deletion notice and therefore
 * keeps the reference client's alert colour. When deleted content is visible,
 * however, the original body must use the normal theme text colour; only the
 * server-provided deletion notice remains red.
 */
internal fun toshiakiPostBodyUsesAlertColor(post: ClassicPostSnapshot): Boolean =
    post.isContentRedacted

internal fun toshiakiDeletedNoticeRanges(
    post: ClassicPostSnapshot,
    plainMessage: String
): List<ToshiakiDeletedNoticeRange> {
    if (post.isContentRedacted || (!post.isDeleted && !post.isIsolated)) return emptyList()
    return postDeletionNoticeRanges(plainMessage).map { range ->
        ToshiakiDeletedNoticeRange(range.first, range.last + 1)
    }
}
