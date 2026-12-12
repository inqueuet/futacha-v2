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
import kotlinx.serialization.json.Json

/**
 * Futaba-only data in every form the stores write (AM-B0): the iOS and desktop shared stores encode these models with
 * `encodeDefaults = true` (their `encodedSnapshotBytes` is the byte size of the snapshot's string), the settings backup
 * with its own encoder, and a saved thread's metadata with the saved-thread repository's. A field AM-B2 adds must not
 * change one byte of these.
 */
internal object FutabaOnlyEncodings {
    private val storeJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }
    private val savedJson = Json { ignoreUnknownKeys = true }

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

    fun all(): Map<String, String> = linkedMapOf(
        "board" to storeJson.encodeToString(ClassicBoard.serializer(), board),
        "tab" to storeJson.encodeToString(ClassicTab.serializer(), tab),
        "history" to storeJson.encodeToString(ClassicHistoryEntry.serializer(), history),
        "snapshot" to storeJson.encodeToString(ClassicThreadSnapshot.serializer(), snapshot),
        "backup" to encodeCompatSettingsBackup(backup),
        "metadata" to savedJson.encodeToString(SavedThreadMetadata.serializer(), metadata),
    )
}
