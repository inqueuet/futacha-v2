package com.valoser.futacha.shared.state.room.compat

import androidx.room.Database
import androidx.room.RoomDatabase
import com.valoser.futacha.shared.state.room.history.HistoryDao
import com.valoser.futacha.shared.state.room.history.HistoryEntryEntity
import com.valoser.futacha.shared.state.room.history.HistoryMetaEntity
import com.valoser.futacha.shared.state.room.history.HistoryPositionEntity
import com.valoser.futacha.shared.state.room.history.HistorySkippedEntity
import com.valoser.futacha.shared.state.room.history.HistoryTombstoneEntity
import com.valoser.futacha.shared.state.room.rowset.OwnPostEntity
import com.valoser.futacha.shared.state.room.rowset.RowSetDao
import com.valoser.futacha.shared.state.room.rowset.RowSetMetaEntity
import com.valoser.futacha.shared.state.room.rowset.WatchAlertLedgerEntity
import com.valoser.futacha.shared.state.room.rowset.WatchResultEntity
import com.valoser.futacha.shared.state.room.savedthread.SavedThreadDao
import com.valoser.futacha.shared.state.room.savedthread.SavedThreadEntity
import com.valoser.futacha.shared.state.room.savedthread.SavedThreadFolderIdentityEntity
import com.valoser.futacha.shared.state.room.savedthread.SavedThreadMetaEntity
import com.valoser.futacha.shared.state.room.savedthread.SavedThreadSkippedEntity

/**
 * 12-S1 (design part 2, 1-1): the one Room database over classic_tabs_compat.db, version 17 (15 and 16 frozen; 16
 * adds 12-S6's board columns, 17 12-S7's history columns). It never creates the file: the compatibility helper makes or
 * upgrades it to 14, [CompatSchema15] takes it to 17 on a plain connection, Room's migrations take a file at 15 or 16 to 17, and Room
 * only opens it (design 1-2). The compatibility store writes through its open helper (ClassicSql); the
 * history tables of 12-S3 (design 3-2) through [historyDao] and the auto-save index tables of 12-S2 (design 4-2)
 * through [savedThreadDao], outside the compatibility store's Mutex (design 1-7). The row sets of 12-S4 (design 5)
 * through [rowSetDao]; watch_result by the compatibility store itself, inside its Mutex (its preference rows' place).
 */
@Database(
    entities = [
        CompatMetadataEntity::class,
        CompatBoardEntity::class,
        CompatWorkspaceEntity::class,
        CompatTabEntity::class,
        CompatReplyDraftEntity::class,
        CompatBuildDraftEntity::class,
        CompatHistoryEntity::class,
        CompatThreadSnapshotEntity::class,
        CompatPostEntity::class,
        CompatCatalogPreferenceEntity::class,
        CompatCatalogSnapshotEntity::class,
        CompatCatalogItemEntity::class,
        CompatPreferenceEntity::class,
        CompatToolbarEntity::class,
        CompatNgRuleEntity::class,
        CompatWatchRuleEntity::class,
        CompatClosedBatchEntity::class,
        ArchiveReportOutboxEntity::class,
        CompatCatalogDroppedEntity::class,
        CompatHistoryTombstoneEntity::class,
        CompatTabViewEntity::class,
        HistoryEntryEntity::class,
        HistoryTombstoneEntity::class,
        HistoryMetaEntity::class,
        HistorySkippedEntity::class,
        HistoryPositionEntity::class,
        SavedThreadEntity::class,
        SavedThreadMetaEntity::class,
        SavedThreadFolderIdentityEntity::class,
        SavedThreadSkippedEntity::class,
        OwnPostEntity::class,
        WatchResultEntity::class,
        WatchAlertLedgerEntity::class,
        RowSetMetaEntity::class,
    ],
    version = FutachaDatabase.VERSION,
    exportSchema = true,
)
abstract class FutachaDatabase : RoomDatabase() {
    abstract fun historyDao(): HistoryDao

    abstract fun savedThreadDao(): SavedThreadDao

    abstract fun rowSetDao(): RowSetDao

    companion object {
        const val VERSION = 17
    }
}
