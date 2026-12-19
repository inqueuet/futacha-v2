package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Two rules for a screen that shows one page in a view of its own:
 *
 * - A screen that draws on a fixed colour (`setBackgroundColor(...)`) tells the bars which colour that is: it passes
 *   its own bar styles to `enableEdgeToEdge`. The automatic style follows the system's dark mode, and light icons then
 *   vanish on a white page. A screen with no fixed colour follows the theme, and the automatic style is right there.
 * - A WebView kept across loads (a field of the screen) loads only through [com.valoser.futacha.shared.util.LatestPickedRead],
 *   with `isLatest()` checked before the load: a link followed while the earlier page was still being read was shown
 *   and then replaced by the slower earlier one. A WebView made for one load and destroyed after needs neither.
 */
class FixedPageArchitectureTest {
    private val files by lazy {
        ProductionCode.files.map { it.nameWithExtension to blankCommentsAndStrings(it.text) }
    }

    private fun barProblems(name: String, code: String): List<String> {
        if (!Regex("""\bsetBackgroundColor\(""").containsMatchIn(code)) return emptyList()
        return Regex("""\benableEdgeToEdge\(\s*\)""").findAll(code).map { "$name: enableEdgeToEdge() on a fixed colour" }.toList()
    }

    private fun loadProblems(name: String, code: String): List<String> {
        val kept = Regex("""\b(?:(?:private|internal|protected|lateinit)\s+)*var\s+(\w+)\s*:\s*WebView\b""").findAll(code).map { it.groupValues[1] }.toSet()
        return kept.flatMap { view ->
            Regex("""\b$view\.(loadDataWithBaseURL|loadData|loadUrl)\(""").findAll(code).mapNotNull { load ->
                val start = code.lastIndexOf(".start { isLatest ->", load.range.first)
                val inRead = start >= 0 && closingBrace(code, code.indexOf('{', start)) > load.range.first
                val checked = inRead && Regex("""!isLatest\(\)""").containsMatchIn(code.substring(start, load.range.first))
                if (checked) null else "$name: $view.${load.groupValues[1]} outside a newest-read-wins load"
            }.toList()
        }
    }

    private fun closingBrace(code: String, open: Int): Int {
        var depth = 0
        for (i in open until code.length) {
            when (code[i]) { '{' -> depth++; '}' -> if (--depth == 0) return i }
        }
        return code.length
    }

    @Test fun theRulesFindTheScreens() {
        assertTrue(files.any { (name, code) -> name == "SavedHtmlViewerActivity.kt" && "setBackgroundColor(" in code && "webView.loadDataWithBaseURL(" in code })
    }

    @Test fun aScreenOnAFixedColourSetsItsBarsAndAKeptWebViewLoadsNewestFirst() {
        assertEquals(emptyList<String>(), files.flatMap { (name, code) -> barProblems(name, code) + loadProblems(name, code) })
    }

    @Test fun theRulesFindTheEarlierViewer() {
        val earlier = blankCommentsAndStrings(
            """
            class Viewer : ComponentActivity() {
                private lateinit var webView: WebView
                override fun onCreate(state: Bundle?) {
                    enableEdgeToEdge()
                    webView = WebView(this).apply { setBackgroundColor(Color.WHITE) }
                }
                private fun load(uri: Uri) {
                    lifecycleScope.launch {
                        val html = withContext(Dispatchers.IO) { read(uri) }
                        webView.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
                    }
                }
            }
            """.trimIndent()
        )
        assertEquals(1, barProblems("Earlier.kt", earlier).size)
        assertEquals(1, loadProblems("Earlier.kt", earlier).size)
    }
}
