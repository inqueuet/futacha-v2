package com.valoser.futacha.shared.text

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** The scans find what Kotlin's own find, over texts and expressions made at random (seeded) and at the edges. */
class RegexScanTest {
    private val expressions = listOf("a", "a*", "(?<=b)a", "(a)(b)?", "<t[^>]{0,5}>", "</t>", "(?=a)", "^a", "b$", "").map(::Regex)
    private fun texts(): Sequence<String> {
        val random = Random(1226)
        val parts = listOf("a", "b", "<t>", "</t>", "<t a", ">", "\n", "あ", "😀")
        return sequenceOf("", "a", "aaaa", "b\na") + generateSequence { List(random.nextInt(12)) { parts[random.nextInt(parts.size)] }.joinToString("") }.take(3_000)
    }

    private fun of(match: MatchResult) = listOf(match.range, match.value, match.groupValues, match.groups.map { it?.value to it?.range })

    @Test fun eachMatchIsWhatFindAllFinds() = texts().forEach { text ->
        expressions.forEach { regex ->
            assertEquals(regex.findAll(text).map(::of).toList(), regex.eachMatch(text).map(::of).toList(), "$regex in $text")
        }
    }

    @Test fun replaceEachIsWhatReplaceMakes() = texts().forEach { text ->
        expressions.forEach { regex ->
            assertEquals(regex.replace(text) { "[$1\\${it.value}]" }, regex.replaceEach(text) { "[$1\\${it.value}]" }, "$regex in $text")
        }
    }

    @Test fun aForwardSearchFindsWhatASearchFromEachPlaceFinds() = texts().forEach { text ->
        listOf(Regex("<t[^>]{0,5}>"), Regex("</t>")).forEach { regex ->
            // The places a cut asks from: just past a tag's end.
            val places = listOf(0) + text.indices.filter { text[it] == '>' }.map { it + 1 }
            val search = ForwardRegexSearch(regex, text)
            places.forEach { from -> assertEquals(regex.find(text, from)?.let(::of), search.firstFrom(from)?.let(::of), "$regex from $from in $text") }
        }
    }

    @Test fun aMatchKeepsItsValuesAndTheSequenceStartsOver() {
        val matches = Regex("(\\p{Nd})(x)?").eachMatch("1x2")
        val first = matches.first()
        assertEquals(2, matches.count())
        assertEquals(listOf("1x", "1", "x"), first.groupValues)
        assertNull(matches.last().groups[2])
        assertEquals("1", first.destructured.component1())
        assertFailsWith<UnsupportedOperationException> { first.next() }
        val search = ForwardRegexSearch(Regex("a"), "aba")
        assertEquals(2, search.firstFrom(1)?.range?.first)
        assertFailsWith<IllegalArgumentException> { search.firstFrom(0) }
    }
}
