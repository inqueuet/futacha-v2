package com.valoser.futacha

import android.app.Activity
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.play.core.splitinstall.SplitInstallManager
import com.google.android.play.core.splitinstall.SplitInstallSessionState
import com.google.android.play.core.splitinstall.SplitInstallStateUpdatedListener
import com.google.android.play.core.splitinstall.model.SplitInstallSessionStatus
import com.valoser.futacha.shared.media.analysis.AiFeatureFailure
import com.valoser.futacha.shared.media.analysis.AiFeatureInstallState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

/**
 * Where the installer's work runs and how its start ends. Every look at Play's module list, SplitCompat and the runtime
 * (a resume, Play's answer, Play's news) runs on the installer's own worker, never on the thread that called (the main
 * thread for a resume and for Play's default listeners). A registration or a start that throws leaves a state the next
 * request can leave. 再試行 is decided on the installer's clock.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayAiFeatureInstallerWorkTest {
    /** The installer's worker, run by hand: what was handed to it waits until [run]. */
    private class HeldWork : java.util.concurrent.Executor {
        val waiting = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) { waiting.addLast(command) }
        fun run() { while (waiting.isNotEmpty()) waiting.removeFirst().run() }
    }

    private class FakePlay {
        var installed: Set<String> = emptySet()
        var moduleListCalls = 0
        var registerFailures = 0
        var startThrows = 0
        val listeners = mutableListOf<SplitInstallStateUpdatedListener>()
        val starts = mutableListOf<TaskCompletionSource<Int>>()
        val manager: SplitInstallManager = Proxy.newProxyInstance(
            SplitInstallManager::class.java.classLoader, arrayOf(SplitInstallManager::class.java)
        ) { _, method, args ->
            when (method.name) {
                "registerListener" -> {
                    if (registerFailures > 0) { registerFailures--; throw IllegalStateException("Play not bound") }
                    listeners += args!![0] as SplitInstallStateUpdatedListener; null
                }
                "unregisterListener" -> null
                "startInstall" -> {
                    if (startThrows > 0) { startThrows--; throw IllegalStateException("Play went away") }
                    TaskCompletionSource<Int>().also { starts += it }.task
                }
                "getInstalledModules" -> { moduleListCalls++; installed }
                "deferredInstall" -> TaskCompletionSource<Void?>().task
                "hashCode" -> 0
                "equals" -> false
                "toString" -> "FakePlay"
                else -> throw UnsupportedOperationException(method.name)
            }
        } as SplitInstallManager

        fun news(session: Int, status: Int, bytes: Long = 0) = listeners.forEach {
            it.onStateUpdate(SplitInstallSessionState.create(session, status, 0, bytes, 100, listOf(PlayAiFeatureInstaller.MODULE), emptyList()))
        }
    }

    private fun installer(play: FakePlay, work: java.util.concurrent.Executor, present: () -> Boolean = { false }, now: () -> Long = { 0L }) =
        PlayAiFeatureInstaller(org.robolectric.RuntimeEnvironment.getApplication(), play.manager,
            nowElapsedMillis = now, runtimePresent = present, work = work)

    private fun idleMain() = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

    @Test fun aResumeLooksAtNothingOnTheMainThreadAndTakesInAModuleOnTheWorker() {
        val play = FakePlay().apply { installed = setOf(PlayAiFeatureInstaller.MODULE) }
        val work = HeldWork()
        var looks = 0
        // The runtime is seen once the module was taken in (Play's list read, SplitCompat run).
        val installer = installer(play, work, present = { looks++; play.moduleListCalls > 0 })
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

        installer.onActivityResumed(activity)
        assertEquals("looked on the main thread", 0, looks)
        assertEquals("Play asked on the main thread", 0, play.moduleListCalls)
        assertEquals(AiFeatureInstallState.Missing, installer.state.value)

        work.run()
        idleMain()
        assertEquals(1, play.moduleListCalls)
        assertTrue(looks > 0)
        assertEquals(AiFeatureInstallState.Installed, installer.state.value)
    }

    @Test fun playsAnswerAndNewsRunOnTheWorkerInTheOrderTheyCame() {
        val play = FakePlay()
        val work = HeldWork()
        var looks = 0
        val installer = installer(play, work, present = { looks++; false })
        installer.install()
        work.run()
        val start = play.starts.single()
        assertEquals(AiFeatureInstallState.Pending, installer.state.value)

        // Play's answer "nothing to fetch" (session 0) and a news, both delivered on the main thread.
        val before = looks
        start.setResult(0)
        play.news(5, SplitInstallSessionStatus.DOWNLOADING, bytes = 10)
        idleMain()
        assertEquals("SplitCompat and the runtime's look ran on the main thread", before, looks)
        assertEquals(AiFeatureInstallState.Pending, installer.state.value)

        work.run()
        idleMain()
        assertTrue(looks > before)
        assertEquals(AiFeatureInstallState.Failed(AiFeatureFailure.RESTART_NEEDED), installer.state.value)
    }

    @Test fun aRegistrationThatThrowsLeavesTheStateAndIsTriedAgainByTheNextRequest() {
        val play = FakePlay().apply { registerFailures = 1 }
        val installer = installer(play, Runnable::run)
        installer.install()
        assertEquals("a request without news shown as under way", AiFeatureInstallState.Missing, installer.state.value)
        assertEquals(0, play.starts.size)

        installer.install()
        assertEquals(1, play.listeners.size)
        assertEquals(1, play.starts.size)
        play.starts.single().setResult(9)
        play.news(9, SplitInstallSessionStatus.DOWNLOADING, bytes = 40)
        assertEquals("the second registration's news arrived", AiFeatureInstallState.Downloading(40, 100), installer.state.value)
        // Registered once: a third request adds no second listener.
        play.news(9, SplitInstallSessionStatus.FAILED)
        installer.install()
        assertEquals(1, play.listeners.size)
    }

    @Test fun aStartThatThrowsAtOnceEndsLikeAFailedStartAndANewRequestMayFollow() {
        val play = FakePlay().apply { startThrows = 1 }
        var now = 0L
        val installer = installer(play, Runnable::run, now = { now })
        installer.install()
        assertEquals(AiFeatureInstallState.Failed(AiFeatureFailure.OTHER), installer.state.value)
        assertEquals(0L, installer.millisUntilRequestAllowed())

        // No minute's wait: the next press makes a request at once.
        now = 1_000L
        installer.install()
        assertEquals(1, play.starts.size)
        assertEquals(AiFeatureInstallState.Pending, installer.state.value)
        // The new request follows its own session's news.
        play.starts.single().setResult(4)
        play.news(4, SplitInstallSessionStatus.PENDING)
        assertEquals(AiFeatureInstallState.Pending, installer.state.value)
    }

    @Test fun retryIsAllowedExactlyWhenARequestWouldBeMadeAndSameValueNewsStartsTheWaitAgain() {
        val play = FakePlay()
        var now = 0L
        val installer = installer(play, Runnable::run, now = { now })
        installer.install()
        play.starts.single().setResult(3)
        play.news(3, SplitInstallSessionStatus.DOWNLOADING, bytes = 10)
        val newsBefore = installer.news.value
        now = 59_000L
        play.news(3, SplitInstallSessionStatus.DOWNLOADING, bytes = 10)
        assertEquals("a repeated value is news too", newsBefore + 1, installer.news.value)
        for (at in listOf(59_000L, 60_000L, 118_999L, 119_000L)) {
            now = at
            val allowed = installer.millisUntilRequestAllowed() == 0L
            val requestsBefore = play.starts.size
            installer.install()
            assertEquals("at $at", allowed, play.starts.size > requestsBefore)
            if (allowed) return
        }
        error("no request was allowed a minute after the last news")
    }
}
