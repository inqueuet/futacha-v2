package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.repo.aimoge.AimogePendingExtras
import com.valoser.futacha.shared.ui.toshiaki.applyCompatPickedPictures
import com.valoser.futacha.shared.ui.toshiaki.applyCompatPreparedPictures
import com.valoser.futacha.shared.ui.toshiaki.locateCompatPickedPictures
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Owner 2026-12-07 (external review 12-07): a multiple pick held up to 10 pictures of 32 MB in memory together. The
 * pictures now wait in temp files, are read one at a time, and the files go when the pick ends.
 */
class PickedPictureTest {
    private val directory: File = Files.createTempDirectory("picked-pictures").toFile()

    @AfterTest fun clean() {
        AimogePendingExtras.clearAll()
        directory.deleteRecursively()
    }

    private fun img(n: Int) = ImageData(ByteArray(4096) { (it * n).toByte() }, "p$n.jpg")
    private fun files() = directory.listFiles().orEmpty().toList()
    private val asIs: suspend (ImageData) -> Result<SanitizedAttachment> = { Result.success(SanitizedAttachment.forTest(it)) }

    @Test fun aStagedPictureReadsBackTheSameBytesAndName() = runBlocking<Unit> {
        val picture = PickedPicture.stage(directory, img(3))
        assertEquals(1, files().size)
        val read = picture.read()
        assertContentEquals(img(3).bytes, read.bytes)
        assertEquals("p3.jpg", read.fileName)
        assertEquals("p3.jpg", picture.fileName)
        assertFalse(picture.isHandwriting)
        assertFalse(read.isHandwriting)
    }

    @Test fun aStashedAttachmentReadsBackTheSameAttachment() = runBlocking<Unit> {
        val drawn = SanitizedAttachment.forTest(ImageData(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47), "drawing.png", true))
        val stashed = SanitizedAttachment.Stashed.of(drawn, directory)
        assertTrue(stashed.isHandwriting)
        assertEquals("drawing.png", stashed.fileName)
        // Bytes, name, handwriting flag and policy (ImageData compares its array by identity, so field by field).
        val read = stashed.read()
        assertContentEquals(drawn.bytes, read.bytes)
        assertEquals("drawing.png", read.fileName)
        assertTrue(read.isHandwriting)
        assertEquals(drawn.policy, read.policy)
    }

    @Test fun aDiscardedPictureIsDeletedAndCannotBeRead() = runBlocking<Unit> {
        val picture = PickedPicture.stage(directory, img(1))
        val stashed = SanitizedAttachment.Stashed.of(SanitizedAttachment.forTest(img(2)), directory)
        assertEquals(2, files().size)
        picture.discard()
        stashed.discard()
        assertTrue(files().isEmpty())
        assertFailsWith<Exception> { picture.read() }
        assertFailsWith<Exception> { stashed.read() }
    }

    @Test fun theSweepDeletesOnlyFilesLeftFromAnEarlierPick() = runBlocking<Unit> {
        val fresh = PickedPicture.stage(directory, img(2))
        val now = System.currentTimeMillis()
        // A file a killed pick left two hours ago.
        val stale = File(directory, "pick-stale.bin").apply { writeBytes(byteArrayOf(1)); setLastModified(now - 2 * PICKED_PICTURE_STALE_MILLIS) }
        assertEquals(1, PickedPicture.sweep(directory, nowMillis = now))
        assertFalse(stale.exists())
        assertContentEquals(img(2).bytes, fresh.read().bytes, "a pick still running keeps its pictures")
    }

    @Test fun aPickReadsAndUploadsOnePictureAtATimeAndLeavesNoFiles() = runBlocking<Unit> {
        val events = mutableListOf<String>()
        val picked = listOf(img(1), img(2), img(3), img(4)).staged(directory)
        assertEquals(4, files().size)
        var attached: ImageData? = null
        val message = applyCompatPickedPictures(
            picked, current = null, attachmentAllowed = true, isAimoge = false, boardUrl = "https://may.2chan.net/b/futaba.php",
            setAttachment = { attached = it; events += "attach ${it.fileName}"; true },
            upload = { events += "upload ${it.fileName}"; it.fileName },
            appendName = { true }, prepareExtra = asIs,
            prepareUpload = { events += "read ${it.fileName}"; Result.success(SanitizedAttachment.forTest(it)) }, isLatest = { true }
        )
        assertContentEquals(img(1).bytes, attached?.bytes)
        assertEquals(
            listOf("attach p1.jpg", "read p2.jpg", "upload p2.jpg", "read p3.jpg", "upload p3.jpg", "read p4.jpg", "upload p4.jpg"),
            events,
            message
        )
        assertTrue(files().isEmpty(), "the pick's files go when it ends: ${files()}")
    }

    @Test fun aPickThatFailsStillLeavesNoFiles() = runBlocking<Unit> {
        val picked = listOf(img(1), img(2)).staged(directory)
        assertFailsWith<IllegalStateException> {
            applyCompatPickedPictures(
                picked, current = null, attachmentAllowed = true, isAimoge = false, boardUrl = "",
                setAttachment = { error("the form failed") }, upload = { it.fileName }, appendName = { true },
                prepareExtra = asIs, prepareUpload = asIs, isLatest = { true }
            )
        }
        assertTrue(files().isEmpty())
    }

    // としあき(仮): every picture loses its place first, one at a time; one that cannot fails the pick, as before.
    @Test fun toshiakisPickLocatesOneAtATimeAndAFailureLeavesNoFiles() = runBlocking<Unit> {
        // The second picture cannot be read (its file is gone): the pick fails and the first one's file goes too.
        val failing = listOf(ImageData(byteArrayOf(1, 2, 3), "a.bin"), ImageData(byteArrayOf(4, 5, 6), "b.bin")).staged(directory)
        failing[1].discard()
        assertFailsWith<Exception> { locateCompatPickedPictures(failing) }
        assertTrue(files().isEmpty(), "nothing is left: ${files()}")

        val picked = listOf(ImageData(byteArrayOf(1, 2, 3), "a.bin"), ImageData(byteArrayOf(4, 5, 6), "b.bin")).staged(directory)
        val located = locateCompatPickedPictures(picked)
        assertEquals(listOf("a.bin", "b.bin"), located.map { it.fileName })
        assertEquals(2, files().size, "only the located ones wait")
        val uploaded = mutableListOf<String>()
        applyCompatPreparedPictures(
            located, current = SanitizedAttachment.forTest(img(9)), attachmentAllowed = true, isAimoge = false,
            boardUrl = "https://may.2chan.net/b/futaba.php", setAttachment = { true }, upload = { uploaded += it.fileName; it.fileName },
            appendName = { true }, isLatest = { true }
        )
        assertEquals(listOf("a.bin", "b.bin"), uploaded)
        assertTrue(files().isEmpty())
    }
}
