package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.text.eachMatch
import com.valoser.futacha.shared.util.postBodyHtmlFor
import com.valoser.futacha.shared.util.PostTextUse
import com.valoser.futacha.shared.site.canonicalizeSiteThreadUrlAsLegacy
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.text.normalizeCompatSearchText

enum class ClassicExtractionKind {
    OWN,
    MANY_SAIDANE,
    MANY_REPLIES,
    DELETED,
    CONTAINS_URL,
    HAS_IMAGE,
    KEYWORD,
    NG
}

enum class ClassicNgExtractionAction {
    REQUEST_DEL,
    REQUEST_USER_DELETE
}

fun classicNgExtractionAction(isLongClick: Boolean): ClassicNgExtractionAction =
    if (isLongClick) ClassicNgExtractionAction.REQUEST_USER_DELETE else ClassicNgExtractionAction.REQUEST_DEL

private val CLASSIC_EXTRACTION_NUMBER_REGEX = Regex("[0-9]+")
private val CLASSIC_EXTRACTION_URL_REGEX = Regex("https?://", RegexOption.IGNORE_CASE)

data class ClassicThreadNgRuleIndex(
    val postNos: Set<String>,
    val posterIds: Set<String>,
    val bodyAndHeaderWords: List<String>,
    val bodyWords: List<String>,
    val headerWords: List<String>,
    val imageUrls: Set<String>,
    val imagePhashes: List<String>,
    /** 18-20: regular-expression words, matched against the body/header text as written. */
    val bodyAndHeaderRegexes: List<ClassicNgRegexWord> = emptyList(),
    val bodyRegexes: List<ClassicNgRegexWord> = emptyList(),
    val headerRegexes: List<ClassicNgRegexWord> = emptyList(),
    /** The picture rules' `trimmedHashes`. */
    val trimmedImagePhashes: List<String> = emptyList()
) {
    @Volatile private var keptSimilar: Pair<Int, SimilarPictures>? = null

    /** Kept here: asked for every post, and finding it by thousands of hashes each time is work of its own. */
    internal fun similarPictures(threshold: Int): SimilarPictures = keptSimilar?.takeIf { it.first == threshold }?.second
        ?: SimilarPictures.of(imagePhashes, threshold, trimmedImagePhashes).also { keptSimilar = threshold to it }

    /** A regular expression is probed and matched off the main thread (Android cannot stop a running match). */
    val hasRegex: Boolean
        get() = bodyAndHeaderRegexes.isNotEmpty() || bodyRegexes.isNotEmpty() || headerRegexes.isNotEmpty()
}

private val CLASSIC_HEADER_POST_NO_REGEX = Regex("no\\.([0-9]+)")

/**
 * The posts a header rule names by number. としあき(仮)'s NG登録 offers 「No.123」 among a post's header lines and stores it as a
 * header word, but the number is no part of the header text the words are looked for in: such a rule hid nothing. The
 * whole word has to be the number, so 「No.12」 never hides No.123.
 */
private fun classicHeaderPostNos(headerWords: List<String>): Set<String> =
    headerWords.mapNotNullTo(HashSet()) { CLASSIC_HEADER_POST_NO_REGEX.matchEntire(it)?.groupValues?.get(1) }

fun buildCompatThreadNgRuleIndex(
    rules: List<ClassicNgRule>,
    scopeKey: String,
    boardKey: String? = null
): ClassicThreadNgRuleIndex {
    val scoped = rules.asSequence().filter { rule ->
        when (rule.kind) {
            ClassicNgKind.THREAD_POST_NO -> rule.scopeKey == scopeKey || rule.scopeKey == "*" ||
                com.valoser.futacha.shared.site.canonicalizeSiteThreadUrlAsLegacy(rule.scopeKey)?.let { compatTabKey(it.canonicalUrl) == scopeKey } == true
            ClassicNgKind.THREAD_IMAGE,
            ClassicNgKind.THREAD_IMAGE_PHASH -> boardKey?.let { rule.appliesToThreadImage(it, scopeKey) }
                ?: (rule.scopeKey == scopeKey || rule.scopeKey == "*")
            else -> rule.scopeKey == scopeKey || rule.scopeKey == "*"
        }
    }.toList()
    fun normalizedValues(kind: ClassicNgKind): List<String> = scoped.asSequence()
        .filter { it.kind == kind && !it.isRegex }
        .map { normalizeCompatSearchText(it.normalizedValue) }
        .filter(String::isNotBlank)
        .distinct()
        .toList()
    val headerWords = normalizedValues(ClassicNgKind.THREAD_REFUSE)
    return ClassicThreadNgRuleIndex(
        postNos = scoped.asSequence().filter { it.kind == ClassicNgKind.THREAD_POST_NO }
            .map(ClassicNgRule::normalizedValue).toSet() + classicHeaderPostNos(headerWords),
        posterIds = scoped.asSequence().filter { it.kind == ClassicNgKind.THREAD_POSTER_ID }
            .mapNotNull { parseCompatPosterIdentity(it.normalizedValue)?.display }.toSet(),
        bodyAndHeaderWords = normalizedValues(ClassicNgKind.THREAD_WORD),
        bodyWords = normalizedValues(ClassicNgKind.THREAD_IGNORE),
        headerWords = headerWords,
        imageUrls = scoped.asSequence().filter { it.kind == ClassicNgKind.THREAD_IMAGE }
            .map(ClassicNgRule::normalizedValue).toSet(),
        imagePhashes = scoped.asSequence().filter { it.kind == ClassicNgKind.THREAD_IMAGE_PHASH }
            .map(ClassicNgRule::normalizedValue).toList(),
        trimmedImagePhashes = scoped.filter { it.kind == ClassicNgKind.THREAD_IMAGE_PHASH }.flatMap { it.trimmedHashes },
        bodyAndHeaderRegexes = classicNgRegexWords(scoped.asSequence().filter { it.kind == ClassicNgKind.THREAD_WORD }),
        bodyRegexes = classicNgRegexWords(scoped.asSequence().filter { it.kind == ClassicNgKind.THREAD_IGNORE }),
        headerRegexes = classicNgRegexWords(scoped.asSequence().filter { it.kind == ClassicNgKind.THREAD_REFUSE })
    )
}

fun ClassicPostSnapshot.matchesCompatThreadNg(
    index: ClassicThreadNgRuleIndex,
    imagePhashes: List<String> = emptyList(),
    imagePhashThreshold: Int = ClassicImagePhash.DEFAULT_THRESHOLD
): Boolean {
    if (matchesCompatThreadNgWithoutText(index, imagePhashes, imagePhashThreshold)) return true
    if (!index.hasTextWords()) return false

    val rawText = postBodyHtmlFor(messageHtml, PostTextUse.ON_SCREEN).toCompatPlainText()
    val plainText = normalizeCompatSearchText(rawText)
    return classicThreadNgTextMatches(index, plainText, { classicThreadNgHeaderText() }, { rawText }, { classicThreadNgRawHeaderFields() })
}

/** Post number, poster ID, image URL and image hash rules: everything but the word rules. */
private fun ClassicPostSnapshot.matchesCompatThreadNgWithoutText(
    index: ClassicThreadNgRuleIndex,
    /** The hash of each of the post's pictures that has one. */
    imagePhashes: List<String>,
    imagePhashThreshold: Int
): Boolean {
    if (postNo in index.postNos) return true
    if (classicPosterIdentity(this)?.display in index.posterIds) return true
    if (index.imageUrls.isNotEmpty() && (imageUrl in index.imageUrls || thumbnailUrl in index.imageUrls ||
            // The 2nd and 3rd pictures hide their post as the first does.
            attachments.any { it.url in index.imageUrls || it.thumbnailUrl in index.imageUrls })) return true
    return imagePhashes.isNotEmpty() && index.imagePhashes.isNotEmpty() &&
        index.similarPictures(imagePhashThreshold).let { similar -> imagePhashes.any(similar::matches) }
}

private fun ClassicThreadNgRuleIndex.hasTextWords(): Boolean =
    bodyWords.isNotEmpty() || headerWords.isNotEmpty() || bodyAndHeaderWords.isNotEmpty() || hasRegexWords()

private fun ClassicThreadNgRuleIndex.hasRegexWords(): Boolean =
    bodyRegexes.isNotEmpty() || headerRegexes.isNotEmpty() || bodyAndHeaderRegexes.isNotEmpty()

/** The header fields one by one, so a regular expression can use ^ and $ on a name or an ID (18-20). */
private fun ClassicPostSnapshot.classicThreadNgRawHeaderFields(): List<String> =
    listOfNotNull(subject, author, mail, timestamp) + classicPosterIdentities(this).map { it.display }

private fun ClassicPostSnapshot.classicThreadNgHeaderText(): String =
    normalizeCompatSearchText(classicThreadNgRawHeaderFields().joinToString(" "))

/** Word rules against an already normalized body; the header text is only built when the body does not match. */
private inline fun classicThreadNgTextMatches(
    index: ClassicThreadNgRuleIndex,
    plainText: String,
    headerText: () -> String,
    rawText: () -> String,
    rawHeaderFields: () -> List<String>
): Boolean {
    if (index.bodyWords.any(plainText::contains)) return true
    val header = headerText()
    if (index.headerWords.any(header::contains)) return true
    if (index.bodyAndHeaderWords.any { plainText.contains(it) || header.contains(it) }) return true
    if (!index.hasRegexWords()) return false
    val raw = rawText()
    if (index.bodyRegexes.any { it.takes(raw) }) return true
    val rawHeader = rawHeaderFields()
    if (index.headerRegexes.any { regex -> rawHeader.any(regex::takes) }) return true
    return index.bodyAndHeaderRegexes.any { regex -> regex.takes(raw) || rawHeader.any(regex::takes) }
}

/**
 * Normalized text of one post and, for the word rules it was last judged against, the verdict.
 * [matched] is null when the verdict has not been computed for the cache's current words.
 */
internal class ClassicThreadNgTextEntry(
    val post: ClassicPostSnapshot,
    val plainText: String,
    val headerText: String,
    val matched: Boolean?
) {
    /** The only fields the word rules read; a refreshed snapshot with the same text keeps the entry valid. */
    fun isFor(other: ClassicPostSnapshot): Boolean = post === other || (
        post.messageHtml == other.messageHtml && post.subject == other.subject &&
            post.author == other.author && post.mail == other.mail && post.timestamp == other.timestamp &&
            post.posterId == other.posterId
        )
}

/**
 * Per-thread memory of the word-rule work, handed from one [filterCompatThreadPostsCached]
 * run to the next. Re-filtering after an append-only update (auto-scroll reloads, read-aloud
 * reloads, a progressive image-hash result) then only normalizes and judges the new posts;
 * a changed word list re-judges every post but still reuses the normalized texts.
 */
class ClassicThreadNgFilterCache internal constructor(
    internal val bodyWords: List<String>,
    internal val headerWords: List<String>,
    internal val bodyAndHeaderWords: List<String>,
    internal val entries: Map<String, ClassicThreadNgTextEntry>
) {
    internal var regexes: List<List<ClassicNgRegexWord>> = emptyList()

    internal fun sameWords(index: ClassicThreadNgRuleIndex): Boolean =
        bodyWords == index.bodyWords && headerWords == index.headerWords &&
            bodyAndHeaderWords == index.bodyAndHeaderWords && regexes == index.regexLists()
}

private fun ClassicThreadNgRuleIndex.regexLists(): List<List<ClassicNgRegexWord>> =
    listOf(bodyRegexes, headerRegexes, bodyAndHeaderRegexes)

/** Holds the latest cache between runs of one thread screen's filter effect. */
class ClassicThreadNgFilterCacheHolder {
    var cache: ClassicThreadNgFilterCache? = null
}

class ClassicThreadNgFilterResult(
    val posts: List<ClassicPostSnapshot>,
    val cache: ClassicThreadNgFilterCache?
)

/**
 * Same posts as [filterCompatThreadPosts], reusing [previous] for posts whose text did not
 * change. The returned cache replaces [previous] for the next run (it only holds this run's posts).
 */
fun filterCompatThreadPostsCached(
    posts: List<ClassicPostSnapshot>,
    ngEnabled: Boolean,
    index: ClassicThreadNgRuleIndex,
    aiHiddenPostNos: Set<String> = emptySet(),
    previous: ClassicThreadNgFilterCache? = null,
    imagePhashes: Map<String, List<String>> = emptyMap(),
    imagePhashThreshold: Int = ClassicImagePhash.DEFAULT_THRESHOLD
): ClassicThreadNgFilterResult {
    if (!ngEnabled) return ClassicThreadNgFilterResult(posts, previous)
    val hasWords = index.hasTextWords()
    val sameWords = previous?.sameWords(index) == true
    val entries = HashMap<String, ClassicThreadNgTextEntry>()
    val visible = posts.filter { post ->
        if (post.postNo in aiHiddenPostNos) return@filter false
        if (post.matchesCompatThreadNgWithoutText(index, imagePhashes[post.postNo].orEmpty(), imagePhashThreshold)) {
            return@filter false
        }
        if (!hasWords) return@filter true
        val reusable = previous?.entries?.get(post.postNo)?.takeIf { it.isFor(post) }
        val entry: ClassicThreadNgTextEntry = if (reusable != null && sameWords && reusable.matched != null) {
            reusable
        } else {
            val plain = reusable?.plainText ?: normalizeCompatSearchText(postBodyHtmlFor(post.messageHtml, PostTextUse.ON_SCREEN).toCompatPlainText())
            val header = reusable?.headerText ?: post.classicThreadNgHeaderText()
            val matched = classicThreadNgTextMatches(
                index, plain, { header }, { postBodyHtmlFor(post.messageHtml, PostTextUse.ON_SCREEN).toCompatPlainText() }, { post.classicThreadNgRawHeaderFields() }
            )
            ClassicThreadNgTextEntry(post, plain, header, matched)
        }
        entries[post.postNo] = entry
        entry.matched != true
    }
    return ClassicThreadNgFilterResult(
        visible,
        ClassicThreadNgFilterCache(index.bodyWords, index.headerWords, index.bodyAndHeaderWords, entries)
            .also { it.regexes = index.regexLists() }
    )
}

fun ClassicPostSnapshot.matchesCompatThreadNg(
    rules: List<ClassicNgRule>,
    scopeKey: String,
    imagePhash: String? = null,
    imagePhashThreshold: Int = ClassicImagePhash.DEFAULT_THRESHOLD,
    boardKey: String? = null
): Boolean {
    return matchesCompatThreadNg(
        index = buildCompatThreadNgRuleIndex(rules, scopeKey, boardKey),
        imagePhashes = listOfNotNull(imagePhash),
        imagePhashThreshold = imagePhashThreshold
    )
}

/** Display filtering is temporary; it never adds AI decisions to persisted NG rules. */
fun filterCompatThreadPosts(
    posts: List<ClassicPostSnapshot>,
    ngEnabled: Boolean,
    index: ClassicThreadNgRuleIndex,
    aiHiddenPostNos: Set<String> = emptySet(),
    imagePhashes: Map<String, List<String>> = emptyMap(),
    imagePhashThreshold: Int = ClassicImagePhash.DEFAULT_THRESHOLD
): List<ClassicPostSnapshot> = if (!ngEnabled) posts else posts.filter { post ->
    post.postNo !in aiHiddenPostNos && !post.matchesCompatThreadNg(
        index, imagePhashes = imagePhashes[post.postNo].orEmpty(), imagePhashThreshold = imagePhashThreshold
    )
}

fun extractCompatPosts(
    posts: List<ClassicPostSnapshot>,
    kind: ClassicExtractionKind,
    scopeKey: String,
    ngRules: List<ClassicNgRule> = emptyList(),
    boardKey: String? = null,
    ownPostNos: Set<String> = emptySet(),
    keyword: String = "",
    saidaneThreshold: Int = 3,
    quoteThreshold: Int = 3,
    aiHiddenPostNos: Set<String> = emptySet()
): List<ClassicPostSnapshot> {
    val ngIndex = if (kind == ClassicExtractionKind.NG) {
        buildCompatThreadNgRuleIndex(ngRules, scopeKey, boardKey)
    } else {
        null
    }
    return posts.filter { post ->
        when (kind) {
            ClassicExtractionKind.OWN -> post.postNo in ownPostNos
            ClassicExtractionKind.MANY_SAIDANE ->
                CLASSIC_EXTRACTION_NUMBER_REGEX.eachMatch(post.saidaneLabel.orEmpty()).lastOrNull()?.value?.toIntOrNull()?.let {
                    it >= saidaneThreshold
                } == true
            ClassicExtractionKind.MANY_REPLIES -> post.referencedCount >= quoteThreshold
            ClassicExtractionKind.DELETED -> post.isDeleted
            ClassicExtractionKind.CONTAINS_URL ->
                CLASSIC_EXTRACTION_URL_REGEX.containsMatchIn(postBodyHtmlFor(post.messageHtml, PostTextUse.ON_SCREEN).toCompatPlainText())
            ClassicExtractionKind.HAS_IMAGE -> post.imageUrl != null || post.thumbnailUrl != null
            ClassicExtractionKind.KEYWORD -> keyword.isNotEmpty() && (
                postBodyHtmlFor(post.messageHtml, PostTextUse.ON_SCREEN).toCompatPlainText().contains(keyword) || post.mail.orEmpty().contains(keyword)
            )
            ClassicExtractionKind.NG -> post.postNo in aiHiddenPostNos || post.matchesCompatThreadNg(checkNotNull(ngIndex))
        }
    }
}
