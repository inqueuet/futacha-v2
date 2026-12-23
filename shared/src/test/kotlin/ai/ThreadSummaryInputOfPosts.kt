package com.valoser.futacha.shared.ai

import com.valoser.futacha.shared.classic.withheldIds
import com.valoser.futacha.shared.model.Post

/** For the tests of the AI services, which have no screen: every post is shown. */
internal fun ThreadSummaryInput(threadId: String, title: String?, posts: List<Post>, isTruncated: Boolean = false) =
    ThreadSummaryInput(threadId, title, ShownPosts.of(posts, withheldIds()), threadId, isTruncated)
