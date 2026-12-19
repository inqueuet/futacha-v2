package com.valoser.futacha.shared.ui.board.thread

import com.valoser.futacha.shared.util.postBodyHtmlFor
import com.valoser.futacha.shared.util.PostTextUse
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.model.postDeletionKind
import com.valoser.futacha.shared.model.threadDeletionSummary
import com.valoser.futacha.shared.parser.messageHtmlToPlainText

internal fun threadDeletionSummaryForPage(page: ThreadPage): String? = threadDeletionSummary(
    page.deletedNotice,
    page.posts.drop(1).mapNotNull { post ->
        // The plain text is only read for a deleted, not isolated, post; skip converting every other body.
        if (!post.isDeleted && !post.isIsolated) return@mapNotNull null
        val plainMessage = if (post.isDeleted && !post.isIsolated) messageHtmlToPlainText(postBodyHtmlFor(post.messageHtml, PostTextUse.ON_SCREEN)) else ""
        postDeletionKind(plainMessage, post.isDeleted, post.isIsolated)
    }
)
