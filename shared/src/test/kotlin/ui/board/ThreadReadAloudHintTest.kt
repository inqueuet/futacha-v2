package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.ui.board.thread.ReadAloudSegment
import com.valoser.futacha.shared.ui.board.thread.ThreadReadAloudRunnerCallbacks
import com.valoser.futacha.shared.ui.board.thread.runThreadReadAloudSession
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield

/** The voice is told the next text ahead only once that post may be spoken itself. */
class ThreadReadAloudHintTest {
    private val segments = listOf(ReadAloudSegment(0, "1", "いち"), ReadAloudSegment(1, "2", "に"), ReadAloudSegment(2, "3", "さん"))

    private suspend fun run(now: suspend (ReadAloudSegment) -> ReadAloudSegment?, speak: suspend (String) -> Unit = {}): List<String> {
        val told = mutableListOf<String>()
        val result = runThreadReadAloudSession(0, segments, { true }, { false }, ThreadReadAloudRunnerCallbacks(
            speakSegment = { told += "speak ${it.body}"; speak(it.body) }, hintNextSegments = { told += "next ${it.map { next -> next.body }}" }), segmentNow = now)
        assertTrue(result.completedNormally)
        return told
    }

    @Test fun aPostThatMayBeSpokenIsToldBeforeTheOneBeforeItIsSpoken() = runBlocking {
        assertEquals(listOf("next [に]", "next [に, さん]", "speak いち", "next [さん]", "speak に", "next []", "speak さん"), run({ segment -> segment }))
    }

    @Test fun aPostHiddenMeanwhileIsNeverTold() = runBlocking {
        val told = run({ segment -> segment.takeIf { it.postId != "2" } })
        assertEquals(emptyList(), told.filter { "に" in it })
        assertEquals(listOf("speak いち", "speak さん"), told.filter { it.startsWith("speak") })
    }

    /** Its picture is still being judged: nothing is told until then, and the post before it is spoken without waiting. */
    @Test fun aPostNotDecidedYetIsToldOnlyOnceItIs() = runBlocking {
        val judged = CompletableDeferred<Unit>()
        val told = mutableListOf<String>()
        val all = run({ segment -> if (segment.postId == "2") judged.await(); segment }) { body ->
            if (body == "いち") { told += "spoken before the answer"; judged.complete(Unit); repeat(5) { yield() } }
        }
        assertEquals(listOf("spoken before the answer"), told)
        assertEquals(listOf("next []", "speak いち", "next [に]", "next [に, さん]", "next [さん]", "speak に", "next []", "speak さん"), all)
    }
}
