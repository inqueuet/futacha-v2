package com.valoser.futacha.shared.ui.picker

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The one rule every post form follows for its attachment (PostFormWork): a change is asked for when the person acts,
 * only the newest changes the form, the form is at work while any change runs (a send waits), and a confirmation is of
 * the form as it was then.
 *
 * The forms had a control per entry: a picker's read had its own newest-first queue, a paste none, a several-picture
 * pick decided where its pictures went by the form when its files came back, a removal or reset stopped nothing. So a
 * slower earlier picture replaced a newer one or brought back a removed one, a send pressed while a file was still read
 * went with the picture before, and a confirmation sent what came after it.
 */
class PostFormWorkTest {
    /** A form on screen: what it shows, and what went out to あぷ小. */
    private class Form(val work: PostFormWork) {
        var attachment: String? = "earlier"
        val uploaded = mutableListOf<String>()
        val body = StringBuilder()
    }

    /**
     * Every way the person changes the attachment, as each form runs it: [act] is the moment they act (asks the
     * request), and the change then runs to [gate] (its file read, its picture converted) before it commits.
     */
    private enum class Entrance(val value: String?, val runs: Boolean) {
        PICK("picked", runs = true),
        VIDEO("video", runs = true),
        PASTE("pasted", runs = true),
        SHARED("shared", runs = true),
        DRAWING("drawn", runs = true),
        MULTI("multi", runs = true),
        COMPRESSION("compressed", runs = true),
        REMOVE(null, runs = false),
        RESET(null, runs = false);
    }

    /** One entrance's change in flight: it commits once [gate] opens. */
    private class Change(val entrance: Entrance, val gate: CompletableDeferred<Unit>, val job: Job?)

    /**
     * [stopsOnCancel] false: the work does not stop when a newer change is asked (a blocking decode, a save kept to its
     * end): it still reaches the commit, which must then do nothing.
     */
    private fun TestScope.act(form: Form, entrance: Entrance, scope: CoroutineScope, stopsOnCancel: Boolean): Change {
        val gate = CompletableDeferred<Unit>()
        if (entrance == Entrance.RESET) {
            val _ = form.work.ask(PostFormPiece.UPLOAD)
        }
        val request = form.work.ask()
        if (!entrance.runs) {
            val _ = form.work.commitNow(request) { form.attachment = entrance.value }
            return Change(entrance, gate, null)
        }
        val job = form.work.start(scope, request) {
            if (stopsOnCancel) gate.await() else kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { gate.await() }
            if (entrance == Entrance.MULTI) {
                // The first picture is taken first; the rest go only while the pick is still the newest.
                val taken = form.work.commitNow(request) { form.attachment = entrance.value }
                if (taken) for (rest in listOf("multi-2", "multi-3")) {
                    if (!form.work.isLatest(request)) break
                    form.uploaded += rest
                }
            } else {
                val _ = form.work.commitNow(request) { form.attachment = entrance.value }
            }
        }
        return Change(entrance, gate, job)
    }

    /**
     * Every ordered pair of entrances (the first acted on, then the second), against every order their work ends in
     * (the first's gate before the second's, after it, and the first's gate before the second is even acted on). The
     * form always ends with what the person did last; a pick replaced before its gate sends nothing outside; the form
     * is at work exactly while a change runs; and a confirmation taken before the second act no longer sends.
     */
    @Test fun everyPairOfEntrancesInEveryOrderOfEndingKeepsWhatWasDoneLast() = runTest(StandardTestDispatcher()) {
        var cases = 0
        val endings = listOf("first-before-second-acts", "first-ends-first", "second-ends-first")
        for (stops in listOf(true, false)) for (first in Entrance.entries) for (second in Entrance.entries) for (ending in endings) {
            val form = Form(PostFormWork("sweep:$stops:$first:$second:$ending") { "sweep:$stops:$first:$second:$ending" })
            val scope = CoroutineScope(coroutineContext + Job())
            val one = act(form, first, scope, stops)
            advanceUntilIdle()
            assertEquals(first.runs, form.work.isWorking, "$first runs until its gate opens")
            if (ending == "first-before-second-acts") { one.gate.complete(Unit); advanceUntilIdle() }
            val confirmed = form.work.confirmation()
            val two = act(form, second, scope, stops)
            assertFalse(form.work.isAsConfirmed(confirmed), "$first→$second: a confirmation before the second act")
            when (ending) {
                "first-ends-first" -> { one.gate.complete(Unit); advanceUntilIdle(); two.gate.complete(Unit) }
                "second-ends-first" -> { two.gate.complete(Unit); advanceUntilIdle(); one.gate.complete(Unit) }
                else -> two.gate.complete(Unit)
            }
            advanceUntilIdle()
            val case = "$first then $second, $ending, stops on cancel: $stops"
            assertEquals(second.value, form.attachment, case)
            assertFalse(form.work.isWorking, "$case: nothing left at work")
            val firstSent = first == Entrance.MULTI && ending == "first-before-second-acts"
            val secondSent = second == Entrance.MULTI
            assertEquals((if (firstSent) 2 else 0) + (if (secondSent) 2 else 0), form.uploaded.size, "$case: ${form.uploaded}")
            assertTrue(form.work.isAsConfirmed(form.work.confirmation()))
            scope.coroutineContext[Job]!!.cancelAndJoin()
            cases++
        }
        assertEquals(2 * Entrance.entries.size * Entrance.entries.size * endings.size, cases)
    }

    /** A form opened again (or another mode's) finds the requests asked before it stale: they live as long as the drafts. */
    @Test fun aFormOpenedAgainStillFindsItsEarlierRequestsStale() = runTest {
        val before = PostFormWork("reopen") { "reopen" }
        val picked = before.ask()
        val purpose = before.purpose(picked, PickAfterTheAppEnded.TAKE)
        val again = PostFormWork("reopen") { "reopen" }
        val removed = again.ask()
        assertFalse(again.isLatest(again.request(purpose) { error("lost") }!!), "the pick from before the removal")
        assertTrue(again.isLatest(removed))
        assertNull(PostFormWork("other") { "other" }.request(purpose) {}?.takeIf { PostFormWork("other") { "other" }.isLatest(it) }, "another form's")
        assertNull(again.start(this, picked) {}, "a stale request starts nothing")
    }

    /** What this process did to the form before a file chosen in the process that ended comes in. */
    private enum class Since(val byPerson: Boolean) {
        NOTHING(false), PICTURE_READ_BACK(false), EMPTIED_FOR_THE_DRAFT(false), PICKED(true), TAKEN_OFF(true);

        fun act(work: PostFormWork) {
            when (this) {
                NOTHING -> Unit
                PICTURE_READ_BACK -> { val _ = work.askForTheForm() }
                EMPTIED_FOR_THE_DRAFT -> { val _ = work.commitNow(work.askForTheForm()) {} }
                PICKED -> { val _ = work.ask() }
                TAKEN_OFF -> { val _ = work.commitNow(work.ask()) {} }
            }
        }
    }

    /** A pick's purpose saved by a process that ended: the requests of that process were another holder's. */
    private fun savedByAnEndedProcess(form: String, draft: String, then: PickAfterTheAppEnded): String {
        val ended = com.valoser.futacha.shared.util.LatestChanges<PostFormSlot>()
        return ended.encode(
            ended.ask(PostFormSlot(form, PostFormPiece.ATTACHMENT)), draft, afterTheEnd = then == PickAfterTheAppEnded.TAKE
        )
    }

    /**
     * A picture chosen as Android ended the app behind the picker, against everything the new process may have done, the
     * draft that opened, and what was to become of it. It is the draft's attachment unless it is another draft's, the
     * person changed the attachment since, or it may not be taken after the end; and whenever it is not, that is told.
     * Every such picture was dropped before, with no word on the forms a second reading of the request came to.
     */
    @Test fun aPictureChosenBeforeTheAppEndedIsTakenByItsOwnDraftOrTold() = runTest(StandardTestDispatcher()) {
        var taken = 0
        var toldOf = 0
        for (since in Since.entries) for (sameDraft in listOf(true, false)) for (then in PickAfterTheAppEnded.entries) {
            val case = "$since, same draft: $sameDraft, $then"
            val name = "ended:$case"
            // One form name for every draft, as ふたばー風's.
            val form = Form(PostFormWork(name) { if (sameDraft) "thread-1" else "thread-2" })
            since.act(form.work)
            val versionBefore = form.work.confirmation()
            val purpose = savedByAnEndedProcess(name, "thread-1", then)
            var told = 0
            val request = form.work.request(purpose) { told++ }
            val expected = sameDraft && !since.byPerson && then == PickAfterTheAppEnded.TAKE
            assertEquals(expected, request != null, case)
            assertEquals(if (expected) 0 else 1, told, "$case: told")
            if (request == null) { toldOf++; continue }
            taken++
            assertTrue(request.fromEndedProcess, case)
            assertFalse(form.work.isAsConfirmed(versionBefore), "$case: a confirmation from before it does not send")
            // The picker reads the request once more as it hands the file on: it is the same one.
            val again = form.work.request(purpose) { error("told on the second reading") }!!
            assertTrue(form.work.isLatest(again), case)
            assertTrue(form.work.isLatest(request), case)
            val _ = form.work.start(this, request) { val _ = form.work.commitNow(again) { form.attachment = "chosen" } }
            advanceUntilIdle()
            assertEquals("chosen", form.attachment, case)
        }
        assertEquals(3, taken)
        assertEquals(Since.entries.size * 4 - 3, toldOf)
    }

    /** What the person does after a picture of an ended process came in is newer than it, at every stage of its work. */
    @Test fun whatThePersonDoesAfterItCameInDecides() = runTest(StandardTestDispatcher()) {
        for (stops in listOf(true, false)) for (second in Entrance.entries) for (duringTheRead in listOf(true, false)) {
            val case = "$second, stops on cancel: $stops, during the read: $duringTheRead"
            val form = Form(PostFormWork("ended-then:$case") { "draft" })
            val request = form.work.request(savedByAnEndedProcess(form.work.form, "draft", PickAfterTheAppEnded.TAKE)) { error("told") }!!
            val gate = CompletableDeferred<Unit>()
            val scope = CoroutineScope(coroutineContext + Job())
            val _ = form.work.start(scope, request) {
                if (stops) gate.await() else kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { gate.await() }
                val _ = form.work.commitNow(request) { form.attachment = "chosen before" }
            }
            advanceUntilIdle()
            if (!duringTheRead) { gate.complete(Unit); advanceUntilIdle(); assertEquals("chosen before", form.attachment, case) }
            val later = act(form, second, scope, stops)
            gate.complete(Unit)
            later.gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(second.value, form.attachment, case)
            assertFalse(form.work.isWorking, case)
            scope.coroutineContext[Job]!!.cancelAndJoin()
        }
    }

    /** One of this process is of its own draft too: a form kept for another thread does not take it. */
    @Test fun aPickOfThisProcessIsTakenOnlyByItsOwnDraft() {
        var draft = "thread-1"
        val work = PostFormWork("one-form") { draft }
        val purpose = work.purpose(work.ask(), PickAfterTheAppEnded.TAKE)
        assertTrue(work.isLatest(work.request(purpose) { error("told") }!!))
        draft = "thread-2"
        var told = 0
        assertNull(work.request(purpose) { told++ })
        assertEquals(1, told)
    }

    /** The あぷ小 piece and the attachment are apart: a new attachment leaves an upload under way, a reset ends both. */
    @Test fun theUploadAndTheAttachmentAreSeparatePieces() {
        val work = PostFormWork("pieces") { "pieces" }
        val upload = work.ask(PostFormPiece.UPLOAD)
        val _ = work.ask()
        assertTrue(work.isLatest(upload), "a new picture does not stop an あぷ小 upload")
        val _ = work.ask(PostFormPiece.UPLOAD)
        assertFalse(work.isLatest(upload), "a reset does")
    }

    /**
     * Every way a change ends leaves the form not at work: an answer, a failure, a cancel while it runs, a cancel before
     * it began (its body never runs), and a newer change asked meanwhile (which stops it).
     */
    @Test fun everyWayAChangeEndsLeavesTheFormNotAtWork() = runTest(StandardTestDispatcher()) {
        val work = PostFormWork("endings") { "endings" }
        val parent = CoroutineScope(coroutineContext + kotlinx.coroutines.SupervisorJob())
        val answer = work.start(parent, work.ask()) {}!!
        advanceUntilIdle()
        assertTrue(answer.isCompleted)
        assertFalse(work.isWorking)

        val failed = work.start(CoroutineScope(parent.coroutineContext + kotlinx.coroutines.CoroutineExceptionHandler { _, _ -> }), work.ask()) { error("broken") }!!
        advanceUntilIdle()
        assertTrue(failed.isCancelled)
        assertFalse(work.isWorking)

        val gate = CompletableDeferred<Unit>()
        val running = work.start(parent, work.ask()) { gate.await() }!!
        advanceUntilIdle()
        assertTrue(work.isWorking)
        running.cancelAndJoin()
        assertFalse(work.isWorking)

        var ran = false
        val before = work.start(parent, work.ask()) { ran = true }!!
        before.cancel()
        advanceUntilIdle()
        assertFalse(ran)
        assertFalse(work.isWorking, "a cancel before it began")

        val replaced = work.start(parent, work.ask()) { CompletableDeferred<Unit>().await() }!!
        advanceUntilIdle()
        val _ = work.ask()
        advanceUntilIdle()
        assertTrue(replaced.isCancelled, "a newer change stops it")
        assertFalse(work.isWorking)

        val request = work.ask()
        val once = work.start(parent, request) {}
        assertNull(work.start(parent, request) {}, "started once only")
        once!!.join()
    }

    /** A confirmation sends only the form it was taken of: not while a change runs, not after a commit or a request. */
    @Test fun aConfirmationIsOfTheFormAsItWasThen() = runTest(StandardTestDispatcher()) {
        val work = PostFormWork("confirm") { "confirm" }
        val shown = work.confirmation()
        assertTrue(work.isAsConfirmed(shown))
        val gate = CompletableDeferred<Unit>()
        val request = work.ask()
        val _ = work.start(this, request) { gate.await(); val _ = work.commitNow(request) {} }
        advanceUntilIdle()
        val whileWorking = work.confirmation()
        assertFalse(work.isAsConfirmed(whileWorking), "a change runs")
        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse(work.isAsConfirmed(whileWorking), "the change committed since")
        assertTrue(work.isAsConfirmed(work.confirmation()))
    }
}
