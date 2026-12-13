package com.valoser.futacha.hilt

import com.valoser.futacha.di.NetworkServices
import com.valoser.futacha.shared.util.FileSystem
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * The Hilt graph on a device (H-5): NetworkServices is a singleton built from the
 * StorageModule objects and reaches ready off the main thread. Run with
 * `-Pfutacha.hiltInstrumentation` (see HiltTestRunner).
 */
@HiltAndroidTest
class NetworkServicesHiltInstrumentedTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Inject
    lateinit var networkServices: NetworkServices

    @Inject
    lateinit var networkServicesAgain: NetworkServices

    @Inject
    lateinit var fileSystem: FileSystem

    @Inject
    lateinit var appStateStoreForStart: com.valoser.futacha.shared.state.AppStateStore

    @Before
    fun inject() {
        hiltRule.inject()
        // As FutachaApplication would: the storage start steps, from the app's own list.
        com.valoser.futacha.AppStorageStart.all(
            androidx.test.core.app.ApplicationProvider.getApplicationContext(),
            appStateStoreForStart,
        )
    }

    @Test
    fun networkServicesIsASingletonThatBecomesReady() = runBlocking {
        assertSame(networkServices, networkServicesAgain)
        assertNotNull(fileSystem)
        assertEquals(false, networkServices.ready.value)

        networkServices.start(MutableStateFlow(0))
        val (ready, error) = withTimeout(30_000) {
            combine(networkServices.ready, networkServices.error) { ready, error -> ready to error }
                .first { (ready, error) -> ready || error != null }
        }

        assertNull(error)
        assertTrue(ready)
        assertNotNull(networkServices.futabaHttp)
        assertNotNull(networkServices.boardRepository)
        assertNotNull(networkServices.watchSyncManager)
        assertTrue(TestAppScopeModule.failures.isEmpty(), "${TestAppScopeModule.failures}")
    }
}
