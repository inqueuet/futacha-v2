package com.valoser.futacha.shared.ui.futaber.mht

import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.ui.futaber.FutaberThreadRef
import com.valoser.futacha.shared.util.FaultyFileSystem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What a save or a delete of an MHT file says matches the file, for a cancel at every step (before a call, and during
 * it: the call happens and its answer is lost), and for a screen whose last progress throws. Before, a cancel or a
 * failure after the file was placed or removed (the last progress, the viewer's picture folders) said "cancelled" or
 * "failed" of a file that was saved or gone. A delete that says it is done took the viewer's pictures of the file too.
 */
class MhtCommitAnswerTest {
    private val board = BoardSummary("may27", "test", "", "https://may.2chan.net/27/", "")
    private val ref = FutaberThreadRef("may27", "324989", "Thread", "", 1)
    /** The thread as it is at [now] (100, 200, 300): a post more each time, so a later save holds all of an earlier one. */
    private fun page(now: Long) = ThreadPage("324989", null, null, null,
        (1..(now / 100).toInt()).map { Post("${324988 + it}", it - 1, null, null, "test", null, "hello ${it * 100}", null, null) })

    private enum class Said { Saved, Failed, Cancelled }

    /** Runs [work] in a job the file system cancels at its step; what the work said, or Cancelled. */
    private suspend fun FaultyFileSystem.answerOf(work: suspend () -> Boolean): Said {
        var said = Said.Cancelled
        coroutineScope {
            val job = async(start = CoroutineStart.LAZY) { said = if (work()) Said.Saved else Said.Failed }
            cancelJob = job
            try {
                job.await()
            } catch (_: CancellationException) {
                // Said is what the work returned before the cancel, if it did.
            }
        }
        return said
    }

    @Test
    fun aCancelAnywhereInASaveOrADeleteSaysWhatHappenedToTheFile() = runBlocking {
        val fake = FakeHttp(HttpStack.OkHttp) { respond("", 404) }
        try {
            suspend fun saved(): Pair<FaultyFileSystem, FutaberMhtEntry> {
                val fs = FaultyFileSystem()
                val entry = FutaberMhtLibrary(fs, fake.http).save(board, ref, page(100L), false, 100L).getOrThrow().entry
                fs.resetCounting()
                return fs to entry
            }
            fun pictures(of: FutaberMhtEntry) = "$FUTABER_MHT_CACHE_DIRECTORY/${of.fileName.removeSuffix(".mht")}/1.jpg"
            val (reference, entry) = saved()
            val before = reference.readBytes(entry.relativePath).getOrThrow()
            reference.resetCounting()
            val replacing = FutaberMhtLibrary(reference, fake.http).save(board, ref, page(300L), false, 300L).getOrThrow().entry
            val saveSteps = reference.steps
            val good = reference.readBytes(entry.relativePath).getOrThrow()
            reference.writeString(pictures(replacing), "x").getOrThrow()
            reference.resetCounting()
            FutaberMhtLibrary(reference, fake.http).delete(replacing).getOrThrow()
            val deleteSteps = reference.steps
            var cancels = 0
            val missed = ArrayList<String>()
            for (losesAnswer in listOf(false, true)) {
                for (n in 1..saveSteps) {
                    val (fs, _) = saved()
                    fs.cancelAt = n
                    fs.cancelLosesAnswer = losesAnswer
                    val said = fs.answerOf { FutaberMhtLibrary(fs, fake.http).save(board, ref, page(300L), false, 300L).isSuccess }
                    if (fs.cancelled) cancels++ else missed += "save $n $losesAnswer ${fs.log.toList()}"
                    fs.resetCounting()
                    val now = fs.readBytes(entry.relativePath).getOrThrow()
                    val log = "a cancel ${if (losesAnswer) "during" else "before"} step $n of the save said $said"
                    if (said == Said.Saved) assertContentEquals(good, now, log) else assertContentEquals(before, now, log)
                    assertTrue(fs.snapshot().keys.none { ".partial-" in it }, "$log and left its temporary file")
                }
                for (n in 1..deleteSteps) {
                    val (fs, chosen) = saved()
                    fs.writeString(pictures(chosen), "x").getOrThrow()
                    fs.resetCounting()
                    fs.cancelAt = n
                    fs.cancelLosesAnswer = losesAnswer
                    val said = fs.answerOf { FutaberMhtLibrary(fs, fake.http).delete(chosen).isSuccess }
                    if (fs.cancelled) cancels++ else missed += "delete $n $losesAnswer ${fs.log.toList()}"
                    fs.resetCounting()
                    val there = fs.exists(entry.relativePath)
                    val log = "a cancel ${if (losesAnswer) "during" else "before"} step $n of the delete said $said"
                    assertEquals(said != Said.Saved, there, log)
                    assertEquals(there, fs.exists(pictures(chosen)), "$log, and its pictures")
                }
            }
            assertEquals(2 * (saveSteps + deleteSteps), cancels, "every cancel was made: $missed")
        } finally {
            fake.close()
        }
    }

    @Test
    fun aScreenWhoseLastProgressThrowsIsToldTheFileWasSaved() = runBlocking {
        val fake = FakeHttp(HttpStack.OkHttp) { respond("", 404) }
        try {
            val fs = FaultyFileSystem()
            val library = FutaberMhtLibrary(fs, fake.http)
            val first = library.save(board, ref, page(100L), false, 100L).getOrThrow()
            var calls = 0
            library.save(board, ref, page(200L), false, 200L) { _, _ -> calls++ }.getOrThrow()
            val last = calls
            calls = 0
            val again = library.save(board, ref, page(300L), false, 300L) { _, _ -> if (++calls == last) error("the screen is gone") }
            assertNull(again.exceptionOrNull())
            val shown = library.open(library.list().single()).getOrThrow().page.posts.last().toString()
            assertTrue("hello 300" in shown, shown)
            assertEquals(first.entry.relativePath, again.getOrThrow().entry.relativePath)
        } finally {
            fake.close()
        }
    }
}
