package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.util.FileSystem
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.*

/**
 * 12-S3 (design part 2, 3-5): the case runs on each subclass's store - [ReadingPositionRestartTest] the split files,
 * ReadingPositionRestartRoomTest the history tables.
 */
abstract class ReadingPositionRestartCases {
    protected val json = Json { ignoreUnknownKeys = true }

    /** A store on what this class keeps the history in; a new one on the same place after a restart. */
    internal abstract fun historyStore(files: FileSystem, tag: String): AppStateHistoryStore

    @Test fun firstMiddleAndLastPositionsSurviveRecreatingBothStateAndHistoryStores(): Unit = runBlocking {
        val storage = FakePlatformStateStorage()
        val files = InMemoryFileSystem()
        for ((index, id, offset) in listOf(Triple(0, "100", 0), Triple(61, "160", 37), Triple(114, "213", 235))) {
            val store = AppStateStore(storage, historyStore(files, "write"))
            store.setHistory(listOf(ThreadHistoryEntry("100", "b", "fixture", "", "board", "https://may.2chan.net/b/res/100.htm",
                lastVisitedEpochMillis = 1, replyCount = 120)))
            store.updateHistoryScrollPositionImmediately(AppStateHistoryScrollUpdateRequest(
                threadId = "100", boardId = "b", index = index, offset = offset, postId = id,
                title = "fixture", titleImageUrl = "", boardName = "board", boardUrl = "https://may.2chan.net/b/res/100.htm", replyCount = 120))
            store.close()
            val restarted = AppStateStore(storage, historyStore(files, "restart"))
            try {
                val restored = restarted.readHistory().single()
                assertEquals(index, restored.lastReadItemIndex)
                assertEquals(id, restored.lastReadPostId)
                assertEquals(offset, restored.lastReadItemOffset)
            } finally { restarted.close() }
        }
    }
}

class ReadingPositionRestartTest : ReadingPositionRestartCases() {
    override fun historyStore(files: FileSystem, tag: String): AppStateHistoryStore = AppStateHistoryFileStore(files, json, tag)
}
