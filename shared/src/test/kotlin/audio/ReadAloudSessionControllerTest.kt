package com.valoser.futacha.shared.audio

import android.os.Bundle
import android.os.Looper
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 9-4: only the controllers the read-aloud session should serve may connect to it. */
@RunWith(RobolectricTestRunner::class)
class ReadAloudSessionControllerTest {
    private val player = ReadAloudPlayer(Looper.getMainLooper()) {}
    private val session = MediaSession.Builder(ApplicationProvider.getApplicationContext(), player).setId("test").build()

    @AfterTest fun release() { session.release(); player.release() }

    private fun controller(packageName: String, trusted: Boolean) = MediaSession.ControllerInfo.createTestOnlyControllerInfo(
        packageName, 0, 0, MediaSession.ControllerInfo.LEGACY_CONTROLLER_VERSION,
        MediaSession.ControllerInfo.LEGACY_CONTROLLER_INTERFACE_VERSION, trusted, Bundle.EMPTY, false)

    private fun accepts(packageName: String, trusted: Boolean = false, sdk: Int = 35) =
        AndroidSpeechPlaybackService.acceptsController(session, controller(packageName, trusted), "com.valoser.futacha", sdk)

    @Test fun ownAppAndTrustedControllersConnect() {
        assertTrue(accepts("com.valoser.futacha"))
        assertTrue(accepts("com.android.systemui", trusted = true))
        assertTrue(accepts("com.google.android.wearable.app", trusted = true))
    }

    @Test fun anUntrustedAppIsRefused() {
        assertFalse(accepts("com.example.other"))
        assertFalse(accepts(MediaSession.ControllerInfo.LEGACY_CONTROLLER_PACKAGE_NAME, sdk = 28))
    }

    @Test fun anUnnamedLegacyControllerConnectsBeforeApi28() {
        assertTrue(accepts(MediaSession.ControllerInfo.LEGACY_CONTROLLER_PACKAGE_NAME, sdk = 27))
        assertFalse(accepts("com.example.other", sdk = 27))
    }
}
