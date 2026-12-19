package com.valoser.futacha.shared.ui.toshiaki

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import java.io.IOException
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The parts of the posting form: one gate for every command, rounds that drop an answer asked for before the form was
 * started over, and attachment files that go only once no saved draft and no save under way names them.
 */
class ToshiakiPostFormTest {
    @Test fun aCommandRunsOnlyWhileTheFormIsIdleAndEnabledSaysTheSame() {
        var busy = false
        val ran = mutableListOf<String>()
        val commands = ToshiakiPostCommands({ busy }, mapOf("reset" to { ran += "reset" }, "discard" to { ran += "discard" }))
        assertTrue(commands.enabled("reset"))
        busy = true
        assertFalse(commands.enabled("reset"))
        assertFalse(commands.idle)
        commands.run("reset")
        commands.run("discard")
        assertEquals(emptyList(), ran)
        busy = false
        commands.run("discard")
        commands.run("missing")
        assertFalse(commands.enabled("missing"))
        assertEquals(listOf("discard"), ran)
    }

    @Test fun anAnswerAskedBeforeTheFormStartedOverIsDropped() = runBlocking {
        val rounds = ToshiakiPostRounds()
        val used = mutableListOf<String>()
        for (startsOver in listOf(false, true)) {
            val answer = CompletableDeferred<String>()
            val asked = async(start = CoroutineStart.UNDISPATCHED) { rounds.answerFor({ answer.await() }) { used += it } }
            if (startsOver) rounds.startOver()
            answer.complete("host-$startsOver")
            asked.await()
        }
        assertEquals(listOf("host-false"), used)
        // Asked after the start over: used again.
        rounds.answerFor({ "after" }) { used += it }
        assertEquals(listOf("host-false", "after"), used)
    }

    private class Files {
        val removed = mutableListOf<String>()
        val part = ToshiakiRetiredAttachments { removed += it }
    }

    @Test fun aReplacedFileGoesOnlyAfterADraftWithoutItWasSaved() = runBlocking {
        val files = Files()
        files.part.retire("old")
        assertEquals(emptyList(), files.removed)
        files.part.saveDraft("new", { "new" }) { true }
        assertEquals(listOf("old"), files.removed)
    }

    @Test fun aFailedOrSkippedSaveRemovesNothing() = runBlocking {
        val files = Files()
        files.part.retire("old")
        assertFailsWith<IOException> { files.part.saveDraft("new", { "new" }) { throw IOException("disk full") } }
        files.part.saveDraft("new", { "new" }) { false }
        assertEquals(emptyList(), files.removed)
        files.part.saveDraft("new", { "new" }) { true }
        assertEquals(listOf("old"), files.removed)
    }

    @Test fun aFileNamedAgainOrByTheFormStays() = runBlocking {
        val files = Files()
        files.part.retire("first")
        files.part.named("first")
        files.part.retire("second")
        files.part.saveDraft(null, { "second" }) { true }
        assertEquals(emptyList(), files.removed)
        files.part.draftDeleted { null }
        assertEquals(listOf("second"), files.removed)
    }

    @Test fun aSaveUnderWayThatNamesAFileKeepsIt() = runBlocking {
        val files = Files()
        val firstSaved = CompletableDeferred<Unit>()
        val first = async(start = CoroutineStart.UNDISPATCHED) { files.part.saveDraft("old", { "new" }) { firstSaved.await(); true } }
        files.part.retire("old")
        files.part.saveDraft("new", { "new" }) { true }
        assertEquals(emptyList(), files.removed)
        firstSaved.complete(Unit)
        first.await()
        assertEquals(emptyList(), files.removed)
        files.part.saveDraft("new", { "new" }) { true }
        assertEquals(listOf("old"), files.removed)
    }

    /**
     * Seeded random orders of: choosing a new attachment (the old one retired), choosing an old one again, saves that
     * start and end in any order and succeed, fail or save nothing, and deleting the draft. After every step, no removed
     * file is the form's attachment or the one the stored draft names.
     */
    @Test fun noOrderRemovesTheFileOfTheStoredDraftOrTheForm() {
        var steps = 0
        repeat(400) { seed ->
            val random = Random(seed)
            runBlocking {
                val files = Files()
                var current: String? = null
                var stored: String? = null
                var next = 0
                val open = mutableListOf<Pair<CompletableDeferred<Boolean>, kotlinx.coroutines.Deferred<Unit>>>()
                val made = mutableListOf<String>()
                repeat(30) {
                    steps++
                    when (random.nextInt(6)) {
                        0 -> {
                            val chosen = "file-${next++}"
                            made += chosen
                            files.part.named(chosen)
                            files.part.retire(current)
                            current = chosen
                        }
                        1 -> if (made.isNotEmpty()) {
                            val again = made.random(random)
                            if (again !in files.removed) {
                                files.part.named(again)
                                files.part.retire(current?.takeIf { it != again })
                                current = again
                            }
                        }
                        2 -> {
                            val named = current
                            val answer = CompletableDeferred<Boolean>()
                            val save = async(start = CoroutineStart.UNDISPATCHED) {
                                runCatching {
                                    files.part.saveDraft(named, { current }) { answer.await().also { saved -> if (saved) stored = named } }
                                }
                                Unit
                            }
                            open += answer to save
                        }
                        3, 4 -> if (open.isNotEmpty()) {
                            val (answer, save) = open.removeAt(random.nextInt(open.size))
                            when (random.nextInt(3)) {
                                0 -> answer.complete(true)
                                1 -> answer.complete(false)
                                else -> answer.completeExceptionally(IOException("disk full"))
                            }
                            save.await()
                        }
                        else -> if (open.isEmpty()) {
                            stored = null
                            files.part.draftDeleted { current }
                        }
                    }
                    yield()
                    assertFalse(current != null && current in files.removed, "seed $seed: the form's file went")
                    assertFalse(stored != null && stored in files.removed, "seed $seed: the stored draft's file went")
                }
                open.forEach { (answer, save) -> answer.complete(true); save.await() }
            }
        }
        assertEquals(400 * 30, steps)
    }
}
