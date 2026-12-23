package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.BaseInMemoryPlatformStateStorage
import com.valoser.futacha.shared.ui.board.HistoryViewSettings
import com.valoser.futacha.shared.ui.board.boards.DialogWithLoad
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Rule
import org.robolectric.RobolectricTestRunner
import org.junit.runner.RunWith
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/**
 * The selection screens of the history tools own one load: closing the dialog, opening another, a second press and
 * turning the tools off each drop the load, so a slow read never opens a dialog afterwards, and of two presses only the
 * later one shows.
 */
@RunWith(RobolectricTestRunner::class)
class HistorySelectionLoadTest {
    @get:Rule val compose = createComposeRule()

    /** Each history read waits for its own release; a read dropped while it waits is counted. */
    private class HeldHistoryStorage : BaseInMemoryPlatformStateStorage() {
        val waiting = LinkedBlockingQueue<CompletableDeferred<Unit>>()
        val dropped = AtomicInteger()
        /** Every read is held while this is on. */
        @Volatile var holding = false
        /** Holds the next read only (taken by the first reader), so another reader of the history is never held instead. */
        private val holdNext = java.util.concurrent.atomic.AtomicBoolean(false)
        fun holdNextRead() = holdNext.set(true)
        override val historyJson: Flow<String?> = flow {
            if (holding || holdNext.compareAndSet(true, false)) {
                val release = CompletableDeferred<Unit>()
                waiting.put(release)
                try { release.await() } catch (cancelled: kotlin.coroutines.cancellation.CancellationException) {
                    dropped.incrementAndGet(); throw cancelled
                }
            }
            emitAll(historyState)
        }
        fun nextRead(): CompletableDeferred<Unit> = checkNotNull(waiting.poll(10, TimeUnit.SECONDS)) { "no read started" }
    }

    private fun entry(id: String) = ThreadHistoryEntry(threadId = id, boardId = "may", title = "T$id", titleImageUrl = "",
        boardName = "may", boardUrl = "https://may.2chan.net/b/res/$id.htm", lastVisitedEpochMillis = 1L, replyCount = 1)

    private fun withTools(block: suspend (ToshiakiHistoryTools, HeldHistoryStorage) -> Unit) = runBlocking {
        val storage = HeldHistoryStorage()
        val state = AppStateStore(storage)
        state.setHistory(listOf(entry("1")))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            storage.holding = true
            block(ToshiakiHistoryTools(mutableStateOf(HistoryViewSettings()), scope, com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(scope), state), storage)
        } finally { scope.cancel(); state.close() }
    }

    private suspend fun waitFor(check: () -> Boolean) = withTimeout(10_000) { while (!check()) yield() }

    @Test fun aClosedSelectionIsNotOpenedByItsLateRead() = withTools { tools, storage ->
        tools.openArchive()
        tools.openExportSelection()
        val read = storage.nextRead()
        tools.dismiss()
        read.complete(Unit)
        waitFor { storage.dropped.get() == 1 }
        assertNull(tools.dialog)
    }

    @Test fun anotherDialogIsNotReplacedByAnEarlierRead() = withTools { tools, storage ->
        tools.openExportSelection()
        val read = storage.nextRead()
        tools.openFilter()
        read.complete(Unit)
        waitFor { storage.dropped.get() == 1 }
        assertEquals(ToshiakiHistoryToolsDialog.Filter, tools.dialog)
    }

    /** Pressed twice, the reads end in the reverse order: the first is dropped, the second shows. */
    @Test fun ofTwoPressesOnlyTheLaterShows() = withTools { tools, storage ->
        tools.openExportSelection()
        val first = storage.nextRead()
        tools.openExportSelection()
        val second = storage.nextRead()
        second.complete(Unit)
        waitFor { tools.dialog is ToshiakiHistoryToolsDialog.ExportSelection }
        first.complete(Unit)
        assertEquals(1, storage.dropped.get())
        assertIs<ToshiakiHistoryToolsDialog.ExportSelection>(tools.dialog)
    }

    /** Turning the tools off drops the read; turned on again, nothing opens late. */
    @Test fun turningTheToolsOffDropsTheRead() {
        val storage = HeldHistoryStorage()
        val state = AppStateStore(storage)
        runBlocking { state.setHistory(listOf(entry("1"))) }
        var enabled by mutableStateOf(true)
        var tools: ToshiakiHistoryTools? = null
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            val shown = rememberCompatHistoryTools(
                stateStore = state,
                preferences = mapOf(TOSHIAKI_HISTORY_TOOLS_STORAGE_KEY to if (enabled) "ON" else "OFF"),
                fileSystem = null, sources = com.valoser.futacha.shared.ui.HistoryArchiveSources.of(null, null, null), importedHistoryRepository = null,
                historyRefresher = null, appVersion = "1", onMessage = {}
            )
            if (shown != null) tools = shown
            BasicText(if (shown == null) "off" else "on")
        }}
        compose.waitForIdle()
        // Only the selection's read is held (the drawer's history subscription reads the same storage).
        compose.runOnIdle { storage.holdNextRead(); checkNotNull(tools).openExportSelection() }
        // The read starts on the composition's dispatcher: wait through Compose, which runs it (blocking this thread
        // in a poll kept the dispatcher from starting it, and the test failed when the read had not begun yet).
        compose.waitUntil(10_000) { storage.waiting.isNotEmpty() }
        val read = storage.nextRead()
        compose.runOnIdle { enabled = false }
        compose.waitForIdle()
        read.complete(Unit)
        compose.waitUntil(10_000) { storage.dropped.get() == 1 }
        compose.runOnIdle { enabled = true }
        compose.waitForIdle()
        assertNull(checkNotNull(tools).dialog)
        state.close()
    }

    /** The part itself: a cancelled or older load never shows, and a null result closes. */
    @Test fun thePartShowsOnlyTheLatestLoad() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val dialogs = DialogWithLoad<String>()
            val first = CompletableDeferred<String>()
            val second = CompletableDeferred<String>()
            dialogs.showAfter(scope, "待つ1", { first.await() }) { it }
            dialogs.showAfter(scope, "待つ2", { second.await() }) { it }
            first.complete("古い")
            second.complete("新しい")
            waitFor { dialogs.shown == "新しい" }
            val third = CompletableDeferred<String?>()
            dialogs.showAfter(scope, null, { third.await() }) { null }
            assertNull(dialogs.shown)
            dialogs.show("別")
            third.complete("遅い")
            yield()
            assertEquals("別", dialogs.shown)
        } finally { scope.cancel() }
    }
}
