package com.valoser.futacha.shared.util

/**
 * The one way a text is cut to a length (2026-12-15: about 18 places cut with `take` or `substring`, and an emoji, a
 * flag or a letter with its mark could be split in half, leaving a broken character on the screen or in a payload).
 * The Lint check RawTextCut fails a raw `take`, `takeLast` or `substring(0, n)` of a text anywhere else.
 *
 * Only a text that may be shown shorter is cut: a title, a name, a body shown as a preview, a search word. What must not
 * be lost (an id, a URL, a key) is never cut: the caller refuses it whole instead (CLAUDE.md, ownership and lifetime 5).
 *
 * The length counts UTF-16 units, as `take` did, so a cut text still fits a limit set in units (a payload, a field); the
 * cut ends before a character it would split, so it is at most [maxUnits] long and only shorter where a split would have
 * been (the frozen modes look the same unless a character was split). Characters are the user-perceived ones
 * ([characterEnd]): surrogate pairs, emoji sequences joined by ZWJ, skin tones, flags, keycaps, variation selectors, tag
 * sequences and combining marks (the kana voicing marks included), and CR LF.
 */
fun CharSequence.cutText(maxUnits: Int): String {
    if (maxUnits <= 0) return ""
    if (length <= maxUnits) return toString()
    var end = 0
    while (end < length) {
        val next = characterEnd(this, end)
        if (next > maxUnits) break
        end = next
    }
    return subSequence(0, end).toString()
}

/**
 * An edit of an input field under a limit of [maxUnits]: [edited] when it fits, else [previous] (the edit is refused
 * whole, never cut). A cut kept the start of a pasted password, key or address and saved something else than was typed,
 * and a check made afterwards saw only the cut text (two passwords alike in their first 256 units were "the same").
 * The Lint check CutFieldEdit fails a cut inside an input field's change handler; a search word, which may be lost, is
 * cut with [searchWordEdit] instead.
 *
 * A text already longer than the limit (a draft kept whole, never cut to fit) takes every edit that makes it shorter:
 * refusing them left the person unable to delete down to the limit.
 */
fun fieldEdit(previous: String, edited: String, maxUnits: Int): String =
    if (edited.length <= maxUnits || edited.length < previous.length) edited else previous

/**
 * [fieldEdit] for a field whose text is shown, in a file that also masks one: the name says the person sees a refused
 * edit (the text stays as it was). A masked field (a password, a key) takes `MaskedInput`, which tells a refusal it cannot
 * show; `MaskedFieldArchitectureTest` holds a file that masks a field to these two.
 */
fun visibleFieldEdit(previous: String, edited: String, maxUnits: Int): String = fieldEdit(previous, edited, maxUnits)

/** A search word's edit: a search word may be shown and sent shorter (it is not kept), so an over-long one is cut. */
fun searchWordEdit(edited: String, maxUnits: Int): String = edited.cutText(maxUnits)

/**
 * [cutText] with [mark] added when something was cut; the mark counts toward [maxUnits], so the result is never longer
 * than [maxUnits]. A mark that does not fit (longer than [maxUnits]) is left out: the text is cut without it. Before, the
 * mark was added whole and a limit of 1 with "..." gave 3 units.
 */
fun CharSequence.cutTextMarked(maxUnits: Int, mark: String = "…"): String {
    if (length <= maxUnits) return toString()
    if (mark.length > maxUnits) return cutText(maxUnits)
    return cutText(maxUnits - mark.length) + mark
}

/** The last at most [maxUnits] UTF-16 units of [text], starting at a character's start ([cutText] from the end). */
fun CharSequence.cutTextEnd(maxUnits: Int): String {
    if (maxUnits <= 0) return ""
    if (length <= maxUnits) return toString()
    val earliest = length - maxUnits
    var start = 0
    while (start < earliest) start = characterEnd(this, start)
    return subSequence(start, length).toString()
}

/** The first [count] user-perceived characters of [text] (counted as a person counts them, not in units). */
fun takeCharacters(text: String?, count: Int): String {
    if (text == null || count <= 0) return ""
    if (text.length <= count) return text
    var index = 0
    var taken = 0
    while (index < text.length && taken < count) {
        index = characterEnd(text, index)
        taken++
    }
    return text.substring(0, index)
}

private fun codePointAt(text: CharSequence, index: Int): Int {
    val high = text[index]
    if (high.isHighSurrogate() && index + 1 < text.length && text[index + 1].isLowSurrogate()) {
        return ((high.code - 0xD800) shl 10) + (text[index + 1].code - 0xDC00) + 0x10000
    }
    return high.code
}

private fun charCount(codePoint: Int) = if (codePoint >= 0x10000) 2 else 1

private fun isRegionalIndicator(cp: Int) = cp in 0x1F1E6..0x1F1FF

/** Marks that always stay with the character before them. */
private fun isExtender(cp: Int) =
    cp in 0x0300..0x036F || cp in 0x1AB0..0x1AFF || cp in 0x1DC0..0x1DFF || cp in 0x20D0..0x20FF ||
        cp in 0xFE20..0xFE2F || cp in 0x3099..0x309A || // combining marks, incl. the kana voicing marks
        cp in 0xFE00..0xFE0F || cp in 0xE0100..0xE01EF || // variation selectors
        cp in 0x1F3FB..0x1F3FF || // skin tones
        cp in 0xE0020..0xE007F // emoji tag characters (subdivision flags)

/**
 * The index just past the user-perceived character that starts at [start]. An approximation of the Unicode grapheme
 * rules that covers what thread titles and bodies carry (common code has no BreakIterator), the one reference app 18-20's
 * TextClip.take followed.
 */
fun characterEnd(text: CharSequence, start: Int): Int {
    val first = codePointAt(text, start)
    var index = start + charCount(first)
    if (first == '\r'.code && index < text.length && text[index] == '\n') return index + 1
    if (isRegionalIndicator(first) && index < text.length) {
        val next = codePointAt(text, index)
        if (isRegionalIndicator(next)) index += charCount(next)
        return index
    }
    while (index < text.length) {
        val cp = codePointAt(text, index)
        when {
            isExtender(cp) -> index += charCount(cp)
            cp == 0x200D -> { // zero width joiner: the next character joins this one
                index += 1
                if (index < text.length) index += charCount(codePointAt(text, index))
            }
            else -> return index
        }
    }
    return index
}
