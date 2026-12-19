package com.valoser.futacha.shared.state.room.history

import com.valoser.futacha.shared.state.AppStateHistoryStore
import com.valoser.futacha.shared.state.HistoryTombstonePersistenceCases
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 12-S3 (design part 2, 3-5): HistoryTombstonePersistenceTest's restart cases on the history tables. */
@RunWith(RobolectricTestRunner::class)
class HistoryTombstonePersistenceRoomTest : HistoryTombstonePersistenceCases() {
    private val tables = RoomHistoryStoreFixture("history-tombstone-room-test.db")

    @AfterTest fun closeTables() = tables.close()

    override fun historyStore(tag: String): AppStateHistoryStore = tables.store(files, tag)

    @Test fun anUnreadableListOfOpensIsKeptAsideAndNeverWrittenOver() = runBlocking {
        val dao = tables.database.tables.dao
        withContext(Dispatchers.IO) { dao.setMeta(HistoryMetaEntity(HistoryTables.META_OTHER_MODE_OPENS, "{not json")) }
        withStore { store ->
            val row = ThreadHistoryEntry("1", "b", "題1", "", "may", "https://may.2chan.net/b/res/1.htm", lastVisitedEpochMillis = now(), replyCount = 3)
            store.open(row)
            assertEquals("{not json", withContext(Dispatchers.IO) { dao.meta(HistoryTables.META_OTHER_MODE_OPENS_UNREADABLE) })
            assertEquals(listOf("https://may.2chan.net/b/res/1.htm"), store.otherModeOpens().getOrThrow().map { it.threadUrl })
        }
    }
}
