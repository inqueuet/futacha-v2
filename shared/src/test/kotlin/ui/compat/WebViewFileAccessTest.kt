package com.valoser.futacha.shared.ui.compat

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** SEC-02: every WebView of the app that shows web pages turns file:// and content:// loading off. */
class WebViewFileAccessTest {
    @Test fun theReverseSearchAndTheChangeLogWebViewsLoadNoFileOrContentPage() {
        listOf(
            "src/main/kotlin/ui/compat/CompatReverseImageSearchWebView.android.kt",
            "src/main/kotlin/ui/compat/CompatReferenceChangeLogView.android.kt",
            "src/main/kotlin/network/AndroidPostingBrowser.kt",
        ).forEach { path ->
            val source = File(path).readText()
            assertTrue(Regex("""allowFileAccess = false""").containsMatchIn(source), path)
            assertTrue(Regex("""allowContentAccess = false""").containsMatchIn(source), path)
        }
    }
}
