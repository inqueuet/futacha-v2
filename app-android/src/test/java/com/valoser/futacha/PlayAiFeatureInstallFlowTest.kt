package com.valoser.futacha

import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.play.core.splitinstall.SplitInstallManager
import com.google.android.play.core.splitinstall.SplitInstallSessionState
import com.google.android.play.core.splitinstall.SplitInstallStateUpdatedListener
import com.google.android.play.core.splitinstall.model.SplitInstallErrorCode
import com.google.android.play.core.splitinstall.model.SplitInstallSessionStatus
import com.valoser.futacha.shared.media.analysis.AiFeatureFailure
import com.valoser.futacha.shared.media.analysis.AiFeatureInstallState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

/**
 * The real installer with a fake Play: the news Play sends before it answers startInstall (its own session's and an
 * older one's, progress and the end, the same end twice) in every order, then the answer naming the session, then a
 * late progress. What the screen shows is what the session's last news said, an end being final.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayAiFeatureInstallFlowTest {
    private class FakePlay(val installedModules: () -> Set<String> = { emptySet() }) {
        var listener: SplitInstallStateUpdatedListener? = null
        val starts = mutableListOf<TaskCompletionSource<Int>>()
        val manager: SplitInstallManager = Proxy.newProxyInstance(
            SplitInstallManager::class.java.classLoader, arrayOf(SplitInstallManager::class.java)
        ) { _, method, args ->
            when (method.name) {
                "registerListener" -> { listener = args!![0] as SplitInstallStateUpdatedListener; null }
                "unregisterListener" -> null
                "startInstall" -> TaskCompletionSource<Int>().also { starts += it }.task
                "getInstalledModules" -> installedModules()
                "deferredInstall" -> TaskCompletionSource<Void?>().task
                "hashCode" -> 0
                "equals" -> false
                "toString" -> "FakePlay"
                else -> throw UnsupportedOperationException(method.name)
            }
        } as SplitInstallManager

        fun news(session: Int, status: Int, error: Int = 0, bytes: Long = 0) = listener!!.onStateUpdate(
            SplitInstallSessionState.create(session, status, error, bytes, 100, listOf(PlayAiFeatureInstaller.MODULE), emptyList())
        )
    }

    private data class News(val session: Int, val status: Int, val label: String)

    private fun expectedFor(final: Int): AiFeatureInstallState = when (final) {
        SplitInstallSessionStatus.INSTALLED -> AiFeatureInstallState.Installed
        SplitInstallSessionStatus.FAILED -> AiFeatureInstallState.Failed(AiFeatureFailure.NETWORK)
        else -> AiFeatureInstallState.Missing
    }

    @Test fun theSessionsLastNewsBeforeTheAnswerIsShownAndAnEndIsFinal() {
        val own = 7; val older = 3
        var cases = 0
        for (final in listOf(SplitInstallSessionStatus.INSTALLED, SplitInstallSessionStatus.FAILED, SplitInstallSessionStatus.CANCELED)) {
            val pool = listOf(
                News(own, SplitInstallSessionStatus.DOWNLOADING, "own progress"),
                News(own, final, "own end"),
                News(own, final, "own end again"),
                News(older, final, "older end"),
                News(older, SplitInstallSessionStatus.DOWNLOADING, "older progress"),
            )
            for (count in 0..3) for (chosen in pool.indices.toList().orders(count)) {
                var installedSeen = false
                val play = FakePlay()
                val installer = PlayAiFeatureInstaller(org.robolectric.RuntimeEnvironment.getApplication(), play.manager,
                    nowElapsedMillis = { 0L }, runtimePresent = { installedSeen }, work = Runnable::run)
                installer.install()
                val sent = chosen.map { pool[it] }
                sent.forEach { n ->
                    if (n.session == own && n.status == SplitInstallSessionStatus.INSTALLED) installedSeen = true
                    play.news(n.session, n.status, error = if (n.status == SplitInstallSessionStatus.FAILED) SplitInstallErrorCode.NETWORK_ERROR else 0)
                }
                play.starts.single().setResult(own)
                shadowIdle()
                val ownNews = sent.filter { it.session == own }
                val firstEnd = ownNews.indexOfFirst { it.status == final }
                val expected = when {
                    firstEnd >= 0 -> expectedFor(final)
                    ownNews.isNotEmpty() -> AiFeatureInstallState.Downloading(0, 100)
                    else -> AiFeatureInstallState.Pending
                }
                assertEquals("final=$final $sent", expected, installer.state.value)
                // A late progress of the session after its end changes nothing.
                play.news(own, SplitInstallSessionStatus.DOWNLOADING, bytes = 50)
                if (firstEnd >= 0) assertEquals("final=$final $sent, late progress", expected, installer.state.value)
                cases++
            }
        }
        assertEquals(3 * (1 + 5 + 20 + 60), cases)
    }

    /** The button's thread is free at once while Play's module list is slow, and the slow call is not made on it. */
    @Test fun installReturnsAtOnceAndAsksPlayOnItsOwnThread() {
        val asking = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val askedOn = java.util.concurrent.atomic.AtomicReference<Thread>()
        val play = FakePlay(installedModules = {
            // Bounded, so a call made on the caller fails the timing check below instead of hanging the run.
            askedOn.set(Thread.currentThread()); asking.countDown(); release.await(2, java.util.concurrent.TimeUnit.SECONDS); emptySet()
        })
        val presentOn = java.util.concurrent.ConcurrentLinkedQueue<Thread>()
        val installer = PlayAiFeatureInstaller(org.robolectric.RuntimeEnvironment.getApplication(), play.manager,
            nowElapsedMillis = { 0L }, runtimePresent = { presentOn += Thread.currentThread(); false })
        val caller = Thread.currentThread()
        val started = System.nanoTime()
        installer.install()
        installer.prefetch(modelsInstalled = false)
        assertTrue("install and prefetch waited for Play", System.nanoTime() - started < 500_000_000L)
        assertTrue("Play was never asked", asking.await(5, java.util.concurrent.TimeUnit.SECONDS))
        assertTrue(askedOn.get() !== caller)
        release.countDown()
        val deadline = System.nanoTime() + 5_000_000_000L
        while (play.starts.isEmpty() && System.nanoTime() < deadline) Thread.sleep(10)
        assertEquals("the request was made once", 1, play.starts.size)
        assertTrue("the runtime was looked up on the caller", presentOn.isNotEmpty() && presentOn.none { it === caller })
    }

    private fun shadowIdle() = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

    /** Every ordered choice of [count] of the items. */
    private fun List<Int>.orders(count: Int): List<List<Int>> =
        if (count == 0) listOf(emptyList()) else flatMap { first -> (this - first).orders(count - 1).map { listOf(first) + it } }
}
