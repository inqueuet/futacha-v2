package com.valoser.futacha.shared.service

import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SingleMediaSaveReplaceTest {
    private fun offlineClient() = FakeHttp(HttpStack.OkHttp) { error("Local exports must not use the network") }

    private suspend fun SingleMediaSaveService.saveFixed() = saveMedia(
        "/cache/source.jpg", "b", "1",
        baseDirectory = "manual",
        storageDirectoryOverride = "",
        useTypeSubdirectory = false,
        outputFileNameOverride = "fixed.jpg", whenWritten = {}
    )

    @Test
    fun failedReSaveKeepsTheExistingFixedNameFile() = runBlocking {
        val backing = InMemoryFileSystem()
        val previous = "previous".encodeToByteArray()
        backing.writeBytes("manual/fixed.jpg", previous).getOrThrow()
        backing.writeBytes("/cache/source.jpg", byteArrayOf(1, 2)).getOrThrow()
        // Declares more bytes than the source delivers: the save must fail midway.
        val fs = object : FileSystem by backing {
            override suspend fun getFileSize(path: String): Long =
                if (path.endsWith("cache/source.jpg")) 100L else backing.getFileSize(path)
        }
        offlineClient().use { client ->
            val result = SingleMediaSaveService(client.http, fs).saveFixed()
            assertTrue(result.isFailure)
        }
        assertContentEquals(previous, backing.readBytes("manual/fixed.jpg").getOrThrow())
    }

    /** A fixed name says nothing of whose file is there: another content goes beside it, the same is found saved. */
    @Test
    fun aFileUnderTheFixedNameIsNeverReplacedAndTheSameContentIsSavedOnce() = runBlocking {
        for (earlier in listOf("previous".encodeToByteArray(), ByteArray(0))) {
        val fs = InMemoryFileSystem()
        fs.writeBytes("manual/fixed.jpg", earlier).getOrThrow()
        val fresh = ByteArray(5_000) { (it % 200).toByte() }
        fs.writeBytes("/cache/source.jpg", fresh).getOrThrow()
        offlineClient().use { client ->
            val saved = SingleMediaSaveService(client.http, fs).saveFixed().getOrThrow()
            assertEquals("fixed_2.jpg", saved.relativePath)
            assertFalse(saved.alreadySaved)
            assertContentEquals(fresh, fs.readBytes("manual/fixed_2.jpg").getOrThrow())
            assertContentEquals(earlier, fs.readBytes("manual/fixed.jpg").getOrThrow())
            val again = SingleMediaSaveService(client.http, fs).saveFixed().getOrThrow()
            assertTrue(again.alreadySaved)
            assertEquals("fixed_2.jpg", again.relativePath)
            assertEquals(setOf("fixed.jpg", "fixed_2.jpg"), fs.listFiles("manual").toSet())
        }
        }
    }
}
