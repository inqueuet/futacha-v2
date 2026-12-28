package com.valoser.futacha.shared.parser

/**
 * Whether [title], kept as a thread's name, is what one of its replies says. Up to 2026-12 a thread opened from a search of
 * the replies was named by the reply found, and としあき(仮) and ふたったー風 keep the name a thread was opened with, so it stayed
 * in the tabs and the history for good.
 *
 * Only on proof: the opening post ([opening]: its text, its subject) does not have the words, and a reply is exactly them,
 * whole, by its first line, or by its start where the kept name was cut ([STORED_REPLY_TITLE_CHARS]). A catalog's title is
 * the start of the opening post, so it is never taken for one. False with nothing of the opening post to compare with
 * (it was deleted): the kept name may be all that is left of it.
 */
internal fun isTitleOfAReply(title: String, opening: List<String?>, replies: Sequence<String>): Boolean {
    val kept = title.trim().replace(AIMOGE_FOUND_REPLY_PREFIX, "").lettersOnly()
    if (kept.isEmpty()) return false
    val first = opening.mapNotNull { text -> text?.lettersOnly()?.takeIf(String::isNotEmpty) }
    if (first.isEmpty() || first.any { kept in it || it in kept }) return false
    val wasCut = title.trim().length >= STORED_REPLY_TITLE_CHARS - 1
    return replies.any { reply ->
        val text = reply.lettersOnly()
        text == kept || (wasCut && text.startsWith(kept)) ||
            (text.startsWith(kept) && reply.lineSequence().map { it.lettersOnly() }.firstOrNull(String::isNotEmpty) == kept)
    }
}

/** Without the white space and the invisible marks, which a title keeps, drops or turns into others. */
private fun String.lettersOnly(): String =
    filterNot { it.isWhitespace() || it.category == CharCategory.CONTROL || it.category == CharCategory.FORMAT }

/** The names were cut to this many letters. */
private const val STORED_REPLY_TITLE_CHARS = 100

/** あいもげ's search named a reply `No.4：…`. */
private val AIMOGE_FOUND_REPLY_PREFIX = Regex("""^No\.\p{Nd}+：""")
