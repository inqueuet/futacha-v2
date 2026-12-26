package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.util.DisturbedRuns
import com.valoser.futacha.shared.util.FaultyFileSystem
import com.valoser.futacha.shared.util.WorkFault
import com.valoser.futacha.shared.util.writeJournalEntries
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The ZIP of a thread's pictures saved with every file call disturbed in every way, with an earlier ZIP of the same
 * name in place. Looked at after the next start of the app:
 *
 * - what is under the usual name is the earlier ZIP, or a whole one that holds all the earlier one does;
 * - every other ZIP beside it is whole, and there is none unless the save was told as saved (or the process was killed);
 * - told as saved, the ZIP it names is there with as many pictures as it said; told as failed or cancelled, the folder
 *   is as it was, or (the earlier ZIP was gone by then) the whole new one is under its name, never beside the earlier;
 * - said again, the save ends well, and nothing it works with is left.
 */
internal abstract class ImageZipSaveFaultSweepCases {
    /** Where one run saves; [thread] is its own, for the lock the process keeps by the ZIP's name. */
    private class Place(val location: SaveLocation, val thread: String, val before: Map<String, List<Byte>>) {
        var told: ImageZipSaveResult? = null
    }

    protected abstract fun locationOf(number: Int): SaveLocation

    private val runs = DisturbedRuns(parallel = 16, writesTheIndex = false)
    private fun pictureOf(name: String) = "the bytes of $name ".repeat(20)
    private val server = FakeHttp(HttpStack.OkHttp) { request -> respond(pictureOf(request.encodedPath.substringAfterLast('/'))) }

    @AfterTest fun closeServer() = server.close()

    private suspend fun save(fs: FaultyFileSystem, location: SaveLocation, thread: String, names: List<String>, told: (ImageZipSaveResult) -> Unit = {}) =
        ImageZipSaveService(server.http, fs).save(names.map { "https://may.2chan.net/b/src/$it" }, "b", thread, baseSaveLocation = location, whenWritten = told)

    /**
     * The files of the folder a person sees: name to bytes. A hidden file a killed replace left (it keeps no record where
     * the storage swaps) is no file to a person; a later save of the same ZIP sweeps it once it is old.
     */
    private fun visible(fs: FaultyFileSystem) = fs.snapshot().filterKeys { !it.startsWith("/data/") }.mapKeys { it.key.substringAfterLast('/') }
        .filterKeys { !(it.startsWith(".") && ".partial-" in it) }

    /** The names in a ZIP read to its end, each entry's bytes looked at; a cut or broken one fails. */
    private fun namesIn(zip: List<Byte>): Set<String> {
        val names = linkedSetOf<String>()
        ZipInputStream(ByteArrayInputStream(zip.toByteArray())).use { input ->
            while (true) {
                val entry = input.nextEntry ?: break
                assertEquals(pictureOf(entry.name), input.readBytes().decodeToString(), "the entry ${entry.name}")
                names += entry.name
            }
        }
        // The list at the end is what a file manager reads.
        val listed = kotlinx.coroutines.runBlocking {
            val source = ByteArrayInputStream(zip.toByteArray())
            readZipEntries(object : com.valoser.futacha.shared.util.FileReadSource {
                override suspend fun read(bytes: ByteArray, offset: Int, length: Int): Int = source.read(bytes, offset, length)
            })
        }
        assertEquals(names, listed?.keys, "the list at the end of the ZIP")
        return names
    }

    private fun sweep(earlier: List<String>, asked: List<String>, faults: Set<WorkFault>) {
        val answers = runs.sweep(
            faults,
            seed = { fs, number ->
                val location = locationOf(number)
                assertEquals(earlier.size, save(fs, location, "$number", earlier).getOrThrow().savedItems)
                Place(location, "$number", visible(fs))
            },
            work = { fs, place -> save(fs, place.location, place.thread, asked) { place.told = it } },
        ) { run ->
            val (fs, place) = run.fs to run.seeded
            val usual = "b_${place.thread}_media.zip"
            val after = visible(fs)
            // Told before a cancel ended the call: the person is told that it was saved.
            val told = run.answer?.getOrNull() ?: place.told
            val held = namesIn(assertNotNull(after[usual], "nothing under $usual: ${after.keys}"))
            assertTrue(held.containsAll(earlier), "$usual held $earlier and now holds $held")
            val others = (after - usual).mapValues { namesIn(it.value) }
            if (told != null) {
                val saved = assertNotNull(after[told.fileName.substringAfterLast('/')], "told as ${told.fileName}: ${after.keys}")
                assertEquals(told.savedItems, namesIn(saved).size, "$told")
                assertEquals(asked.size, told.savedItems + told.failedItems, "$told")
                assertTrue(others.size <= 1, "more than the one told: $others")
            } else if (run.fault != WorkFault.Dies && after != place.before) {
                // Told as failed, yet the whole new ZIP is there, under the usual name or beside: only a replace the next
                // start finished (its clean-up failed as well, or the earlier ZIP was gone by then), or a call that worked
                // and answered a failure.
                assertTrue(run.finishedLater || run.fault == WorkFault.WorksAndFails, "not told as saved, and the folder is not as it was: ${after.keys}")
                val new = after.filter { (name, bytes) -> place.before[name] != bytes }
                // One failure or one cancel leaves the clean-up whole: a new ZIP may then appear later only in place of an
                // earlier one that was gone. Beside the earlier one still there, the save had not begun as far as anyone was told.
                if (run.fault in eachFailureOrCancel) assertEquals(setOf(usual), new.keys, "told as not saved, and a new ZIP came beside the earlier one")
                val holds = new.values.map(::namesIn).single()
                // A second fault can meet a new ZIP that is one picture short already (that picture's own write failed).
                val short = if (run.fault == WorkFault.FailsTwice) 1 else 0
                assertTrue(asked.containsAll(holds) && holds.size >= asked.size - short, "neither the earlier ZIP nor the new one: ${new.keys}: $holds")
            }

            val again = save(fs, place.location, place.thread, asked).getOrThrow()
            assertEquals(asked.size to 0, again.savedItems to again.failedItems, "$again")
            val last = visible(fs)
            assertEquals(asked.toSet(), namesIn(last.getValue(again.fileName.substringAfterLast('/'))), "the next save")
            assertTrue(namesIn(last.getValue(usual)).containsAll(earlier), "the next save lost what $usual held")
            for ((name, bytes) in last) assertTrue(name.endsWith(".zip") && namesIn(bytes).isNotEmpty(), "left in the folder: $name")
            assertEquals(emptyList(), fs.writeJournalEntries().map { it.entry.own }, "a write record is left")
            assertEquals(emptyList(), fs.snapshot().keys.filter { "/zip-resume/" in it && it.endsWith(".media") }, "pictures kept for a save that ended")
        }
        // A killed save answers nothing.
        if (faults != setOf(WorkFault.Dies)) assertTrue(true in answers, "some save with a fault still ended well: $answers")
    }

    private val pictures = listOf("1.jpg", "2.png", "3.webm")
    private val eachFailureOrCancel = setOf(WorkFault.Fails, WorkFault.CancelledBefore, WorkFault.CancelledWhile)

    // The page lists one picture more than the earlier ZIP holds: the new ZIP takes its place.
    @Test fun aFullerZipThatFailsOrIsCancelledAnywhere() = sweep(pictures.take(2), pictures, eachFailureOrCancel)
    @Test fun aFullerZipKilledAnywhere() = sweep(pictures.take(2), pictures, setOf(WorkFault.Dies))
    @Test fun aFullerZipFailingTwice() = sweep(pictures.take(2), pictures, setOf(WorkFault.FailsTwice))
    @Test fun aFullerZipWhoseCallWorkedAndAnsweredAFailure() = sweep(pictures.take(2), pictures, setOf(WorkFault.WorksAndFails))

    // The first picture is no longer listed: the new ZIP goes beside the earlier one.
    @Test fun aPoorerZipThatFailsOrIsCancelledAnywhere() = sweep(pictures.take(2), pictures.drop(1), eachFailureOrCancel)
    @Test fun aPoorerZipKilledAnywhere() = sweep(pictures.take(2), pictures.drop(1), setOf(WorkFault.Dies))
    @Test fun aPoorerZipWhoseCallWorkedAndAnsweredAFailure() = sweep(pictures.take(2), pictures.drop(1), setOf(WorkFault.WorksAndFails))
}

internal class ImageZipSaveIntoAFolderFaultSweepTest : ImageZipSaveFaultSweepCases() {
    override fun locationOf(number: Int) = SaveLocation.Path("/storage/zips-$number")
}

/** A folder of a provider: the new ZIP is put beside the earlier one and takes its name. */
internal class ImageZipSaveIntoAChosenFolderFaultSweepTest : ImageZipSaveFaultSweepCases() {
    override fun locationOf(number: Int) = SaveLocation.TreeUri("content://tree/zips-$number")
}
