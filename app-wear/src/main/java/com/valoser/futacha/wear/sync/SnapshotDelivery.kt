package com.valoser.futacha.wear.sync

import com.google.android.gms.tasks.Task
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A delivered snapshot item: [save] decides whether the store takes it, and only then is the phone's protocol version
 * that came with it recorded, with its sender and the phones connected now ([connectedNodes]; null when unknown), by the
 * same rule as a read-back item (`WatchPhoneModeStore.recordReadBackPhoneProtocolVersion`: fresh only from a connected
 * phone). Before, the version was recorded first: an empty, unreadable or older snapshot the store refused, or a late
 * item from a phone replaced since, still marked the phone's version as new. Answers whether the snapshot is to be
 * acknowledged.
 */
internal suspend fun takeSnapshotItem(
    version: Int,
    sourceNodeId: String?,
    save: suspend () -> Boolean,
    connectedNodes: suspend () -> Set<String>?,
    record: (version: Int, sourceNodeId: String?, connected: Set<String>?) -> Unit,
): Boolean {
    if (!save()) return false
    record(version, sourceNodeId, connectedNodes())
    return true
}

/** How handing an ACK to Play services ended. */
internal enum class AckHandOver { Taken, Failed, Late }

/**
 * Hands an ACK to Play services and waits at most [waitMillis] for it to be taken. Every way it can end is an answer,
 * never a throw, so the listener goes on with the next item: a [put] that throws before it returns a task, a task that
 * fails, one Play cancels (only a cancel of the caller itself goes on), and one that is late. Before, the put was made
 * outside the try, and a task Play cancelled was thrown on as the caller's own cancel.
 */
internal suspend fun handOverAck(waitMillis: Long, put: () -> Task<*>, failed: (Exception) -> Unit): AckHandOver =
    withTimeoutOrNull(waitMillis) {
        try {
            put().await()
            AckHandOver.Taken
        } catch (cancelled: CancellationException) {
            // The caller's own cancel (or the time limit) goes on; a task Play cancelled is a failed hand-over.
            currentCoroutineContext().ensureActive()
            failed(cancelled)
            AckHandOver.Failed
        } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // whatever Play services failed with
            failed(failure)
            AckHandOver.Failed
        }
    } ?: AckHandOver.Late
