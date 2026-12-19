package com.valoser.futacha

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import kotlinx.coroutines.launch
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
         * drop it); a chained job with nothing left to wait for ends at once. The registration runs on [scope], never on
         * the caller's thread (which may hold a lock), and [onResult] is told once: null when stored, the reason when not.
         */
        fun enqueue(work: BackgroundWork, scope: kotlinx.coroutines.CoroutineScope, onResult: (Throwable?) -> Unit) {
            val request = OneTimeWorkRequestBuilder<TransferKeepAliveWorker>().build()
            val _ = scope.launch {
                onResult(
                    when (val outcome = work.enqueueUnique(UNIQUE_WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)) {
                        WorkRequestOutcome.Stored -> null
                        is WorkRequestOutcome.Refused -> outcome.reason
                        WorkRequestOutcome.Unknown -> java.util.concurrent.TimeoutException("not stored in time")
                    }
                )
            }
        }
    }
}
