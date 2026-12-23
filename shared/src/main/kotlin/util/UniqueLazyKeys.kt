package com.valoser.futacha.shared.util

/**
 * Keys for a lazy list's (or pager's) rows that are unique however the rows repeat. A lazy layout throws ("Key ... was
 * already used") when two rows share a key, and rows read from storage, a backup, another app or the network can repeat
 * (a word list restored twice, a duplicated history row): the screen ended the app the moment it opened.
 *
 * What it keeps:
 * - A row whose key is the first of its kind keeps that key, so a list with no repeats has exactly the keys it had (a
 *   kept scroll position and remembered row state stay with their rows).
 * - A repeat gets a text key no other row has or can get: it is checked against every row's own key and every key given
 *   out before. Keys stay of the kinds a saved state can hold (the row's own key, or a text).
 * - One list of the rows' own keys and one set of them; a second list only when something repeats.
 */
fun <T> uniqueLazyKeys(rows: List<T>, key: (T) -> Any): List<Any> = unique(rows.map(key)) { repeat -> repeat }

/** [uniqueLazyKeys] for keys that are texts, as texts. */
fun <T> uniqueLazyTextKeys(rows: List<T>, key: (T) -> String): List<String> = unique(rows.map(key)) { repeat -> repeat }

private inline fun <K : Any> unique(own: List<K>, crossinline fromText: (String) -> K): List<K> {
    val ownSet = HashSet<K>(own)
    if (ownSet.size == own.size) return own
    val given = HashSet<Any>(own.size * 2)
    return own.map { base ->
        if (given.add(base)) base else {
            var occurrence = 1
            var candidate: String
            do {
                candidate = "$base\u0000repeat:$occurrence"
                occurrence += 1
            } while (ownSet.contains<Any>(candidate) || !given.add(candidate))
            fromText(candidate)
        }
    }
}
