package com.valoser.futacha

import androidx.work.ListenableWorker
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StorageMaintenanceWorkerTest {
    @Test
    fun buildConstraints_requiresSafeMaintenanceConditions() {
        val constraints = StorageMaintenanceWorker.buildConstraints()

        assertTrue(constraints.requiresCharging())
        assertTrue(constraints.requiresDeviceIdle())
        assertTrue(constraints.requiresBatteryNotLow())
        // The cleanup must also run when storage is low (it frees space).
        assertFalse(constraints.requiresStorageNotLow())
    }

    // Audit 13: a failure to get the file system used to end as success, skipping the log and the retry.
    @Test
    fun aFileSystemThatCannotBeObtainedIsRetriedThenFails() = runBlocking {
        val warnings = mutableListOf<String>()
        val first = StorageMaintenanceWorker.runMaintenance(
            runAttemptCount = 0,
            warn = { warnings += it },
            fileSystem = { throw IllegalStateException("storage not ready") }
        )
        val last = StorageMaintenanceWorker.runMaintenance(
            runAttemptCount = 2,
            warn = { warnings += it },
            fileSystem = { throw IllegalStateException("storage not ready") }
        )

        assertEquals(ListenableWorker.Result.retry(), first)
        assertEquals(ListenableWorker.Result.failure(), last)
        assertEquals(2, warnings.size)
        assertTrue(warnings.all { "storage not ready" in it })
    }
}
