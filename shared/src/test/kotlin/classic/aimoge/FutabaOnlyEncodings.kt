package com.valoser.futacha.shared.classic.aimoge

import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicCatalogPreference
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ClassicSettingsBackup
import com.valoser.futacha.shared.classic.ClassicSharedTabView
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import com.valoser.futacha.shared.classic.ClassicWorkspaceRecord
import com.valoser.futacha.shared.classic.ScrollAnchor
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.classic.encodeCompatSettingsBackup
import com.valoser.futacha.shared.model.QuoteReference
import com.valoser.futacha.shared.model.SavedPost
import com.valoser.futacha.shared.model.SavedThreadMetadata
import com.valoser.futacha.shared.classic.saveThreadSnapshotCountingPosts
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.repository.SavedThreadRepository
import com.valoser.futacha.shared.service.ThreadSaveService
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.util.FileSystem

/**
 * Data of Futaba alone in the forms the app writes: the rows of the store's database, the settings backup and a saved
 * thread's metadata, each through the code that writes them (a copy of the encoder's settings in the test passed whatever
 * the app wrote). A field added for another site must not change one byte of these.
 */
internal object FutabaOnlyEncodings {
    private const val boardUrl = "https://may.2chan.net/b/"
    private const val threadUrl = "https://may.2chan.net/b/res/1439323740.htm"
    private val boardKey = compatBoardKey(boardUrl)
    private val tabKey = compatTabKey(threadUrl)

    val board = ClassicBoard(boardKey, "虹裏may", boardUrl, "https://may.2chan.net/b/futaba.php", 0)
    val tab = ClassicTab(
        key = tabKey, canonicalUrl = threadUrl, originalUrl = threadUrl, boardKey = boardKey, boardName = "虹裏may",
        threadNo = "1439323740", title = "スレ", thumbnailUrl = "https://may.2chan.net/b/thumb/1s.jpg",
        replyCount = 12, checkedReplyCount = 3, favorite = true, insertedAtEpochMillis = 1_000L,
        contentUpdatedAtEpochMillis = 2_000L, scrollAnchor = ScrollAnchor("1439323745", 12, 4, 7L), snapshotRevision = 7L
    )
    val history = ClassicHistoryEntry(
        canonicalUrl = threadUrl, originalUrl = threadUrl, boardKey = boardKey, boardName = "虹裏may",
        threadNo = "1439323740", title = "スレ", replyCount = 12, contentUpdatedAtEpochMillis = 2_000L,
        lastVisitedEpochMillis = 3_000L
    )
    val snapshot = ClassicThreadSnapshot(
        tabKey = tabKey, revision = 7L, fetchedAtEpochMillis = 2_000L, boardTitle = "二次元裏", expiresAtLabel = "19:54頃消えます",
        posts = listOf(
            ClassicPostSnapshot(position = 0, postNo = "1439323740", timestamp = "26/11/10(月)11:59:00", messageHtml = "本文"),
            ClassicPostSnapshot(
                position = 1, postNo = "1439323741", author = "としあき", mail = "sage", timestamp = "26/11/10(月)12:00:00",
                posterId = "ID:abcd", messageHtml = "&gt;&gt;1439323740", imageUrl = "https://may.2chan.net/b/src/1.jpg",
                thumbnailUrl = "https://may.2chan.net/b/thumb/1s.jpg", saidaneLabel = "そうだねx2", referencedCount = 1,
                thumbnailWidth = 250, thumbnailHeight = 188, imageFileSizeBytes = 12_345L,
                quoteReferences = listOf(QuoteReference(">>1439323740", listOf("1439323740"))), quoteReferencesParsed = true
            )
        )
    )
    val backup = ClassicSettingsBackup(
        exportedAtEpochMillis = 5_000L,
        boards = listOf(board),
        tabs = listOf(tab),
        history = listOf(history),
        catalogPreferences = listOf(ClassicCatalogPreference(boardKey)),
        preferences = mapOf("compat.thread.threadFontSize" to "18"),
        ngRules = listOf(ClassicNgRule("ng1", ClassicNgKind.CATALOG_WORD, boardKey, "word", 4_000L)),
        workspace = ClassicWorkspaceRecord(activeTabKey = tabKey),
        tabViews = listOf(ClassicSharedTabView(tabKey, "futaber", 0, 1_000L))
    )
    val metadata = SavedThreadMetadata(
        threadId = "1439323740", boardId = "may-b", boardName = "虹裏may", boardUrl = boardUrl, title = "スレ",
        savedAt = 6_000L, expiresAtLabel = null, totalSize = 99L,
        posts = listOf(
            SavedPost("1439323740", 0, null, null, "26/11/10(月)11:59:00", "本文", "https://may.2chan.net/b/src/1.jpg",
                "images/1.jpg", null, null, "https://may.2chan.net/b/thumb/1s.jpg", "thumbs/1s.jpg")
        )
    )

    /** The rows the store writes for these, table by table, every column by name. */
    suspend fun storeRows(store: AndroidCompatibilityStore): Map<String, String> {
        store.initialize()
        store.upsertBoard(board)
        store.openTab(tab, history)
        store.saveThreadSnapshotCountingPosts(snapshot)
        return store.withSqlForTest { sql ->
            linkedMapOf<String, String>().apply {
                listOf("compat_board", "compat_tab", "history_entry", "history_position", "compat_thread_snapshot", "compat_post").forEach { table ->
                    put(table, sql.rawQuery("SELECT * FROM $table ORDER BY rowid", null).use { c ->
                        buildList { while (c.moveToNext()) add((0 until c.columnCount).joinToString("|") { "${c.getColumnName(it)}=${c.getString(it)}" }) }
                    }.joinToString("\n"))
                }
            }
        }
    }

    /** The files' texts: the backup by its own encoder, a thread's metadata by the repository's own and as a save writes it. */
    suspend fun files(fileSystem: FileSystem): Map<String, String> = linkedMapOf(
        "backup" to encodeCompatSettingsBackup(backup),
        "metadata" to SavedThreadRepository(fileSystem).json.encodeToString(SavedThreadMetadata.serializer(), metadata),
        "savedMetadata" to savedMetadata(fileSystem),
    )

    /**
     * metadata.json as saving a thread leaves it. Taken out: the time of the save, the folder's name made from it and a random
     * end, and the size, which counts that name.
     */
    private suspend fun savedMetadata(fileSystem: FileSystem): String {
        val client = FakeHttp(HttpStack.OkHttp) { respond("", 404) }
        try {
            val post = Post(
                id = "1439323740", author = "としあき", subject = null, timestamp = "26/11/10(月)11:59:00", messageHtml = "本文",
                imageUrl = null, thumbnailUrl = null
            )
            val saved = ThreadSaveService(client.http, fileSystem).saveThread(
                "1439323740", "may-b", "虹裏may", boardUrl, "スレ", null, listOf(post), isTruncated = false,
                baseDirectory = "golden", writeMetadata = true
            ).getOrThrow()
            val text = fileSystem.readBytes(SaveLocation.Path("golden"), "${saved.storageId}/metadata.json").getOrThrow().decodeToString()
            return OF_THE_MOMENT.fold(text) { left, (value, constant) ->
                check(value.containsMatchIn(left)) { "$value is not in $left" }
                left.replace(value, constant)
            }
        } finally { client.close() }
    }

    private val OF_THE_MOMENT = listOf(
        Regex("\"savedAt\":\\d+") to "\"savedAt\":0",
        Regex("_s\\d+_[0-9a-z]+\"") to "_s0_0\"",
        Regex("\"totalSize\":\\d+") to "\"totalSize\":0",
    )
}
