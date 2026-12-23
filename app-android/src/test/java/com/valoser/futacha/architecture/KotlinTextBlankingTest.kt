package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The blanking almost every structural test reads code through: what it blanks, no rule can see. A string's template
 * code was blanked with its string, so a cut, a call or a lock inside `"${'$'}{…}"` passed every rule.
 */
class KotlinTextBlankingTest {
    /** What is left, without the spaces (a blanked character is a space). */
    private fun kept(source: String) = blankCommentsAndStrings(source).replace(Regex("""\s+"""), "")

    @Test fun aTemplatesCodeIsKeptAndTheTextAroundItBlanked() {
        assertEquals("vala=comment.cutText(1000)", kept("val a = \"head ${'$'}{comment.cutText(1000)} tail\""))
        assertEquals("vala=x.f(1)", kept("val a = \"\"\"raw ${'$'}{x.f(1)} \"quoted\" \"\"\""))
        // A template's own string, and a template inside it.
        assertEquals("f(g(h()))", kept("f(\"${'$'}{g(\"in ${'$'}{h()}\")}\")"))
        // Braces inside a template's code (a lambda) do not end it.
        assertEquals("s(list.map{it.take(3)}.size)", kept("s(\"${'$'}{list.map { it.take(3) }.size}\")"))
        // A simple template is a name only.
        assertEquals("p()", kept("p(\"${'$'}name done\")"))
    }

    @Test fun commentsStringsAndCharsAreBlankedAndTheLengthKept() {
        val source = "a() // cutText(1)\n/* b() /* nested */ c() */ d(\"e()\", '\"', '\\'')\nval r = \"\"\"x\"\"\"\"\n"
        val blanked = blankCommentsAndStrings(source)
        assertEquals(source.length, blanked.length)
        assertEquals(source.count { it == '\n' }, blanked.count { it == '\n' })
        assertEquals("a()d(,,)valr=", kept(source))
        // An escaped quote does not end a string, and an escaped dollar starts no template.
        assertEquals("q()", kept("q(\"a \\\" ${'$'}{'$'}{not code}\")".replace("${'$'}{'$'}", "\\${'$'}")))
    }
}
