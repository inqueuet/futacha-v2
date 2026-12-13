package com.valoser.futacha.shared.state.classicstore

import com.valoser.futacha.shared.util.FaultyFileSystem
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.runBlocking
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

/**
 * A kept attachment is read through the shared limited read alone. A size looked up first (from before that read)
 * made a size that could not be read a failure to read the attachment.
 */
class ClassicPostAttachmentReadTest {
    @Test
    fun aSizeThatCannotBeLookedUpDoesNotStopTheRead() = runBlocking {
        val disk = FaultyFileSystem()
        val locator = classicPostAttachmentLocator(tabKey = "tab", fileName = "a.png", payloadHash = "0123456789abcdef")
        val bytes = ByteArray(1_000) { it.toByte() }
        disk.writeBytes(locator, bytes).getOrThrow()
        val sizeUnknown = object : FileSystem by disk {
            override suspend fun getFileSize(path: String): Long = throw IOException("the size could not be read")
        }
        val read = loadCompatPostAttachment(sizeUnknown, locator)
        assertTrue(read.isSuccess, "read: ${read.exceptionOrNull()}")
        assertContentEquals(bytes, read.getOrThrow().bytes)
    }
}
