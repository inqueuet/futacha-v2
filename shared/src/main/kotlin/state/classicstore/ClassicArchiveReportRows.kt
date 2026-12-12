package com.valoser.futacha.shared.state.classicstore

import android.content.ContentValues
import com.valoser.futacha.shared.classic.ARCHIVE_REPORT_MAINTENANCE_BATCH_ROWS
import com.valoser.futacha.shared.classic.ARCHIVE_REPORT_MAINTENANCE_START_ROWS
import com.valoser.futacha.shared.classic.ARCHIVE_REPORT_MAINTENANCE_TARGET_ROWS
import com.valoser.futacha.shared.classic.ArchiveReportPayload
import com.valoser.futacha.shared.classic.buildArchiveReportPayload
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

// The archive-report outbox rows of the store (reports waiting to be sent, retried and trimmed). Split out of AndroidCompatibilityStore.kt.

internal data class ArchiveReportDbRow(
    val threadId: String,
    val threadUrl: String,
    val nextAttemptAt: Long,
    val attemptCount: Int,
    val batchRequestId: String?,
    val batchPayloadHash: String?
) {
    fun normalized() = com.valoser.futacha.shared.classic.NormalizedArchiveThread(threadId, threadUrl)
}

internal fun ClassicSql.archiveReportRowCount(): Int = query(
    "archive_report_outbox", arrayOf("COUNT(*)"), null, null, null, null, null
).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }

/** Rows waiting to be sent, due or not. */
internal fun ClassicSql.archiveReportSendableCount(): Int = query(
    "archive_report_outbox",
    arrayOf("COUNT(*)"),
    "state IN ('pending','retry')",
    null,
    null,
    null,
    null
).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }

/**
 * Rows a run started now could send: unsent and due (audit 56). A row still in its first delay, backing off after a
 * failure or held by the server is not counted toward the urgent send, which could not take it anyway.
 */
internal fun ClassicSql.archiveReportDueCount(nowEpochMillis: Long): Int = query(
    "archive_report_outbox",
    arrayOf("COUNT(*)"),
    "state IN ('pending','retry') AND next_attempt_at<=?",
    arrayOf(nowEpochMillis.toString()),
    null,
    null,
    null
).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }

internal fun ArchiveReportPayload.isValidArchiveReportPayload(): Boolean =
    bytes.size <= com.valoser.futacha.shared.classic.ARCHIVE_REPORT_MAX_BODY_BYTES &&
        threadIds.size == urls.size &&
        buildArchiveReportPayload(
            requestId,
            threadIds.zip(urls).map { (threadId, url) ->
                com.valoser.futacha.shared.classic.NormalizedArchiveThread(threadId, url)
            }
        )?.let { rebuilt ->
            rebuilt.threadIds == threadIds && rebuilt.urls == urls && rebuilt.sha256 == sha256
        } == true

internal fun ClassicSql.readArchiveReportRows(
    selection: String,
    selectionArgs: Array<String>,
    limit: String? = null
): List<ArchiveReportDbRow> = query(
    "archive_report_outbox",
    arrayOf(
        "thread_id", "thread_url", "next_attempt_at", "CASE WHEN attempt_count<0 THEN 0 " +
            "WHEN attempt_count>2147483647 THEN 2147483647 ELSE attempt_count END",
        "batch_request_id", "batch_payload_hash"
    ),
    selection,
    selectionArgs,
    null,
    null,
    "thread_id ASC",
    limit
).use { cursor ->
    buildList {
        while (cursor.moveToNext()) {
            add(
                ArchiveReportDbRow(
                    threadId = cursor.getString(0),
                    threadUrl = cursor.getString(1),
                    nextAttemptAt = cursor.getLong(2),
                    attemptCount = cursor.getInt(3),
                    batchRequestId = if (cursor.isNull(4)) null else cursor.getString(4),
                    batchPayloadHash = if (cursor.isNull(5)) null else cursor.getString(5)
                )
            )
        }
    }
}

internal fun ClassicSql.updateArchiveReportRows(
    threadIds: List<String>,
    values: ContentValues,
    additionalWhere: String,
    additionalArgs: Array<String> = emptyArray()
): Int {
    if (threadIds.isEmpty()) return 0
    val placeholders = threadIds.joinToString(",") { "?" }
    return update(
        "archive_report_outbox",
        values,
        "thread_id IN ($placeholders) AND ($additionalWhere)",
        (threadIds + additionalArgs).toTypedArray()
    )
}

/** Makes room for at least one row (a retry batch is dropped whole) without ever deleting a sending row. */
internal fun ClassicSql.makeArchiveReportCapacity(): Boolean {
    val oldestPending = query(
        "archive_report_outbox", arrayOf("thread_id"),
        "state='pending' AND batch_request_id IS NULL", null, null, null,
        "first_seen_at ASC", "1"
    ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    if (oldestPending != null) {
        return delete("archive_report_outbox", "thread_id=?", arrayOf(oldestPending)) > 0
    }
    val retry = query(
        "archive_report_outbox", arrayOf("thread_id", "batch_request_id"),
        "state='retry'", null, null, null, "first_seen_at ASC", "1"
    ).use { cursor ->
        if (!cursor.moveToFirst()) null
        else cursor.getString(0) to if (cursor.isNull(1)) null else cursor.getString(1)
    }
    if (retry != null) {
        return if (retry.second == null) {
            delete("archive_report_outbox", "thread_id=?", arrayOf(retry.first)) > 0
        } else {
            delete("archive_report_outbox", "state='retry' AND batch_request_id=?", arrayOf(retry.second)) > 0
        }
    }
    val finalized = query(
        "archive_report_outbox", arrayOf("thread_id"),
        "state IN ('accepted','abandoned')", null, null, null, "first_seen_at ASC", "1"
    ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    return finalized != null && delete("archive_report_outbox", "thread_id=?", arrayOf(finalized)) > 0
}

/**
 * Bounded background maintenance required by client.txt §6. It never touches sending
 * rows and never runs in the foreground enqueue transaction. Finalized rows are only
 * eligible after their retention expiry; pending/retry rows are removed oldest-first,
 * keeping retry batches intact.
 */
internal fun ClassicSql.maintainArchiveReportOutbox(nowEpochMillis: Long): Int {
    delete(
        "archive_report_outbox",
        "state IN ('accepted','abandoned') AND expires_at IS NOT NULL AND expires_at<=?",
        arrayOf(nowEpochMillis.toString())
    )
    val count = archiveReportRowCount()
    // The first call starts at 4,500; subsequent bounded worker calls continue an
    // already-started drain while the count remains above the 4,000 target.
    if (count < ARCHIVE_REPORT_MAINTENANCE_START_ROWS && count <= ARCHIVE_REPORT_MAINTENANCE_TARGET_ROWS) {
        return 0
    }
    val target = (count - ARCHIVE_REPORT_MAINTENANCE_TARGET_ROWS)
        .coerceAtMost(ARCHIVE_REPORT_MAINTENANCE_BATCH_ROWS)
    if (target <= 0) return 0

    var removed = 0
    while (removed < target) {
        val oldestPending = query(
            "archive_report_outbox", arrayOf("thread_id"),
            "state='pending' AND batch_request_id IS NULL", null, null, null,
            "first_seen_at ASC, thread_id ASC", "1"
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        if (oldestPending != null) {
            removed += delete("archive_report_outbox", "thread_id=?", arrayOf(oldestPending))
            continue
        }

        val retryBatch = query(
            "archive_report_outbox", arrayOf("batch_request_id"),
            "state='retry'", null, null, null,
            "first_seen_at ASC, thread_id ASC", "1"
        ).use { cursor ->
            if (!cursor.moveToFirst()) null
            else if (cursor.isNull(0)) "" else cursor.getString(0)
        }
        if (retryBatch != null) {
            val where = if (retryBatch.isEmpty()) {
                "state='retry' AND batch_request_id IS NULL"
            } else {
                "state='retry' AND batch_request_id=?"
            }
            val args = if (retryBatch.isEmpty()) null else arrayOf(retryBatch)
            val batchCount = query(
                "archive_report_outbox", arrayOf("COUNT(*)"), where, args,
                null, null, null
            ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }
            // A retry batch is kept atomic. Normal batches are <=20, so this remains
            // within the 100-row maintenance bound from the specification.
            if (removed + batchCount > target && removed > 0) break
            removed += delete("archive_report_outbox", where, args)
            continue
        }

        val finalized = query(
            "archive_report_outbox", arrayOf("thread_id"),
            "state IN ('accepted','abandoned')", null, null, null,
            "first_seen_at ASC, thread_id ASC", "1"
        ).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        if (finalized == null) break
        removed += delete("archive_report_outbox", "thread_id=?", arrayOf(finalized))
    }
    return removed
}
