package com.valoser.futacha.shared.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class InMemoryFileSystemConcurrencyTest {
    // The thread save writes media in parallel on the IO dispatcher, so the test file system must not lose writes.
    @Test
    fun parallelWritesAreAllKept() = runBlocking {
        repeat(20) { round ->
            val fs = InMemoryFileSystem()
            val count = 256
            (0 until count).map { index ->
                async(Dispatchers.IO) {
                    fs.writeBytes("/virtual/r$round/dir$index/file.bin", byteArrayOf(index.toByte())).getOrThrow()
                }
            }.awaitAll()
            val missing = (0 until count).filter { index ->
                fs.readBytes("/virtual/r$round/dir$index/file.bin").isFailure
            }
            assertEquals(emptyList(), missing, "round $round lost writes")
        }
    }
}
