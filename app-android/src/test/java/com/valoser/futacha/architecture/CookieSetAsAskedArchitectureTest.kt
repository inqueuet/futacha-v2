package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A cookie the person sets on a screen is written to the disk before the screen says it is set: `setCookieAsAsked`.
 * The jar's `setCookie` keeps a cookie in memory when the disk refuses it (right for a server's cookie), and the ptmt
 * editor said 「変更しました」 for a value gone after a restart. Screens (the `ui` packages) never call `setCookie` on the
 * cookie repository.
 *
 * Kept: the ftutter cookie import, which sets its cookies in one transaction and then calls `flushPendingChanges()` (it
 * fails when the file is not written).
 */
class CookieSetAsAskedArchitectureTest {
    private val call = Regex("""\b(repository|cookieRepository|cookies)\??\.setCookie\s*\(""")

    private fun found(name: String, code: String): List<String> =
        call.findAll(code).map { "$name:${code.substring(0, it.range.first).count { c -> c == '\n' } + 1}" }.toList()

    @Test fun screensSetCookiesOnlyAsAsked() {
        val all = ProductionCode.files.filter { it.extension == "kt" && "/ui/" in it.path.replace('\\', '/') }
            .filter { it.name !in KEPT }
            .flatMap { found(it.name, blankCommentsAndStrings(it.text)) }
        assertEquals("a screen sets a cookie without writing it to the disk: use setCookieAsAsked", emptyList<String>(), all)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        assertEquals(listOf("X:1"), found("X", blankCommentsAndStrings("""repository.setCookie(requestUrl = "https://www.2chan.net/", name = "ptmt")""")))
        assertEquals(emptyList<String>(), found("X", blankCommentsAndStrings("""repository.setCookieAsAsked("https://www.2chan.net/", "ptmt")""")))
    }

    private companion object {
        val KEPT = setOf("FtutterCookieImport")
    }
}
