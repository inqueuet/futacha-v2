package com.valoser.futacha.shared.media.video

import com.valoser.futacha.shared.media.*
import com.valoser.futacha.shared.media.edit.EditRaster
import com.valoser.futacha.shared.media.video.model.*
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.util.*
import kotlinx.coroutines.*
import kotlin.test.*

class VideoEditExportTest {
    @Test fun temporalEllipseBlackCoverAndOverlappingMosaicNeverRevealOriginal(): Unit = runBlocking {
        val input = EditRaster(100, 100, IntArray(10_000) { 0xffeeeeee.toInt() })
        val cover = MosaicRegion("black", shape = MosaicShape.ELLIPSE, startUs = 100, endUs = 200, style = MosaicStyle.BLACK,
            keyframes = listOf(MosaicKeyframe(0, MosaicBounds(.5f, .5f, .6f, .6f))))
        val mosaic = cover.copy(id = "mosaic", style = MosaicStyle.PIXELATE, darkness = .1f)
        for (regions in listOf(listOf(cover, mosaic), listOf(mosaic, cover))) {
            val doc = MosaicDocument(regions)
            assertContentEquals(input.argb, renderVideoPreview(input, doc, 99).argb)
            assertContentEquals(input.argb, renderVideoPreview(input, doc, 200).argb)
            val pixels = renderVideoPreview(input, doc, 100).argb
            assertEquals(0xff000000.toInt(), pixels[50 * 100 + 50])
            assertEquals(0xffeeeeee.toInt(), pixels[21 * 100 + 21]) // rectangle corner is outside the ellipse.
        }
    }
    @Test fun motionUsesActualTimestampAndPreservesUncoveredPixels(): Unit = runBlocking {
        val input = EditRaster(100, 100, IntArray(10_000) { 0xffffffff.toInt() })
        val region = MosaicRegion("moving", endUs = 400, style = MosaicStyle.BLACK,
            keyframes = listOf(MosaicKeyframe(0, MosaicBounds(.2f, .5f, .2f, .2f)), MosaicKeyframe(300, MosaicBounds(.8f, .5f, .2f, .2f))))
        val image = renderVideoPreview(input, MosaicDocument(listOf(region)), 150)
        assertEquals(0xff000000.toInt(), image.argb[50 * 100 + 50])
        assertEquals(0xffffffff.toInt(), image.argb[50 * 100 + 20])
        assertContentEquals(IntArray(10_000) { 0xffffffff.toInt() }, input.argb)
    }
    @Test fun invalidOrUnreviewedVideoCannotStartExport() {
        val info = VideoEditInfo(100, 100, buildVideoFrameIndex(listOf(0, 100), 200), false, false, 0)
        assertFailsWith<IllegalArgumentException> { validateVideoEditDocument(MosaicDocument(), info) }
        val valid = MosaicDocument(listOf(MosaicRegion("one", endUs = 200)))
        validateVideoEditDocument(valid, info)
        assertFailsWith<IllegalArgumentException> { validateVideoEditDocument(valid, info.copy(hdr = true)) }
        assertFailsWith<IllegalArgumentException> { validateVideoEditDocument(valid.copy(regions = listOf(MosaicRegion("one", endUs = 300))), info) }
    }
    private suspend fun source(fs: FileSystem, gate: MediaFeatureGate): VideoEditSource {
        val bytes = byteArrayOf(0, 0, 0, 24) + "ftypisom".encodeToByteArray()
        var position = 0
        return VideoEditSource.import(fs, "/virtual/videos", "phone.mov", object : FileReadSource {
            override suspend fun read(out: ByteArray, offset: Int, length: Int): Int {
                if (position == bytes.size) return -1
                val count = minOf(length, bytes.size - position); bytes.copyInto(out, offset, position, position + count); position += count; return count
            }
        }, gate, gate.permit(MediaFeature.VIDEO_EDITOR)!!, null)
    }
    @Test fun savingOnlyCopiesOwnedOutputAndKeepsOriginalUnchanged(): Unit = runBlocking {
        val fs = InMemoryFileSystem(); val gate = MediaFeatureGate().apply { update(MediaFeatureSettings(videoEditorEnabled = true)) }
        val source = source(fs, gate); val target = SaveLocation.Path("saved")
        try {
            val original = fs.readBytes(source.path).getOrThrow()
            val output = EditedVideo.keptIn(source.path.substringBeforeLast('/'), "edited-123-abc.mp4")!!
            val payload = ByteArray(600_000) { (it % 251).toByte() }; fs.writeBytes(output.path, payload).getOrThrow()
            val path = saveEditedVideo(source, fs, output, target, whenWritten = {})
            assertContentEquals(payload, fs.readBytes(target, path).getOrThrow())
            assertContentEquals(original, fs.readBytes(source.path).getOrThrow())
            assertFailsWith<IllegalArgumentException> { saveEditedVideo(source, fs, EditedVideo.keptIn("/foreign", "edited-123-abc.mp4")!!, target, whenWritten = {}) }
            gate.update(MediaFeatureSettings.Disabled)
            assertFailsWith<IllegalStateException> { saveEditedVideo(source, fs, output, target, whenWritten = {}) }
            source.close()
            assertContentEquals(payload, fs.readBytes(target, path).getOrThrow())
        } finally { source.close() }
    }
    @Test fun disablingDuringDestinationCopyRemovesPartialOutput(): Unit = runBlocking {
        val fs = InMemoryFileSystem(); val gate = MediaFeatureGate().apply { update(MediaFeatureSettings(videoEditorEnabled = true)) }
        val source = source(fs, gate); val target = SaveLocation.Path("saved")
        val name = "edited-124-abc.mp4"; val output = EditedVideo.keptIn(source.path.substringBeforeLast('/'), "$name")!!
        fs.writeBytes(output.path, ByteArray(600_000) { 12 }).getOrThrow()
        val cancelling = object : FileSystem by fs {
            override suspend fun writeByteStream(location: SaveLocation, relativePath: String, block: suspend (FileWriteSink) -> Unit): Result<Unit> =
                fs.writeByteStream(location, relativePath) { sink -> block(object : FileWriteSink {
                    override suspend fun write(bytes: ByteArray, offset: Int, length: Int) {
                        sink.write(bytes, offset, length); gate.update(MediaFeatureSettings.Disabled)
                    }
                }) }
        }
        try {
            assertFails { saveEditedVideo(source, cancelling, output, target, whenWritten = {}) }
            assertTrue(fs.listFiles(target, "edited_videos").isEmpty())
            assertTrue(fs.exists(source.path))
        } finally { source.close() }
    }
    /**
     * A save cancelled just as the video takes its name is told to the editor: the file is there, and the editor used to
     * say nothing of it (the read's way back from its thread ended the call with the cancel). The read runs on another
     * thread here, as it does on a device.
     */
    @Test fun aCancelAsTheVideoTakesItsNameStillTellsTheSavedVideo(): Unit = runBlocking {
        val fs = InMemoryFileSystem(); val gate = MediaFeatureGate().apply { update(MediaFeatureSettings(videoEditorEnabled = true)) }
        val source = source(fs, gate); val target = SaveLocation.Path("saved")
        val output = EditedVideo.keptIn(source.path.substringBeforeLast('/'), "edited-127-abc.mp4")!!
        fs.writeBytes(output.path, ByteArray(1000) { 7 }).getOrThrow()
        var caller: kotlinx.coroutines.Job? = null
        val cancelAtTheName = object : FileSystem by fs {
            override suspend fun <T> readByteStream(path: String, block: suspend (com.valoser.futacha.shared.util.FileReadSource) -> T): Result<T> =
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { fs.readByteStream(path, block) }
            override suspend fun renameIfAbsent(base: SaveLocation, fromRelative: String, toRelative: String) =
                fs.renameIfAbsent(base, fromRelative, toRelative).also { requireNotNull(caller).cancel() }
        }
        var told: String? = null
        var endedWithTheCancel = false
        try {
            val job = launch {
                try { val _ = saveEditedVideo(source, cancelAtTheName, output, target, whenWritten = { told = it }) }
                catch (cancelled: kotlinx.coroutines.CancellationException) { endedWithTheCancel = true; throw cancelled }
            }
            caller = job
            job.join()
            assertTrue(endedWithTheCancel, "the save's answer reached the caller; the test did not reach the case")
            val path = assertNotNull(told, "the video took its name and the editor was not told")
            assertEquals(1000, fs.readBytes(target, path).getOrThrow().size)
        } finally { source.close() }
    }
    /** Saving the same edit again never touches the file saved before: a failed retry leaves it, a good one goes beside it. */
    @Test fun savingAgainKeepsTheEarlierSave(): Unit = runBlocking {
        val fs = InMemoryFileSystem(); val gate = MediaFeatureGate().apply { update(MediaFeatureSettings(videoEditorEnabled = true)) }
        val source = source(fs, gate); val target = SaveLocation.Path("saved")
        try {
            val output = EditedVideo.keptIn(source.path.substringBeforeLast('/'), "edited-125-abc.mp4")!!
            fs.writeBytes(output.path, byteArrayOf(1, 2, 3)).getOrThrow()
            val first = saveEditedVideo(source, fs, output, target, whenWritten = {})
            val failing = object : FileSystem by fs {
                override suspend fun createDirectory(location: SaveLocation, relativePath: String): Result<Unit> =
                    Result.failure(java.io.IOException("simulated directory error"))
            }
            assertFailsWith<java.io.IOException> { saveEditedVideo(source, failing, output, target, whenWritten = {}) }
            assertContentEquals(byteArrayOf(1, 2, 3), fs.readBytes(target, first).getOrThrow())
            // A failure while writing removes only the new file.
            val breaking = object : FileSystem by fs {
                override suspend fun writeByteStream(location: SaveLocation, relativePath: String, block: suspend (FileWriteSink) -> Unit): Result<Unit> =
                    fs.writeByteStream(location, relativePath) { sink -> sink.write(byteArrayOf(9)); throw java.io.IOException("simulated write error") }
            }
            assertFails { saveEditedVideo(source, breaking, output, target, whenWritten = {}) }
            assertContentEquals(byteArrayOf(1, 2, 3), fs.readBytes(target, first).getOrThrow())
            assertEquals(listOf(first.substringAfterLast('/')), fs.listFiles(target, "edited_videos"))
            // A lookup that wrongly says every name is free, and a read that fails: the earlier save is still there.
            val unsure = object : FileSystem by fs {
                override suspend fun exists(base: SaveLocation, relativePath: String): Boolean = false
                override suspend fun <T> readByteStream(path: String, block: suspend (FileReadSource) -> T): Result<T> =
                    Result.failure(java.io.IOException("simulated read error"))
            }
            assertFails { saveEditedVideo(source, unsure, output, target, whenWritten = {}) }
            assertContentEquals(byteArrayOf(1, 2, 3), fs.readBytes(target, first).getOrThrow())
            assertEquals(listOf(first.substringAfterLast('/')), fs.listFiles(target, "edited_videos"))
            val second = saveEditedVideo(source, fs, output, target, whenWritten = {})
            assertNotEquals(first, second)
            assertContentEquals(byteArrayOf(1, 2, 3), fs.readBytes(target, first).getOrThrow())
            assertContentEquals(byteArrayOf(1, 2, 3), fs.readBytes(target, second).getOrThrow())
        } finally { source.close() }
    }

    /** Where files can be renamed, the save ends under the plain name, or the next free one; nothing is replaced. */
    @Test fun aWholeSaveTakesTheFirstFreePlainName(): Unit = runBlocking {
        val fs = InMemoryFileSystem(); val gate = MediaFeatureGate().apply { update(MediaFeatureSettings(videoEditorEnabled = true)) }
        val source = source(fs, gate); val target = SaveLocation.Path("saved")
        try {
            val output = EditedVideo.keptIn(source.path.substringBeforeLast('/'), "edited-126-abc.mp4")!!
            fs.writeBytes(output.path, byteArrayOf(4, 5)).getOrThrow()
            assertEquals("edited_videos/edited-126-abc.mp4", saveEditedVideo(source, fs, output, target, whenWritten = {}))
            assertEquals("edited_videos/edited-126-abc-2.mp4", saveEditedVideo(source, fs, output, target, whenWritten = {}))
            assertEquals(setOf("edited-126-abc.mp4", "edited-126-abc-2.mp4"), fs.listFiles(target, "edited_videos").toSet())
        } finally { source.close() }
    }

    /** From the name the export itself makes to the file in the person's folder: a hand-written name hid that none was saved. */
    @Test fun everyNameAnExportMakesIsSaved(): Unit = runBlocking {
        val fs = InMemoryFileSystem(); val gate = MediaFeatureGate().apply { update(MediaFeatureSettings(videoEditorEnabled = true)) }
        val source = source(fs, gate); val target = SaveLocation.Path("saved")
        val folder = java.nio.file.Files.createTempDirectory("futacha-edited-names").toFile()
        try {
            // The first of a millisecond, the numbered ones after it, and those with letters once the numbers are used up.
            val made = List(12) { EditedVideo.reserve(folder, nowMillis = 1_766_400_000_000) }
            assertEquals(12, made.map { it.name }.toSet().size)
            made.forEachIndexed { i, exported ->
                val output = EditedVideo.keptIn(source.path.substringBeforeLast('/'), exported.name)!!
                fs.writeBytes(output.path, byteArrayOf(i.toByte(), 9)).getOrThrow()
                val saved = saveEditedVideo(source, fs, output, target, whenWritten = {})
                assertContentEquals(byteArrayOf(i.toByte(), 9), fs.readBytes(target, saved).getOrThrow(), exported.name)
            }
        } finally { source.close(); folder.deleteRecursively() }
    }

    @Test fun aNameThatIsNoVideoOfTheFolderIsNoExportResult() {
        for (name in listOf("../other/edited-1.mp4", "a/b.mp4", "..", ".mp4", "document.json", "")) assertEquals(null, EditedVideo.keptIn("/work", name), name)
    }
}
