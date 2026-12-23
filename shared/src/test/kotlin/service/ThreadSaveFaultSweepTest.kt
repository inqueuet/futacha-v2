package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.model.SaveStatus
import com.valoser.futacha.shared.model.SavedThread
import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.repository.SweptIndexJson
import com.valoser.futacha.shared.repository.SweptIndexTables
import com.valoser.futacha.shared.repository.SweptSavedThreadIndex
import com.valoser.futacha.shared.repository.ThreadStorageLockRegistry
import com.valoser.futacha.shared.repository.buildThreadStorageId
import com.valoser.futacha.shared.repository.buildThreadStorageLockKey
import com.valoser.futacha.shared.ui.board.buildManualThreadSaveStorageOptions
import com.valoser.futacha.shared.ui.toshiaki.createCompatSavedThreadRepository
import com.valoser.futacha.shared.util.AUTO_SAVE_DIRECTORY
import com.valoser.futacha.shared.util.AfterARun
import com.valoser.futacha.shared.util.DisturbedRuns
import com.valoser.futacha.shared.util.FaultyFileSystem
import com.valoser.futacha.shared.util.WorkFault
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.util.writeJournalEntries
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The whole save of a thread (its page, its pictures, its record, its row in the index) with every file call disturbed
 * in every way: over an earlier save of the same thread, and into a place that holds none. Read back as the next start
 * of the app reads it:
 *
 * - the thread the index names has a record, and every file that record names is there with the bytes the server gave;
 * - the record is the earlier one, whole, or the new one, whole, never a part of each; the earlier save's pictures are
 *   named and there whichever it is (the server no longer has one of them);
 * - told as saved, it is the new one, and the index says of it what the save said; told as failed or cancelled, it is
 *   the earlier one (or none);
 * - said again, the save ends well, with nothing half-made beside it.
 */
internal abstract class ThreadSaveFaultSweep {
    /** What a save told: its answer (or what it had told before a cancel), and whether the index took it. */
    protected class Told(val saved: SavedThread, val indexed: Boolean)

    /** Where one run saves, and what its save told once its record was written. */
    protected class Place(val location: SaveLocation?, val root: String, val hadASave: Boolean) {
        var told: Told? = null
    }

    protected val first = Page("first", listOf(post(1, "first"), post(2, "first")))
    protected val second = Page("second", listOf(post(1, "second"), post(2, "second"), post(3, "second")))

    /** The page with [picturesOnly]: no thumbnails, for the sweeps that go one run after the other. */
    protected class Page(val title: String, val posts: List<Post>) {
        fun picturesOnly() = Page(title, posts.map { it.copy(thumbnailUrl = null) })
        val html get() = "<html><head><title>$title</title></head><body>PAGE $title " +
            posts.joinToString("") { "<a href=\"/b/src/${it.id}.jpg\"><img src=\"/b/thumb/${it.id}s.jpg\"></a>" } + " END $title</body></html>"
    }

    private fun post(n: Int, page: String) = Post(
        "$n", order = n, author = null, subject = null, timestamp = "t", messageHtml = "body $n of $page",
        imageUrl = "$WEB/src/$n.jpg", thumbnailUrl = "$WEB/thumb/${n}s.jpg"
    )

    private fun bytesOf(path: String) = "the bytes of /$path"

    /** The server as it is for [page]: at the second one the first picture is gone. */
    private fun server(page: Page) = FakeHttp(HttpStack.OkHttp) { request ->
        val path = request.encodedPath
        when {
            path.endsWith("/res/$THREAD.htm") -> respond(page.html)
            page.title == "second" && path == "/b/src/1.jpg" -> respondError(404)
            else -> respond(bytesOf(path.removePrefix("/")))
        }
    }

    protected fun service(page: Page, fs: FaultyFileSystem) = ThreadSaveService(servers.getValue(page.title).http, fs)
    private val servers = listOf(first, second).associate { it.title to server(it) }

    @AfterTest fun closeServers() = servers.values.forEach { it.close() }

    /** One save of [page], as the app does it from the press to the index. */
    protected abstract suspend fun save(fs: FaultyFileSystem, place: Place, page: Page): Result<Told>

    protected abstract fun repository(fs: FaultyFileSystem, place: Place): SavedThreadRepository

    protected abstract fun place(number: Int, hadASave: Boolean): Place

    protected open fun pages(): Pair<Page, Page> = first to second

    protected abstract val runs: DisturbedRuns

    /** Whether the save writes the page's HTML too. */
    protected open val savesTheHtml = false

    protected fun sweep(hadASave: Boolean, faults: Set<WorkFault>, alsoCheck: suspend (AfterARun<Place, Told>, SavedThreadMetadata) -> Unit = { _, _ -> }) {
        val (earlier, later) = pages()
        // Into a place that holds nothing, the page whose every picture the server still has.
        val new = if (hadASave) later else earlier
        val answers = runs.sweep(
            faults,
            seed = { fs, number ->
                place(number, hadASave).also { place ->
                    if (hadASave) {
                        assertTrue(save(fs, place, earlier).getOrThrow().indexed)
                        place.told = null
                    }
                }
            },
            work = { fs, place -> save(fs, place, new) },
        ) { run -> check(run, earlier, new, alsoCheck) }
        // A killed save answers nothing.
        if (faults != setOf(WorkFault.Dies)) assertTrue(true in answers, "some save with a fault still ended well: $answers")
    }

    private suspend fun check(
        run: AfterARun<Place, Told>, earlier: Page, new: Page, alsoCheck: suspend (AfterARun<Place, Told>, SavedThreadMetadata) -> Unit
    ) {
        val (fs, place) = run.fs to run.seeded
        // Told before a cancel ended the call: the person is told that it was saved.
        val told = run.answer?.getOrNull() ?: place.told
        val row = repository(fs, place).getAllThreads().singleOrNull()
        val record = if (row == null) null else {
            repository(fs, place).loadThreadMetadata(THREAD, "b").getOrThrow().also { assertEquals(row.storageId, it.storageId, "the row and the record") }
        }
        if (place.hadASave) assertNotNull(record, "the thread saved before is no longer in the list")
        if (record != null) {
            val page = listOf(earlier, new).first { it.title == record.title }
            assertWhole(fs, record, page, allOfIt = (place.hadASave && page === earlier) || (row?.title == new.title && row.status == SaveStatus.COMPLETED))
            alsoCheck(run, record)
        }
        // The process killed between the record and the row leaves the earlier row over the new, whole record. So does a
        // row that could not be written (told: not indexed), a record written by a call that answered a failure (no one
        // can know that it worked), and one a later start puts under its name: the record under the row is whole, and the
        // next save puts them right.
        val recordUnknown = run.fault == WorkFault.Dies || run.fault == WorkFault.WorksAndFails || run.finishedLater
        val mayBeOfTwo = recordUnknown || told?.indexed == false
        if (!mayBeOfTwo) assertEquals(record?.title, row?.title, "the row and the record are of two saves")
        if (told != null) {
            assertEquals(new.title, record?.title.takeIf { told.indexed } ?: new.title, "told as saved, and the earlier save is what is there")
            if (told.indexed) assertEquals(told.saved, row, "the list says something else than the save")
        } else if (!recordUnknown) {
            assertEquals(earlier.title.takeIf { place.hadASave }, record?.title, "not told as saved")
        }

        // The next save, undisturbed, ends well, over whatever was left.
        val again = save(fs, place, new).getOrThrow()
        assertTrue(again.indexed)
        val after = repository(fs, place)
        assertEquals(again.saved, after.getAllThreads().single(), "after the next save")
        val now = after.loadThreadMetadata(THREAD, "b").getOrThrow()
        assertEquals(new.title, now.title)
        assertWhole(fs, now, new, allOfIt = true)
        assertEquals(emptyList(), fs.snapshot().keys.filter { ".partial-" in it }, "a hidden file is left")
        assertEquals(emptyList(), fs.writeJournalEntries().map { it.entry.own }, "a write record is left")
    }

    /** [record] is all of [page] and names only files that are there whole; with [allOfIt] it names every one of them. */
    private fun assertWhole(fs: FaultyFileSystem, record: SavedThreadMetadata, page: Page, allOfIt: Boolean) {
        assertEquals(page.posts.map { it.id to it.messageHtml }, record.posts.map { it.id to it.messageHtml }, "the posts of ${page.title}")
        val files = fs.snapshot().filterKeys { "/${record.storageId}/" in it }.mapKeys { it.key.substringAfter("/${record.storageId}/") }
        fun text(path: String) = files[path]?.toByteArray()?.decodeToString()
        for (post in record.posts) {
            for ((url, path) in listOf(post.originalImageUrl to post.localImagePath, post.originalThumbnailUrl to post.localThumbnailPath)) {
                if (path != null) assertEquals(bytesOf("b/" + checkNotNull(url).substringAfter("/b/")), text(path), "${page.title} names $path")
                if (url != null && allOfIt) assertNotNull(path, "${page.title} does not name what $url gave")
            }
        }
        val html = record.rawHtmlPath
        if (savesTheHtml && allOfIt) assertNotNull(html, "${page.title} names no page")
        if (html != null) {
            val saved = assertNotNull(text(html), "${page.title} names $html")
            assertTrue(listOf("first", "second").any { "PAGE $it" in saved && "END $it" in saved }, "a cut page: $saved")
            for (named in Regex("b/(src|thumb)/\\w+\\.jpg").findAll(saved).map { it.value }.toSet()) {
                if (allOfIt) assertNotNull(files[named], "the page names $named")
            }
        }
    }

    protected companion object {
        const val WEB = "https://may.2chan.net/b"
        const val THREAD = "1"
        val EACH_FAILURE_OR_CANCEL = setOf(WorkFault.Fails, WorkFault.CancelledBefore, WorkFault.CancelledWhile)
    }
}

/** The save the person asks for, into a folder of the device and into a chosen folder. */
internal abstract class ThreadPageSaveFaultSweepCases : ThreadSaveFaultSweep() {
    // The index of these saves is index.json in the place itself, in the app too.
    override val runs = DisturbedRuns(parallel = 16)
    override val savesTheHtml = true

    abstract fun locationOf(number: Int): SaveLocation

    override fun place(number: Int, hadASave: Boolean) = Place(locationOf(number), "", hadASave)

    override fun repository(fs: FaultyFileSystem, place: Place) = createCompatSavedThreadRepository(fs, place.location)

    override suspend fun save(fs: FaultyFileSystem, place: Place, page: Page): Result<Told> = runSuspendCatchingPreservingCancellation {
        place.told = null
        val saved = service(page, fs).saveThread(
            THREAD, "b", "may/b", "$WEB/", page.title, null, page.posts, isTruncated = false, baseSaveLocation = place.location,
            writeMetadata = true, rawHtmlOptions = RawHtmlSaveOptions(enable = true, stripExternalResources = true),
            limits = ThreadSaveLimits(maxParallelDownloads = 1),
            storageOptions = buildManualThreadSaveStorageOptions(fs, "b", THREAD, place.location),
            whenWritten = { place.told = Told(it, repository(fs, place).addThreadToIndex(it, startedAtMillis = it.savedAt).isSuccess) }
        ).getOrThrow()
        checkNotNull(place.told) { "$saved was not told as written" }
    }

    @Test fun aSaveOverAnEarlierOneThatFailsOrIsCancelledAnywhere() = sweep(hadASave = true, EACH_FAILURE_OR_CANCEL)
    @Test fun aSaveOverAnEarlierOneKilledAnywhere() = sweep(hadASave = true, setOf(WorkFault.Dies))
    @Test fun aSaveOverAnEarlierOneFailingTwice() = sweep(hadASave = true, setOf(WorkFault.FailsTwice))
    @Test fun aSaveOverAnEarlierOneWhoseCallWorkedAndAnsweredAFailure() = sweep(hadASave = true, setOf(WorkFault.WorksAndFails))
    @Test fun aFirstSaveThatFailsOrIsCancelledAnywhere() = sweep(hadASave = false, EACH_FAILURE_OR_CANCEL)
    @Test fun aFirstSaveKilledAnywhere() = sweep(hadASave = false, setOf(WorkFault.Dies))
    @Test fun aFirstSaveWhoseCallWorkedAndAnsweredAFailure() = sweep(hadASave = false, setOf(WorkFault.WorksAndFails))

    /**
     * The page is written before the record that names it, each whole. Ended between them, the save is told as failed and
     * the newer page is under the earlier record, which holds the earlier posts. An earlier page under a newer record is
     * one kept because the page could not be got or written again, and the record says so.
     */
    @Test fun anEarlierPageUnderANewerRecordIsSaidByTheRecord() =
        sweep(hadASave = true, setOf(WorkFault.Fails, WorkFault.CancelledBefore, WorkFault.Dies)) { run, record ->
            val html = record.rawHtmlPath
            // Its new page could not take its name: whole and recorded, a later start gives it.
            if (html == null) return@sweep assertTrue(record.isHtmlMissing, "the record names no page and does not say so")
            val page = run.fs.snapshot().entries.single { it.key.endsWith("/${record.storageId}/$html") }.value.toByteArray().decodeToString()
            if ("PAGE first" in page && record.title == "second") assertTrue(record.isHtmlMissing, "the record says its page is its own: $page")
        }
}

internal class ThreadPageSaveIntoAFolderFaultSweepTest : ThreadPageSaveFaultSweepCases() {
    override fun locationOf(number: Int) = SaveLocation.Path("/storage/saves-$number")
}

/** A folder of a provider: nothing is swapped in, each file is put beside the earlier one and takes its name. */
internal class ThreadPageSaveIntoAChosenFolderFaultSweepTest : ThreadPageSaveFaultSweepCases() {
    override fun locationOf(number: Int) = SaveLocation.TreeUri("content://tree/saves-$number")
}

/** The save the app makes by itself: the open thread's into its own folder, the background's into a new one. */
internal abstract class ThreadAutoSaveFaultSweepCases : ThreadSaveFaultSweep() {
    protected abstract val index: SweptSavedThreadIndex

    override val runs by lazy { DisturbedRuns(index, everyCut = false) }

    override fun pages() = first.picturesOnly() to second.picturesOnly()

    override fun place(number: Int, hadASave: Boolean) = Place(null, AUTO_SAVE_DIRECTORY, hadASave)

    override fun repository(fs: FaultyFileSystem, place: Place) = SavedThreadRepository(fs, AUTO_SAVE_DIRECTORY)

    private val ownFolder = buildThreadStorageId("b", THREAD)
    private var generations = 0
    private var intoANewFolder = false

    override suspend fun save(fs: FaultyFileSystem, place: Place, page: Page): Result<Told> = runSuspendCatchingPreservingCancellation {
        place.told = null
        val repository = repository(fs, place)
        val named = repository.resolveIndexedStorageId(THREAD, "b")
        // The earlier save is the open thread's, in its own folder.
        val options = if (intoANewFolder && page.title == "second") {
            generations += 1
            ThreadSaveStorageOptions("$ownFolder-$generations", clearExistingOutput = true, seedFromStorageId = named)
        } else ThreadSaveStorageOptions(
            ownFolder, clearExistingOutput = false, reuseExistingMedia = true, pruneUnreferencedExistingMedia = true, seedFromStorageId = named
        )
        var written: SavedThread? = null
        suspend fun index(saved: SavedThread) {
            written = null
            place.told = Told(saved, repository.addThreadToIndex(saved, startedAtMillis = saved.savedAt).isSuccess)
        }
        try {
            ThreadStorageLockRegistry.withFolderOfAnAutoSave(buildThreadStorageLockKey(ownFolder, AUTO_SAVE_DIRECTORY)) {
                service(page, fs).saveThread(
                    THREAD, "b", "may/b", "$WEB/", page.title, null, page.posts, isTruncated = false, baseDirectory = AUTO_SAVE_DIRECTORY,
                    writeMetadata = true, rawHtmlOptions = RawHtmlSaveOptions(enable = false),
                    limits = ThreadSaveLimits(maxParallelDownloads = 1), storageOptions = options,
                    // The index is written once the folder's lock is let go.
                    whenWritten = { written = it }
                )
            }.getOrThrow().let { index(it) }
        } finally {
            // As the screen does for a cancel that came after the record was written.
            written?.let { saved -> withContext(NonCancellable) { index(saved) } }
        }
        checkNotNull(place.told)
    }

    private fun sweepNewFolder(hadASave: Boolean, faults: Set<WorkFault>) {
        intoANewFolder = true
        sweep(hadASave, faults) { run, record ->
            // Nothing told, and no kill: the folder it had begun is gone.
            if (run.seeded.told == null && run.fault != WorkFault.Dies) {
                val folders = run.fs.snapshot().keys.filter { "/$AUTO_SAVE_DIRECTORY/$ownFolder" in it }
                    .map { it.substringAfter("/$AUTO_SAVE_DIRECTORY/").substringBefore('/') }.toSet()
                assertEquals(setOf(record.storageId), folders, "folders no row names")
            }
        }
    }

    @Test fun anAutoSaveIntoItsOwnFolderDisturbedAnywhere() = sweep(hadASave = true, EACH_FAILURE_OR_CANCEL + WorkFault.Dies)
    @Test fun anAutoSaveIntoItsOwnFolderWhoseCallWorkedAndAnsweredAFailure() = sweep(hadASave = true, setOf(WorkFault.WorksAndFails))
    @Test fun aFirstAutoSaveDisturbedAnywhere() = sweep(hadASave = false, EACH_FAILURE_OR_CANCEL + WorkFault.Dies)
    @Test fun anAutoSaveIntoANewFolderDisturbedAnywhere() = sweepNewFolder(hadASave = true, EACH_FAILURE_OR_CANCEL + WorkFault.Dies)
    @Test fun anAutoSaveIntoANewFolderWhoseCallWorkedAndAnsweredAFailure() = sweepNewFolder(hadASave = true, setOf(WorkFault.WorksAndFails))
}

internal class ThreadAutoSaveFaultSweepTest : ThreadAutoSaveFaultSweepCases() {
    override val index = SweptIndexJson()
}

/** The same with the index in the auto-save tables, their calls among the steps. */
@RunWith(RobolectricTestRunner::class)
internal class ThreadAutoSaveFaultSweepRoomTest : ThreadAutoSaveFaultSweepCases() {
    override val index = SweptIndexTables("thread-auto-save-sweep")

    @AfterTest fun closeTables() = index.close()
}
