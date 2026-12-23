package com.valoser.futacha.shared.ui.util

import android.app.Activity
import android.view.WindowManager
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowDialog
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class PlatformDialogTest {
    @Test fun aDialogTakesTheScreensProtectionAndIsDismissed() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val dialog = PlatformDialog()
        dialog.show(activity) { it.setTitle("x").setMessage("y") }
        val shown = ShadowDialog.getLatestDialog()
        assertTrue(shown.isShowing)
        assertTrue(shown.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)

        dialog.dismiss()
        assertFalse(shown.isShowing)
    }

    @Test fun anUnprotectedScreenGivesNoProtection() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        PlatformDialog().show(activity) { it.setTitle("x") }
        assertEquals(0, ShadowDialog.getLatestDialog().window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
    }

    @Test fun anEndingActivityShowsNothing() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.finish()
        PlatformDialog().show(activity) { it.setTitle("x") }
        assertNull(ShadowDialog.getLatestDialog())
    }

    @Test fun aSecondDialogReplacesTheFirst() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val dialog = PlatformDialog()
        dialog.show(activity) { it.setTitle("first") }
        val first = ShadowDialog.getLatestDialog()
        dialog.show(activity) { it.setTitle("second") }
        assertFalse(first.isShowing)
        assertTrue(ShadowDialog.getLatestDialog().isShowing)
    }
}
