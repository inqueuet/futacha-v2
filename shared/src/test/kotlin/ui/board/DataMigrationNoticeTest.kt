package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.state.room.compat.CompatDatabases
import com.valoser.futacha.shared.state.room.compat.CompatLegacyReason
import com.valoser.futacha.shared.state.room.history.HistoryImportStatus
import com.valoser.futacha.shared.state.room.rowset.RowSetImportStatus
import com.valoser.futacha.shared.state.room.savedthread.SavedThreadImportStatus
import com.valoser.futacha.shared.ui.ScreenSources
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 12-S1 (design part 2, 1-3's table): the settings row - "空きが足りない" with the size, "移せていません" with the count,
 * "もう一度試す" only after 10 failures, nothing on Room or while opening - and that each mode's settings top has
 * exactly one such row (the frozen modes get nothing else).
 */
class DataMigrationNoticeTest {
    private fun open(reason: CompatLegacyReason?) = CompatDatabases.Status.Open(onRoom = reason == null, legacyReason = reason)

    @Test fun nothingIsToldOnRoomWhileOpeningOrWhenStopped() {
        assertNull(dataMigrationNotice(open(null)))
        assertNull(dataMigrationNotice(CompatDatabases.Status.Opening))
        assertNull(dataMigrationNotice(CompatDatabases.Status.Stopped("x", null)))
        assertNull(dataMigrationNotice(CompatDatabases.Status.Failed("x")))
        assertNull(dataMigrationNotice(open(CompatLegacyReason.ForcedForTest)))
    }

    @Test fun notEnoughSpaceTellsTheSizeItNeeds() {
        val notice = dataMigrationNotice(open(CompatLegacyReason.NoSpace(requiredBytes = 60L * 1024 * 1024 + 512 * 1024, usableBytes = 1)))!!
        assertEquals("データの移行", notice.title)
        assertEquals("空きが足りないので移せていません（要る大きさ 60.5 MB）", notice.summary)
        assertEquals(false, notice.canRetry)
    }

    @Test fun failuresAreCountedAndTenOfferTheRetry() {
        val three = dataMigrationNotice(open(CompatLegacyReason.SchemaChangeFailed(3, tried = true)))!!
        assertEquals("移せていません（3 回失敗）。次に起動した時にもう一度試します", three.summary)
        assertEquals(false, three.canRetry)
        val ten = dataMigrationNotice(open(CompatLegacyReason.SchemaChangeFailed(10, tried = false)))!!
        assertEquals("移せていません（10 回失敗）。自動では試しません", ten.summary)
        assertEquals(true, ten.canRetry)
        val reset = dataMigrationNotice(open(CompatLegacyReason.SchemaChangeFailed(0, tried = false)))!!
        assertEquals("次に起動した時にもう一度移します", reset.summary)
        assertEquals(false, reset.canRetry)
    }

    /** 12-S3 (design part 2, 1-3's table, per source): a failed history import, told only with the database on Room. */
    @Test fun aFailedHistoryImportIsToldOnTheSameRow() {
        val three = dataMigrationNotice(open(null), HistoryImportStatus.Failure(3, gaveUp = false))!!
        assertEquals("履歴を移せていません（3 回失敗）。次に起動した時にもう一度試します", three.summary)
        assertEquals(false, three.canRetry)
        val ten = dataMigrationNotice(open(null), HistoryImportStatus.Failure(10, gaveUp = true))!!
        assertEquals("履歴を移せていません（10 回失敗）。自動では試しません", ten.summary)
        assertEquals(true, ten.canRetry)
        assertEquals("次に起動した時に履歴をもう一度移します", dataMigrationNotice(open(null), HistoryImportStatus.Failure(0, gaveUp = false))!!.summary)
        val schema = dataMigrationNotice(open(CompatLegacyReason.SchemaChangeFailed(2, tried = true)), HistoryImportStatus.Failure(3, gaveUp = false))!!
        assertEquals("移せていません（2 回失敗）。次に起動した時にもう一度試します", schema.summary)
        assertNull(dataMigrationNotice(CompatDatabases.Status.Opening, HistoryImportStatus.Failure(3, gaveUp = false)))
    }

    /** 12-S2 (design part 2, 1-3's table, per source): a failed auto-save index import, after the history's. */
    @Test fun aFailedAutoSaveIndexImportIsToldOnTheSameRow() {
        val three = dataMigrationNotice(open(null), null, SavedThreadImportStatus.Failure(3, gaveUp = false))!!
        assertEquals("自動保存の一覧を移せていません（3 回失敗）。次に起動した時にもう一度試します", three.summary)
        assertEquals(false, three.canRetry)
        val ten = dataMigrationNotice(open(null), null, SavedThreadImportStatus.Failure(10, gaveUp = true))!!
        assertEquals("自動保存の一覧を移せていません（10 回失敗）。自動では試しません", ten.summary)
        assertEquals(true, ten.canRetry)
        val both = dataMigrationNotice(open(null), HistoryImportStatus.Failure(2, gaveUp = false), SavedThreadImportStatus.Failure(3, gaveUp = false))!!
        assertEquals("履歴を移せていません（2 回失敗）。次に起動した時にもう一度試します", both.summary)
        assertNull(dataMigrationNotice(CompatDatabases.Status.Opening, null, SavedThreadImportStatus.Failure(3, gaveUp = false)))
    }

    /** 12-S4 (design part 2, 1-3's table, per source): the row sets' imports, told after the auto-save index's. */
    @Test fun aFailedRowSetImportIsToldOnTheSameRow() {
        val three = dataMigrationNotice(open(null), null, null, RowSetImportStatus.Failure(3, gaveUp = false))!!
        assertEquals("${ROW_SET_NOTICE_WHAT}を移せていません（3 回失敗）。次に起動した時にもう一度試します", three.summary)
        assertEquals(false, three.canRetry)
        val ten = dataMigrationNotice(open(null), null, null, RowSetImportStatus.Failure(10, gaveUp = true))!!
        assertEquals("${ROW_SET_NOTICE_WHAT}を移せていません（10 回失敗）。自動では試しません", ten.summary)
        assertEquals(true, ten.canRetry)
        val both = dataMigrationNotice(open(null), null, SavedThreadImportStatus.Failure(2, gaveUp = false), RowSetImportStatus.Failure(3, gaveUp = false))!!
        assertEquals("自動保存の一覧を移せていません（2 回失敗）。次に起動した時にもう一度試します", both.summary)
        assertNull(dataMigrationNotice(CompatDatabases.Status.Opening, null, null, RowSetImportStatus.Failure(3, gaveUp = false)))
    }

    @Test fun eachModesSettingsTopHasOneRowAndNothingElse() {
        // The toshiaki settings screen is split into pieces (Phase 14 readability); they are read together.
        listOf(
            listOf("ui/board/settings/GlobalSettingsComponents.kt"),
            ScreenSources.TOSHIAKI_SETTINGS,
            listOf("ui/ftutter/FtutterSettingsHost.kt"),
            listOf("ui/futaber/FutaberSettingsScreen.kt"),
        ).forEach { files ->
            val path = files.first()
            // Import lines name the parts without using them; only uses count.
            val text = ScreenSources.text(files).lines().filterNot { it.startsWith("import ") }.joinToString("\n")
            assertEquals(1, Regex("rememberDataMigrationNotice\\(\\)").findAll(text).count(), path)
            assertEquals(1, Regex("DATA_MIGRATION_ROW_TAG").findAll(text).count(), path)
        }
        val compat = ScreenSources.text(ScreenSources.TOSHIAKI_SETTINGS)
        assertTrue(compat.contains("if (path == \"root\" && !modernPresentation) com.valoser.futacha.shared.ui.board.rememberDataMigrationNotice() else null"))
    }
}
