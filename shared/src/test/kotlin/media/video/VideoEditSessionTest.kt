package com.valoser.futacha.shared.media.video

import com.valoser.futacha.shared.media.video.model.MosaicAnalysisIssue
import com.valoser.futacha.shared.media.video.model.MosaicBounds
import com.valoser.futacha.shared.media.video.model.MosaicDocument
import com.valoser.futacha.shared.media.video.model.MosaicDocumentCodec
import com.valoser.futacha.shared.media.video.model.MosaicKeyframe
import com.valoser.futacha.shared.media.video.model.MosaicMask
import com.valoser.futacha.shared.media.video.model.MosaicMaskKeyframe
import com.valoser.futacha.shared.media.video.model.MosaicRegion
import com.valoser.futacha.shared.media.video.model.MosaicReview
import com.valoser.futacha.shared.media.video.model.MosaicShape
import com.valoser.futacha.shared.media.video.model.MosaicStyle
import com.valoser.futacha.shared.media.video.model.MosaicTrajectory
import com.valoser.futacha.shared.util.AbandonedSessions
import com.valoser.futacha.shared.util.FaultyFileSystem
import com.valoser.futacha.shared.util.ProcessDied
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A video edit kept in its work folder comes back after the process ends; a failure or a kill at any step of a keep
 * leaves the previous whole edit or none, never a part; the sweep of earlier processes leaves a kept folder; a kept edit
 * no screen names again goes after its days.
 */
class VideoEditSessionTest {
    private val root = "cache"
    private val folder = "$root/device-video-1000-abc"

    private suspend fun FaultyFileSystem.importedCopy() {
        writeBytes("$folder/input.mp4", ByteArray(64) { it.toByte() }).getOrThrow()
        writeBytes("$folder/edited.mp4", ByteArray(8)).getOrThrow()
    }

    private fun document(): MosaicDocument {
        val trajectory = MosaicTrajectory.Builder().apply {
            add(0, MosaicBounds.DEFAULT); add(40_000, MosaicBounds(.4f, .4f, .3f, .3f), uncertain = true)
        }.build()
        val region = MosaicRegion(
            id = "r1", shape = MosaicShape.ELLIPSE, startUs = 0, endUs = 1_000_000, blockFraction = .05f, interpolate = false,
            keyframes = listOf(MosaicKeyframe(0, MosaicBounds.DEFAULT), MosaicKeyframe(500_000, MosaicBounds(.6f, .5f, .2f, .2f))),
            trajectory = trajectory, label = "顔", darkness = .3f, style = MosaicStyle.BLACK,
            masks = listOf(MosaicMaskKeyframe(0, MosaicMask.from { x, y -> x == y }), MosaicMaskKeyframe(40_000, null)), maskMargin = 4,
        )
        return MosaicDocument(listOf(region), MosaicReview(0, 1_000_000, 25, "全体", listOf(MosaicAnalysisIssue(1, 2, "暗い")), confirmed = true))
    }

    @Test fun theDocumentComesBackWhole() {
        val original = document()
        val back = MosaicDocumentCodec.decode(MosaicDocumentCodec.encode(original)).getOrThrow()
        val (a, b) = original.regions.single() to back.regions.single()
        assertEquals(a.copy(trajectory = null, masks = emptyList()), b.copy(trajectory = null, masks = emptyList()))
        assertEquals(original.review, back.review)
        val t = assertNotNull(b.trajectory)
        assertEquals(2, t.size)
        assertEquals(a.trajectory!!.boundsAtIndex(1), t.boundsAtIndex(1))
        assertTrue(t.uncertainAt(1))
        assertContentEquals(a.masks[0].mask!!.toBytes(), assertNotNull(b.masks[0].mask).toBytes())
        assertNull(b.masks[1].mask)
        assertTrue(MosaicDocumentCodec.decode("{\"v\":1}").isFailure, "damaged is no empty edit")
        assertTrue(MosaicDocumentCodec.decode("not json").isFailure)
        assertEquals(MosaicDocument(), MosaicDocumentCodec.decode(MosaicDocumentCodec.encode(MosaicDocument())).getOrThrow())
    }

    @Test fun aKeptEditComesBackAfterTheProcessEnds() = runBlocking<Unit> {
        val files = FaultyFileSystem().apply { importedCopy() }
        val output = EditedVideo.keptIn(files.resolveAbsolutePath(folder), "edited.mp4")!!
        VideoEditSession.keep(files, folder, "input.mp4", "clip.mp4", "doc-1", output).getOrThrow()
        files.restart()
        val kept = assertNotNull(VideoEditSession.read(files, folder).getOrThrow())
        assertEquals("input.mp4", kept.fileName)
        assertEquals("clip.mp4", kept.displayName)
        assertEquals("doc-1", kept.document)
        assertEquals(output, kept.output)
        assertNull(VideoEditSession.read(files, "$root/../elsewhere").getOrThrow(), "a folder that is no edit's reads nothing")
    }

    /** A failure or a kill at each step of a second keep: the first edit or the second, whole; never a part. */
    @Test fun aFailureOrAKillAtAnyStepOfAKeepLeavesAWholeEdit() = runBlocking<Unit> {
        val steps = FaultyFileSystem().let { probe ->
            probe.importedCopy()
            val before = probe.steps
            VideoEditSession.keep(probe, folder, "input.mp4", "clip.mp4", "doc-2", null).getOrThrow()
            probe.steps - before
        }
        var faults = 0
        for (step in 1..steps) for (kill in listOf(false, true)) {
            val files = FaultyFileSystem().apply { importedCopy() }
            VideoEditSession.keep(files, folder, "input.mp4", "clip.mp4", "doc-1", null).getOrThrow()
            val at = files.steps + step
            if (kill) files.dieAt = at else files.failAt = at
            try { val _ = VideoEditSession.keep(files, folder, "input.mp4", "clip.mp4", "doc-2", null) } catch (_: ProcessDied) { }
            if (files.failed != null || files.dead) faults++
            files.restart(); files.failAt = null
            val kept = assertNotNull(VideoEditSession.read(files, folder).getOrThrow(), "step $step kill=$kill")
            assertTrue(kept.document == "doc-1" || kept.document == "doc-2", "step $step kill=$kill: ${kept.document}")
        }
        assertTrue(faults > 0, "no fault was made")
    }

    /** A failure or a kill at each step of the first keep: a whole edit or none (the mark is written last). */
    @Test fun aFailureOrAKillAtAnyStepOfTheFirstKeepLeavesAWholeEditOrNone() = runBlocking<Unit> {
        val steps = FaultyFileSystem().let { probe ->
            probe.importedCopy()
            val before = probe.steps
            VideoEditSession.keep(probe, folder, "input.mp4", "clip.mp4", "doc", null).getOrThrow()
            probe.steps - before
        }
        for (step in 1..steps) for (kill in listOf(false, true)) {
            val files = FaultyFileSystem().apply { importedCopy() }
            val at = files.steps + step
            if (kill) files.dieAt = at else files.failAt = at
            try { val _ = VideoEditSession.keep(files, folder, "input.mp4", "clip.mp4", "doc", null) } catch (_: ProcessDied) { }
            files.restart(); files.failAt = null
            val kept = VideoEditSession.read(files, folder).getOrThrow()
            if (kept != null) assertEquals("doc", kept.document, "step $step kill=$kill")
        }
    }

    @Test fun theSweepOfEarlierProcessesLeavesAKeptEdit() = runBlocking<Unit> {
        val files = FaultyFileSystem().apply { importedCopy() }
        files.writeBytes("$root/device-video-2000-def/input.mp4", ByteArray(16)).getOrThrow()
        VideoEditSession.keep(files, folder, "input.mp4", "clip.mp4", "doc", null).getOrThrow()
        AbandonedSessions("test") { it.matches(Regex("device-video-[0-9]+-[0-9a-z]+")) }.beforeFirstSession(files, root) {}
        assertNotNull(VideoEditSession.read(files, folder).getOrThrow())
        assertTrue(!files.exists("$root/device-video-2000-def"), "an earlier process's plain folder goes")
    }

    @Test fun aKeptEditNoScreenNamesGoesAfterItsDays() = runBlocking<Unit> {
        val files = FaultyFileSystem().apply { importedCopy() }
        VideoEditSession.keep(files, folder, "input.mp4", "clip.mp4", "doc", null).getOrThrow()
        assertEquals(0, VideoEditSession.removeKeptOlderThan(files, root, cutoffMillis = 500, named = null).getOrThrow())
        // The screen's own edit it could not open stays however old it is: the person may still try again.
        assertEquals(0, VideoEditSession.removeKeptOlderThan(files, root, cutoffMillis = 5_000, named = folder).getOrThrow())
        assertEquals("doc", VideoEditSession.read(files, folder).getOrThrow()?.document)
        assertEquals(1, VideoEditSession.removeKeptOlderThan(files, root, cutoffMillis = 5_000, named = null).getOrThrow())
        assertNull(VideoEditSession.read(files, folder).getOrThrow())
    }

    /** The days count from the last keep or opening, not from when the video was picked: the open edit went. */
    @Test fun anEditWorkedOnTodayStaysHoweverLongAgoItWasBegun() = runBlocking<Unit> {
        val real = FaultyFileSystem().apply { importedCopy() }
        var now = 1_000L
        val times = mutableMapOf<String, Long>()
        val files = object : com.valoser.futacha.shared.util.FileSystem by real {
            override suspend fun writeBytes(path: String, bytes: ByteArray): Result<Unit> = real.writeBytes(path, bytes).onSuccess { times[path] = now }
            override suspend fun lastModifiedMillis(path: String): Long? = times[path]
        }
        VideoEditSession.keep(files, folder, "input.mp4", "clip.mp4", "doc", null).getOrThrow()
        now = 9_000
        VideoEditSession.openedAgain(files, folder).getOrThrow()
        assertEquals(0, VideoEditSession.removeKeptOlderThan(files, root, cutoffMillis = 5_000, named = null).getOrThrow())
        assertEquals("doc", VideoEditSession.read(files, folder).getOrThrow()?.document)
        assertEquals(1, VideoEditSession.removeKeptOlderThan(files, root, cutoffMillis = 10_000, named = null).getOrThrow())
    }

    @Test fun onlyAnEditsFolderIsGivenUp() = runBlocking<Unit> {
        val files = FaultyFileSystem().apply { importedCopy() }
        files.writeBytes("$root/other/file", ByteArray(1)).getOrThrow()
        assertTrue(VideoEditSession.discard(files, "$root/other").isFailure)
        assertTrue(files.exists("$root/other/file"))
        VideoEditSession.discard(files, folder).getOrThrow()
        assertTrue(!files.exists("$folder/input.mp4"))
    }
}
