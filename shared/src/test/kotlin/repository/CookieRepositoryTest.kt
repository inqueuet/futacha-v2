package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.network.PersistentCookieStorage
import com.valoser.futacha.shared.network.cookie.Cookie
import com.valoser.futacha.shared.network.url.Url
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CookieRepositoryTest {
    private val site = Url("https://dec.2chan.net/b/")

    private suspend fun jarWithOne(): PersistentCookieStorage = PersistentCookieStorage(InMemoryFileSystem(), STORAGE_PATH).also {
        it.addCookie(site, Cookie(name = "cxyl", value = "abc", domain = "dec.2chan.net", path = "/"))
    }

    /** "すべて削除" clears the WebView's store too (it sent the cookies on to the image search), before the jar. */
    @Test fun clearAllClearsTheWebViewsStoreFirstThenTheJar() = runBlocking {
        val storage = jarWithOne()
        val jarAtTheWebViewsTurn = mutableListOf<Int>()
        val webView = RecordingWebViewCookies { jarAtTheWebViewsTurn += runBlocking { storage.listCookies().size } }
        CookieRepository(storage, webView).clearAll()
        assertEquals(listOf("removeAll"), webView.calls)
        assertEquals(listOf(1), jarAtTheWebViewsTurn, "the WebView's store goes first, while the jar still lists the cookie")
        assertTrue(storage.listCookies().isEmpty())
    }

    /** Deleting one cookie deletes it in the WebView's store too, before the jar. */
    @Test fun deleteRemovesTheWebViewsCopyFirstThenTheJars() = runBlocking {
        val storage = jarWithOne()
        val webView = RecordingWebViewCookies()
        CookieRepository(storage, webView).deleteCookie("dec.2chan.net", "/", "cxyl")
        assertEquals(listOf("remove dec.2chan.net / cxyl"), webView.calls)
        assertTrue(storage.listCookies().isEmpty())
    }

    /** A WebView store that cannot remove leaves the jar as it was and says so: the person can try again. */
    @Test fun aWebViewThatCannotRemoveLeavesTheJarAndFails() = runBlocking {
        val storage = jarWithOne()
        val repository = CookieRepository(storage, RecordingWebViewCookies(failing = true))
        assertFailsWith<IllegalStateException> { repository.clearAll() }
        assertFailsWith<IllegalStateException> { repository.deleteCookie("dec.2chan.net", "/", "cxyl") }
        assertEquals(1, storage.listCookies().size, "the jar went although the WebView kept its cookies")
    }

    @Test
    fun hasValidCookieFor_returnsFalseForInvalidUrlAndMatchesPreferredNames() = runBlocking {
        val storage = PersistentCookieStorage(InMemoryFileSystem(), STORAGE_PATH)
        val repository = CookieRepository(storage, com.valoser.futacha.shared.repository.RecordingWebViewCookies())

        storage.addCookie(
            Url("https://dec.2chan.net/b/"),
            Cookie(name = "cxyl", value = "abc", domain = "dec.2chan.net", path = "/")
        )

        assertFalse(repository.hasValidCookieFor("not a url"))
        assertTrue(repository.hasValidCookieFor("https://dec.2chan.net/b/res/123.htm"))
        assertTrue(
            repository.hasValidCookieFor(
                "https://dec.2chan.net/b/res/123.htm",
                preferredNames = setOf("cxyl")
            )
        )
        assertFalse(
            repository.hasValidCookieFor(
                "https://dec.2chan.net/b/res/123.htm",
                preferredNames = setOf("sid")
            )
        )
    }

    @Test
    fun deleteCookie_and_clearAll_delegateToStorage() = runBlocking {
        val storage = PersistentCookieStorage(InMemoryFileSystem(), STORAGE_PATH)
        val repository = CookieRepository(storage, com.valoser.futacha.shared.repository.RecordingWebViewCookies())

        storage.addCookie(
            Url("https://dec.2chan.net/b/"),
            Cookie(name = "a", value = "1", domain = "dec.2chan.net", path = "/")
        )
        storage.addCookie(
            Url("https://dec.2chan.net/b/"),
            Cookie(name = "b", value = "2", domain = "dec.2chan.net", path = "/")
        )

        repository.deleteCookie("dec.2chan.net", "/", "a")
        assertEquals(listOf("b"), repository.listCookies().map { it.name })

        repository.clearAll()
        assertTrue(repository.listCookies().isEmpty())
    }

    @Test
    fun commitOnSuccess_rollsBackViaRepository() = runBlocking {
        val storage = PersistentCookieStorage(InMemoryFileSystem(), STORAGE_PATH)
        val repository = CookieRepository(storage, com.valoser.futacha.shared.repository.RecordingWebViewCookies())

        storage.addCookie(
            Url("https://dec.2chan.net/b/"),
            Cookie(name = "initial", value = "1", domain = "dec.2chan.net", path = "/")
        )

        assertFailsWith<IllegalStateException> {
            repository.commitOnSuccess {
                storage.addCookie(
                    Url("https://dec.2chan.net/b/"),
                    Cookie(name = "temp", value = "2", domain = "dec.2chan.net", path = "/")
                )
                error("boom")
            }
        }

        assertEquals(listOf("initial"), repository.listCookies().map { it.name })
    }

    @Test
    fun commitEvenOnFailure_persistsViaRepository() = runBlocking {
        val storage = PersistentCookieStorage(InMemoryFileSystem(), STORAGE_PATH)
        val repository = CookieRepository(storage, com.valoser.futacha.shared.repository.RecordingWebViewCookies())

        assertFailsWith<IllegalStateException> {
            repository.commitEvenOnFailure {
                storage.addCookie(
                    Url("https://dec.2chan.net/b/"),
                    Cookie(name = "posttime", value = "1", domain = "dec.2chan.net", path = "/")
                )
                error("post failed")
            }
        }

        assertEquals(listOf("posttime"), repository.listCookies().map { it.name })
    }

    @Test
    fun webViewCookieBridgeExportsMatchingCookiesAndImportsBoundedHeader() = runBlocking {
        val storage = PersistentCookieStorage(InMemoryFileSystem(), STORAGE_PATH)
        val repository = CookieRepository(storage, com.valoser.futacha.shared.repository.RecordingWebViewCookies())
        storage.addCookie(
            Url("https://lens.google.com/uploadbyurl"),
            Cookie(name = "session", value = "before", path = "/", secure = true)
        )
        storage.addCookie(
            Url("https://example.com/"),
            Cookie(name = "other", value = "ignored", path = "/", secure = true)
        )

        assertEquals(
            listOf("session"),
            repository.getCookiesFor("https://lens.google.com/search").map { it.name }
        )
        // Only the cookie the jar holds takes the new value; one it does not hold has no scope to be stored with.
        assertEquals(
            1,
            repository.importWebViewCookies(
                "https://lens.google.com/search",
                "session=after; token=value=with=equals; invalid"
            )
        )
        assertEquals(
            mapOf("session" to "after"),
            repository.getCookiesFor("https://lens.google.com/").associate { it.name to it.value }
        )
        assertEquals(0, repository.importWebViewCookies("javascript:alert(1)", "x=1"))
        assertTrue(parseWebViewCookieHeader("x=" + "a".repeat(2_049)).isEmpty())
    }

    companion object {
        private const val STORAGE_PATH = "private/cookies/repository-test-cookies.json"
    }
}
