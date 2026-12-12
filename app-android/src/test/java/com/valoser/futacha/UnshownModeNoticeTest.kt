package com.valoser.futacha

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A saved mode switch whose new screen the system refused to start is said once at the next start of the app. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
// A plain Application: the app's own one starts its services, which a test of this class does not need.
@org.robolectric.annotation.Config(sdk = [34], application = android.app.Application::class)
class UnshownModeNoticeTest {
    private var stored: String? = null
    private val notice = UnshownModeNotice(read = { stored }, write = { stored = it })

    @Test
    fun aRefusedStartIsKeptAndSaidOnceAtTheNextStart() {
        assertFalse(notice.startOrKeep { throw SecurityException("background start refused") })
        assertEquals(UNSHOWN_MODE_MESSAGE, notice.pending())
        // Not shown yet (the screen went first): still there next time.
        assertEquals(UNSHOWN_MODE_MESSAGE, notice.pending())
        notice.acknowledge()
        assertNull(notice.pending())
    }

    @Test
    fun aStartThatWorksLeavesNothingToSay() {
        var started = false
        assertTrue(notice.startOrKeep { started = true })
        assertTrue(started)
        assertNull(notice.pending())
    }

    /** A refusal after the screen was scheduled (scheduling itself worked) is the case this keeps. */
    @Test
    fun theScheduledStartFailingLaterIsKeptEvenThoughSchedulingWorked() {
        val scheduled = mutableListOf<() -> Unit>()
        // Scheduling returns at once; the start runs later and is refused.
        scheduled += { notice.startOrKeep { throw IllegalStateException("not allowed now") } }
        assertNull(notice.pending())
        scheduled.single().invoke()
        assertEquals(UNSHOWN_MODE_MESSAGE, notice.pending())
    }
}
