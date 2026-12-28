package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.text.eachMatch
import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.util.postBodyHtmlFor
import com.valoser.futacha.shared.util.PostTextUse
import com.valoser.futacha.shared.parser.ThreadHtmlParserCore

enum class ClassicHeaderExtractionKind { QUOTE, ID, IP }

sealed interface ClassicHeaderTapTarget {
    data class Url(val value: String) : ClassicHeaderTapTarget
    data class Email(val value: String) : ClassicHeaderTapTarget
}

data class ClassicPosterIdentity(val kind: ClassicHeaderExtractionKind, val value: String) {
    val display: String get() = "${kind.name}:$value"
}

/** The ordinal and total count shown after an ID/IP in the reference header. */
data class ClassicPosterIdentityProgress(
    val identity: ClassicPosterIdentity,
    val current: Int,
    val total: Int
) {
    val label: String get() = "$current/$total"
}

fun parseCompatPosterIdentity(raw: String?): ClassicPosterIdentity? {
    val value = raw?.trim().orEmpty()
    if (value.isBlank()) return null
    return when {
        value.startsWith("IP:", ignoreCase = true) -> ClassicPosterIdentity(
            ClassicHeaderExtractionKind.IP,
            value.substringAfter(':').trim()
        )
        value.startsWith("ID:", ignoreCase = true) -> ClassicPosterIdentity(
            ClassicHeaderExtractionKind.ID,
            value.substringAfter(':').trim()
        )
        else -> ClassicPosterIdentity(ClassicHeaderExtractionKind.ID, value)
    }.takeIf { it.value.isNotBlank() }
}

private val classicHeaderIdentityPattern = Regex("(?:ID|IP):[^${REGEX_SPACE}<]+", RegexOption.IGNORE_CASE)

/**
 * Returns every visible ID/IP token in source order.  New parser snapshots normally keep
 * an ID in posterId, while IP (and older cached IDs) can still be present in timestamp.
 */
fun classicPosterIdentities(post: ClassicPostSnapshot): List<ClassicPosterIdentity> =
    classicPosterIdentities(post.timestamp, post.posterId)

/** Header fields only: callers with a live Post need not allocate a compatibility snapshot. */
internal fun classicPosterIdentities(timestamp: String, posterId: String?): List<ClassicPosterIdentity> {
    val fromTimestamp = classicHeaderIdentityPattern.eachMatch(timestamp)
        .mapNotNull { parseCompatPosterIdentity(it.value) }
        .toList()
    return (fromTimestamp + listOfNotNull(parseCompatPosterIdentity(posterId)))
        .distinct()
}

/**
 * Futaba normally exposes an ID/IP inside the timestamp span. The shared parser currently
 * promotes IDs to [ClassicPostSnapshot.posterId], while legacy IP headers can remain only in
 * [ClassicPostSnapshot.timestamp]. Keep the compatibility layer tolerant of both shapes so that
 * cached snapshots and boards using IP display behave like the original application.
 */
fun classicPosterIdentity(post: ClassicPostSnapshot): ClassicPosterIdentity? =
    parseCompatPosterIdentity(post.posterId)
        ?: classicPosterIdentities(post).firstOrNull()

/**
 * Builds the exact current/total values used by reference app.  Counts are calculated from
 * the complete raw snapshot, not the currently filtered rows, so NG and visibility changes
 * cannot change an ID's displayed total.
 */
fun classicPosterIdentityProgress(
    post: ClassicPostSnapshot,
    posts: List<ClassicPostSnapshot>
): List<ClassicPosterIdentityProgress> {
    val identities = classicPosterIdentities(post)
    if (identities.isEmpty()) return emptyList()
    return identities.map { identity ->
        val matching = posts.filter { candidate ->
            identity in classicPosterIdentities(candidate)
        }
        ClassicPosterIdentityProgress(
            identity = identity,
            current = matching.count { it.position <= post.position }.coerceAtLeast(1),
            total = matching.size.coerceAtLeast(1)
        )
    }
}

/**
 * Builds identity progress for an entire snapshot in one pass.
 *
 * The straightforward implementation above is useful for an individual post,
 * but calling it for every post makes thread rendering O(n²) and reparses the
 * ID/IP regexes repeatedly. A live Futaba thread can contain thousands of
 * responses, so the UI must precompute the per-identity totals and ordinals
 * once before composing the LazyColumn.
 */
fun classicPosterIdentityProgressByPost(
    posts: List<ClassicPostSnapshot>
): Map<String, List<ClassicPosterIdentityProgress>> {
    if (posts.isEmpty()) return emptyMap()
    val identitiesByPostNo = posts.associate { post ->
        post.postNo to classicPosterIdentities(post)
    }
    val totals = identitiesByPostNo.values
        .flatten()
        .groupingBy { it }
        .eachCount()
    val currentByIdentity = mutableMapOf<ClassicPosterIdentity, Int>()
    val result = mutableMapOf<String, List<ClassicPosterIdentityProgress>>()
    posts.sortedBy(ClassicPostSnapshot::position).forEach { post ->
        result[post.postNo] = identitiesByPostNo[post.postNo].orEmpty().map { identity ->
            val current = (currentByIdentity[identity] ?: 0) + 1
            currentByIdentity[identity] = current
            ClassicPosterIdentityProgress(
                identity = identity,
                current = current.coerceAtLeast(1),
                total = totals[identity].orZero().coerceAtLeast(1)
            )
        }
    }
    return result
}

private fun Int?.orZero(): Int = this ?: 0

/**
 * Counts all posts carrying the same visible ID/IP.  The old viewer shows this
 * next to the identity, and counting the raw snapshot (rather than the NG
 * filtered list) keeps the number stable while the user changes filters.
 */
fun classicPosterReplyCounts(posts: List<ClassicPostSnapshot>): Map<ClassicPosterIdentity, Int> =
    posts.mapNotNull(::classicPosterIdentity).groupingBy { it }.eachCount()

fun classicPosterReplyCount(
    post: ClassicPostSnapshot,
    counts: Map<ClassicPosterIdentity, Int>
): Int? = classicPosterIdentity(post)?.let(counts::get)?.takeIf { it > 1 }

fun classicHeaderTapTarget(text: String): ClassicHeaderTapTarget? {
    val url = Regex("https?://[^${REGEX_SPACE}<>]+", RegexOption.IGNORE_CASE).find(text)?.value
    if (url != null) return ClassicHeaderTapTarget.Url(url.trimEnd('.', ',', ')', ']', '」', '。'))
    classicInlineLinks(text).firstOrNull()?.let { return ClassicHeaderTapTarget.Url(it.url) }
    val email = Regex("[-+.0-9a-z]+@[-a-z0-9]+(?:\\.[-a-z0-9]+)*\\.[a-z]{2,6}", RegexOption.IGNORE_CASE)
        .find(text)?.value
    return email?.let(ClassicHeaderTapTarget::Email)
}

fun classicHeaderText(post: ClassicPostSnapshot): String = listOfNotNull(
    post.subject?.takeIf(String::isNotBlank),
    post.author?.takeIf(String::isNotBlank),
    post.timestamp.takeIf(String::isNotBlank),
    post.mail?.takeIf(String::isNotBlank),
    classicPosterIdentity(post)?.display
        ?.takeUnless { post.timestamp.contains(it, ignoreCase = true) },
    "No.${post.postNo}"
).joinToString(" ")

fun classicHeaderExtractionKinds(
    post: ClassicPostSnapshot,
    posts: List<ClassicPostSnapshot>
): List<ClassicHeaderExtractionKind> = buildList {
    // Only "is there at least one reply" is needed here, so stop at the first one.
    if (post.referencedCount > 0 || posts.any(classicQuoteReplyPredicate(post, posts))) {
        add(ClassicHeaderExtractionKind.QUOTE)
    }
    classicPosterIdentities(post).map(ClassicPosterIdentity::kind).distinct().forEach { add(it) }
}

/**
 * Whether a candidate is a later post quoting [source]. The source's identities, media file
 * names and text matcher are derived once and reused for every candidate line.
 */
private fun classicQuoteReplyPredicate(source: ClassicPostSnapshot, posts: List<ClassicPostSnapshot>): (ClassicPostSnapshot) -> Boolean {
    // Only built for a quote the plain source test cannot decide (number-prefixed text, text that only
    // contains a source line); the common case never pays for it.
    val resolver by lazy(LazyThreadSafetyMode.NONE) { ClassicQuoteIndex(posts) }
    val sourceFileNames by lazy(LazyThreadSafetyMode.NONE) { classicPostMediaFileNames(source) }
    val sourceIdentities by lazy(LazyThreadSafetyMode.NONE) { classicPosterIdentities(source) }
    val sourceMatcher by lazy(LazyThreadSafetyMode.NONE) { ClassicQuoteTextMatcher(source) }
    // Old snapshots have no parsed mappings. Rebuild once only if one of their
    // nested quotes needs the same depth/block semantics as the displayed count.
    val rebuiltReferences by lazy(LazyThreadSafetyMode.NONE) {
        val page = ClassicThreadSnapshot("", 0L, 0L, posts = posts.sortedBy { it.position }).toThreadPage("")
        ThreadHtmlParserCore.rebuildReferences(page.posts).associate { it.id to it.quoteReferences }
    }
    // A thread read by the current parser carries quote mappings; a post of it without one only has quotes the parser
    // could not resolve, which the "Nレス" count leaves out. Older caches have none anywhere and keep the compatibility
    // matching below (M12).
    val parsedThread = posts.any { it.quoteReferencesParsed || it.quoteReferences.isNotEmpty() }
    return predicate@{ candidate ->
        if (candidate.position <= source.position) return@predicate false
        val plainText = postBodyHtmlFor(candidate.messageHtml, PostTextUse.ON_SCREEN).toCompatPlainText()
        val quotesSourceIp = plainText.lineSequence().any { line ->
            val query = classicQuoteQueryForLine(line.trimStart()) ?: return@any false
            query.startsWith("ip:", ignoreCase = true) && query.substringAfter(':').trim().let { value ->
                sourceIdentities.any { it.kind == ClassicHeaderExtractionKind.IP && classicIdentityValueMatches(it.value, value) }
            }
        }
        if (quotesSourceIp) return@predicate true
        if (candidate.quoteReferences.isNotEmpty()) {
            return@predicate candidate.quoteReferences.any { source.postNo in it.replyTargetPostIds }
        }
        if (parsedThread) {
            // L138: no unbounded partial-text match for those (it listed posts the count did not include); an IP quote
            // is still listed, as before (the decision for L138).
            return@predicate plainText.lineSequence().any { line ->
                val query = classicQuoteQueryForLine(line.trimStart()) ?: return@any false
                query.startsWith("ip:", ignoreCase = true) && query.substringAfter(':').trim().let { value ->
                    sourceIdentities.any { it.kind == ClassicHeaderExtractionKind.IP && classicIdentityValueMatches(it.value, value) }
                }
            }
        }
        if (plainText.lineSequence().any { line -> line.trimStart().takeWhile { it == '>' || it == '＞' }.length > 1 }) {
            val references = rebuiltReferences[candidate.postNo].orEmpty()
            if (references.isNotEmpty()) return@predicate references.any { source.postNo in it.replyTargetPostIds }
        }
        // Keep the compatibility resolver's number-led text, IP, header and
        // partial-text fallbacks for legacy lines with no parsed mapping.
        plainText.lineSequence().any { line ->
            val query = classicQuoteQueryForLine(line.trimStart()) ?: return@any false
            when {
                query.startsWith("no:", ignoreCase = true) ->
                    classicQuoteQueryPostNo(query) == source.postNo ||
                        (classicQuoteQueryTextFallback(query) != null &&
                            resolver.resolve(candidate.position, query).any { it.postNo == source.postNo })
                query.startsWith("id:", ignoreCase = true) -> {
                    val value = query.substringAfter(':').trim()
                    sourceIdentities.any { it.kind == ClassicHeaderExtractionKind.ID && classicIdentityValueMatches(it.value, value) }
                }
                query.startsWith("ip:", ignoreCase = true) -> {
                    val value = query.substringAfter(':').trim()
                    sourceIdentities.any { it.kind == ClassicHeaderExtractionKind.IP && classicIdentityValueMatches(it.value, value) }
                }
                query.startsWith("file:", ignoreCase = true) -> {
                    val value = query.substringAfter(':').trim()
                    sourceFileNames.any { it.equals(value, ignoreCase = true) }
                }
                query.startsWith("text:", ignoreCase = true) -> {
                    val text = query.substringAfter(':')
                    sourceMatcher.matches(text) || sourceMatcher.matchesLineInside(text)
                }
                else -> false
            }
        }
    }
}

fun extractCompatHeaderPosts(
    posts: List<ClassicPostSnapshot>,
    source: ClassicPostSnapshot,
    kind: ClassicHeaderExtractionKind
): List<ClassicPostSnapshot> = when (kind) {
    ClassicHeaderExtractionKind.QUOTE -> posts.filter(classicQuoteReplyPredicate(source, posts))
    ClassicHeaderExtractionKind.ID,
    ClassicHeaderExtractionKind.IP -> {
        val identities = classicPosterIdentities(source).filter { it.kind == kind }
        if (identities.isEmpty()) emptyList()
        else posts.filter { candidate ->
            classicPosterIdentities(candidate).any { it in identities }
        }
    }
}
