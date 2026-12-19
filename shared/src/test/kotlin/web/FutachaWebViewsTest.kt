package com.valoser.futacha.shared.web

import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.ui.FutachaAppLockHolder
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Every page stops while the app lock is up and runs again on unlock; a window not under the lock, or a posting step,
 * keeps them running while it holds; a view made while stopped starts stopped. The timer switch is a fake that records
 * what was put on it last (the real one is checked on a device by WebViewLockInstrumentedTest).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FutachaWebViewsTest {
    private class RecordingTimers : FutachaWebViews.Timers {
        val calls = mutableListOf<String>()
        val targets = mutableListOf<WebView>()
        override fun pause(view: WebView) { calls += "pause"; targets += view }
        override fun resume(view: WebView) { calls += "resume"; targets += view }
        val last get() = calls.lastOrNull()
    }

    /** A view whose stopLoading fails. */
    private class FailingStopView(context: android.content.Context) : WebView(context) {
        override fun stopLoading() = throw IllegalStateException("stop failed")
    }

    /** A view whose own destroy fails, as a WebView whose renderer is in a bad state may. */
    private class FailingDestroyView(context: android.content.Context) : WebView(context) {
        var destroys = 0
        override fun destroy() {
            destroys++
            throw IllegalStateException("destroy failed")
        }
    }

    private val timers = RecordingTimers()
    private val held = mutableListOf<FutachaWebViews.Hold>()

    @Before fun reset() = FutachaWebViews.resetForTest(timers)

    @After fun releaseHolds() {
        held.forEach { it.release() }
        FutachaWebViews.resetForTest(RecordingTimers())
    }

    private fun view() = FutachaWebViews.create(ApplicationProvider.getApplicationContext())

    private fun hold() = checkNotNull(FutachaWebViews.hold()).also { held += it }

    @Test fun thePagesStopUnderTheLockAndRunAfterIt() {
        view()
        assertEquals(listOf("resume"), timers.calls)
        FutachaWebViews.setAppLocked(true)
        assertEquals("pause", timers.last)
        FutachaWebViews.setAppLocked(true)
        assertEquals(2, timers.calls.size, "the same state again puts nothing")
        FutachaWebViews.setAppLocked(false)
        assertEquals("resume", timers.last)
    }

    @Test fun aViewMadeUnderTheLockStartsStopped() {
        FutachaWebViews.setAppLocked(true)
        assertEquals(emptyList(), timers.calls, "no view, nothing to switch")
        view()
        assertEquals(listOf("pause"), timers.calls)
        view()
        assertEquals(listOf("pause", "pause"), timers.calls)
    }

    @Test fun aHoldKeepsThePagesRunningUnderTheLockUntilItIsReleasedOnce() {
        view()
        FutachaWebViews.setAppLocked(true)
        val first = hold()
        assertEquals("resume", timers.last)
        val second = hold()
        first.release()
        first.release()
        assertEquals("resume", timers.last, "a hold released twice gives back one place: the other still holds")
        assertTrue(!FutachaWebViews.paused)
        second.release()
        assertEquals("pause", timers.last)
        assertTrue(FutachaWebViews.paused)
    }

    @Test fun pastTheCapNoHoldIsGivenAndThePagesStayStopped() {
        view()
        FutachaWebViews.setAppLocked(true)
        repeat(FutachaWebViews.MAX_HOLDS) { hold() }
        assertNull(FutachaWebViews.hold())
        held.forEach { it.release() }
        held.clear()
        assertEquals("pause", timers.last)
    }

    /** The lock holder and the pages together: each change of the holder reaches the pages at once. */
    @Test fun theLockHolderStopsAndRunsThePages() {
        view()
        val holder = FutachaAppLockHolder()
        assertEquals("pause", timers.last, "a new holder is locked until the app content is shown")
        holder.unlockSession()
        assertEquals("pause", timers.last, "unlocked but the lock screen still shown")
        holder.setContentVisible(true)
        assertEquals("resume", timers.last)
        holder.lockSession()
        assertEquals("pause", timers.last, "locked in ON_STOP, before any recomposition")
        holder.unlockSession()
        assertEquals("resume", timers.last)
    }

    /** The posting step's order: its view is destroyed, then its hold given back; the pause goes to the page left. */
    @Test fun afterAPostTheNextPauseGoesToThePageThatIsLeft() {
        val page = view()
        val running = hold()
        val post = view()
        FutachaWebViews.setAppLocked(true)
        val sentBefore = timers.targets.size
        FutachaWebViews.destroy(post)
        running.release()
        assertEquals("pause", timers.last)
        assertTrue(timers.targets.drop(sentBefore).all { it === page }, "only the page left is sent anything")
        held.remove(running)
    }

    @Test fun aDestroyedViewIsNeverSentAnythingAndIsDestroyedOnce() {
        val page = view()
        val other = view()
        FutachaWebViews.destroy(other)
        FutachaWebViews.destroy(other)
        assertTrue(FutachaWebViews.isDestroyed(other))
        val sentBefore = timers.targets.size
        repeat(3) {
            FutachaWebViews.setAppLocked(true)
            hold().release()
            FutachaWebViews.setAppLocked(false)
        }
        held.clear()
        assertTrue(timers.targets.drop(sentBefore).isNotEmpty())
        assertTrue(timers.targets.drop(sentBefore).none { it === other }, "the destroyed view was sent a pause or resume")
        assertTrue(timers.targets.drop(sentBefore).all { it === page })
    }

    @Test fun aViewWhoseDestroyFailsIsStillOffTheList() {
        val page = view()
        val failing = FailingDestroyView(ApplicationProvider.getApplicationContext())
        FutachaWebViews.register(failing)
        val sentBefore = timers.targets.size
        kotlin.runCatching { FutachaWebViews.destroy(failing) }.let { assertTrue(it.isFailure) }
        FutachaWebViews.destroy(failing)
        assertEquals(1, failing.destroys, "a second destroy does not call it again")
        FutachaWebViews.setAppLocked(true)
        assertEquals("pause", timers.last)
        assertTrue(timers.targets.drop(sentBefore).all { it === page })
    }

    @Test fun whenTheLastViewIsDestroyedNothingIsSentUntilANewOne() {
        val only = view()
        FutachaWebViews.destroy(only)
        val sentBefore = timers.calls.size
        FutachaWebViews.setAppLocked(true)
        assertEquals(sentBefore, timers.calls.size, "no live view, nothing sent")
        val next = view()
        assertEquals("pause", timers.last)
        assertTrue(timers.targets.last() === next)
    }

    private enum class Fault { NONE, MAKE, BLOCK, CANCEL, STOP, DESTROY }

    /**
     * The posting step's shape, a hold around a view, with a failure or a cancel at each step: however it ends, the hold
     * is back (the pages stop under the lock again) and a view that was made is destroyed and off the list.
     */
    @Test fun theHoldIsBackAndTheViewDestroyedWhateverStepFails() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val page = view()
        FutachaWebViews.setAppLocked(true)
        var tried = 0
        Fault.entries.forEach { fault ->
            var made: WebView? = null
            val ended = runCatching {
                FutachaWebViews.withPagesRunning {
                    assertTrue(!FutachaWebViews.paused, "$fault: the pages run inside")
                    FutachaWebViews.withWebViewMadeBy({
                        if (fault == Fault.MAKE) throw IllegalStateException("make failed")
                        when (fault) {
                            Fault.STOP -> FailingStopView(context)
                            Fault.DESTROY -> FailingDestroyView(context)
                            else -> WebView(context)
                        }.also { FutachaWebViews.register(it); made = it }
                    }) {
                        when (fault) {
                            Fault.BLOCK -> throw IllegalStateException("block failed")
                            Fault.CANCEL -> throw kotlinx.coroutines.CancellationException("cancelled")
                            else -> "answer"
                        }
                    }
                }
            }
            tried++
            assertEquals(fault == Fault.NONE, ended.isSuccess, "$fault: $ended")
            assertTrue(FutachaWebViews.paused, "$fault: the hold was not given back")
            assertEquals("pause", timers.last, "$fault")
            made?.let { assertTrue(FutachaWebViews.isDestroyed(it), "$fault: the view was not destroyed") }
            assertEquals(fault == Fault.MAKE, made == null, "$fault")
            val sentBefore = timers.targets.size
            hold().release()
            held.clear()
            assertTrue(timers.targets.drop(sentBefore).all { it === page }, "$fault: only the page left is sent anything")
        }
        assertEquals(Fault.entries.size, tried)
    }

    @Test fun aWindowInFrontKeepsThePagesRunningWhileResumedOnly() {
        view()
        FutachaWebViews.setAppLocked(true)
        val owner = object : androidx.lifecycle.LifecycleOwner {
            val registry = androidx.lifecycle.LifecycleRegistry.createUnsafe(this)
            override val lifecycle get() = registry
        }
        FutachaWebViews.keepPagesRunningWhileResumed(owner)
        owner.registry.currentState = androidx.lifecycle.Lifecycle.State.RESUMED
        assertTrue(!FutachaWebViews.paused)
        owner.registry.handleLifecycleEvent(androidx.lifecycle.Lifecycle.Event.ON_PAUSE)
        assertTrue(FutachaWebViews.paused)
        owner.registry.handleLifecycleEvent(androidx.lifecycle.Lifecycle.Event.ON_RESUME)
        assertTrue(!FutachaWebViews.paused)
        owner.registry.currentState = androidx.lifecycle.Lifecycle.State.DESTROYED
        assertTrue(FutachaWebViews.paused, "a destroyed window holds nothing")
        assertEquals("pause", timers.last)
    }
}
