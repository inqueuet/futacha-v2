package com.valoser.futacha

import android.app.Activity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

/**
 * The in-app update controller against the orders Play's answers and the screen's life come in: a flow that ended without
 * telling, an answer after the screen left, and a record that could not be read. (Robolectric for the app's log.)
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34], application = android.app.Application::class)
class InAppUpdateOrderTest {
    private class Screen : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
        fun to(state: Lifecycle.State) { registry.currentState = state }
    }

    /** Play's answers wait until the test gives them, in order. */
    private class FakePlay : PlayUpdates {
        val waiting = ArrayDeque<(PlayUpdateInfo) -> Unit>()
        val started = mutableListOf<AndroidInAppUpdateKind>()
        var flowResult: ((Int) -> Unit)? = null
        override fun register(onInstallStatus: (Int) -> Unit) = Unit
        override fun unregister() = Unit
        override fun info(onAnswer: (PlayUpdateInfo) -> Unit, onFailure: (Exception) -> Unit) { waiting += onAnswer }
        override fun startFlow(
            info: PlayUpdateInfo, kind: AndroidInAppUpdateKind, onResult: (Int) -> Unit, onFailure: (Exception) -> Unit,
        ): Boolean {
            started += kind
            flowResult = onResult
            return true
        }
        override fun complete(onFailure: (Exception) -> Unit) = Unit
        fun answer(info: PlayUpdateInfo) = waiting.removeFirst()(info)
    }

    private class MemoryStore(var record: String? = null, val unreadable: Boolean = false) : InAppUpdateFlowStore {
        override fun read(): String? = if (unreadable) throw IllegalStateException("unreadable") else record
        override fun write(record: String?) { this.record = record }
    }

    private val now = Executor { it.run() }

    private fun info(
        status: Int = InstallStatus.UNKNOWN,
        availability: Int = UpdateAvailability.UPDATE_AVAILABLE,
    ) = PlayUpdateInfo(status, availability, availableVersionCode = 165, stalenessDays = 0, updatePriority = 0,
        flexibleAllowed = true, immediateAllowed = true)

    private class Made(val controller: AndroidInAppUpdateController, val play: FakePlay, val screen: Screen) {
        var downloaded = 0
    }

    private fun made(record: InAppUpdateFlowRecord = InAppUpdateFlowRecord(MemoryStore(), now, now)): Made {
        val screen = Screen().apply { to(Lifecycle.State.RESUMED) }
        val play = FakePlay()
        lateinit var made: Made
        val controller = AndroidInAppUpdateController(screen.lifecycle, play, record, { made.downloaded++ }, {})
        made = Made(controller, play, screen)
        controller.register()
        return made
    }

    /** An OK result and then no install status: the next resume still asks Play, and finds the finished download. */
    @Test fun aFlowThatEndedWithoutTellingDoesNotStopTheResumeCheck() {
        val m = made()
        m.controller.checkForNewUpdate()
        m.play.answer(info())
        assertEquals(listOf(AndroidInAppUpdateKind.FLEXIBLE), m.play.started)
        m.play.flowResult!!(Activity.RESULT_OK)

        m.controller.resumeUpdateIfNeeded()
        assertEquals("the resume asked Play", 1, m.play.waiting.size)
        m.play.answer(info(status = InstallStatus.DOWNLOADED))
        assertEquals(1, m.downloaded)
    }

    /** A flow Play says failed, found at a resume, no longer holds back the next check's start. */
    @Test fun aFailedFlowFoundAtAResumeLetsTheNextCheckStart() {
        val m = made()
        m.controller.checkForNewUpdate()
        m.play.answer(info())
        m.play.flowResult!!(Activity.RESULT_OK)
        m.controller.resumeUpdateIfNeeded()
        m.play.answer(info(status = InstallStatus.FAILED))

        m.controller.checkForNewUpdate()
        m.play.answer(info())
        assertEquals(listOf(AndroidInAppUpdateKind.FLEXIBLE, AndroidInAppUpdateKind.FLEXIBLE), m.play.started)
    }

    /** Asked, then the person left, then Play answered: nothing starts until the screen is resumed again, then once. */
    @Test fun anAnswerAfterTheScreenLeftStartsNothingUntilItResumes() {
        val m = made()
        m.controller.checkForNewUpdate()
        m.screen.to(Lifecycle.State.CREATED)
        m.play.answer(info())
        assertEquals(emptyList<AndroidInAppUpdateKind>(), m.play.started)

        m.screen.to(Lifecycle.State.RESUMED)
        m.controller.resumeUpdateIfNeeded()
        m.play.answer(info())
        assertEquals(listOf(AndroidInAppUpdateKind.FLEXIBLE), m.play.started)
    }

    /** An interrupted immediate flow found while the screen is not shown is resumed only once it is. */
    @Test fun anInterruptedImmediateFlowIsResumedOnlyOnAShownScreen() {
        val m = made(InAppUpdateFlowRecord(MemoryStore(record = "IMMEDIATE:165"), now, now))
        m.screen.to(Lifecycle.State.STARTED)
        m.controller.resumeUpdateIfNeeded()
        m.play.answer(info(availability = UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS))
        assertEquals(emptyList<AndroidInAppUpdateKind>(), m.play.started)

        m.screen.to(Lifecycle.State.RESUMED)
        m.controller.resumeUpdateIfNeeded()
        m.play.answer(info(availability = UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS))
        assertEquals(listOf(AndroidInAppUpdateKind.IMMEDIATE), m.play.started)
    }

    /**
     * A record that could not be read is not "no record": a flow in progress is left to finish, never taken over as an
     * immediate one (before, a failed read counted as read and empty).
     */
    @Test fun anUnreadableRecordNeverTakesAFlowOverFullScreen() {
        val record = InAppUpdateFlowRecord(MemoryStore(unreadable = true), now, now)
        assertEquals(InAppUpdateFlowRecord.Read.Unreadable, record.current)
        val m = made(record)
        m.controller.resumeUpdateIfNeeded()
        m.play.answer(info(availability = UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS))
        assertEquals(emptyList<AndroidInAppUpdateKind>(), m.play.started)
    }

    /**
     * A recreated screen reads what the one before set, though its write has not reached the file: one record, written
     * in order on one writer.
     */
    @Test fun aRecreatedScreenReadsTheRecordTheOneBeforeSetBeforeItsWrite() {
        val writes = ArrayDeque<Runnable>()
        val store = MemoryStore()
        val record = InAppUpdateFlowRecord(store, { writes += it }, now)
        writes.removeFirst().run() // the read
        val first = made(record)
        first.controller.checkForNewUpdate()
        first.play.answer(info())
        first.controller.unregister()
        assertEquals("not written yet", null, store.record)

        val second = made(record)
        second.controller.resumeUpdateIfNeeded()
        second.play.answer(info(status = InstallStatus.DOWNLOADING, availability = UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS))
        assertEquals("the flexible download is left to finish", emptyList<AndroidInAppUpdateKind>(), second.play.started)
        writes.forEach { it.run() }
        assertEquals("FLEXIBLE:165", store.record)
    }

    /** A record set before the file's read ended is newer than the file: the read does not bring the older one back. */
    @Test fun aSetBeforeTheReadEndedIsNotReplacedByTheFile() {
        val writes = ArrayDeque<Runnable>()
        val record = InAppUpdateFlowRecord(MemoryStore(record = "IMMEDIATE:164"), { writes += it }, now)
        record.set("FLEXIBLE:165")
        writes.removeFirst().run() // the read, queued first
        assertEquals(InAppUpdateFlowRecord.Read.Value("FLEXIBLE:165"), record.current)
    }

    /** The check waits for the record's read, and runs on the main executor once it ends. */
    @Test fun aCheckWaitsForTheRecordsRead() {
        val reads = ArrayDeque<Runnable>()
        val onMain = ArrayDeque<Runnable>()
        val record = InAppUpdateFlowRecord(MemoryStore(record = "FLEXIBLE:165"), { reads += it }, { onMain += it })
        val m = made(record)
        m.controller.resumeUpdateIfNeeded()
        m.play.answer(info(status = InstallStatus.DOWNLOADING, availability = UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS))
        assertTrue(onMain.isEmpty())
        reads.removeFirst().run()
        onMain.removeFirst().run()
        assertEquals(emptyList<AndroidInAppUpdateKind>(), m.play.started)
    }
}
