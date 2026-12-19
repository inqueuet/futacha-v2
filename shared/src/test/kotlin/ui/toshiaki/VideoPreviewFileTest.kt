package com.valoser.futacha.shared.ui.toshiaki

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Each video preview has a file of its own, complete before it is named, and keeps the extension the player's type is
 * taken from. Before, a second preview of the same video wrote over the file the player read (one name from the bytes'
 * hash), and a long name lost its extension.
 */
class VideoPreviewFileTest {
    private val directory = Files.createTempDirectory("preview").toFile()

    @Test fun aSecondPreviewOfTheSameVideoLeavesTheFirstWhole() {
        val video = ByteArray(10_000) { it.toByte() }
        val first = writeCompatPreviewFile(directory, "a.mp4", video)
        val second = writeCompatPreviewFile(directory, "a.mp4", video.copyOf(10))
        assertNotEquals(first, second)
        assertContentEquals(video, first.readBytes(), "the first preview is not written over")
        assertEquals("a.mp4", first.name)
        assertTrue(directory.walk().none { it.name == ".writing" }, "nothing half written is named or left")
    }

    @Test fun aLongNameKeepsTheExtensionThePlayersTypeComesFrom() {
        for (name in listOf("x".repeat(300) + ".mp4", "動画".repeat(100) + ".webm", "😀".repeat(80) + ".MOV", "a.mp4")) {
            val made = videoPreviewFileName(name)
            assertTrue(made.length <= 120, made)
            assertEquals(name.substringAfterLast('.'), made.substringAfterLast('.'), name)
            assertNotEquals("video/*", videoPreviewMimeType(made), name)
        }
        assertEquals("video/*", videoPreviewMimeType(videoPreviewFileName("x".repeat(300) + ".bin")))
        assertEquals("video.bin", videoPreviewFileName(""))
        assertEquals("_mp4", videoPreviewFileName("。mp4"))
    }

    @Test fun onlyTheNewestPreviewsAreKept() {
        File(directory, "123-old.mp4").writeBytes(byteArrayOf(1)) // an earlier version's loose file
        repeat(20) { writeCompatPreviewFile(directory, "v$it.mp4", byteArrayOf(it.toByte())) }
        assertEquals(16, directory.listFiles()!!.size)
    }
}
