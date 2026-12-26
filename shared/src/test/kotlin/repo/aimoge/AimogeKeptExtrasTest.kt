package com.valoser.futacha.shared.repo.aimoge

import com.valoser.futacha.shared.site.AimogeAvailability
import com.valoser.futacha.shared.util.FaultyFileSystem
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.ProcessDied
import com.valoser.futacha.shared.util.SanitizedAttachment
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The 2nd and 3rd pictures of an あいもげ post kept on the disk: they come back with the very first picture they were
 * picked with, whole, or not at all and told; whatever fails, is cancelled or killed in between, a form never gets the
 * pictures of an earlier choice.
 */
@RunWith(RobolectricTestRunner::class)
class AimogeKeptExtrasTest {
    private val board = "https://nijiurachan.net/b/aimg/"
    private val form = "toshiaki:thread-1"
    private fun picture(n: Int, name: String = "p$n.jpg") =
        ImageData(byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + ByteArray(60) { (it + n).toByte() } + byteArrayOf(0xFF.toByte(), 0xD9.toByte()), name)
    private fun attached(n: Int) = SanitizedAttachment.forTest(picture(n))

    @BeforeTest fun on() { AimogeAvailability.sitesEnabled = true }
    @AfterTest fun off() { AimogePendingExtras.clearAll(); AimogeKeptExtras.clearKeepers(); AimogeAvailability.sitesEnabled = false }

    /** One opening of the form. */
    private inner class Form(val keeper: AimogeKeptExtras, val owner: Any = Any()) {
        var shown: SanitizedAttachment? = null
        suspend fun shows(picture: SanitizedAttachment?): KeptExtrasAnswer {
            shown = picture
            AimogePendingExtras.follow(owner, picture, listOf(form), matchContent = true)
            return settle()
        }
        suspend fun settle(): KeptExtrasAnswer { val now = shown; return keeper.settle(form, board, owner, now) { now != null && shown === now } }
        suspend fun holds(first: SanitizedAttachment, vararg rest: SanitizedAttachment): KeptExtrasAnswer {
            AimogePendingExtras.set(board, rest.toList(), owner, first.image)
            return shows(first)
        }
        fun held() = AimogePendingExtras.of(board, owner)
        fun leaves() { shown = null; AimogePendingExtras.park(owner, listOf(form)) }
    }

    private fun nextStart(files: FaultyFileSystem): Form {
        AimogePendingExtras.clearAll()
        files.restart()
        return Form(AimogeKeptExtras.ofANewProcess(files))
    }
    private fun keptFiles(files: FaultyFileSystem) = files.snapshot().filterKeys { "aimoge_extras" in it }

    private fun assertHeld(expected: List<Int>, form: Form, at: String) {
        assertEquals(expected.map { "p$it.jpg" }, form.held().map { it.fileName }, at)
        expected.zip(form.held()).forEach { (n, held) -> assertContentEquals(picture(n).bytes, held.bytes, at) }
    }

    @Test fun theyComeBackOnlyWithTheirOwnFirstPicture() = runBlocking<Unit> {
        val files = FaultyFileSystem()
        val before = Form(AimogeKeptExtras.ofANewProcess(files))
        assertEquals(KeptExtrasAnswer.NothingToTell, before.holds(attached(1), attached(2), attached(3)))

        val after = nextStart(files)
        assertEquals(KeptExtrasAnswer.NothingToTell, after.shows(null), "the draft is not back yet: they stay kept")
        assertEquals(KeptExtrasAnswer.BroughtBack(2), after.shows(attached(1)))
        assertHeld(listOf(2, 3), after, "the same first picture")

        val other = nextStart(files)
        assertEquals(KeptExtrasAnswer.NothingToTell, other.shows(attached(9)))
        assertHeld(emptyList(), other, "another first picture")
        assertTrue(keptFiles(files).isEmpty(), "and they are forgotten")
        assertEquals(KeptExtrasAnswer.NothingToTell, nextStart(files).shows(attached(1)))
    }

    @Test fun aFirstPictureDrawnAgainFromItsKeptFileBringsThemBack() = runBlocking<Unit> {
        val files = FaultyFileSystem()
        val _ = Form(AimogeKeptExtras.ofANewProcess(files)).holds(attached(1), attached(2))
        val kept = picture(1)
        com.valoser.futacha.shared.util.rememberReadBack(kept)
        val drawnAgain = SanitizedAttachment.forTest(picture(50, "p1.jpg"), madeFrom = kept)
        assertEquals(KeptExtrasAnswer.BroughtBack(1), nextStart(files).shows(drawnAgain))
    }

    @Test fun aSentOrTakenOffOrLeftForm() = runBlocking<Unit> {
        val files = FaultyFileSystem()
        val keeper = AimogeKeptExtras.ofANewProcess(files)
        // Sent as its form closed: no form is there to see it go.
        val sent = Form(keeper)
        val _ = sent.holds(attached(1), attached(2))
        val pictures = sent.held()
        sent.leaves()
        assertTrue(keptFiles(files).isNotEmpty(), "a form left keeps them")
        AimogePendingExtras.clearIfStill(pictures)
        assertTrue(keptFiles(files).isEmpty(), "sent")
        // Taken off.
        val taken = Form(keeper)
        val _ = taken.holds(attached(1), attached(2))
        val _ = taken.shows(null)
        assertTrue(keptFiles(files).isEmpty(), "taken off")
        // Left before its keep had its turn: it is kept all the same.
        val left = Form(keeper)
        AimogePendingExtras.set(board, listOf(attached(2)), left.owner, picture(1))
        AimogePendingExtras.follow(left.owner, attached(1), listOf(form))
        // (the picture shown is another object of the same bytes, so the pick is claimed through its own first)
        val first = attached(1)
        AimogePendingExtras.set(board, listOf(attached(2)), left.owner, first.image)
        AimogePendingExtras.follow(left.owner, first, listOf(form))
        left.leaves()
        val _ = left.settle()
        assertEquals(KeptExtrasAnswer.BroughtBack(1), nextStart(files).shows(attached(1)))
    }

    /** Left at each moment it is asked whether it is still shown, the last of them just after the pictures were put back. */
    @Test fun aFormThatLeftAsTheyCameBackHoldsNothingAndTheyStayKept() = runBlocking<Unit> {
        var leftAt = 0
        while (true) {
            val files = FaultyFileSystem()
            val _ = Form(AimogeKeptExtras.ofANewProcess(files)).holds(attached(1), attached(2))
            val left = nextStart(files)
            var asked = 0
            val answer = left.keeper.settle(form, board, left.owner, attached(1)) { asked++ < leftAt }
            if (asked <= leftAt) { // asked no more: this one stayed to the end
                assertEquals(KeptExtrasAnswer.BroughtBack(1), answer)
                break
            }
            assertEquals(KeptExtrasAnswer.NothingToTell, answer, "left at $leftAt")
            assertHeld(emptyList(), left, "left at $leftAt")
            assertEquals(KeptExtrasAnswer.BroughtBack(1), nextStart(files).shows(attached(1)), "left at $leftAt")
            leftAt++
        }
        assertTrue(leftAt >= 3, "asked $leftAt times: before the read, before they are put back and after")
    }

    /**
     * What the disk may say after a keep of (1: 4) over an earlier (1: 2, 3) ended badly at some step. [beforeAnyWrite]: the
     * app ended before the keep wrote anything, as if it had ended before the choice.
     */
    private suspend fun checkAfterABadEnd(files: FaultyFileSystem, at: String, beforeAnyWrite: Boolean = false) {
        val next = nextStart(files)
        val answer = next.shows(attached(1))
        val names = next.held().map { it.fileName }
        when (answer) {
            is KeptExtrasAnswer.BroughtBack -> assertHeld(if (beforeAnyWrite) listOf(2, 3) else listOf(4), next, at)
            KeptExtrasAnswer.Lost, KeptExtrasAnswer.NothingToTell -> assertEquals(emptyList(), names, at)
            KeptExtrasAnswer.NotKept, KeptExtrasAnswer.NotRead -> error("$at: $answer")
        }
        next.keeper.sweep(nowMillis = System.currentTimeMillis()).getOrThrow()
        if (answer !is KeptExtrasAnswer.BroughtBack) assertTrue(keptFiles(files).isEmpty(), "$at: ${keptFiles(files).keys}")
    }

    private suspend fun FaultyFileSystem.withAnEarlierChoice(): Form =
        Form(AimogeKeptExtras.ofANewProcess(this)).also { val _ = it.holds(attached(1), attached(2), attached(3)); resetCounting() }

    /** A new choice beside the same first picture. */
    private suspend fun Form.choosesAnother(): KeptExtrasAnswer = holds(checkNotNull(shown), attached(4))

    private fun stepsOfAKeep(): Int = runBlocking {
        val files = FaultyFileSystem()
        assertEquals(KeptExtrasAnswer.NothingToTell, files.withAnEarlierChoice().choosesAnother())
        files.steps.also { assertTrue(it >= 4, "a keep made $it steps") }
    }

    @Test fun aKeepThatFailsAtAnyStepIsToldOrWhole() = runBlocking<Unit> {
        var told = 0
        for (step in 1..stepsOfAKeep()) for (cut in FaultyFileSystem.Cut.entries) {
            val files = FaultyFileSystem()
            val before = files.withAnEarlierChoice()
            files.cut = cut
            files.failAt = step
            val answer = before.choosesAnother()
            assertTrue(files.failedOwnStep, "step $step")
            files.failAt = null
            if (answer == KeptExtrasAnswer.NotKept) told++
            val next = nextStart(files)
            val back = next.shows(attached(1))
            if (answer == KeptExtrasAnswer.NothingToTell) assertEquals(KeptExtrasAnswer.BroughtBack(1), back, "step $step: said kept")
            if (back is KeptExtrasAnswer.BroughtBack) assertHeld(listOf(4), next, "step $step") else assertHeld(emptyList(), next, "step $step")
        }
        assertTrue(told > 0, "no failure was told")
    }

    @Test fun aKillAtAnyStepNeverBringsBackAnEarlierChoice() = runBlocking<Unit> {
        var killed = 0
        var beforeAnyWrite = 0
        for (step in 1..stepsOfAKeep()) for (cut in FaultyFileSystem.Cut.entries) {
            val files = FaultyFileSystem()
            val before = files.withAnEarlierChoice()
            files.cut = cut
            files.dieAt = step
            val earlier = files.snapshot()
            try { val _ = before.choosesAnother() } catch (_: ProcessDied) { }
            if (files.dead) killed++
            if (files.snapshot() == earlier) beforeAnyWrite++
            checkAfterABadEnd(files, "killed at $step, $cut", beforeAnyWrite = files.dead && files.snapshot() == earlier)
        }
        assertTrue(killed > 0, "no step was killed")
        assertTrue(beforeAnyWrite < killed / 2, "$beforeAnyWrite of $killed kills came before anything was written")
    }

    @Test fun aCancelAtAnyStepNeverBringsBackAnEarlierChoice() = runBlocking<Unit> {
        var cancels = 0
        for (step in 1..stepsOfAKeep()) for (losesAnswer in listOf(false, true)) {
            val files = FaultyFileSystem()
            val before = files.withAnEarlierChoice()
            val caller = launch(start = CoroutineStart.LAZY) { val _ = before.choosesAnother() }
            files.cancelJob = caller
            files.cancelAt = step
            files.cancelLosesAnswer = losesAnswer
            caller.start()
            caller.join()
            if (files.cancelled) cancels++
            checkAfterABadEnd(files, "cancelled at $step, $losesAnswer")
        }
        assertTrue(cancels > 0, "no step was cancelled")
    }

    /** Bringing them back: a failure keeps them (told as not read) or a kill does; the next opening has them whole. */
    @Test fun aFailedOrKilledReadLosesNothing() = runBlocking<Unit> {
        suspend fun kept() = FaultyFileSystem().also { val _ = Form(AimogeKeptExtras.ofANewProcess(it)).holds(attached(1), attached(2), attached(3)) }
        val steps = kept().let { files -> val next = nextStart(files); val _ = next.shows(attached(1)); files.steps }
        var failed = 0
        var killed = 0
        for (step in 1..steps) for (kill in listOf(false, true)) {
            val files = kept()
            val next = nextStart(files)
            if (kill) files.dieAt = step else files.failAt = step
            val answer = try { next.shows(attached(1)) } catch (_: ProcessDied) { null }
            if (files.dead) killed++ else {
                failed++
                assertTrue(answer == KeptExtrasAnswer.NotRead || answer == KeptExtrasAnswer.BroughtBack(2), "step $step: $answer")
            }
            val again = nextStart(files)
            assertEquals(KeptExtrasAnswer.BroughtBack(2), again.shows(attached(1)), "step $step, killed $kill")
            assertHeld(listOf(2, 3), again, "step $step, killed $kill")
        }
        assertTrue(failed > 0 && killed > 0)
    }

    @Test fun agedPicturesGoAndTheirFormIsTold() = runBlocking<Unit> {
        val files = FaultyFileSystem()
        val _ = Form(AimogeKeptExtras.ofANewProcess(files)).holds(attached(1), attached(2))
        val day = 86_400_000L
        val made = 1_000 * day
        val dated = object : FileSystem by files { override suspend fun lastModifiedMillis(path: String): Long = made }
        fun start(): Form { AimogePendingExtras.clearAll(); return Form(AimogeKeptExtras.ofANewProcess(dated)) }
        val young = start()
        young.keeper.sweep(made + (AIMOGE_KEPT_EXTRAS_DAYS - 1) * day).getOrThrow()
        assertEquals(KeptExtrasAnswer.BroughtBack(1), young.shows(attached(1)))
        val old = start()
        old.keeper.sweep(made + (AIMOGE_KEPT_EXTRAS_DAYS + 1) * day).getOrThrow()
        assertEquals(1, keptFiles(files).size, "only what tells of them")
        assertEquals(KeptExtrasAnswer.Lost, old.shows(attached(1)))
        assertTrue(keptFiles(files).isEmpty(), "told once")
    }

    @Test fun aManifestThatIsNotOursTakesNothing() = runBlocking<Unit> {
        val files = FaultyFileSystem()
        val _ = Form(AimogeKeptExtras.ofANewProcess(files)).holds(attached(1), attached(2))
        val manifest = keptFiles(files).keys.first { it.endsWith("manifest.json") }
        val whole = files.snapshot().getValue(manifest).toByteArray().decodeToString()
        for (text in listOf("", "{", "[]", "{}", whole.replace("\"p-", "\"../p-"), whole.replace("\"v\":1", "\"v\":2"), whole.dropLast(3))) {
            files.writeString(manifest, text).getOrThrow()
            val next = nextStart(files)
            assertIs<KeptExtrasAnswer.Lost>(next.shows(attached(1)), text)
            assertHeld(emptyList(), next, text)
            val _ = next.holds(attached(1), attached(2))
        }
    }

    @Test fun thePersonsClearRemovesEveryForms() = runBlocking<Unit> {
        val files = FaultyFileSystem()
        val keeper = AimogeKeptExtras.ofANewProcess(files)
        val _ = Form(keeper).holds(attached(1), attached(2))
        keeper.clearAll().getOrThrow()
        assertTrue(keptFiles(files).isEmpty())
    }
}
