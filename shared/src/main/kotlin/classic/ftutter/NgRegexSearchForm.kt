package com.valoser.futacha.shared.classic.ftutter

/**
 * [pattern] without a `.*` at its very start or end. An NG rule asks only whether the pattern is anywhere in the text,
 * and there `.*広告.*` answers as `広告` does; but written so, the engine reads the rest of the line again from every
 * letter of it, and a thread of 1,000 posts took 1.4 s for that one rule (0.01 s without), near the time a rule may use.
 *
 * Only what changes no answer is taken off: `.*+` gives nothing back, `\.*` is dots, `\G` asks where the search began,
 * and in `\Q…\E` or with a flag for comments the same letters mean something else.
 */
internal fun ngRegexSearchForm(pattern: String): String {
    if ("\\G" in pattern || "\\Q" in pattern || COMMENTS_FLAG.containsMatchIn(pattern)) return pattern
    var form = pattern
    while (form.startsWith(ANY) && form.getOrNull(2) !in QUANTIFIER_SIGNS) form = form.removePrefix(ANY)
    while (form.endsWith(ANY) && form.dropLast(2).takeLastWhile { it == '\\' }.length % 2 == 0) form = form.removeSuffix(ANY)
    return form
}

private const val ANY = ".*"
private val QUANTIFIER_SIGNS = setOf('+', '?', '*', '{')
private val COMMENTS_FLAG = Regex("""\(\?[a-zA-Z]*x""")

/** What answers "is [pattern] in the text", or null when the pattern cannot be read. */
internal fun ngSearchRegexOrNull(pattern: String): Regex? {
    val written = runCatching { Regex(pattern) }.getOrNull() ?: return null
    val form = ngRegexSearchForm(pattern)
    return if (form == pattern) written else runCatching { Regex(form) }.getOrDefault(written)
}
