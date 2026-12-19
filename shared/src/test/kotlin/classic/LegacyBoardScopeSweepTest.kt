package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.ui.toshiaki.buildCompatLegacyRestorePlan
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every board field an old keyword.cfg can hold, in every list that has one: a rule goes to every board only when the
 * file says `allboard`; a board read from the field gets the rule only on that board (a catalog word) or is left out
 * (a thread NG word, which here would apply to every board); a field not read is never every board. What is left out
 * is counted by its reason. Before, a field not read became the same null as `allboard`, and the rule went on every
 * board; a thread NG word kept for one board went on every board too.
 */
class LegacyBoardScopeSweepTest {
    private val may = ClassicBoard(compatBoardKey("https://may.2chan.net/b/"), "虹裏", "https://may.2chan.net/b/", "https://may.2chan.net/b/", 0)
    private val img = ClassicBoard(compatBoardKey("https://img.2chan.net/b/"), "二次元裏", "https://img.2chan.net/b/", "https://img.2chan.net/b/", 1)

    private enum class Field(val json: String?) {
        ALL("allboard"), ALL_UPPER("ALLBOARD"), ALL_SPACED(" allboard "),
        LISTED("https%3A%2F%2Fmay.2chan.net%2Fb%2F"), LISTED_PLAIN("https://may.2chan.net/b/"),
        NOT_LISTED("https%3A%2F%2Fdat.2chan.net%2Fb%2F"),
        EMPTY(""), SPACES("   "), WORD("board"), OTHER_SITE("https%3A%2F%2Fexample.com%2Fb%2F"), BROKEN_ESCAPE("%E3%8"),
        MISSING(null), NUMBER(null);
        val isAll get() = this == ALL || this == ALL_UPPER || this == ALL_SPACED
        val isListed get() = this == LISTED || this == LISTED_PLAIN
    }

    /** The four lists that carry a board, and the place of the board in each pair. */
    private enum class List(val key: String, val boardFirst: Boolean, val catalog: Boolean, val kind: ClassicNgKind) {
        CATALOG_EXTRACT("arrCatalogExtractList", true, true, ClassicNgKind.CATALOG_EXTRACT),
        CATALOG_NG("arrCatalogIgnoreList", true, true, ClassicNgKind.CATALOG_IGNORE),
        THREAD_REFUSE("arrThreadRefuseOnlyList", false, false, ClassicNgKind.THREAD_REFUSE),
        THREAD_NG("arrThreadIgnoreOnlyList", false, false, ClassicNgKind.THREAD_IGNORE),
    }

    private fun pair(field: Field, list: List): String {
        val board = when (field) {
            Field.MISSING -> null
            Field.NUMBER -> "7"
            else -> "\"${field.json}\""
        }
        return when {
            board == null -> """["w"]"""
            list.boardFirst -> """[$board,"w"]"""
            else -> """["w",$board]"""
        }
    }

    @Test fun everyBoardFieldInEveryListGoesOnlyWhereTheFileSays() {
        var tried = 0
        for (list in List.entries) for (field in Field.entries) {
            // A pair with no board: a catalog pair then has no word either (its word is second), so it is left out
            // whole; a thread pair keeps its word with no board.
            val json = """{"strFileType":"keyword","${list.key}":[${pair(field, list)}]}"""
            val decoded = decodeCompatLegacyBackup(json)
            val plan = buildCompatLegacyRestorePlan(listOf(decoded), listOf(may, img), emptyList(), emptySet(), 1L)
            val scopes = plan.backup.ngRules.filter { it.kind == list.kind }.map(ClassicNgRule::scopeKey)
            val what = "$list $field"
            val catalogWithoutWord = list.catalog && field == Field.MISSING
            when {
                catalogWithoutWord -> assertEquals(emptyList(), scopes, what)
                field.isAll -> assertEquals(listOf("*"), scopes, what)
                field.isListed && list.catalog -> assertEquals(listOf(may.key), scopes, what)
                else -> assertEquals(emptyList(), scopes, what)
            }
            assertTrue("*" !in scopes || field.isAll, what)
            val notTaken = plan.notTaken
            val expectUnreadable = !catalogWithoutWord && !field.isAll && !field.isListed && field != Field.NOT_LISTED
            assertEquals(if (expectUnreadable) 1 else 0, notTaken.unreadableBoard, what)
            assertEquals(if (field == Field.NOT_LISTED && list.catalog) 1 else 0, notTaken.boardNotListed, what)
            val oneBoard = !list.catalog && (field.isListed || field == Field.NOT_LISTED)
            assertEquals(if (oneBoard) 1 else 0, notTaken.threadNgForOneBoard, what)
            assertEquals(scopes.size + notTaken.total, if (catalogWithoutWord) 0 else 1, what)
            tried++
        }
        assertEquals(List.entries.size * Field.entries.size, tried)
    }

    @Test fun theListsWithNoBoardAreEveryBoard() {
        val decoded = decodeCompatLegacyBackup(
            """{"strFileType":"keyword","arrThreadRefuseList":["h"],"arrThreadIgnoreList":["b"]}"""
        )
        val plan = buildCompatLegacyRestorePlan(listOf(decoded), listOf(may), emptyList(), emptySet(), 1L)
        assertEquals(listOf("*", "*"), plan.backup.ngRules.map(ClassicNgRule::scopeKey))
        assertEquals(0, plan.notTaken.total)
    }

    @Test fun whatWasLeftOutIsToldWithItsReason() {
        val decoded = decodeCompatLegacyBackup(
            """{"strFileType":"keyword",
              "arrCatalogIgnoreList":[["???","a"],["https%3A%2F%2Fdat.2chan.net%2Fb%2F","b"],["allboard","c"]],
              "arrThreadIgnoreOnlyList":[["d","https%3A%2F%2Fmay.2chan.net%2Fb%2F"]]}"""
        )
        val plan = buildCompatLegacyRestorePlan(listOf(decoded), listOf(may), emptyList(), emptySet(), 1L)
        assertEquals(listOf("*"), plan.backup.ngRules.map(ClassicNgRule::scopeKey))
        val told = plan.notTaken.told()
        assertTrue("板が読めない物1件" in told && "今の板一覧に無い板の物1件" in told && "1 つの板だけのスレNG1件" in told, told)
        // Nothing left out, nothing told.
        val clean = decodeCompatLegacyBackup("""{"strFileType":"keyword","arrCatalogIgnoreList":[["allboard","c"]]}""")
        assertEquals("", buildCompatLegacyRestorePlan(listOf(clean), listOf(may), emptyList(), emptySet(), 1L).notTaken.told())
    }
}
