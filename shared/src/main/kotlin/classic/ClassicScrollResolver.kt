package com.valoser.futacha.shared.classic

/** The toolbar stops at the visible new-reply marker before continuing to the footer. */
fun resolveCompatThreadBottomScrollIndex(
    visiblePosts: List<ClassicPostSnapshot>,
    newReplyNotice: ClassicNewReplyNotice?,
    firstVisibleItemIndex: Int,
    lastItemIndex: Int
): Int {
    val newIndex = newReplyNotice?.let { notice ->
        visiblePosts.indexOfFirst { it.position >= notice.firstNewPostPosition }
    } ?: -1
    return if (newIndex > firstVisibleItemIndex && newIndex <= lastItemIndex) {
        newIndex
    } else {
        lastItemIndex.coerceAtLeast(0)
    }
}

data class ClassicScrollPosition(
    val index: Int,
    val offsetPx: Int
)

/** Uses the stable post number first and falls back to the stored list position. */
fun resolveCompatScrollIndex(snapshot: ClassicThreadSnapshot, anchor: ScrollAnchor): Int {
    if (snapshot.posts.isEmpty()) return 0
    val byPostNo = anchor.postNo?.let { no -> snapshot.posts.indexOfFirst { it.postNo == no } } ?: -1
    return (if (byPostNo >= 0) byPostNo else anchor.fallbackIndex)
        .coerceIn(0, snapshot.posts.lastIndex)
}

/** Resolves the same stable post and pixel offset used by the active thread list. */
fun resolveCompatScrollPosition(
    snapshot: ClassicThreadSnapshot,
    anchor: ScrollAnchor
): ClassicScrollPosition = ClassicScrollPosition(
    index = resolveCompatScrollIndex(snapshot, anchor),
    offsetPx = anchor.offsetPx.coerceAtLeast(0)
)
