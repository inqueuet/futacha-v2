package com.valoser.futacha

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.valoser.futacha.shared.util.AndroidFileSystem
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Cleans temporary files in app-scoped external storage only while the device is idle and charging.
 * Startup cleanup intentionally excludes these roots because Context.getExternalFilesDirs may block.
 */
@androidx.hilt.work.HiltWorker
class StorageMaintenanceWorker @dagger.assisted.AssistedInject constructor(
    @dagger.assisted.Assisted appContext: Context,
    @dagger.assisted.Assisted params: WorkerParameters,
    private val fileSystemProvider: dagger.Lazy<com.valoser.futacha.shared.util.FileSystem>
) : CoroutineWorker(appContext, params) {

    // 12-S1 (design part 2, 1-4): the storage housekeeping waits for the compatibility database's opening like the
    // other background work; a stop or a slow open leaves this run to the next one.
    override suspend fun doWork(): Result = BackgroundDatabaseGate.runWhenOpen(applicationContext, quiet = Result.success()) {
        runMaintenance(runAttemptCount) {
            fileSystemProvider.get()
        }
    }

    companion object {
        /**
         * One maintenance pass. A failure to obtain the file system (audit 13) takes the same log-and-retry path as a
         * failed cleanup, instead of counting as success and postponing the cleanup to the next period.
         */
        internal suspend fun runMaintenance(
            runAttemptCount: Int,
            cleanup: suspend (AndroidFileSystem) -> Int = { fileSystem ->
                withContext(Dispatchers.IO) {
                    fileSystem.cleanupTempFiles(includeExternalStorage = true).getOrThrow()
                }
            },
            warn: (String) -> Unit = { message -> Logger.w(TAG, message) },
            fileSystem: () -> com.valoser.futacha.shared.util.FileSystem
        ): Result = try {
            // Only the Android file system has app-scoped external temp roots; any other implementation has
            // nothing to clean here.
            when (val resolved = fileSystem()) {
                is AndroidFileSystem -> {
                    val deletedCount = cleanup(resolved)
                    if (deletedCount > 0) {
                        Logger.i(TAG, "Cleaned up $deletedCount stale temporary files")
                    }
                }
                else -> Unit
            }
            Result.success()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            warn("Storage maintenance failed: ${error.message}")
            if (runAttemptCount < MAX_RETRY_ATTEMPTS) Result.retry() else Result.failure()
        }

        private const val TAG = "StorageMaintenanceWorker"
        internal const val UNIQUE_WORK_NAME = "storage_temp_cleanup_periodic"
        private const val REPEAT_INTERVAL_HOURS = 24L
        private const val MAX_RETRY_ATTEMPTS = 2

        internal fun buildConstraints(): Constraints = Constraints.Builder()
            .setRequiresCharging(true)
            .setRequiresDeviceIdle(true)
            .setRequiresBatteryNotLow(true)
            // No storage-not-low: this cleanup frees space, so a full device is when it is needed most.
            .build()

        fun enqueuePeriodic(workManager: WorkManager) {
            val request = PeriodicWorkRequestBuilder<StorageMaintenanceWorker>(
                REPEAT_INTERVAL_HOURS,
                TimeUnit.HOURS
            )
                .setConstraints(buildConstraints())
                .build()
            workManager.enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
