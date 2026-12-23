package com.valoser.futacha.shared.ui.board

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Phase 14 stage 3 (design 5, 12-B6): the full-screen drafts go through one queue without a limit. With every
 * attachment write slowed to 200 ms, the picture is replaced 5 times, the form closed and the screen left and opened
 * again at once. Recorded: the writes made, and the time from opening again until the stored draft is back. The
 * design fixes the queue only when that time is over 500 ms.
 *
 * Two cases: the 5 replacements inside the 1.5 s pause (as when pictures are swapped quickly), and each replacement
 * after the pause (the most writes the screen can queue: one per replacement). The pause runs on the test clock while
 * the writes take real time, so in the second case all 5 writes wait at once: what a user sees only when one write
 * takes longer than the time between two replacements.
 *
 * Values of 2026-12-10 (three runs): inside the pause 1 write, shown again after 245–259 ms; after the pause 5 writes,
 * 1,088–1,096 ms.
 */
@RunWith(RobolectricTestRunner::class)
class FutachaDraftQueueMeasureTest {
    @get:Rule val compose = createComposeRule()

    private val boardUrl = "https://may.2chan.net/b/"
    private val threadUrl = "${boardUrl}res/1001.htm"
    private val tabKey = compatTabKey(threadUrl)
    private val boardKey = compatBoardKey(boardUrl)

    @Test fun replacementsInsideThePause() = measure(gapMillis = 300L, expectedWritesAtMost = 2)

    @Test fun eachReplacementAfterThePause() = measure(gapMillis = FUTACHA_DRAFT_DEBOUNCE_MILLIS + 100L, expectedWritesAtMost = 7)

    private fun measure(gapMillis: Long, expectedWritesAtMost: Int) {
        val directory = Files.createTempDirectory("futacha-draft-queue").toFile()
        val writes = AtomicInteger()
        val plain = JvmFileSystem(directory)
        val slow: FileSystem = object : FileSystem by plain {
            override suspend fun writeBytes(path: String, bytes: ByteArray): Result<Unit> {
                writes.incrementAndGet()
                delay(SLOW_WRITE_MILLIS)
                return plain.writeBytes(path, bytes)
            }
        }
        val store = androidCompatibilityStore(plain)
        try {
            runBlocking {
                store.initialize()
                store.upsertBoard(ClassicBoard(boardKey, "may/b", boardUrl, boardUrl, 0))
                store.openTab(ClassicTab(tabKey, threadUrl, threadUrl, boardKey, "may/b", "1001", "スレ",
                    insertedAtEpochMillis = 1L, contentUpdatedAtEpochMillis = 1L))
            }
            compose.mainClock.autoAdvance = false
            var fields by mutableStateOf(FutachaDraftFields(comment = "本文"))
            var open by mutableStateOf(true)
            var shown by mutableStateOf(true)
            var restoredAtNanos = 0L
            var restored: FutachaDraftFields? = null
            val form = FutachaDraftFormBinding(sendRecord = FutachaSendRecord(), read = { fields }, isOpen = { open }, restore = {
                restored = it; restoredAtNanos = System.nanoTime(); fields = it
            }, sending = { null })
            compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
                // Read here so that the closed form and the left screen are each composed.
                if (!open && shown) Unit
                if (shown) {
                    FutachaDraftPersistenceEffect(
                        store, slow, FutachaDraftOwner.Reply(tabKey), enabled = true, form = form, onMessage = {}
                    )
                }
            }}
            settle()
            writes.set(0)
            repeat(5) { index ->
                fields = fields.copy(image = ImageData(ByteArray(64 * 1024) { (it + index).toByte() }, "p$index.jpg"))
                compose.mainClock.advanceTimeBy(gapMillis)
                compose.waitForIdle()
            }
            open = false
            compose.mainClock.advanceTimeByFrame(); compose.waitForIdle()
            shown = false
            compose.mainClock.advanceTimeByFrame(); compose.waitForIdle()
            compose.mainClock.autoAdvance = true
            restored = null
            fields = FutachaDraftFields() // a screen opened afresh has an empty form
            val reopenedAt = System.nanoTime()
            shown = true
            open = true
            compose.waitUntil(10_000) { restored != null }
            val millis = (restoredAtNanos - reopenedAt) / 1_000_000
            println("MEASURE|12-B6|gap=${gapMillis}ms|writes=${writes.get()}|reshown=${millis}ms")
            assertEquals("p4.jpg", restored?.image?.fileName)
            assertTrue(writes.get() <= expectedWritesAtMost, "writes ${writes.get()}")
        } finally {
            runBlocking { FutachaDraftWriter.answer { } }
            store.close()
            directory.deleteRecursively()
        }
    }

    private fun settle() {
        repeat(20) { compose.mainClock.advanceTimeByFrame(); compose.waitForIdle(); Thread.sleep(5) }
        runBlocking { FutachaDraftWriter.answer { } }
        compose.waitForIdle()
    }

    private companion object {
        const val SLOW_WRITE_MILLIS = 200L
    }
}
