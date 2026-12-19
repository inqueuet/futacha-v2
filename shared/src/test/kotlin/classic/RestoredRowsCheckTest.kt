package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Every history row and tab of a settings file holds together before anything is written: a row with a bad address,
 * a number or board that is not its thread's, a negative count or time, or an over-long text refuses the whole file,
 * read alone and restored into a store that already has content. The other site's valid forms pass.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class RestoredRowsCheckTest {
    private val futabaBoardUrl = "https://may.2chan.net/b/"
    private val otherBoardUrl = "https://img.2chan.net/b/"
    private val aimogeBoardUrl = "https://nijiurachan.net/b/aimoge/"
    private val board = ClassicBoard(compatBoardKey(futabaBoardUrl), "虹裏", futabaBoardUrl, futabaBoardUrl, 0)
    private val otherBoard = ClassicBoard(compatBoardKey(otherBoardUrl), "二次元裏", otherBoardUrl, otherBoardUrl, 1)
    private val aimogeBoard = ClassicBoard(compatBoardKey(aimogeBoardUrl), "あいもげ", aimogeBoardUrl, aimogeBoardUrl, 2)
    private val thread = "${futabaBoardUrl}res/123.htm"
    private val aimogeId = "0193b2c4-1a2b-7c3d-8e4f-5a6b7c8d9e0f"
    private val aimogeThread = "${aimogeBoardUrl}thread/$aimogeId"

    private val goodHistory = ClassicHistoryEntry(thread, thread, board.key, board.name, "123", "スレ", replyCount = 3,
        contentUpdatedAtEpochMillis = 5L, lastVisitedEpochMillis = 6L)
    private val companionUrl = "${futabaBoardUrl}res/1.htm"
    /** A good row of another thread, so a file with a bad row is refused for that row, never for a duplicate. */
    private val companionHistory get() = goodHistory.copy(canonicalUrl = companionUrl, originalUrl = companionUrl, threadNo = "1")
    private val companionTab get() = goodTab.copy(key = compatTabKey(companionUrl), canonicalUrl = companionUrl, originalUrl = companionUrl, threadNo = "1")
    private val goodTab = ClassicTab(compatTabKey(thread), thread, thread, board.key, board.name, "123", "スレ",
        replyCount = 3, checkedReplyCount = 2, insertedAtEpochMillis = 5L, contentUpdatedAtEpochMillis = 6L)

    /** One bad value per field the check covers; each refuses the file on its own. */
    private val badHistory: Map<String, ClassicHistoryEntry> = mapOf(
        "not a thread address" to goodHistory.copy(canonicalUrl = "bad", originalUrl = "bad"),
        "a board address" to goodHistory.copy(canonicalUrl = futabaBoardUrl, originalUrl = futabaBoardUrl),
        "a thread address not in its canonical form" to goodHistory.copy(canonicalUrl = "http://may.2chan.net/b/res/123.htm"),
        "an original address of another thread" to goodHistory.copy(originalUrl = "${futabaBoardUrl}res/124.htm"),
        "an original address of another host" to goodHistory.copy(originalUrl = "https://example.com/b/res/123.htm"),
        "a number that is not the thread's" to goodHistory.copy(threadNo = "124"),
        "an empty number" to goodHistory.copy(threadNo = ""),
        "the board of another thread" to goodHistory.copy(boardKey = otherBoard.key),
        "a negative count" to goodHistory.copy(replyCount = -1),
        "a negative update time" to goodHistory.copy(contentUpdatedAtEpochMillis = -1L),
        "a negative visit time" to goodHistory.copy(lastVisitedEpochMillis = -1L),
        "an empty board key" to goodHistory.copy(boardKey = ""),
        "an over-long title" to goodHistory.copy(title = "x".repeat(MAX_COMPAT_PREFERENCE_VALUE_CHARS + 1)),
        "an over-long board name" to goodHistory.copy(boardName = "x".repeat(MAX_COMPAT_PREFERENCE_VALUE_CHARS + 1)),
        "an over-long thumbnail address" to goodHistory.copy(thumbnailUrl = "https://may.2chan.net/" + "x".repeat(8_192)),
        "an あいもげ address with a Futaba number" to goodHistory.copy(canonicalUrl = aimogeThread, originalUrl = aimogeThread,
            boardKey = aimogeBoard.key, threadNo = "1"),
    )
    private val badTabs: Map<String, ClassicTab> = mapOf(
        "not a thread address" to goodTab.copy(key = compatTabKey("bad"), canonicalUrl = "bad", originalUrl = "bad"),
        "a key that is not the thread's" to goodTab.copy(key = "tab-1"),
        "a number that is not the thread's" to goodTab.copy(threadNo = "124"),
        "the board of another thread" to goodTab.copy(boardKey = otherBoard.key),
        "an original address of another thread" to goodTab.copy(originalUrl = "${futabaBoardUrl}res/124.htm"),
        "a negative count" to goodTab.copy(replyCount = -1),
        "a negative checked count" to goodTab.copy(checkedReplyCount = -1),
        "a negative insert time" to goodTab.copy(insertedAtEpochMillis = -1L),
        "a negative update time" to goodTab.copy(contentUpdatedAtEpochMillis = -1L),
        "an over-long title" to goodTab.copy(title = "x".repeat(MAX_COMPAT_PREFERENCE_VALUE_CHARS + 1)),
    )

    private fun file(history: List<ClassicHistoryEntry> = emptyList(), tabs: List<ClassicTab> = emptyList(),
                     boards: List<ClassicBoard> = listOf(board, otherBoard, aimogeBoard)) =
        encodeCompatSettingsBackup(ClassicSettingsBackup(exportedAtEpochMillis = 1L, boards = boards, tabs = tabs, history = history))

    @Test fun everyBadFieldOfAHistoryRowOrATabRefusesTheFileItIsIn() {
        decodeCompatSettingsBackup(file(listOf(goodHistory), listOf(goodTab)))
        for ((name, row) in badHistory) {
            assertFailsWith<IllegalArgumentException>("history: $name") { decodeCompatSettingsBackup(file(listOf(companionHistory, row))) }
        }
        // The reason told is the row's first problem: an address not in its canonical form is that, never "the
        // original address" (which, compared with it, also differs).
        val notCanonical = assertFailsWith<IllegalArgumentException> { decodeCompatSettingsBackup(file(listOf(companionHistory,
            badHistory.getValue("a thread address not in its canonical form")))) }
        assertEquals("バックアップの履歴に読めない行があります（1件：スレのURL）", notCanonical.message)
        for ((name, tab) in badTabs) {
            assertFailsWith<IllegalArgumentException>("tab: $name") { decodeCompatSettingsBackup(file(tabs = listOf(companionTab, tab))) }
        }
    }

    @Test fun theOtherSitesValidFormsAndTheEdgesPass() {
        val forms = listOf(
            goodHistory.copy(originalUrl = "http://may.2chan.net/b/res/123.htm"),
            goodHistory.copy(originalUrl = "https://MAY.2chan.net//b/res/123.htm?x=1#no4"),
            goodHistory.copy(replyCount = 0, contentUpdatedAtEpochMillis = 0L, lastVisitedEpochMillis = 0L),
            goodHistory.copy(title = "x".repeat(MAX_COMPAT_PREFERENCE_VALUE_CHARS), boardName = "",
                thumbnailUrl = "https://may.2chan.net/" + "x".repeat(8_192 - "https://may.2chan.net/".length)),
            goodHistory.copy(boardKey = "a-board-the-file-does-not-hold"),
            goodHistory.copy(canonicalUrl = aimogeThread, originalUrl = aimogeThread, boardKey = aimogeBoard.key, threadNo = aimogeId),
            goodHistory.copy(canonicalUrl = aimogeThread, originalUrl = "$aimogeThread#post-$aimogeId", boardKey = aimogeBoard.key,
                threadNo = aimogeId),
        )
        for (row in forms) decodeCompatSettingsBackup(file(listOf(row)))
        decodeCompatSettingsBackup(file(tabs = listOf(goodTab.copy(key = compatTabKey(aimogeThread), canonicalUrl = aimogeThread,
            originalUrl = aimogeThread, boardKey = aimogeBoard.key, threadNo = aimogeId))))
    }

    /** Into a store that already has rows: a refused file changes nothing, also when only the store's board shows it. */
    @Test fun aRefusedFileLeavesTheStoreAsItWas() = runBlocking {
        val directory = Files.createTempDirectory("restored-rows").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(directory))
        try {
            store.initialize()
            store.upsertBoard(board)
            store.upsertBoard(otherBoard)
            val existingUrl = "${futabaBoardUrl}res/7.htm"
            store.openTab(goodTab.copy(key = compatTabKey(existingUrl), canonicalUrl = existingUrl, originalUrl = existingUrl, threadNo = "7"),
                goodHistory.copy(canonicalUrl = existingUrl, originalUrl = existingUrl, threadNo = "7"), select = true)
            val before = Triple(store.boards.first(), store.tabs.first(), store.history.first())
            val files = badHistory.values.map { file(listOf(companionHistory, it)) } + badTabs.values.map { file(tabs = listOf(companionTab, it)) } +
                // The file names no boards: the stored board of the key is another thread's board.
                file(listOf(goodHistory.copy(boardKey = otherBoard.key)), boards = emptyList())
            for (payload in files) {
                assertFailsWith<IllegalArgumentException> { store.importSettingsBackup(payload) }
                assertEquals(before, Triple(store.boards.first(), store.tabs.first(), store.history.first()))
            }
            store.importSettingsBackup(file(listOf(goodHistory), listOf(goodTab), boards = emptyList()))
            assertTrue(store.history.first().any { it.canonicalUrl == thread })
        } finally { store.close(); directory.deleteRecursively() }
    }
}
