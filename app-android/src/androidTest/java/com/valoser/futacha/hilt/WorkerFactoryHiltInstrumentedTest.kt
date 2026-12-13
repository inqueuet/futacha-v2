package com.valoser.futacha.hilt

import androidx.hilt.work.HiltWorkerFactory
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.TestListenableWorkerBuilder
import com.valoser.futacha.ArchiveReportWorker
import com.valoser.futacha.HistoryRefreshWorker
import com.valoser.futacha.StorageMaintenanceWorker
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import kotlin.test.assertIs
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * 10-11: the three workers are @HiltWorker and WorkManager builds them through HiltWorkerFactory.
 * The class names (the WorkSpec keys) are unchanged. Run with `-Pfutacha.hiltInstrumentation`.
 */
@HiltAndroidTest
class WorkerFactoryHiltInstrumentedTest {
    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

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
    fun hiltWorkerFactoryBuildsEachWorkerByItsClassName() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        assertIs<StorageMaintenanceWorker>(build<StorageMaintenanceWorker>(context))
        assertIs<ArchiveReportWorker>(build<ArchiveReportWorker>(context))
        assertIs<HistoryRefreshWorker>(build<HistoryRefreshWorker>(context))
    }

    private inline fun <reified W : androidx.work.ListenableWorker> build(context: android.content.Context): W =
        TestListenableWorkerBuilder<W>(context)
            .setWorkerFactory(workerFactory)
            .build()
}
