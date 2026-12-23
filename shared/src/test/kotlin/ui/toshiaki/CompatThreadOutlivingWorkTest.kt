package com.valoser.futacha.shared.ui.toshiaki

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** audit2 S17C-02: 削除 / del / そうだね / NG registration go on after Back and report where they still can. */
class CompatThreadOutlivingWorkTest {
    @Test
    fun aStoreWriteGoesOnAfterTheScreenIsLeftAndReportsAsANotice() = runTest {
        val workspace = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val onScreen = mutableListOf<String>()
        val notices = mutableListOf<String>()
        val work = ToshiakiThreadOutlivingWork(com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(workspace), { onScreen += it }, { notices += it })
        val sent = CompletableDeferred<Unit>()
        var written = false

        work.launchStore("post deletion", "削除処理に失敗しました") {
            sent.await()
            written = true
            work.report("削除を送信しました")
        }
        advanceUntilIdle()
        // Back: the screen goes while the request is still out.
        work.screenShown = false
        sent.complete(Unit)
        advanceUntilIdle()

        assertTrue(written)
        assertEquals(emptyList(), onScreen)
        assertEquals(listOf("削除を送信しました"), notices)
        workspace.cancel()
    }

    @Test
    fun aStoreWriteIsNotCancelledPartWay() = runTest {
        val workspace = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val work = ToshiakiThreadOutlivingWork(com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(workspace), {}, {})
        val sent = CompletableDeferred<Unit>()
        var written = false

        val job: Job = work.launchStore("thread post NG registration", "NGの登録に失敗しました") {
            sent.await()
            written = true
        }
        advanceUntilIdle()
        job.cancel()
        sent.complete(Unit)
        advanceUntilIdle()

        assertTrue(written)
        workspace.cancel()
    }

    @Test
    fun whileTheScreenIsShownResultsAndFailuresGoToIt() = runTest {
        val workspace = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val onScreen = mutableListOf<String>()
        val notices = mutableListOf<String>()
        val work = ToshiakiThreadOutlivingWork(com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(workspace), { onScreen += it }, { notices += it })

        work.launch { work.report("そうだねx2") }
        work.launchStore("thread image pHash NG registration", "画像NGの保存に失敗しました") {
            error("disk full")
        }
        advanceUntilIdle()

        assertEquals(listOf("そうだねx2", "画像NGの保存に失敗しました: disk full"), onScreen)
        assertEquals(emptyList(), notices)
        workspace.cancel()
    }
}
