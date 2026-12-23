package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What makes a result again and what tells that it is ready compare the same way. `produceState`, `remember` and the
 * effects compare their keys by equality; a check with `===` wants the very same list. A refresh that brings an equal
 * list (only the page's expiry changed) then ran nothing again, and the check never held: ふたったー風's jump from a
 * search, the record of what was read and the summary waited for ever, ふたばー風 kept its NG list "not ready", its catalog
 * lost the watch-word badges, and the title search of ふたったー風's drawer kept its earlier rows.
 *
 * The rule: where a function asks a result `x.posts === name`, what makes that result (a `produceState`, or an effect that
 * sets it) is not keyed by `name` itself but by `SameInstance(name)`, which compares by identity too, or by a data class
 * holding one.
 */
class ListIdentityKeyArchitectureTest {
    private val sources by lazy { ProductionCode.files.map { it.nameWithExtension to blankCommentsAndStrings(it.text) } }
    private val checked = Regex("""\.(?:posts|first)\s*===\s*(\w+)\b(?!\s*[?.(])""")
    private val made = Regex("""(?:\bval\s+(\w+)\s+by\s+)?(?:[\w.]+\.)?\b(?:produceState|LaunchedEffect)\s*(?:<[^({]*>)?\s*\(""")

    /** The top-level function around [at]: from the line before that starts in the first column to the next one. */
    private fun functionAround(text: String, at: Int): String {
        val starts = Regex("""(?m)^(?:@\w+\s+)?(?:(?:internal|private|public|suspend|inline)\s+)*(?:fun|class|object)\b""").findAll(text).map { it.range.first }.toList()
        return text.substring(starts.lastOrNull { it <= at } ?: 0, starts.firstOrNull { it > at } ?: text.length)
    }

    /** The end of the bracket opened at [open]. */
    private fun closing(text: String, open: Int): Int {
        var depth = 0
        for (i in open until text.length) when (text[i]) {
            '(', '{', '[' -> depth++
            ')', '}', ']' -> if (--depth == 0) return i
        }
        return text.length
    }

    private fun arguments(text: String, open: Int): List<String> {
        val end = closing(text, open)
        var from = open + 1
        val found = mutableListOf<String>()
        var i = from
        while (i < end) {
            when (text[i]) {
                '(', '{', '[' -> i = closing(text, i)
                ',' -> { found += text.substring(from, i).trim(); from = i + 1 }
            }
            i++
        }
        return found + text.substring(from, end).trim()
    }

    /** The results asked "are you of [value]" in [function]: `made?.posts === value`, `made?.takeIf { it.posts === value`. */
    private fun askedResults(function: String, value: String): Set<String> =
        Regex("""\b(\w+)\??(?:\.takeIf\s*\{\s*it)?\.(?:posts|first)\s*===\s*$value\b""").findAll(function).map { it.groupValues[1] }.toSet()

    private fun found(name: String, text: String): List<String> = checked.findAll(text).flatMap { check ->
        val value = check.groupValues[1]
        val function = functionAround(text, check.range.first)
        // A token made anew for each change (`remember(...) { Any() }`) equals only itself.
        if (Regex("""\bval\s+$value\s*=\s*remember\([^{]*\)\s*\{\s*Any\(\)\s*}""").containsMatchIn(function)) return@flatMap emptySequence()
        val asked = askedResults(function, value)
        made.findAll(function).filter { maker ->
            if (value !in arguments(function, maker.range.last).map { it.substringAfter("= ") }) return@filter false
            val open = function.indexOf('{', closing(function, maker.range.last))
            val body = if (open < 0) "" else function.substring(open, closing(function, open))
            maker.groupValues[1] in asked || Regex("""\.(?:posts|first)\s*===\s*$value\b""").containsMatchIn(body) ||
                asked.any { Regex("""\b$it\s*=[^=]""").containsMatchIn(body) }
        }.map { maker -> "$name: ${maker.value.trim()} keyed by $value, checked by ===" }
    }.distinct().toList()

    @Test fun aListCheckedByIdentityIsAKeyByIdentity() {
        assertEquals(emptyList<String>(), sources.flatMap { (name, text) -> found(name, text) })
        assertTrue("the checks are seen", sources.sumOf { (_, text) -> checked.findAll(text).count() } >= 8)
        assertTrue(sources.any { (_, text) -> "SameInstance(" in text })
    }

    @Test fun theRuleFindsTheEarlierForms() {
        fun check(text: String) = found("X.kt", text).size
        assertEquals(1, check("""
            fun Thread() {
                val view by produceState<View?>(null, loadedPosts, settings) { value = make(loadedPosts) }
                Jump(ready = { view?.posts === loadedPosts })
            }
        """.trimIndent()))
        assertEquals(1, check("""
            fun Thread() {
                LaunchedEffect(posts, prepared) { snapshot = resolve(posts) }
                val current = snapshot?.takeIf { it.posts === posts }
            }
        """.trimIndent()))
        assertEquals(0, check("""
            fun Thread() {
                val key = SameInstance(posts)
                LaunchedEffect(key, prepared) { snapshot = resolve(posts) }
                LaunchedEffect(SameInstance(posts)) { snapshot = resolve(posts) }
                val current = snapshot?.takeIf { it.posts === posts }
            }
            fun Other(posts: List<Post>) { remember(posts) { count(posts) } }
        """.trimIndent()))
    }
}
