package com.valoser.futacha

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.play.core.splitinstall.SplitInstallManager
import com.google.android.play.core.splitinstall.SplitInstallSessionState
import com.google.android.play.core.splitinstall.SplitInstallStateUpdatedListener
import com.google.android.play.core.splitinstall.model.SplitInstallErrorCode
import com.google.android.play.core.splitinstall.model.SplitInstallSessionStatus
import com.valoser.futacha.shared.media.analysis.AiFeatureFailure
import com.valoser.futacha.shared.media.analysis.AiFeatureInstallState
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * (Play's SplitInstallSessionState.create refuses REQUIRES_USER_CONFIRMATION and the class cannot be extended outside
 * its package, so the confirmation cases stay in AiInstallSessionTrackerTest.)
 *
 * Gemini 12-07 r2 §3-1: P12-25 / M-03 / R2-M10 were tested only through AiInstallSessionTracker; here the installer
 * itself runs against a Play that answers when the test says so.
 */
@RunWith(AndroidJUnit4::class)
class PlayAiFeatureInstallerInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** A SplitInstallManager whose startInstall answers when the test completes [requests]; news goes to [listeners]. */
    private class FakePlay {
        val requests = mutableListOf<TaskCompletionSource<Int>>()
        val listeners = mutableListOf<SplitInstallStateUpdatedListener>()
        val manager: SplitInstallManager = java.lang.reflect.Proxy.newProxyInstance(
            SplitInstallManager::class.java.classLoader, arrayOf(SplitInstallManager::class.java)
        ) { _, method, args ->
            when (method.name) {
                "startInstall" -> TaskCompletionSource<Int>().also { requests += it }.task
                "registerListener" -> { listeners += args!![0] as SplitInstallStateUpdatedListener; null }
                "unregisterListener" -> { listeners -= args!![0] as SplitInstallStateUpdatedListener; null }
                "getInstalledModules" -> emptySet<String>()
                "deferredInstall" -> TaskCompletionSource<Void>().task
                "toString" -> "FakePlay"
                "hashCode" -> 0
                "equals" -> false
                else -> null
            }
        } as SplitInstallManager

        fun news(sessionId: Int, status: Int, error: Int = 0) {
            val state = SplitInstallSessionState.create(
                sessionId, status, error, 10L, 100L, listOf(PlayAiFeatureInstaller.MODULE), emptyList()
            )
            onMain { listeners.toList().forEach { it.onStateUpdate(state) } }
        }
    }

    private fun installer(play: FakePlay) =
        PlayAiFeatureInstaller(context, play.manager, nowElapsedMillis = SystemClock::elapsedRealtime, runtimePresent = { false },
            work = Runnable::run)

    @Test fun anOlderSessionsConfirmationBeforeTheAnswerIsNotShownAndThisSessionsNewsIsShownOnceNamed() {
        val play = FakePlay()
        val installer = installer(play)
        onMain { installer.install() }
        assertEquals(AiFeatureInstallState.Pending, installer.state.value)
        play.news(6, SplitInstallSessionStatus.INSTALLING)
        play.news(7, SplitInstallSessionStatus.DOWNLOADING)
        assertEquals("nothing followed before the answer", AiFeatureInstallState.Pending, installer.state.value)
        onMain { play.requests.single().setResult(7) }
        waitFor { installer.state.value is AiFeatureInstallState.Downloading }
        play.news(6, SplitInstallSessionStatus.FAILED, SplitInstallErrorCode.NETWORK_ERROR)
        assertEquals(AiFeatureInstallState.Downloading(10L, 100L), installer.state.value)
        play.news(7, SplitInstallSessionStatus.INSTALLING)
        assertEquals(AiFeatureInstallState.Installing, installer.state.value)
    }

    @Test fun afterAFailedRequestAnOlderSessionsNewsIsNotFollowedAndRetryAsksAgain() {
        val play = FakePlay()
        val installer = installer(play)
        onMain { installer.install() }
        onMain { play.requests[0].setResult(1) }
        play.news(1, SplitInstallSessionStatus.DOWNLOADING)
        waitFor { installer.state.value is AiFeatureInstallState.Downloading }
        play.news(1, SplitInstallSessionStatus.FAILED, SplitInstallErrorCode.NETWORK_ERROR)
        waitFor { installer.state.value is AiFeatureInstallState.Failed }
        onMain { installer.install() } // 再試行
        assertEquals(2, play.requests.size)
        onMain { play.requests[1].setException(RuntimeException("no Play")) }
        waitFor { installer.state.value == AiFeatureInstallState.Failed(PlayAiFeatureInstaller.failureOf(SplitInstallErrorCode.INTERNAL_ERROR)) }
        play.news(1, SplitInstallSessionStatus.INSTALLING)
        play.news(1, SplitInstallSessionStatus.DOWNLOADING)
        assertEquals("the older session is not followed after the failure",
            AiFeatureInstallState.Failed(PlayAiFeatureInstaller.failureOf(SplitInstallErrorCode.INTERNAL_ERROR)), installer.state.value)
        onMain { installer.install() }
        assertEquals("a new request follows its own session again", 3, play.requests.size)
        onMain { play.requests[2].setResult(3) }
        play.news(3, SplitInstallSessionStatus.DOWNLOADING)
        waitFor { installer.state.value is AiFeatureInstallState.Downloading }
    }

    @Test fun aRequestUnderWayIsNotMadeTwice() {
        val play = FakePlay()
        val installer = installer(play)
        onMain { installer.install(); installer.install() }
        assertEquals(1, play.requests.size)
    }

    @Test fun aSessionsFailureLetsRetryAskAgainAndItsOwnNewsIsFollowed() {
        val play = FakePlay()
        val installer = installer(play)
        onMain { installer.install() }
        onMain { play.requests.single().setResult(4) }
        play.news(4, SplitInstallSessionStatus.DOWNLOADING)
        waitFor { installer.state.value is AiFeatureInstallState.Downloading }
        play.news(4, SplitInstallSessionStatus.FAILED, SplitInstallErrorCode.NETWORK_ERROR)
        waitFor { installer.state.value == AiFeatureInstallState.Failed(PlayAiFeatureInstaller.failureOf(SplitInstallErrorCode.NETWORK_ERROR)) }
        onMain { installer.install() }
        assertEquals(2, play.requests.size)
        onMain { play.requests[1].setResult(5) }
        play.news(4, SplitInstallSessionStatus.CANCELED)
        play.news(5, SplitInstallSessionStatus.INSTALLING)
        waitFor { installer.state.value == AiFeatureInstallState.Installing }
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (!condition()) {
            check(SystemClock.uptimeMillis() < deadline) { "timed out" }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            SystemClock.sleep(20)
        }
    }

    companion object {
        fun onMain(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)
    }
}
