package com.valoser.futacha.shared.repo.aimoge

import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.FakeRequest
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/**
 * Reads of one thread that end in the other order than they began: the copy held is the one of the read begun last.
 * An older full read that ended after a newer automatic read put back the older last number, and the next automatic
 * read asked from it (and missed the post ids in between).
 */
class AimogeReadOrderTest {
    private val board = "https://nijiurachan.net/b/ai2/"
    private val thread = "01a1ab6e-57e8-755b-a01c-66792ff13aef"
    private var now = Instant.parse("2026-11-11T00:00:00Z").toEpochMilliseconds()
    private val requests: MutableList<FakeRequest> = Collections.synchronizedList(mutableListOf())

    @Volatile private var holdNextFull = false
    private val fullArrived = CompletableDeferred<Unit>()
    private val releaseFull = CompletableDeferred<Unit>()

    private fun newPost(seq: Long) = """{"id":"01a1ab6e-0000-7000-8000-${seq.toString().padStart(12, '0')}","seq":$seq,""" +
        """"postSequenceNo":${200000000 + seq},"status":"public","body":"new","createdAt":"2026-11-10T10:00:00.000Z",""" +
        """"sodaneCount":0,"sage":false}"""

    private fun repo(): AimogeBoardRepository {
        val engine = FakeHttp(HttpStack.OkHttp) { request ->
            requests += request
            val path = request.encodedPath
            when {
                path.startsWith("/threads/") -> respond(
                    if (request.queryParameter("after") == "11") """{"archivedAt":null,"newPosts":[${newPost(12)}],"postStates":[]}"""
                    else """{"archivedAt":null,"newPosts":[],"postStates":[]}""",
                    200,
                )
                path.startsWith("/thread/") -> {
                    if (holdNextFull) {
                        holdNextFull = false
                        fullArrived.complete(Unit)
                        releaseFull.await()
                    }
                    respond(AimogeFixtures.THREAD, 200)
                }
                else -> respond("{}", 404)
            }
        }
        return AimogeBoardRepository(engine.http, nowMillis = { now })
    }

    /** A clear of another board keeps this board's copies (a refresh of one board dropped all of them). */
    @Test fun aClearOfAnotherBoardKeepsThisBoardsCopy() = runBlocking<Unit> {
        val r = repo()
        val _ = r.getThread(board, thread)
        fun fullReads() = requests.count { it.encodedPath.startsWith("/thread/") }
        assertEquals(1, fullReads())
        r.clearOpImageCache("https://nijiurachan.net/b/other/", null)
        now += 16_000
        val _ = withAimogeAutomaticFetch { r.getThread(board, thread) }
        assertEquals(1, fullReads(), "the copy stayed: the next read is a delta")
        r.clearOpImageCache(board, null)
        now += 16_000
        val _ = withAimogeAutomaticFetch { r.getThread(board, thread) }
        assertEquals(2, fullReads(), "its own board's clear drops it")
    }

    @Test fun anOlderFullReadThatEndsLastKeepsTheNewerCopy() = runBlocking {
        val r = repo()
        val first = r.getThread(board, thread) // the copy, up to number 11
        holdNextFull = true
        val older = async(Dispatchers.Default) { r.getThread(board, thread) } // a full read, held at the server
        withTimeout(10_000) { fullArrived.await() }

        now += 16_000
        val newer = withAimogeAutomaticFetch { r.getThread(board, thread) } // begun later: brings number 12
        assertEquals(first.posts.size + 1, newer.posts.size)
        releaseFull.complete(Unit)
        val olderAnswer = withTimeout(10_000) { older.await() }

        assertEquals(newer.posts.size, olderAnswer.posts.size, "the older read answers with the copy kept")
        assertEquals(12, deltaAfterNow(r), "the next automatic read asks from the newer copy")
    }

    /** What the next automatic read asks from: the last number of the copy held. */
    private suspend fun deltaAfterNow(r: AimogeBoardRepository): Int {
        now += 16_000
        withAimogeAutomaticFetch { r.getThread(board, thread) }
        return requests.last { it.encodedPath.startsWith("/threads/") }.queryParameter("after")!!.toInt()
    }
}
