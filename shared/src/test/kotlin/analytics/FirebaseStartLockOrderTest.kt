package com.valoser.futacha.shared.analytics

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.remoteconfig.RemoteConfigComponent
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Firebase is started on the main thread only. Off it, Firebase's own locks are taken in different orders by different
 * threads, and Play services' background detector calls Firebase and Remote Config on the main thread when the app
 * comes to the front: a start off the main thread froze the app (twice, in two lock orders) or crashed it on the main
 * thread (Remote Config added an instance while the main thread walked them). On the main thread the start and the
 * detector's calls run one after the other, and the start makes every Remote Config instance the app's parts use.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class FirebaseStartLockOrderTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val options = FirebaseOptions.Builder()
        .setApplicationId("1:1234567890:android:0123456789abcdef")
        .setApiKey("test-only")
        .setProjectId("test-only")
        .build()

    private val handlerBefore = Thread.getDefaultUncaughtExceptionHandler()

    /**
     * Crashlytics, started with Firebase, wraps the default handler of uncaught errors and, with none under it, ends the
     * process. Under Robolectric, Analytics' own thread (Play services' measurement) then fails with a VerifyError, and
     * the test JVM ended: every class after this one went unrun (the full unit run stopped at about 330 classes from
     * 2026-12-13). A handler that only prints goes under Crashlytics' for this test, and the one before comes back after.
     */
    @BeforeTest fun printUncaughtErrorsOfFirebasesThreads() {
        Thread.setDefaultUncaughtExceptionHandler { thread, error -> System.err.println("Uncaught in ${thread.name}: $error") }
    }

    /**
     * Forgotten, not deleted: Firebase's parts are still starting on their own threads, and a part that then found its app
     * deleted failed there, in whichever later test the JVM was running.
     */
    @Suppress("VisibleForTests")
    @AfterTest fun forgetTheApps() {
        FirebaseApp.clearInstancesForTest()
        Thread.setDefaultUncaughtExceptionHandler(handlerBefore)
    }

    @Test
    fun offTheMainThreadFirebaseIsNotStarted() {
        var optionsRead = false
        val thread = Executors.newSingleThreadExecutor()
        val started = try {
            thread.submit<FirebaseApp?> {
                check(Looper.myLooper() != Looper.getMainLooper())
                ensureFirebaseInitialized(app, options = { optionsRead = true; options })
            }.get(30, TimeUnit.SECONDS)
        } finally {
            thread.shutdownNow()
        }
        assertNull(started)
        assertFalse(optionsRead, "a start off the main thread read the options")
        assertTrue(FirebaseApp.getApps(app).isEmpty(), "Firebase started off the main thread")
    }

    @Test
    fun onTheMainThreadTheStartMakesEveryRemoteConfigInstanceTheAppsPartsUse() {
        assertTrue(Looper.myLooper() == Looper.getMainLooper(), "the test runs on the main thread")
        val started = ensureFirebaseInitialized(app, options = { options })
        assertNotNull(started, "Firebase did not start on the main thread")
        val instances = RemoteConfigComponent::class.java.getDeclaredField("frcNamespaceInstancesStatic")
            .apply { isAccessible = true }.get(null) as Map<*, *>
        assertEquals(
            FIREBASE_REMOTE_CONFIG_NAMESPACES.toSet(),
            instances.keys.filter { it in FIREBASE_REMOTE_CONFIG_NAMESPACES }.toSet(),
            "the Remote Config instances made by the start"
        )
        // A second start takes the app as it is.
        assertEquals(started, ensureFirebaseInitialized(app, options = { options }))
    }

    @Test
    fun theTrackersNeverStartFirebase() {
        // On the main thread, where a start would be allowed: the trackers only take an app that was started.
        assertFalse(PlatformAnalytics.configure(app))
        PlatformPerformance.configure(app)
        PlatformCrashReporter.configure(app)
        assertTrue(FirebaseApp.getApps(app).isEmpty(), "a tracker started Firebase")
    }
}
