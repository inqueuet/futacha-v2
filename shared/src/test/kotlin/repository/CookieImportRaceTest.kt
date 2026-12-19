package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.network.PersistentCookieStorage
import com.valoser.futacha.shared.network.cookie.Cookie
import com.valoser.futacha.shared.network.url.Url
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A WebView's value never brings back a cookie deleted or cleared, and never overwrites a newer one: each change of the
 * jar is put before the import, between its decision and its commit (inside an outer transaction), and after it, and
 * the jar is checked as it is and as it reads back after a reopen.
 */
class CookieImportRaceTest {
    private val url = "https://lens.example.com/"
    private val path = "private/cookies/import-race.json"

    private enum class Change { NONE, CLEAR_ALL, REMOVE, SERVER_SETS_AGAIN, SERVER_MAKES_IT_HTTP_ONLY }
    private enum class When { BEFORE, BETWEEN_DECISION_AND_COMMIT, AFTER }

    private suspend fun PersistentCookieStorage.change(change: Change) = when (change) {
        Change.NONE -> Unit
        Change.CLEAR_ALL -> clearAll()
        Change.REMOVE -> removeCookie("lens.example.com", "/", "a")
        Change.SERVER_SETS_AGAIN -> addCookie(Url(url), Cookie(name = "a", value = "server", path = "/", secure = true))
        Change.SERVER_MAKES_IT_HTTP_ONLY ->
            addCookie(Url(url), Cookie(name = "a", value = "old", path = "/", secure = true, httpOnly = true))
    }

    /** What the jar holds for "a" after [change] at [time], as (value, httpOnly), or null when it holds none. */
    private fun expected(change: Change, time: When): Pair<String, Boolean>? = when (change) {
        Change.NONE -> "new" to false
        Change.CLEAR_ALL, Change.REMOVE -> null
        // Before the import the server's cookie is what the WebView's value updates; later it wins.
        Change.SERVER_SETS_AGAIN -> if (time == When.BEFORE) "new" to false else "server" to false
        Change.SERVER_MAKES_IT_HTTP_ONLY -> if (time == When.BEFORE) "new" to true else "old" to true
    }

    private fun PersistentCookieStorage.held() = runBlocking {
        listCookies().filter { it.name == "a" }.map { it.value to it.httpOnly }.singleOrNull()
    }

    @Test fun noChangeOfTheJarIsUndoneByAnImportInAnyOrder() {
        var cases = 0
        Change.entries.forEach { change ->
            When.entries.forEach { time ->
                val files = InMemoryFileSystem()
                val storage = PersistentCookieStorage(files, path)
                runBlocking {
                    storage.addCookie(Url(url), Cookie(name = "a", value = "old", path = "/", secure = true))
                    val repository = CookieRepository(storage, com.valoser.futacha.shared.repository.NoWebViewCookies)
                    val outside = this
                    when (time) {
                        When.BEFORE -> {
                            storage.change(change)
                            repository.importWebViewCookies(url, "a=new")
                        }
                        When.BETWEEN_DECISION_AND_COMMIT -> storage.commitEvenOnFailure {
                            repository.importWebViewCookies(url, "a=new")
                            outside.async { storage.change(change) }.await()
                        }
                        When.AFTER -> {
                            repository.importWebViewCookies(url, "a=new")
                            storage.change(change)
                        }
                    }
                }
                val want = expected(change, time)
                assertEquals(want, storage.held(), "$change $time")
                assertEquals(want, PersistentCookieStorage(files, path).held(), "$change $time, after a reopen")
                cases++
            }
        }
        assertEquals(Change.entries.size * When.entries.size, cases)
    }

    @Test fun aClearDuringTheImportLeavesNothingInMemoryOrOnDisk() = runBlocking {
        val files = InMemoryFileSystem()
        val storage = PersistentCookieStorage(files, path)
        storage.addCookie(Url(url), Cookie(name = "a", value = "old", path = "/", secure = true))
        val outside = this
        storage.commitEvenOnFailure {
            CookieRepository(storage, com.valoser.futacha.shared.repository.NoWebViewCookies).importWebViewCookies(url, "a=new")
            outside.async { storage.clearAll() }.await()
            assertEquals(0, storage.listCookies().size)
        }
        assertEquals(0, storage.listCookies().size)
        assertTrue(PersistentCookieStorage(files, path).listCookies().isEmpty())
    }

    /** A clear after an import and a server's Set-Cookie in the same transaction removes both: neither comes back at its commit. */
    @Test fun aClearAfterAnImportAndAServersCookieRemovesBoth() = runBlocking {
        val files = InMemoryFileSystem()
        val storage = PersistentCookieStorage(files, path)
        storage.addCookie(Url(url), Cookie(name = "a", value = "old", path = "/", secure = true))
        val outside = this
        storage.commitEvenOnFailure {
            CookieRepository(storage, com.valoser.futacha.shared.repository.NoWebViewCookies).importWebViewCookies(url, "a=new")
            storage.save(url, listOf("a=server; Path=/; Secure"), null)
            outside.async { storage.clearAll() }.await()
        }
        assertEquals(null, storage.held())
        assertEquals(null, PersistentCookieStorage(files, path).held())
    }

    /**
     * The jar changes only cookies it handed to the decision in that same step: an equal copy read earlier, or a cookie
     * that does not match the page, changes nothing, so a stale read cannot write.
     */
    @Test fun onlyWhatTheJarHandedOutInThatStepChanges() = runBlocking {
        val storage = PersistentCookieStorage(InMemoryFileSystem(), path)
        storage.addCookie(Url(url), Cookie(name = "a", value = "old", path = "/", secure = true))
        storage.addCookie(Url("https://lens.example.com/other"), Cookie(name = "b", value = "old", path = "/other", secure = true))
        val readEarlier = storage.listCookies().map { it.copy() }
        val changed = storage.updateHeldValues(Url(url)) { _ -> readEarlier.associateWith { "x" } }
        assertEquals(0, changed)
        assertEquals(listOf("old", "old"), storage.listCookies().map { it.value })
        assertEquals(1, storage.updateHeldValues(Url(url)) { held -> held.associateWith { "x" } })
        assertEquals(mapOf("a" to "x", "b" to "old"), storage.listCookies().associate { it.name to it.value })
    }
}
