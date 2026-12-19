package com.valoser.futacha.wear

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The notification request: each answer, its stored form across a restart, the earlier mark, and what is offered. */
@RunWith(RobolectricTestRunner::class)
class NotificationPermissionTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val prefs get() = context.getSharedPreferences(NotificationAskStore.PREFS_NAME, Context.MODE_PRIVATE)

    @Before fun clear() { prefs.edit().clear().commit() }

    @Test fun eachAnswerFromEachStateIsToldApart() {
        for (before in NotificationAsk.entries) {
            assertEquals(NotificationAsk.Allowed, notificationAskAfter(before, granted = true, showRationale = false))
            assertEquals(NotificationAsk.Refused, notificationAskAfter(before, granted = false, showRationale = true))
            val closedOrSecondRefusal = notificationAskAfter(before, granted = false, showRationale = false)
            val expected = if (before == NotificationAsk.Refused || before == NotificationAsk.RefusedForGood) {
                NotificationAsk.RefusedForGood
            } else {
                NotificationAsk.ClosedOrNotShown
            }
            assertEquals(before.name, expected, closedOrSecondRefusal)
        }
    }

    @Test fun whatIsOfferedLeavesAWayToAllowInEveryStateUntilAllowed() {
        for (ask in NotificationAsk.entries) {
            val ui = notificationAskUi(33, granted = false, ask = ask)!!
            assertEquals(NOTIFICATION_ASK_REASON, ui.reason)
            assertTrue(ask.name, ui.canAsk || ui.canOpenSettings)
            assertEquals(ask.name, ask != NotificationAsk.RefusedForGood, ui.canAsk)
            // Where the dialog may no longer show (closed, refused again, taken back), the settings are offered too.
            assertEquals(ask.name, ask != NotificationAsk.NotAsked && ask != NotificationAsk.Refused, ui.canOpenSettings)
            assertNull(notificationAskUi(33, granted = true, ask = ask))
            assertNull(notificationAskUi(32, granted = false, ask = ask))
        }
        assertNull("nothing until the stored answer is read", notificationAskUi(33, granted = false, ask = null))
    }

    @Test fun eachAnswerIsReadBackAsItWasStored() {
        assertEquals(NotificationAsk.NotAsked, NotificationAskStore.read(prefs))
        for (ask in NotificationAsk.entries) {
            assertTrue(NotificationAskStore.write(prefs, ask))
            assertEquals(ask, NotificationAskStore.read(context.getSharedPreferences(NotificationAskStore.PREFS_NAME, Context.MODE_PRIVATE)))
        }
    }

    @Test fun theEarlierMarkIsReadAsAskedOnceAndAnAnswerAfterItWins() {
        prefs.edit().putBoolean(NotificationAskStore.KEY_EARLIER_ASKED, true).commit()
        assertEquals(NotificationAsk.AskedOnce, NotificationAskStore.read(prefs))
        // Asked once by the earlier version: closed, refused or allowed then is not known, so both ways are offered.
        val ui = notificationAskUi(33, granted = false, ask = NotificationAsk.AskedOnce)!!
        assertTrue(ui.canAsk && ui.canOpenSettings)
        NotificationAskStore.write(prefs, NotificationAsk.Refused)
        assertEquals(NotificationAsk.Refused, NotificationAskStore.read(prefs))
        prefs.edit().putBoolean(NotificationAskStore.KEY_EARLIER_ASKED, false).commit()
        assertEquals(NotificationAsk.Refused, NotificationAskStore.read(prefs))
    }

    @Test fun anAnswerALaterVersionWroteOffersBothWays() {
        prefs.edit().putString(NotificationAskStore.KEY_ANSWER, "something_new").commit()
        assertEquals(NotificationAsk.ClosedOrNotShown, NotificationAskStore.read(prefs))
    }
}
