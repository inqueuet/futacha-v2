package com.valoser.futacha.shared.repository

import com.valoser.futacha.shared.network.PersistentCookieStorage
import com.valoser.futacha.shared.network.cookie.Cookie
import com.valoser.futacha.shared.network.url.Url
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A reset (clear all, delete one cookie) is final for everything known when it happens: a transaction begun before it
 * cannot bring a cookie back at its commit, whatever it staged, however it ends, and whether the reset came from
 * outside it or inside it. A server's cookie that comes after the reset is kept, as outside a transaction. The jar is
 * checked as it is and as it reads back from its file.
 */
class CookieResetSweepTest {
    private val url = "https://lens.example.com/"
    private val path = "private/cookies/reset-sweep.json"

    private enum class Reset { CLEAR_ALL, REMOVE_A, REMOVE_B }
    private enum class Stage { SERVER_SETS, SERVER_DELETES, HELD_UPDATE }
    private enum class Order { STAGE_THEN_RESET, RESET_THEN_STAGE }
    private enum class From { OUTSIDE, INSIDE }
    private enum class Ending(val evenOnFailure: Boolean, val commits: Boolean) {
        SUCCESS_ON_SUCCESS(false, true), FAILURE_ON_SUCCESS(false, false), CANCEL_ON_SUCCESS(false, false),
        SUCCESS_EVEN_ON_FAILURE(true, true), FAILURE_EVEN_ON_FAILURE(true, true), CANCEL_EVEN_ON_FAILURE(true, true),
    }

    private suspend fun PersistentCookieStorage.reset(reset: Reset) = when (reset) {
        Reset.CLEAR_ALL -> clearAll()
        Reset.REMOVE_A -> removeCookie("lens.example.com", "/", "a")
        Reset.REMOVE_B -> removeCookie("lens.example.com", "/", "b")
    }

    private suspend fun PersistentCookieStorage.stage(stage: Stage) {
        when (stage) {
            Stage.SERVER_SETS -> save(url, listOf("a=server; Path=/; Secure"), null)
            Stage.SERVER_DELETES -> save(url, listOf("a=; Path=/; Secure; Max-Age=0"), null)
            Stage.HELD_UPDATE -> updateHeldValues(Url(url)) { held -> held.filter { it.name == "a" }.associateWith { "held" } }
        }
    }

    /** What "a" holds after [stage] when it held [start]. */
    private fun staged(stage: Stage, start: String?): String? = when (stage) {
        Stage.SERVER_SETS -> "server"
        Stage.SERVER_DELETES -> null
        Stage.HELD_UPDATE -> start?.let { "held" }
    }

    private fun expectedA(reset: Reset, stage: Stage, order: Order, ending: Ending): String? {
        if (reset == Reset.REMOVE_B) return if (ending.commits) staged(stage, "old") else "old"
        // "a" is gone at the reset; only what is staged after it, and committed, comes back.
        return if (order == Order.RESET_THEN_STAGE && ending.commits) staged(stage, null) else null
    }

    private suspend fun PersistentCookieStorage.values(): Map<String, String> = listCookies().associate { it.name to it.value }

    @Test fun aResetIsFinalForEveryTransactionBegunBeforeIt() = runBlocking {
        val problems = mutableListOf<String>()
        var cases = 0
        for (reset in Reset.entries) for (stage in Stage.entries) for (order in Order.entries)
            for (from in From.entries) for (ending in Ending.entries) {
                cases++
                val case = "$reset $stage $order from $from, $ending"
                val files = InMemoryFileSystem()
                val storage = PersistentCookieStorage(files, path)
                storage.addCookie(Url(url), Cookie(name = "a", value = "old", path = "/", secure = true))
                storage.addCookie(Url(url), Cookie(name = "b", value = "old", path = "/", secure = true))
                runTransaction(this, storage, reset, stage, order, from, ending)
                val expected = buildMap {
                    expectedA(reset, stage, order, ending)?.let { put("a", it) }
                    if (reset == Reset.REMOVE_A) put("b", "old")
                }
                val live = storage.values()
                val reopened = PersistentCookieStorage(files, path).values()
                if (live != expected) problems += "$case: jar $live, expected $expected"
                if (reopened != expected) problems += "$case: file $reopened, expected $expected"
            }
        assertEquals(Reset.entries.size * Stage.entries.size * Order.entries.size * From.entries.size * Ending.entries.size, cases)
        assertEquals(emptyList<String>(), problems)
    }

    private suspend fun runTransaction(
        outside: CoroutineScope, storage: PersistentCookieStorage, reset: Reset, stage: Stage, order: Order, from: From, ending: Ending,
    ) {
        val doReset: suspend () -> Unit = when (from) {
            From.OUTSIDE -> { { outside.async { storage.reset(reset) }.await() } }
            From.INSIDE -> { { storage.reset(reset) } }
        }
        val block: suspend () -> Unit = {
            if (order == Order.STAGE_THEN_RESET) { storage.stage(stage); doReset() } else { doReset(); storage.stage(stage) }
            when (ending) {
                Ending.FAILURE_ON_SUCCESS, Ending.FAILURE_EVEN_ON_FAILURE -> throw IllegalStateException("request failed")
                Ending.CANCEL_ON_SUCCESS, Ending.CANCEL_EVEN_ON_FAILURE -> throw CancellationException("cancelled")
                else -> Unit
            }
        }
        try {
            if (ending.evenOnFailure) storage.commitEvenOnFailure { block() } else storage.commitOnSuccess { block() }
        } catch (_: IllegalStateException) {
            // The ending under test.
        } catch (_: CancellationException) {
            // The ending under test.
        }
    }

    /** A server's cookie after a reset is kept, as it is outside a transaction. */
    @Test fun aServersCookieAfterAResetIsKept() = runBlocking {
        val storage = PersistentCookieStorage(InMemoryFileSystem(), path)
        storage.addCookie(Url(url), Cookie(name = "a", value = "old", path = "/", secure = true))
        storage.clearAll()
        storage.save(url, listOf("a=server; Path=/; Secure"), null)
        assertEquals(mapOf("a" to "server"), storage.values())
    }

    /**
     * Every public operation of the jar is listed: a reset must reach every open transaction, so a new way to remove
     * cookies has to be put in [Reset] above (and through the sweep) before it is listed here.
     */
    @Test fun everyOperationOfTheJarIsListed() {
        val resets = setOf("removeCookie", "clearAll")
        val others = setOf(
            "addCookie", "addImportedCookie", "save", "get", "cookiesFor", "snapshotFor", "updateHeldValues",
            "hasValidCookieFor", "close", "flushPendingChanges", "listCookies", "requestCookies", "commitOnSuccess", "commitEvenOnFailure",
            // The tests' hook between a read and the lock (internal; seen here by its JVM names).
            "getAfterReadForTest\$shared", "setAfterReadForTest\$shared",
        )
        val public = PersistentCookieStorage::class.java.declaredMethods
            .filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic && !it.isBridge }
            .map { it.name.substringBefore('-') }
            .toSortedSet()
        assertEquals((resets + others).toSortedSet().intersect(public), public, "an operation not classified as a reset or not")
        assertEquals(Reset.entries.size, 3, "the resets the sweep tries: clear all, delete this, delete another")
    }
}
