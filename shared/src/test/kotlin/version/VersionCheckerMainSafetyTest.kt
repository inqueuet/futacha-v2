package com.valoser.futacha.shared.version

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.PackageManager
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import com.valoser.futacha.shared.network.http.HttpResponseView
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The update check may be started from the main thread: the installer's name (PackageManager) and the offer record
 * (SharedPreferences) are read on other threads, and the version itself is the value the checker was made with.
 */
@RunWith(RobolectricTestRunner::class)
class VersionCheckerMainSafetyTest {
    private class Recording(base: Context) : ContextWrapper(base) {
        val asked = ConcurrentLinkedQueue<Pair<String, Thread>>()
        override fun getPackageManager(): PackageManager {
            asked += "PackageManager" to Thread.currentThread()
            return super.getPackageManager()
        }
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
            asked += "SharedPreferences" to Thread.currentThread()
            return super.getSharedPreferences(name, mode)
        }
        override fun getApplicationContext(): Context = this
    }

    /** Answers GitHub's latest release without a network. */
    private object NewerRelease : FutachaHttp {
        @Suppress("UNCHECKED_CAST")
        override suspend fun <T> execute(request: HttpRequestSpec, block: suspend (HttpResponseView) -> T): T =
            """{"tag_name":"v99.0.0","name":"99","body":"notes"}""" as T
    }

    @Test fun theCheckAsksTheSystemAndTheDiskOffTheCallersThread() {
        val context = Recording(RuntimeEnvironment.getApplication())
        val checker = createVersionChecker(context, NewerRelease, currentVersion = "1.2.3")
        val caller = Thread.currentThread()
        val info = runBlocking { checker.checkForUpdate() }
        assertNotNull(info, "a newer release is offered")
        assertEquals("1.2.3", info.currentVersion)
        val kinds = context.asked.map { it.first }.toSet()
        assertTrue("PackageManager" in kinds && "SharedPreferences" in kinds, "both were read: $kinds")
        assertTrue(context.asked.none { it.second === caller }, "read on the caller's thread: ${context.asked.map { it.first }}")
        assertTrue(context.asked.isNotEmpty())
    }

    @Test fun theVersionIsTheValueItWasMadeWithAndAsksNothing() {
        val context = Recording(RuntimeEnvironment.getApplication())
        val checker = createVersionChecker(context, NewerRelease, currentVersion = "15.0")
        assertEquals("15.0", checker.currentVersion)
        assertTrue(context.asked.isEmpty(), "the version asked the system: ${context.asked.map { it.first }}")
    }
}
