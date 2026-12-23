package com.valoser.futacha.shared.ui.futaber

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 監査M13：送信中に書き込み画面が外れても、送信は最後まで行われ、結果が知らされる。 */
class FutaberSendOutlivingScreenTest {
    @Test
    fun aSendGoesOnAfterTheScreenIsGoneAndItsResultIsTold() = runBlocking<Unit> {
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val release = CompletableDeferred<Unit>()
        val sent = CompletableDeferred<String>()
        val started = CompletableDeferred<Unit>()
        var open = true
        // 書き込み画面のスコープ：送信を待っている間に外れる（取り消される）。
        val screen = launch(Dispatchers.Default) {
            futaberSendOutlivingScreen(
                scope = com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(appScope),
                send = { started.complete(Unit); release.await(); Result.success("123") },
                screenStillOpen = { open },
                onSentAway = { sent.complete(it) },
                onFailedAway = { sent.complete("failed: ${it.message}") }
            )
        }
        withTimeout(5_000) { started.await() }
        open = false
        screen.cancelAndJoin()
        release.complete(Unit)
        assertEquals("123", withTimeout(5_000) { sent.await() })
        appScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    @Test
    fun aFailureAfterTheScreenIsGoneIsToldAndAThrowIsAFailure() = runBlocking<Unit> {
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val told = CompletableDeferred<Throwable>()
        val result = futaberSendOutlivingScreen<String>(
            scope = com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(appScope),
            send = { throw IllegalStateException("規制中") },
            screenStillOpen = { false },
            onSentAway = {},
            onFailedAway = { told.complete(it) }
        )
        assertTrue(result.isFailure)
        assertEquals("規制中", withTimeout(5_000) { told.await() }.message)
        assertTrue(futaberPostFailedAwayNotice(told.await()).contains("規制中"))
        appScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    @Test
    fun whileTheScreenIsOpenItGetsTheResultAndNothingElseIsTold() = runBlocking<Unit> {
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var told = 0
        val result = futaberSendOutlivingScreen(com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(appScope), { Result.success("9") }, { true }, { told++ }, { told++ })
        assertEquals("9", result.getOrNull())
        assertEquals(0, told)
        appScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    /** Phase 14 7-6 (12-C2): the あいもげ pictures the form fixed when it sent go along into the longer-lasting send. */
    @Test
    fun theAimogePicturesFixedAtSendGoWithTheSendInTheAppScope() = runBlocking<Unit> {
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pictures = listOf(
            com.valoser.futacha.shared.util.SanitizedAttachment.forTest(com.valoser.futacha.shared.util.ImageData(byteArrayOf(1), "b.png"))
        )
        val seen = kotlinx.coroutines.withContext(com.valoser.futacha.shared.repo.aimoge.AimogeExtraPictures(pictures)) {
            futaberSendOutlivingScreen(com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(appScope), {
                Result.success(kotlinx.coroutines.currentCoroutineContext()[com.valoser.futacha.shared.repo.aimoge.AimogeExtraPictures]?.pictures)
            }, { true }, {}, {})
        }
        assertTrue(seen.getOrNull() === pictures, "the send saw the pictures fixed at send")
        val none = futaberSendOutlivingScreen(com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(appScope), {
            Result.success(kotlinx.coroutines.currentCoroutineContext()[com.valoser.futacha.shared.repo.aimoge.AimogeExtraPictures])
        }, { true }, {}, {})
        assertEquals(null, none.getOrNull(), "none fixed, none seen")
        appScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    private enum class ScreenEnds { WAITS_TO_THE_END, CANCELLED_BEFORE_THE_END, CANCELLED_AFTER_THE_END_BEFORE_IT_RESUMED }

    /**
     * Every way the waiting screen ends, against whether it still looks open when the send ends: the result is told
     * exactly once (the away handlers at most once), and when the screen did not take it, the away handlers did. A
     * screen still looking open but cancelled before it took the result left it to no one.
     */
    @Test
    fun theResultIsHandledOnceHoweverTheScreenEnds() = runBlocking<Unit> {
        var cases = 0
        for (ends in ScreenEnds.entries) for (openAtTheEnd in listOf(true, false)) {
            val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            // The screen's own thread, run by hand: its resumption after the send can be held.
            val queued = java.util.concurrent.LinkedBlockingQueue<Runnable>()
            val screenThread = java.util.concurrent.Executor { queued.add(it) }.asCoroutineDispatcher()
            fun runScreen() { while (true) (queued.poll() ?: break).run() }
            val release = CompletableDeferred<Unit>()
            val ended = CompletableDeferred<Unit>()
            val away = java.util.concurrent.atomic.AtomicInteger()
            val awayDone = CompletableDeferred<Unit>()
            var taken = 0
            var open = true
            val screen = launch(screenThread) {
                val _ = futaberSendOutlivingScreen(
                    scope = com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(appScope),
                    send = { release.await(); open = openAtTheEnd; Result.success("1") },
                    screenStillOpen = { open },
                    onSentAway = { away.incrementAndGet(); awayDone.complete(Unit) },
                    onFailedAway = { away.incrementAndGet(); awayDone.complete(Unit) },
                )
                taken++
            }
            runScreen()
            if (ends == ScreenEnds.CANCELLED_BEFORE_THE_END) { screen.cancel(); runScreen() }
            release.complete(Unit)
            // The send ends on the app's threads; its answer to the screen waits in the screen's queue.
            withTimeout(5_000) { while (queued.isEmpty() && screen.isActive && away.get() == 0) kotlinx.coroutines.delay(5) }
            if (ends == ScreenEnds.CANCELLED_AFTER_THE_END_BEFORE_IT_RESUMED) screen.cancel()
            runScreen()
            withTimeout(5_000) { while (!screen.isCompleted) { runScreen(); kotlinx.coroutines.delay(5) } }
            val screenTookIt = taken == 1
            if (!screenTookIt || !openAtTheEnd) withTimeout(5_000) { awayDone.await() }
            kotlinx.coroutines.delay(50)
            val where = "$ends, open at the end: $openAtTheEnd"
            assertTrue(away.get() <= 1, "$where: told away ${away.get()} times")
            if (!screenTookIt) assertEquals(1, away.get(), "$where: no one took the result")
            if (screenTookIt && openAtTheEnd) assertEquals(0, away.get(), "$where: told twice")
            ended.complete(Unit)
            appScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            cases++
        }
        assertEquals(6, cases)
    }
}
