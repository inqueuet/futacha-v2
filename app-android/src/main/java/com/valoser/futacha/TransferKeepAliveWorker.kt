package com.valoser.futacha

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.valoser.futacha.shared.util.TransferKeepAlive

/**
 * Phase 14 11-D6: runs while a download the user started is running (the voice data, an analysis model), so the
 * process is not cached and frozen when the app goes to the background (see [TransferKeepAlive]). It does no work of
 * its own and shows nothing: it waits for the downloads. When the system stops it (its time limit), WorkManager runs
 * it again, and it waits again for what is still running.
 */
@androidx.hilt.work.HiltWorker
class TransferKeepAliveWorker @dagger.assisted.AssistedInject constructor(
    @dagger.assisted.Assisted appContext: Context,
    @dagger.assisted.Assisted params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    // It touches no store, but keeps the rule every worker follows (12-S1): a download starts from the settings, so the
    // database is open already and the wait returns at once; with the database stopped no download runs.
    override suspend fun doWork(): Result = BackgroundDatabaseGate.runWhenOpen(applicationContext, quiet = Result.success()) {
        TransferKeepAlive.awaitAll()
        Result.success()
    }

    companion object {
        internal const val UNIQUE_WORK_NAME = "transfer_keep_alive"

        /**
         * APPEND_OR_REPLACE: a transfer started while a job is ending still gets a job (chained after it, KEEP would
         * drop it); a chained job with nothing left to wait for ends at once.
         */
        fun enqueue(context: Context, onResult: (Throwable?) -> Unit = {}) {
            val request = OneTimeWorkRequestBuilder<TransferKeepAliveWorker>().build()
            val operation = WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
            // The registration itself can fail after this returns (its database write): told, not dropped.
            observeRegistration(operation.result, onResult)
        }

        /** Calls [onResult] once [result] is done: null when it worked, the reason when it failed. */
        @Suppress("TooGenericExceptionCaught") // any failure of the registration is reported to onResult
        internal fun observeRegistration(
            result: com.google.common.util.concurrent.ListenableFuture<*>,
            onResult: (Throwable?) -> Unit,
        ) {
            result.addListener({
                val failure = try {
                    result.get()
                    null
                } catch (failed: java.util.concurrent.ExecutionException) {
                    failed.cause ?: failed
                } catch (failure: Exception) {
                    failure
                }
                onResult(failure)
            }, Runnable::run)
        }
    }
}
