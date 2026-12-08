package com.valoser.futacha.shared.state.room.history

import com.valoser.futacha.shared.state.room.compat.CompatDatabases
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Gemini 12-07 M-05: "clear all history" deleted pre-room/ while a source's files were being moved into it.
@RunWith(RobolectricTestRunner::class)
class SourceMoveLockTest {
    @Test fun aMoveWaitsWhileTheClearHoldsTheCopiesLock() {
        val base = Files.createTempDirectory("move-lock").toFile()
        try {
            val data = File(base, "data")
            val source = File(data, "files/private/history_store/manifest.json").also { it.parentFile!!.mkdirs(); it.writeText("[]") }
            val preRoom = File(base, "pre-room")
            val mover = FileHistorySourceMover(listOf(File(data, "files/private/history_store")), data, preRoom)
            val held = CountDownLatch(1)
            val release = CountDownLatch(1)
            val clear = Thread { CompatDatabases.withCopiesLock { held.countDown(); release.await(5, TimeUnit.SECONDS) } }
            clear.start()
            assertTrue(held.await(5, TimeUnit.SECONDS))
            val moved = CountDownLatch(1)
            val move = Thread { mover.moveAside("7"); moved.countDown() }
            move.start()
            assertFalse(moved.await(300, TimeUnit.MILLISECONDS), "the move waits for the clear")
            assertTrue(source.exists())
            release.countDown()
            assertTrue(moved.await(5, TimeUnit.SECONDS))
            assertTrue(File(preRoom, "7/history/files/private/history_store/manifest.json").isFile)
            clear.join(); move.join()
        } finally {
            base.deleteRecursively()
        }
    }

    // Gemini 12-07 r2 R2-H6: the own-post marks did not go through the lock (the other three sources do).
    @Test fun theOwnPostMarksWaitWhileTheClearHoldsTheCopiesLock() {
        val base = Files.createTempDirectory("move-lock-own").toFile()
        try {
            var value: String? = """{"t":["1"]}"""
            val preRoom = File(base, "pre-room")
            val source = com.valoser.futacha.shared.state.room.rowset.OwnPostSource(
                readValue = { value }, writeValue = { value = it }, dataDirectory = File(base, "data"),
                preRoomDirectory = preRoom, movedMarker = File(base, "nobackup/room-sources/own_post.moved"),
            )
            val held = CountDownLatch(1)
            val release = CountDownLatch(1)
            val clear = Thread { CompatDatabases.withCopiesLock { held.countDown(); release.await(5, TimeUnit.SECONDS) } }
            clear.start()
            assertTrue(held.await(5, TimeUnit.SECONDS))
            val moved = CountDownLatch(1)
            val move = Thread { kotlinx.coroutines.runBlocking { source.moveAside("7") }; moved.countDown() }
            move.start()
            assertFalse(moved.await(300, TimeUnit.MILLISECONDS), "the move waits for the clear")
            assertFalse(preRoom.exists(), "nothing written under pre-room/ meanwhile")
            release.countDown()
            assertTrue(moved.await(5, TimeUnit.SECONDS))
            assertTrue(preRoom.walkTopDown().any { it.isFile })
            clear.join(); move.join()
        } finally {
            base.deleteRecursively()
        }
    }
}
