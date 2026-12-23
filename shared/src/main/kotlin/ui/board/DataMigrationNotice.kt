package com.valoser.futacha.shared.ui.board

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.valoser.futacha.shared.state.room.compat.CompatDatabases
import com.valoser.futacha.shared.state.room.compat.CompatDatabaseOpener
import com.valoser.futacha.shared.state.room.compat.CompatLegacyReason
import com.valoser.futacha.shared.state.room.history.HistoryImportStatus
import com.valoser.futacha.shared.state.room.rowset.RowSetImportStatus
import com.valoser.futacha.shared.state.room.savedthread.SavedThreadImportStatus
import java.util.Locale
import kotlinx.coroutines.launch

/**
 * 12-S1 (design part 2, 1-3's table): what the settings tell while the app's data has not been moved to Room - "空きが
 * 足りない" with the size it needs, or "移せていません" with how many starts failed, and after 10 failures (no more
 * automatic retries) "もう一度試す", which resets the count so the next start tries again. Nothing at all while the
 * data is on Room or still opening. 12-S3: with the database on Room, the same row tells a history import that failed
 * (per source; its "もう一度試す" resets the history's count). 12-S2 the auto-save index, 12-S4 the row sets likewise. Each
 * mode shows it as one row of its own settings top.
 */
internal data class DataMigrationNotice(val title: String, val summary: String, val canRetry: Boolean)

internal const val DATA_MIGRATION_NOTICE_TITLE = "データの移行"
internal const val DATA_MIGRATION_RETRY_LABEL = "もう一度試す"
internal const val DATA_MIGRATION_ROW_TAG = "data-migration-notice"

internal fun dataMigrationNotice(
    status: CompatDatabases.Status,
    /** 12-S3 (design part 2, 1-3's table, per source): the history's import, when the database itself is on Room. */
    historyFailure: HistoryImportStatus.Failure? = null,
    /** 12-S2: the auto-save index's import likewise (told after the history's). */
    autoSaveIndexFailure: SavedThreadImportStatus.Failure? = null,
    /** 12-S4: the row sets' imports (own-post marks, patrol results, the notified ledger; the worst one), told last. */
    rowSetFailure: RowSetImportStatus.Failure? = null,
): DataMigrationNotice? {
    val open = status as? CompatDatabases.Status.Open ?: return null
    return when (val reason = open.legacyReason) {
        is CompatLegacyReason.NoSpace -> DataMigrationNotice(
            DATA_MIGRATION_NOTICE_TITLE,
            "空きが足りないので移せていません（要る大きさ ${formatMegabytes(reason.requiredBytes)}）",
            canRetry = false,
        )
        is CompatLegacyReason.SchemaChangeFailed -> when {
            reason.failures == 0 -> DataMigrationNotice(DATA_MIGRATION_NOTICE_TITLE, "次に起動した時にもう一度移します", canRetry = false)
            reason.failures >= CompatDatabaseOpener.MAX_SCHEMA_FAILURES -> DataMigrationNotice(
                DATA_MIGRATION_NOTICE_TITLE,
                "移せていません（${reason.failures} 回失敗）。自動では試しません",
                canRetry = true,
            )
            else -> DataMigrationNotice(
                DATA_MIGRATION_NOTICE_TITLE,
                "移せていません（${reason.failures} 回失敗）。次に起動した時にもう一度試します",
                canRetry = false,
            )
        }
        CompatLegacyReason.ForcedForTest -> null
        null -> historyFailure?.let(::historyImportNotice)
            ?: autoSaveIndexFailure?.let { sourceImportNotice("自動保存の一覧", it.failures, it.gaveUp) }
            ?: rowSetFailure?.let { sourceImportNotice(ROW_SET_NOTICE_WHAT, it.failures, it.gaveUp) }
    }
}

/** 12-S4: what the row sets are called in the notice. */
internal const val ROW_SET_NOTICE_WHAT = "自分の書き込みの印と監視の記録"

/** A source's failed import (12-S3 the history, 12-S2 the auto-save index, 12-S4 the row sets). */
private fun sourceImportNotice(what: String, failures: Int, gaveUp: Boolean): DataMigrationNotice = when {
    failures == 0 -> DataMigrationNotice(DATA_MIGRATION_NOTICE_TITLE, "次に起動した時に${what}をもう一度移します", canRetry = false)
    gaveUp -> DataMigrationNotice(DATA_MIGRATION_NOTICE_TITLE, "${what}を移せていません（$failures 回失敗）。自動では試しません", canRetry = true)
    else -> DataMigrationNotice(
        DATA_MIGRATION_NOTICE_TITLE,
        "${what}を移せていません（$failures 回失敗）。次に起動した時にもう一度試します",
        canRetry = false,
    )
}

private fun historyImportNotice(failure: HistoryImportStatus.Failure): DataMigrationNotice =
    sourceImportNotice("履歴", failure.failures, failure.gaveUp)

private fun formatMegabytes(bytes: Long): String = String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))

private const val DATA_MIGRATION_RETRY_REFUSED = "\n受け付けられませんでした。もう一度お試しください"

/** The notice and its "もう一度試す", for one settings row; null when there is nothing to tell. */
internal class DataMigrationNoticeState(val notice: DataMigrationNotice, val retry: () -> Unit)

@Composable
internal fun rememberDataMigrationNotice(): DataMigrationNoticeState? {
    val context = LocalContext.current.applicationContext
    val status by remember(context) { CompatDatabases.status(context) }.collectAsStateWithLifecycle()
    val historyFailure by HistoryImportStatus.failure.collectAsStateWithLifecycle()
    val autoSaveIndexFailure by SavedThreadImportStatus.failure.collectAsStateWithLifecycle()
    val rowSetFailure by RowSetImportStatus.failure.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var refused by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val state = dataMigrationNotice(status, historyFailure, autoSaveIndexFailure, rowSetFailure) ?: return null
    val notice = if (refused && state.canRetry) state.copy(summary = state.summary + DATA_MIGRATION_RETRY_REFUSED) else state
    val sourceNotice = (status as? CompatDatabases.Status.Open)?.legacyReason == null
    val historyNotice = sourceNotice && historyFailure != null
    val autoSaveIndexNotice = sourceNotice && autoSaveIndexFailure != null
    return DataMigrationNoticeState(notice) {
        if (notice.canRetry) scope.launch {
            refused = false
            try {
                val taken = when {
                    historyNotice -> HistoryImportStatus.retry()
                    autoSaveIndexNotice -> SavedThreadImportStatus.retry()
                    sourceNotice -> RowSetImportStatus.retry()
                    else -> { CompatDatabases.resetSchemaFailures(context); true }
                }
                refused = !taken
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                refused = true
                com.valoser.futacha.shared.util.Logger.e("DataMigrationNotice", "Resetting the failure count failed", failure)
            }
        }
    }
}
