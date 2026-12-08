package com.valoser.futacha.shared.compat.shared

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 12-S7 step 4 (docs/v2-phase13-design-12-S7.md 3-3, 8-6): the source keeps the table route's rules.
 * - compat_board's rows are deleted in three places only, and each takes the board's history off (or carries it to
 *   the corrected key) first, as compat_history's foreign key did.
 * - futacha's store writes none of としあき(仮)'s columns; CompatHistoryRows writes futacha's columns only on a new row
 *   of its own.
 * - The route is decided with the other routes, before initializeOnce's work reads or writes the history.
 */
class HistoryOnTableSourceTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
    private val main = File(root, "shared/src/main/kotlin")
    private val store = File(main, "com/valoser/futacha/compat/AndroidCompatibilityStore.kt")
    private val rows = File(main, "com/valoser/futacha/compat/CompatHistoryRows.kt")

    @Test fun everyDeletionOfABoardRowTakesItsHistoryFirst() {
        val places = main.walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { file ->
            val lines = file.readLines()
            lines.indices.filter { "delete(\"compat_board\"" in lines[it] }.map { index ->
                val before = lines.subList(maxOf(0, index - 3), index).joinToString("\n")
                Triple(file.name, index + 1, "CompatHistoryRows.releaseBoard" in before || "CompatHistoryRows.moveBoardKey" in before)
            }
        }.toList()
        assertEquals(listOf("AndroidCompatibilityStore.kt", "AndroidCompatibilityStore.kt", "CompatAppBoardRows.kt"), places.map { it.first }.sorted(), "$places")
        assertTrue(places.all { it.third }, "a deletion without the history first: $places")
    }

    @Test fun futachasStoreWritesNoneOfToshiakisColumns() {
        val roomStore = File(main, "state/room/history/RoomHistoryStore.kt").readText()
        listOf("compat_", "history_position", "inCompat =", "compatUrl").forEach { assertTrue(it !in roomStore, "RoomHistoryStore names $it") }
    }

    @Test fun theRowsWriteFutachasColumnsOnlyOnANewRowOfTheirOwn() {
        val text = rows.readText()
        val futachaColumns = listOf("board_url", "board_name", "title_image_url", "last_read_item_index", "has_self_post", "canonical_thread_url")
        futachaColumns.forEach { column ->
            val writes = Regex("""put\("$column"""").findAll(text).count()
            assertTrue(writes <= 1, "$column written $writes times")
        }
        val insert = text.indexOf("sql.insertOrThrow(ENTRY")
        assertTrue(insert > text.indexOf("private fun ownRow"), "the one insert is in ownRow")
        assertEquals(1, Regex("""insertOrThrow\(ENTRY""").findAll(text).count())
    }

    @Test fun theRouteIsDecidedBeforeTheHistoryIsTouched() {
        val text = store.readText()
        val decide = text.substringAfter("private fun decideWatchResults(").substringBefore("if (watchResultsOnTable != null)")
        assertTrue("decideHistoryOnTable(opened)" in decide, decide)
        val helpers = listOf("upsertHistory", "readHistory", "trimHistory", "deleteHistoryRows", "deleteAllHistoryRows",
            "hasHistoryTombstone", "historyTombstoneAt", "putHistoryTombstone", "trimHistoryTombstones", "deleteHistoryTombstone")
        helpers.forEach { name ->
            val body = text.substringAfter("private fun CompatSql.$name(").take(400)
            assertTrue("historyOnTable" in body, "$name does not take the route")
        }
        // Outside the import (design 5 6 empties the table once moved), only the old route's helpers (and one comment).
        val import = text.substringAfter("internal suspend fun importCompatHistory(").substringBefore("internal suspend fun resetCompatHistoryImportFailures(")
        assertEquals(1, Regex("""delete\("compat_history"""").findAll(import).count(), "the import empties compat_history once")
        assertEquals(3, Regex("""delete\("compat_history"""").findAll(text.replace(import, "")).count(), "compat_history's rows are deleted only in the old route's helpers")
    }
}
