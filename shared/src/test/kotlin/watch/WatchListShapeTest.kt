package com.valoser.futacha.shared.watch

import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicWatchResult
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.site.AimogeAvailability
import kotlinx.serialization.json.Json
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The watch list's shape is checked where it is read as the builder makes it, and an item of a board taken off opens on
 * the board the shared reader gives for its address (Futaba and あいもげ, with あいもげ on and off).
 */
class WatchListShapeTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val encode: (WatchList) -> String = { json.encodeToString(WatchList.serializer(), it) }

    private fun result(url: String, boardKey: String = "gone", title: String = "猫", keyword: String = "猫", id: String = "1") =
        ClassicWatchResult(ClassicHistoryEntry(url, url, boardKey, "板", id, title, contentUpdatedAtEpochMillis = 1L), keyword = keyword, insertedAtEpochMillis = 1L)

    private fun item(key: String) = WatchListItem(key, "b", "https://may.2chan.net/b/", "1", "t", "板", "猫", 1L, true)
    private fun list(words: List<WatchListItem> = listOf(item("k1")), total: Int = words.size, hidden: Boolean = false, answers: Int = 0) =
        WatchList(words, emptyList(), total, 0, hidden, List(answers) { WatchListRemoveAnswer("c$it", true) })

    /** Whatever the phone keeps (long texts, long addresses, many items, the lock), what it builds passes the watch's check. */
    @Test fun everyBuiltListHasTheShapeTheWatchTakes() {
        val random = Random(20261218)
        repeat(500) { round ->
            fun results() = List(random.nextInt(0, 40)) { i ->
                val long = random.nextInt(10) == 0
                result(
                    url = "https://may.2chan.net/b/res/${if (long) "9".repeat(300) else "$i"}.htm",
                    title = "猫".repeat(random.nextInt(0, 200)), keyword = "語".repeat(random.nextInt(1, 150)), id = "$i",
                )
            }
            val built = buildWatchList(results(), results(), emptyList(), titlesHidden = random.nextInt(5) == 0,
                removeAnswers = List(random.nextInt(0, 30)) { WatchListRemoveAnswer("c$it", true) }, encode = encode)
            assertTrue(built.hasValidShape(), "round $round: $built")
        }
    }

    @Test fun aListOfAnotherShapeIsRefused() {
        assertTrue(list().hasValidShape())
        assertFalse(list(total = -1).hasValidShape(), "negative total")
        assertFalse(list(total = 0).hasValidShape(), "fewer than sent")
        assertFalse(list(listOf(item("k1"), item("k1"))).hasValidShape(), "one address twice")
        assertFalse(list(List(WATCH_LIST_MAX_ITEMS + 1) { item("k$it") }).hasValidShape(), "too many items")
        assertFalse(list(listOf(item("k1").copy(title = "猫".repeat(WATCH_LIST_TEXT_MAX_CHARS + 1)))).hasValidShape(), "long title")
        assertFalse(list(listOf(item(" "))).hasValidShape(), "blank address")
        assertFalse(list(listOf(item("k".repeat(WATCH_LIST_ADDRESS_MAX_CHARS + 1)))).hasValidShape(), "long address")
        assertFalse(list(hidden = true).hasValidShape(), "items while hidden")
        assertTrue(list(emptyList(), total = 3, hidden = true).hasValidShape())
        assertFalse(list(answers = WATCH_LIST_MAX_ANSWERS + 1).hasValidShape(), "too many answers")
    }

    @Test fun aSnapshotWithABadListIsRefusedAndOneWithoutAListIsTaken() {
        val snapshot = WatchSnapshot(generatedAtMillis = 1L, boards = emptyList(), threads = emptyList(), watchWords = emptyList(), unreadTotal = 0, watchMatchTotal = 0)
        assertTrue(snapshot.hasValidTransportShape())
        assertTrue(snapshot.copy(watchList = list()).hasValidTransportShape())
        assertFalse(snapshot.copy(watchList = list(total = -1)).hasValidTransportShape())
    }

    /** A board taken off: the item still opens on its board, for a Futaba board whose name ends in "res" and for あいもげ. */
    @Test fun anItemOfABoardTakenOffOpensOnItsBoard() {
        val before = AimogeAvailability.sitesEnabled
        try {
            for (aimogeOn in listOf(true, false)) {
                AimogeAvailability.sitesEnabled = aimogeOn
                val built = buildWatchList(emptyList(), listOf(
                    result("https://dec.2chan.net/ures/res/9.htm", id = "9"),
                    result("https://nijiurachan.net/b/news/thread/0b6a3c1e-2f4d-4e5a-9b7c-1d2e3f4a5b6c", id = "0b6a3c1e-2f4d-4e5a-9b7c-1d2e3f4a5b6c"),
                ), emptyList<BoardSummary>(), false, emptyList(), encode)
                assertEquals(listOf("https://dec.2chan.net/ures/", "https://nijiurachan.net/b/news/"), built.patrol.map { it.boardUrl }, "aimoge=$aimogeOn")
            }
        } finally { AimogeAvailability.sitesEnabled = before }
    }
}
