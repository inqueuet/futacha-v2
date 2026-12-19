package com.valoser.futacha.shared.ui.toshiaki

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Every share the person asks for is answered: a file the app never hands out is refused, a share sheet the system does
 * not start is said, and the plain call (a click) tells the person both. Before, a refused file was only logged and the
 * edit screens' messages never showed, and a failure to start was thrown at the click. The address goes out with the
 * type the caller gave: no provider is asked for it on the caller's thread.
 */
@RunWith(RobolectricTestRunner::class)
class ShareLauncherTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(Dispatchers.Main.immediate)

    /** A file saved to a folder the person chose: its address goes as it is. */
    private val saved = "content://com.android.externalstorage.documents/tree/primary%3AFutacha/document/primary%3AFutacha%2Fa.mp4"

    @Test fun aRefusedFileIsAnsweredAndNothingStarts() = runBlocking {
        val jar = File(app.filesDir, "futacha/cookies/cookies.json").apply { parentFile!!.mkdirs(); writeText("{}") }
        assertEquals(ShareOutcome.Refused, ShareLauncher(app, scope).share("", "application/json", jar.path))
        assertNull(shadowOf(app as android.app.Application).nextStartedActivity)
    }

    @Test fun aStartedShareCarriesTheTypeItWasGiven() = runBlocking {
        assertEquals(ShareOutcome.Started, ShareLauncher(app, scope).share("t", "video/mp4", saved))
        val chooser = shadowOf(app as android.app.Application).nextStartedActivity
        val sent = chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals("video/mp4", sent.clipData!!.description.getMimeType(0))
        assertEquals(1, sent.clipData!!.itemCount)
    }

    @Test fun aShareSheetNotStartedIsAnsweredNotThrown() = runBlocking {
        val noSheet = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent?) = throw ActivityNotFoundException("none")
        }
        assertEquals(ShareOutcome.NotStarted, ShareLauncher(noSheet, scope).share("t", "text/plain", null))
        val refusing = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent?) = throw SecurityException("no")
        }
        assertEquals(ShareOutcome.NotStarted, ShareLauncher(refusing, scope).share("t", "text/plain", null))
    }

    @Test fun aClickTellsThePersonWhenNothingWasShared() {
        val jar = File(app.filesDir, "futacha/cookies/cookies.json").apply { parentFile!!.mkdirs(); writeText("{}") }
        ShareLauncher(app, scope)("", "application/json", jar.path)
        repeat(50) { if (ShadowToast.getLatestToast() == null) { Thread.sleep(20); ShadowLooper.idleMainLooper() } }
        assertEquals("このファイルは共有できません", ShadowToast.getTextOfLatestToast())
        val noSheet = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent?) = throw ActivityNotFoundException("none")
        }
        ShareLauncher(noSheet, scope)("t", "text/plain", null)
        ShadowLooper.idleMainLooper()
        assertEquals("共有を始められませんでした", ShadowToast.getTextOfLatestToast())
    }
}
