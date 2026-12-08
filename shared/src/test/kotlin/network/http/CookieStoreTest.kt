package com.valoser.futacha.shared.network.http

import com.valoser.futacha.shared.network.PersistentCookieStorage
import com.valoser.futacha.shared.network.StoredCookie
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `CookieStore` on `PersistentCookieStorage` (Phase 10 design 10-3). */
class CookieStoreTest {
    private val url = "https://may.2chan.net/b/res/123.htm"

    private fun StoredCookie.comparable() = copy(createdAtMillis = 0L, expiresAtMillis = expiresAtMillis?.minus(createdAtMillis))


    @Test fun cookiesForAndSnapshotForApplyDomainPathAndSecure() = runBlocking {
        val store = PersistentCookieStorage(InMemoryFileSystem())
        store.save("https://dec.2chan.net/b/", listOf("s=1; Domain=.2chan.net; Path=/b; Secure", "p=2; Path=/img"), null)
        assertEquals(listOf("s"), store.cookiesFor("https://may.2chan.net/b/res/1.htm").map { it.name })
        assertEquals(emptyList(), store.cookiesFor("http://may.2chan.net/b/res/1.htm").map { it.name })
        assertEquals(listOf("p"), store.cookiesFor("https://dec.2chan.net/img/x").map { it.name })
        assertEquals(listOf("s"), store.snapshotFor("https://may.2chan.net/b/res/1.htm").map { it.name })
        assertEquals(emptyList(), store.snapshotFor("http://may.2chan.net/b/").map { it.name })
    }

    @Test fun snapshotForIsEmptyBeforeTheFirstLoad() = runBlocking {
        val files = InMemoryFileSystem()
        PersistentCookieStorage(files).save(url, listOf("a=1; Max-Age=3600"), null)
        val reopened = PersistentCookieStorage(files)
        assertTrue(reopened.snapshotFor(url).isEmpty())
        reopened.cookiesFor(url)
        assertEquals(listOf("a"), reopened.snapshotFor(url).map { it.name })
    }

    @Test fun aCookieSavedInAFailedTransactionIsDropped() = runBlocking {
        val store = PersistentCookieStorage(InMemoryFileSystem())
        runCatching {
            store.commitOnSuccess {
                store.save(url, listOf("t=1"), transaction = null)
                // Inside the transaction the staged cookie is visible, but not to the synchronous committed view.
                assertEquals(listOf("t"), store.cookiesFor(url).map { it.name })
                assertTrue(store.snapshotFor(url).isEmpty())
                error("request failed")
            }
        }
        assertTrue(store.cookiesFor(url).isEmpty())
    }

    @Test fun aCookieSavedInASuccessfulTransactionIsKept() = runBlocking {
        val store = PersistentCookieStorage(InMemoryFileSystem())
        store.commitOnSuccess { store.save(url, listOf("t=1"), transaction = null) }
        assertEquals(listOf("t"), store.cookiesFor(url).map { it.name })
        assertEquals(listOf("t"), store.snapshotFor(url).map { it.name })
    }

    @Test fun anUnparsableHeaderIsIgnored() = runBlocking {
        val store = PersistentCookieStorage(InMemoryFileSystem())
        store.save(url, listOf("", "ok=1"), null)
        assertEquals(listOf("ok"), store.cookiesFor(url).map { it.name })
    }
}
