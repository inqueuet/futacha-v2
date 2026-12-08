package com.valoser.futacha.shared.util

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class AndroidFileSystemHardLinkTest {
    // Audit 15: when the hard link taken over from another save generation could not be removed, the write went on
    // and truncated the shared contents, damaging the other generation.
    @Test
    fun aHardLinkThatCannotBeRemovedFailsTheWriteAndLeavesTheOtherGenerationIntact() = runBlocking {
        val root = Files.createTempDirectory("futacha-hardlink").toFile()
        val older = File(root, "older").apply { mkdirs() }
        val newer = File(root, "newer").apply { mkdirs() }
        val original = File(older, "0.jpg")
        val saved = byteArrayOf(1, 2, 3, 4, 5)
        original.writeBytes(saved)
        val linked = File(newer, "0.jpg")
        Files.createLink(linked.toPath(), original.toPath())
        // A folder the file cannot be removed from, while the file itself can still be written.
        assertTrue(newer.setWritable(false))
        try {
            val fileSystem = AndroidFileSystem(ApplicationProvider.getApplicationContext())
            val result = fileSystem.writeByteStream(linked.absolutePath) { sink ->
                sink.write(byteArrayOf(9, 9), 0, 2)
            }

            assertTrue(result.isFailure, "the write went on over a link it could not remove")
            assertContentEquals(saved, original.readBytes())
        } finally {
            newer.setWritable(true)
            root.deleteRecursively()
        }
    }
}
