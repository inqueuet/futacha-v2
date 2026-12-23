package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.util.PostTextUse
import com.valoser.futacha.shared.util.postBodyHtmlFor

/**
 * The posts of [posts] that quote one of [hidden], directly or through other such posts (連鎖NG). [hidden] itself is not
 * in the answer. A post is judged by the references read with the page; an older saved copy has none, and its quote lines
 * are resolved as the quote popup does. A deleted post whose text is covered quotes nothing.
 *
 * With [andHiddenOnes] a hidden post that itself quotes another hidden one is in the answer too: for a list that keeps
 * something of a hidden post (its other pictures), where the chain takes away the rest.
 *
 * It reads every post's quotes: call it off the main thread for a large thread.
 */
fun classicNgChain(posts: List<ClassicPostSnapshot>, hidden: Set<String>, andHiddenOnes: Boolean = false): Set<String> {
    if (hidden.isEmpty()) return emptySet()
    val quoteIndex by lazy(LazyThreadSafetyMode.NONE) { ClassicQuoteIndex(posts) }
    fun targets(post: ClassicPostSnapshot): Set<String> = when {
        post.isContentRedacted -> emptySet()
        post.quoteReferencesParsed || post.quoteReferences.isNotEmpty() ->
            post.quoteReferences.flatMapTo(mutableSetOf()) { it.replyTargetPostIds }
        else -> postBodyHtmlFor(post.messageHtml, PostTextUse.ON_SCREEN).toCompatPlainText().lineSequence()
            .mapNotNull(::classicQuoteQueryForLine)
            .flatMapTo(mutableSetOf()) { query -> quoteIndex.resolve(post.position, query).asSequence().map { it.postNo } }
    }
    val replies = HashMap<String, MutableList<String>>()
    posts.forEach { post -> targets(post).forEach { target -> if (target != post.postNo) replies.getOrPut(target) { mutableListOf() } += post.postNo } }
    val seen = HashSet(hidden)
    val queue = ArrayDeque(hidden)
    val chained = LinkedHashSet<String>()
    while (queue.isNotEmpty()) {
        replies[queue.removeFirst()]?.forEach { reply ->
            if (andHiddenOnes && reply in hidden) chained += reply
            if (seen.add(reply)) {
                chained += reply
                queue.addLast(reply)
            }
        }
    }
    return chained
}

/** [shown], what the NG rules left of [all], without the replies to what they hid; [shown] as it is while [chain] is off. */
fun withoutNgChain(all: List<ClassicPostSnapshot>, shown: List<ClassicPostSnapshot>, chain: Boolean): List<ClassicPostSnapshot> {
    if (!chain || shown.size == all.size) return shown
    val left = shown.mapTo(HashSet()) { it.postNo }
    val chained = classicNgChain(all, all.mapNotNullTo(LinkedHashSet()) { post -> post.postNo.takeIf { it !in left } })
    return if (chained.isEmpty()) shown else shown.filter { it.postNo !in chained }
}
