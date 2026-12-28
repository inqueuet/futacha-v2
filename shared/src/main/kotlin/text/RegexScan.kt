package com.valoser.futacha.shared.text

import java.util.regex.Matcher

/**
 * Every match of a regular expression in a text, read with one [Matcher].
 *
 * `Regex.findAll`, `Regex.replace(text) { }` and `Regex.find(text, start)` make a new matcher for each match, and
 * Android's copies the whole text into it each time (`Matcher.find(start)` and `Matcher.reset` copy it as well). The work
 * is then the matches times the length: a thread page of 1,000 replies took 3.8 s on a phone only to be cut into its
 * replies, 4 times as long for twice the replies. On the JVM of the tests nothing is copied, so no test there is slow.
 * Those three are kept out of the production code by `RegexScanArchitectureTest`.
 *
 * What is found is what `findAll` finds: the matches in order, not overlapping, each search seeing the text before it
 * (a look-behind). Each match holds its own values, so it stays right after the next one is read. The search goes on only
 * as the sequence is read, on the caller's thread, and each reading of the sequence starts from the beginning.
 */
internal fun Regex.eachMatch(text: CharSequence): Sequence<MatchResult> = Sequence {
    val matcher = toPattern().matcher(text)
    iterator { while (matcher.find()) yield(FoundMatch(matcher)) }
}

/** [Regex.replace] with a transform, over one matcher: see [eachMatch]. The text put in is taken as it is. */
internal fun Regex.replaceEach(text: CharSequence, transform: (MatchResult) -> CharSequence): String {
    val matcher = toPattern().matcher(text)
    if (!matcher.find()) return text.toString()
    val out = StringBuilder(text.length)
    var copiedTo = 0
    do {
        out.append(text, copiedTo, matcher.start()).append(transform(FoundMatch(matcher)))
        copiedTo = matcher.end()
        // As Kotlin's: an empty match at the very end is not replaced after one that reached it.
    } while (copiedTo < text.length && matcher.find())
    return out.append(text, copiedTo, text.length).toString()
}

/**
 * Searches of one text that go only forward: [firstFrom] gives the first match starting at or after a place, and the
 * places asked for never go back. Matches starting before the place are passed over, so it is for an expression whose
 * match cannot reach over a place asked for (one tag, for places at the end of a tag).
 */
internal class ForwardRegexSearch(regex: Regex, text: CharSequence) {
    private val matcher = regex.toPattern().matcher(text)
    private var found: MatchResult? = null
    private var ended = false
    private var askedFrom = 0

    fun firstFrom(start: Int): MatchResult? {
        require(start >= askedFrom) { "The search goes only forward" }
        askedFrom = start
        while (!ended && (found?.range?.first ?: -1) < start) {
            found = if (matcher.find()) FoundMatch(matcher) else null
            ended = found == null
        }
        return found
    }
}

/** What one match held when it was found; the matcher goes on to the next. */
private class FoundMatch(matcher: Matcher) : MatchResult {
    private val texts: List<String?> = List(matcher.groupCount() + 1) { matcher.group(it) }
    private val ranges: List<IntRange> = List(texts.size) { matcher.start(it) until matcher.end(it) }

    override val range: IntRange get() = ranges[0]
    override val value: String get() = texts[0].orEmpty()
    override val groupValues: List<String> by lazy(LazyThreadSafetyMode.PUBLICATION) { texts.map { it.orEmpty() } }
    override val groups: MatchGroupCollection = object : AbstractCollection<MatchGroup?>(), MatchGroupCollection {
        override val size: Int get() = texts.size
        override fun iterator(): Iterator<MatchGroup?> = texts.indices.asSequence().map(::get).iterator()
        override fun get(index: Int): MatchGroup? = texts[index]?.let { MatchGroup(it, ranges[index]) }
    }

    override fun next(): MatchResult = throw UnsupportedOperationException("Read the next match from the sequence")
}
