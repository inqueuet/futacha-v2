package com.valoser.futacha.shared.ui.board

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import com.valoser.futacha.shared.network.PersistentCookieStorage
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.repository.WebViewCookies
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * futacha's Cookie screen offers clearing every cookie whatever its list shows: the WebView's store may hold cookies
 * the app's list never shows (an image search site's own). Before, the button hid while the app's list was empty, and
 * a list that could not be read showed as empty, so those cookies could not be removed from the settings.
 */
@RunWith(RobolectricTestRunner::class)
class CookieClearAllScreenTest {
    @get:Rule val compose = createComposeRule()

    /** A WebView store that holds cookies by name and empties on removeAll. */
    private class HeldWebViewCookies(names: Set<String>) : WebViewCookies {
        val held = java.util.concurrent.CopyOnWriteArraySet(names)
        override suspend fun removeAll() = held.clear()
        override suspend fun remove(domain: String, path: String, name: String) { held.remove(name) }
        override suspend fun requestHeaderFor(url: String): String? = null
    }

    private val shown = androidx.compose.runtime.mutableStateOf<Pair<CookieRepository, CookieClearAll>?>(null)

    /** One content per test (the rule's limit): each case is a fresh screen under its own key. */
    private fun show(repository: CookieRepository, clearAll: CookieClearAll) {
        if (shown.value == null) {
            shown.value = repository to clearAll
            compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
                shown.value?.let { (r, c) ->
                    androidx.compose.runtime.key(r) { CookieManagementScreen(onBack = {}, repository = r, clearAll = c) }
                }
            }}
        } else {
            shown.value = repository to clearAll
        }
        compose.waitForIdle()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("読み込み中...").fetchSemanticsNodes().isEmpty() }
    }

    private fun button() = compose.onAllNodesWithContentDescription("すべて削除")

    @Test fun everyStateOfTheTwoStoresIsClearedFromTheScreen() {
        for (inJar in listOf(false, true)) for (inWebView in listOf(false, true)) {
            val storage = PersistentCookieStorage(InMemoryFileSystem())
            val webView = HeldWebViewCookies(if (inWebView) setOf("search-site-own") else emptySet())
            val repository = CookieRepository(storage, webView)
            if (inJar) runBlocking { repository.setCookie("https://may.2chan.net/", "ptmt", "listed", domain = "may.2chan.net") }
            val case = "jar $inJar, WebView $inWebView"

            show(repository, CookieClearAll.Always)
            button().assertCountEquals(1)
            compose.onNodeWithContentDescription("すべて削除").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithText("Cookie はありません").fetchSemanticsNodes().isNotEmpty() }
            compose.waitUntil(5_000) { compose.onAllNodesWithText("すべてのCookieを削除しました").fetchSemanticsNodes().isNotEmpty() }
            assertTrue(webView.held.isEmpty(), case)
            assertEquals(emptyList(), runBlocking { repository.listCookies() }, case)
            button().assertCountEquals(1)
        }
    }

    @Test fun aListThatCannotBeReadIsToldAndStillOffersTheClear() {
        val unreadable = object : FileSystem by InMemoryFileSystem() {
            override suspend fun exists(path: String): Boolean = throw java.io.IOException("test: the disk does not answer")
        }
        val webView = HeldWebViewCookies(setOf("search-site-own"))
        show(CookieRepository(PersistentCookieStorage(unreadable), webView), CookieClearAll.Always)
        compose.onAllNodesWithText("Cookie の一覧を読み込めませんでした").assertCountEquals(1)
        compose.onAllNodesWithText("Cookie はありません").assertCountEquals(0)
        button().assertCountEquals(1)
    }

    /** The frozen modes keep the look they had (shown only while listed) until their owner decides. */
    @Test fun whileListedShowsTheClearOnlyWithCookiesListed() {
        val webView = HeldWebViewCookies(setOf("search-site-own"))
        val repository = CookieRepository(PersistentCookieStorage(InMemoryFileSystem()), webView)
        show(repository, CookieClearAll.WhileListed)
        button().assertCountEquals(0)
    }
}
