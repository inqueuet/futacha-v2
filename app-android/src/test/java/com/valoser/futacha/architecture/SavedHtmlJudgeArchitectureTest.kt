package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The saved page viewer judges every request and navigation against the opened document, a value fixed for the window's
 * life (`val opened`): it was judged against the page shown last, a value the main thread changed while the WebView's
 * request thread read it, so a request of the page before could be judged against the next one.
 */
class SavedHtmlJudgeArchitectureTest {
    private val code by lazy {
        blankCommentsAndStrings(ProductionCode.files.single { it.nameWithExtension == "SavedHtmlViewerActivity.kt" }.text)
    }

    @Test fun everyJudgementIsAgainstTheOpenedDocument() {
        assertTrue("the opened document is a val", Regex("""\bval\s+opened\s*:\s*Uri\s*=""").containsMatchIn(code))
        val guards = Regex("""guard\s*\.\s*blocks\(\s*[^,]+,\s*(\w+)\s*\)""").findAll(code).map { it.groupValues[1] }.toList()
        assertTrue("no judgement found: the rule looks at nothing", guards.isNotEmpty())
        assertEquals(guards.map { "opened" }, guards)
        val providers = Regex("""isSameDocumentProvider\s*=.*?contentProviderAuthority\(\s*(\w+)\??\.authority\)\s*$""", RegexOption.MULTILINE)
            .findAll(code).map { it.groupValues[1] }.toList()
        assertEquals(listOf("opened"), providers)
    }
}
