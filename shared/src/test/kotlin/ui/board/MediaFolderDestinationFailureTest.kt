package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.model.*
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.repository.buildCompatManualImageFolderName
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.FileWriteSink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class MediaFolderDestinationFailureTest {
    private val base = SaveLocation.TreeUri("content://tree/chosen")
    private val page = ThreadPage("1", "b", null, null, (1..3).map {
        Post("$it", author = null, subject = null, timestamp = "", messageHtml = "",
            imageUrl = "https://example.invalid/$it.jpg", thumbnailUrl = null)
    })
    @Test fun inaccessibleFolderAbortsTheBatchBeforeDownloadingAnyOfItsMedia() = runBlocking {
        checkDestinationLoss(afterFirst = false)
    }
    @Test fun folderAccessLostDuringTheBatchKeepsCompletedBytesAndStopsFurtherDownloads() = runBlocking {
        checkDestinationLoss(afterFirst = true)
    }
    private suspend fun checkDestinationLoss(afterFirst: Boolean) {
        val backing = InMemoryFileSystem()
        var writes = 0
        var requests = 0
        val fs = object : FileSystem by backing {
            override suspend fun createDirectory(base: SaveLocation, relativePath: String): Result<Unit> =
                if (afterFirst && writes == 0) backing.createDirectory(base, relativePath)
                else Result.failure(IllegalStateException("permission lost"))
            override suspend fun writeByteStream(base: SaveLocation, relativePath: String,
                block: suspend (FileWriteSink) -> Unit): Result<Unit> {
                if (!afterFirst || writes > 0) return Result.failure(IllegalStateException("permission lost"))
                return backing.writeByteStream(base, relativePath, block).also { if (it.isSuccess) writes++ }
            }
        }
        FakeHttp(HttpStack.OkHttp) { requests++; respond(byteArrayOf(1, 2, 3)) }.use { client ->
            val result = runCatching {
                runFutachaMediaOnlySave(FutachaMediaOnlySaveKind.FOLDER, page, "b", "board", "title",
                    base, client.http, fs, MutableStateFlow<SaveProgress?>(null), whenZipWritten = {})
            }
            assertTrue(result.isFailure, "A destination failure must reach the result UI instead of a reasonless count")
            assertEquals(if (afterFirst) 1 else 0, requests)
            assertTrue(result.exceptionOrNull()!!.message!!.contains("選び直し"))
        }
        if (afterFirst) {
            val folder = buildCompatManualImageFolderName("board", "title", "1")
            assertContentEquals(byteArrayOf(1, 2, 3), backing.readBytes(base, "$folder/1.jpg").getOrThrow())
        }
    }
}
