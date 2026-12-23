package com.valoser.futacha.shared.ui.toshiaki

import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * SEC-09: the compat help / change-log WebView had no `onRenderProcessGone`, so a renderer the system killed took the
 * whole app down (the default answer, false, kills the process). It now answers true, drops the dead view and builds
 * a new one.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class CompatReferenceChangeLogRenderGoneTest {
    @get:Rule val compose = createComposeRule()

    private fun View.findWebView(): WebView? = when (this) {
        is WebView -> this
        is ViewGroup -> (0 until childCount).firstNotNullOfOrNull { getChildAt(it).findWebView() }
        else -> null
    }

    private var root: View? = null

    private fun currentWebView(): WebView? {
        compose.waitForIdle()
        var found: WebView? = null
        compose.runOnUiThread { found = root?.rootView?.findWebView() }
        return found
    }

    @Test fun aKilledRendererIsHandledAndTheViewIsRebuilt() {
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            val view = androidx.compose.ui.platform.LocalView.current
            root = view
            ToshiakiReferenceChangeLogView("<p>change log</p>", Modifier, onLinkClicked = {})
        }}
        val first = assertNotNull(currentWebView())
        var handled = false
        compose.runOnUiThread { handled = first.webViewClient.onRenderProcessGone(first, null) }
        assertTrue(handled, "returning false kills the app process")
        assertNull(first.parent, "the dead WebView is removed")
        val second = assertNotNull(currentWebView(), "a new WebView takes its place")
        assertNotSame(first, second)
    }

    @Test fun aRendererKilledAgainAndAgainEndsWithoutAWebViewRatherThanRebuildingForEver() {
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            root = androidx.compose.ui.platform.LocalView.current
            ToshiakiReferenceChangeLogView("<p>change log</p>", Modifier, onLinkClicked = {})
        }}
        repeat(10) {
            val view = currentWebView() ?: return
            var handled = false
            compose.runOnUiThread { handled = view.webViewClient.onRenderProcessGone(view, null) }
            assertTrue(handled)
        }
        assertNull(currentWebView(), "after a few rebuilds the plain-text fallback is shown")
    }
}
