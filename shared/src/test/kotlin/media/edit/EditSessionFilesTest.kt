package com.valoser.futacha.shared.media.edit

import com.valoser.futacha.shared.media.video.model.MosaicMask
import com.valoser.futacha.shared.ui.media.KeptImageEdit
import com.valoser.futacha.shared.ui.media.openKeptImageEdit
import com.valoser.futacha.shared.util.FaultyFileSystem
import com.valoser.futacha.shared.util.ImageData
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The image editor's session kept in a private folder: the picture and the document come back after the process ends
 * (a fresh holder over the same files), and a failure or a kill at any step of a begin never leaves a part of one to be
 * taken for a session.
 */
class EditSessionFilesTest {
    private val picture = ImageData(ByteArray(300) { it.toByte() }, "photo.jpg")

    @Test fun aSessionComesBackAfterTheProcessEnds() = runBlocking<Unit> {
        val files = FaultyFileSystem()
        val before = EditSessionFiles(files)
        val id = before.begin(picture, "session-1").getOrThrow()
        before.keepDocument(id, "doc-1").getOrThrow()
        before.keepDocument(id, "doc-2").getOrThrow()

        files.restart()
        val after = EditSessionFiles(files)
        assertEquals(0, after.removeAllBut(id).getOrThrow(), "the session the screen still names is kept")
        val kept = assertNotNull(after.read(id).getOrThrow())
        assertContentEquals(picture.bytes, kept.source.bytes)
        assertEquals("photo.jpg", kept.source.fileName)
        assertEquals("doc-2", kept.document)

        after.end(id).getOrThrow()
        assertNull(after.read(id).getOrThrow())
    }

    @Test fun leftoversGoButTheLiveAndTheNamedOnesStay() = runBlocking<Unit> {
        val files = FaultyFileSystem()
        val sessions = EditSessionFiles(files)
        sessions.begin(picture, "old").getOrThrow()
        sessions.begin(picture, "named").getOrThrow()
        val fresh = EditSessionFiles(files)
        fresh.begin(picture, "live").getOrThrow()
        assertEquals(1, fresh.removeAllBut("named").getOrThrow())
        assertNull(fresh.read("old").getOrThrow())
        assertNotNull(fresh.read("named").getOrThrow())
        assertNotNull(fresh.read("live").getOrThrow())
    }

    @Test fun anIdThatIsNoPlainNameReadsNothing() = runBlocking<Unit> {
        val sessions = EditSessionFiles(FaultyFileSystem())
        assertNull(sessions.read("../private").getOrThrow())
        assertTrue(sessions.begin(picture, "../escape").isFailure)
    }

    /** A failure at each step of a begin: either a whole session, or nothing that reads as one. */
    @Test fun aFailureAtAnyStepOfABeginLeavesNoPartOfASession() = runBlocking<Unit> {
        val steps = FaultyFileSystem().let { probe -> EditSessionFiles(probe).begin(picture, "s").getOrThrow(); probe.steps }
        assertTrue(steps >= 2, "the begin made $steps steps")
        for (step in 1..steps) {
            val files = FaultyFileSystem().apply { failAt = step }
            val sessions = EditSessionFiles(files)
            val begun = sessions.begin(picture, "s")
            files.failAt = null
            val kept = sessions.read("s").getOrThrow()
            if (begun.isSuccess) assertContentEquals(picture.bytes, assertNotNull(kept, "step $step").source.bytes)
            else assertNull(kept, "step $step: a failed begin left a session")
        }
    }

    /** A kill at each step of a begin: the next start reads a whole session or none, and its look removes the rest. */
    @Test fun aKillAtAnyStepOfABeginLeavesAWholeSessionOrNone() = runBlocking<Unit> {
        val steps = FaultyFileSystem().let { probe -> EditSessionFiles(probe).begin(picture, "s").getOrThrow(); probe.steps }
        var killed = 0
        for (step in 1..steps) {
            val files = FaultyFileSystem().apply { dieAt = step }
            try { val _ = EditSessionFiles(files).begin(picture, "s") } catch (_: com.valoser.futacha.shared.util.ProcessDied) { }
            if (files.dead) killed++
            files.restart()
            val next = EditSessionFiles(files)
            val kept = next.read("s").getOrThrow()
            if (kept != null) assertContentEquals(picture.bytes, kept.source.bytes, "step $step")
            val _ = next.removeAllBut(null).getOrThrow()
            assertNull(next.read("s").getOrThrow(), "step $step: the look for leftovers removes it")
        }
        assertTrue(killed > 0, "no step was killed")
    }

    /**
     * A begin whose caller is cancelled, before a step or while it runs (the step is done, its answer lost), leaves no
     * part of the session: the caller never gets the id, so nothing would name it or end it, and a whole one stayed
     * until the next start (a form kept two copies of one picture).
     */
    @Test fun aCancelAtAnyStepOfABeginLeavesNoPartOfASession() = runBlocking<Unit> {
        val steps = FaultyFileSystem().let { probe -> EditSessionFiles(probe).begin(picture, "s").getOrThrow(); probe.steps }
        var cancels = 0
        for (step in 1..steps) for (losesAnswer in listOf(false, true)) {
            val files = FaultyFileSystem()
            val sessions = EditSessionFiles(files)
            val caller = launch(start = kotlinx.coroutines.CoroutineStart.LAZY) { val _ = sessions.begin(picture, "s") }
            files.cancelJob = caller
            files.cancelAt = step
            files.cancelLosesAnswer = losesAnswer
            caller.start()
            caller.join()
            if (!files.cancelled) continue
            cancels++
            assertTrue(files.snapshot().keys.none { "/s/" in "$it/" || it.endsWith("/s") },
                "step $step (${if (losesAnswer) "while" else "before"}): ${files.snapshot().keys}")
            assertNull(sessions.read("s").getOrThrow())
        }
        assertTrue(cancels > 0, "no step was cancelled")
    }

    /** Sessions no screen names again go after their days, in a session folder or one folder down; newer ones stay. */
    @Test fun oldSessionsAreAgedOut() = runBlocking<Unit> {
        val files = FaultyFileSystem()
        val now = 10_000_000L
        EditSessionFiles(files, "private/kept/one").begin(picture, EditSessionFiles.newId(now - 9_000)).getOrThrow()
        val fresh = EditSessionFiles(files, "private/kept/one").begin(picture, EditSessionFiles.newId(now - 10)).getOrThrow()
        EditSessionFiles(files, "private/kept/two").begin(picture, EditSessionFiles.newId(now - 9_000)).getOrThrow()
        // A start that brought screens back: one of them may name any of these and not have opened it yet.
        assertEquals(0, EditSessionFiles.removeSessionsOlderThan(files, "private/kept", now - 1_000, savedStateCameBack = true).getOrThrow())
        assertEquals(2, EditSessionFiles.removeSessionsOlderThan(files, "private/kept", now - 1_000, savedStateCameBack = false).getOrThrow())
        assertNotNull(EditSessionFiles(files, "private/kept/one").read(fresh).getOrThrow())
        assertTrue(files.listFiles("private/kept").none { it.endsWith("two") }, "an emptied screen folder goes")

        // Sessions straight under the root (the image editor's).
        val direct = EditSessionFiles(files, "private/direct")
        val old = direct.begin(picture, EditSessionFiles.newId(now - 9_000)).getOrThrow()
        val recent = direct.begin(picture, EditSessionFiles.newId(now - 10)).getOrThrow()
        assertEquals(1, EditSessionFiles.removeSessionsOlderThan(files, "private/direct", now - 1_000, savedStateCameBack = false).getOrThrow())
        assertNull(direct.read(old).getOrThrow())
        assertNotNull(direct.read(recent).getOrThrow())
    }

    @Test fun theDocumentComesBackWhole() {
        val contour = MosaicMask.from { x, y -> (x + y) % 3 == 0 }
        val document = ImageEditDocument(
            strokes = listOf(EditStroke(listOf(EditPoint(.1f, .2f), EditPoint(.3f, .4f)), diameter = .05f, erase = false)),
            regions = listOf(EditRegion(id = 1, bounds = EditBounds(.2f, .2f, .3f, .3f), style = EditStyle.BLACK, label = "顔",
                confidence = .8f, contour = contour, contourMargin = 3, contourUncertain = true)),
            brushBlockFraction = .05f, brushOpacity = .7f, analysed = true, reviewed = false,
        )
        val back = ImageEditDocumentCodec.decode(ImageEditDocumentCodec.encode(document)).getOrThrow()
        assertEquals(document.copy(regions = emptyList()), back.copy(regions = emptyList()))
        val region = back.regions.single()
        assertEquals(document.regions.single().copy(contour = null), region.copy(contour = null))
        assertContentEquals(contour.toBytes(), assertNotNull(region.contour).toBytes())
    }

    @Test fun aDamagedOrInvalidDocumentIsAFailureNeverAnEmptyEdit() {
        assertTrue(ImageEditDocumentCodec.decode("").isFailure)
        assertTrue(ImageEditDocumentCodec.decode("{\"v\":1}").isFailure)
        assertTrue(ImageEditDocumentCodec.decode("{\"v\":2,\"strokes\":[],\"regions\":[],\"bbf\":0.04,\"bo\":1,\"an\":false,\"rv\":false}").isFailure)
        // A brush size outside what an edit may hold.
        assertTrue(ImageEditDocumentCodec.decode("{\"v\":1,\"strokes\":[],\"regions\":[],\"bbf\":9,\"bo\":1,\"an\":false,\"rv\":false}").isFailure)
        val blank = ImageEditDocumentCodec.encode(ImageEditDocument())
        assertEquals(ImageEditDocument(), ImageEditDocumentCodec.decode(blank).getOrThrow())
    }

    /** Every field of a picture comes back: a kept drawing came back as a photo, which some boards refuse. */
    @Test fun aKeptDrawingComesBackADrawing() = runBlocking<Unit> {
        for (drawn in listOf(true, false)) {
            val files = FaultyFileSystem()
            val id = EditSessionFiles(files).begin(ImageData(picture.bytes, "tegaki.png", isHandwriting = drawn), "s").getOrThrow()
            files.restart()
            val back = assertNotNull(EditSessionFiles(files).read(id).getOrThrow()).source
            assertEquals(drawn, back.isHandwriting)
            assertEquals("tegaki.png", back.fileName)
            assertContentEquals(picture.bytes, back.bytes)
        }
    }

    /** The days count from the last keep or opening: an old session worked on today stays. */
    @Test fun aSessionUsedTodayStaysHoweverLongAgoItWasBegun() = runBlocking<Unit> {
        val real = FaultyFileSystem()
        var now = 1_000L
        val times = mutableMapOf<String, Long>()
        val files = object : com.valoser.futacha.shared.util.FileSystem by real {
            override suspend fun writeString(path: String, content: String): Result<Unit> = real.writeString(path, content).onSuccess { times[path] = now }
            override suspend fun lastModifiedMillis(path: String): Long? = times[path]
        }
        val sessions = EditSessionFiles(files, "private/direct")
        val edited = sessions.begin(picture, EditSessionFiles.newId(1_000)).getOrThrow()
        val opened = sessions.begin(picture, EditSessionFiles.newId(1_000)).getOrThrow()
        val left = sessions.begin(picture, EditSessionFiles.newId(1_000)).getOrThrow()
        now = 9_000
        sessions.keepDocument(edited, "doc").getOrThrow()
        assertNotNull(sessions.read(opened).getOrThrow())
        assertEquals(1, EditSessionFiles.removeSessionsOlderThan(files, "private/direct", 5_000, savedStateCameBack = false).getOrThrow())
        assertNotNull(sessions.read(edited).getOrThrow())
        assertNotNull(sessions.read(opened).getOrThrow())
        assertNull(sessions.read(left).getOrThrow())
    }

    /** What the editor is told of a kept session: whole, none, or not opened; never an empty edit for a damaged one. */
    @Test fun aSessionThatCannotBeOpenedIsNeverAnEmptyEdit() = runBlocking<Unit> {
        val files = FaultyFileSystem()
        val sessions = EditSessionFiles(files)
        assertTrue(openKeptImageEdit(sessions, "none") is KeptImageEdit.Nothing)
        val id = sessions.begin(picture, "s").getOrThrow()
        assertNull((openKeptImageEdit(sessions, id) as KeptImageEdit.Whole).document, "no edit yet")
        val text = ImageEditDocumentCodec.encode(ImageEditDocument(regions = listOf(EditRegion(1))))
        sessions.keepDocument(id, text).getOrThrow()
        assertEquals(1, (openKeptImageEdit(sessions, id) as KeptImageEdit.Whole).document?.regions?.size)
        for (length in listOf(0, 1, text.length / 2, text.length - 1)) {
            sessions.keepDocument(id, text.substring(0, length)).getOrThrow()
            assertTrue(openKeptImageEdit(sessions, id) is KeptImageEdit.NotOpened, "cut at $length")
            assertNotNull(sessions.read(id).getOrThrow(), "it stays kept")
        }
    }
}
