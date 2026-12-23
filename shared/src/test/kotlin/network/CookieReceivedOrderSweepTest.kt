package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.repository.InMemoryFileSystem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The cookie a server sent last is the one the jar keeps, whichever request commits last: two requests in their own
 * transactions and one outside any receive the same cookie (a new value or a deletion), in every order of receiving
 * and committing, over a jar that held it or not. A long request's older Set-Cookie, committed after a short request
 * that received a newer one, used to replace it.
 */
class CookieReceivedOrderSweepTest {
    private val url = "https://may.2chan.net/b/futaba.php"

    private sealed interface Step {
        data class Receive(val actor: Int) : Step
        data class Commit(val actor: Int) : Step
    }

    /** Actor 0 and 1 are transactions (receive, then commit); actor 2 receives outside any transaction. */
    private fun orders(): List<List<Step>> {
        val steps = listOf(Step.Receive(0), Step.Commit(0), Step.Receive(1), Step.Commit(1), Step.Receive(2))
        fun permutations(rest: List<Step>): List<List<Step>> =
            if (rest.isEmpty()) listOf(emptyList()) else rest.flatMap { first -> permutations(rest - first).map { listOf(first) + it } }
        return permutations(steps).filter { order ->
            (0..1).all { actor -> order.indexOf(Step.Receive(actor)) < order.indexOf(Step.Commit(actor)) }
        }
    }

    @Test fun theCookieReceivedLastIsKeptWhicheverCommitsLast() = runBlocking {
        var cases = 0
        for (order in orders()) for (deletes in 0 until 8) for (heldBefore in listOf(false, true)) {
            val storage = PersistentCookieStorage(InMemoryFileSystem(), "cookies.json")
            if (heldBefore) storage.save(url, listOf("x=before; Path=/"), null)
            val header = { actor: Int -> if (deletes and (1 shl actor) != 0) "x=; Max-Age=0; Path=/" else "x=v$actor; Path=/" }
            val started = List(2) { CompletableDeferred<Unit>() }
            val receive = List(2) { CompletableDeferred<Unit>() }
            val received = List(2) { CompletableDeferred<Unit>() }
            val commit = List(2) { CompletableDeferred<Unit>() }
            val jobs: List<Job> = List(2) { actor ->
                launch {
                    storage.commitOnSuccess {
                        started[actor].complete(Unit)
                        receive[actor].await()
                        storage.save(url, listOf(header(actor)), currentCookieTransaction())
                        received[actor].complete(Unit)
                        commit[actor].await()
                    }
                }
            }
            withTimeout(5_000) {
                started.forEach { it.await() }
                for (step in order) when (step) {
                    is Step.Receive -> if (step.actor == 2) storage.save(url, listOf(header(2)), null) else {
                        receive[step.actor].complete(Unit)
                        received[step.actor].await()
                    }
                    is Step.Commit -> {
                        commit[step.actor].complete(Unit)
                        jobs[step.actor].join()
                    }
                }
            }
            val last = (order.last { it is Step.Receive } as Step.Receive).actor
            val expected = if (deletes and (1 shl last) != 0) null else "v$last"
            val kept = storage.listCookies().singleOrNull { it.name == "x" }?.value
            assertEquals(expected, kept, "order $order, deletes ${deletes.toString(2)}, held before $heldBefore")
            cases++
        }
        assertTrue(cases > 0)
    }
}
