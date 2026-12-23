package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.classic.ftutter.FtutterKeys
import com.valoser.futacha.shared.classic.ftutter.encodeFtutterList
import com.valoser.futacha.shared.model.BoardSummary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The import writes every setting it merges with what is stored from what is stored when it writes, not from the settings
 * as they were when the file was picked. Before, the hidden threads and the NG list were written as merged at the pick, so
 * an NG added or a thread unhidden while the import was being confirmed was undone.
 */
class FtutterImportAdditionsTest {
    private val thread = "https://may.2chan.net/27/res/325098.htm"
    private val prefs: Map<String, FtutterPrefValue> = mapOf(
        "itaList" to FtutterPrefValue.Texts(listOf("""{"name":"ねこ","url":"https://may.2chan.net/27/","favorite":true}""")),
        "rirekiUrlList" to FtutterPrefValue.Texts(listOf(thread)),
        "tabs" to FtutterPrefValue.Texts(listOf(thread)),
        "opening" to FtutterPrefValue.Text(thread),
        "savePath" to FtutterPrefValue.Text("/sdcard/ftutter"),
        "userFontPath" to FtutterPrefValue.Text("/sdcard/font.ttf"),
        "hihyouji" to FtutterPrefValue.Texts(listOf("http://may.2chan.net/27/res/1.htm")),
        "NGList" to FtutterPrefValue.Texts(listOf("""{"text":"荒らし","type":0,"isReg":false,"isActive":true,"ita":null}""")),
        thread to FtutterPrefValue.Text("""{"url":"$thread","title":"ねこスレ","resuSuu":3,"kokomade":2,"protected":true,"resuList":[{"no":325098,"marked":1}],"kakikomiData":{"comment":"書きかけ"}}"""),
    )
    private val hiddenAtThePick = "https://may.2chan.net/27/res/9.htm"
    private val ngAtThePick = FtutterNgRule("前からの", 0)
    private val storedAtThePick = mapOf(
        FtutterKeys.HIDDEN_THREADS to encodeFtutterList(listOf(hiddenAtThePick)),
        FtutterKeys.NG_LIST to encodeFtutterNgList(listOf(ngAtThePick)),
        FtutterKeys.READ_COUNTS to encodeFtutterReadCounts(mapOf("https://may.2chan.net/27/res/7.htm" to 4)),
        FtutterKeys.TABS to encodeFtutterList(listOf("https://may.2chan.net/27/res/7.htm")),
        FtutterKeys.PROTECTED to encodeFtutterList(listOf("https://may.2chan.net/27/res/7.htm")),
        FTUTTER_SHARED_DESTINATION_KEY to "content://chosen",
        com.valoser.futacha.shared.ui.futaber.FUTABER_CUSTOM_FONT_PREFERENCE_KEY to "content://font",
    )

    private fun plan(stored: Map<String, String>, ng: List<FtutterNgRule>) =
        ftutterBackupPlan(prefs, emptyList(), existingNg = ng, existingPreferences = stored, now = 0)

    /** The rule: a setting whose planned value depends on what was stored is written from what is stored then. */
    @Test fun everySettingMergedWithWhatWasStoredIsWrittenFromWhatIsStoredThen() {
        val bare = plan(emptyMap(), emptyList())
        val merged = plan(storedAtThePick, listOf(ngAtThePick))
        val dependent = (bare.preferences.keys + merged.preferences.keys).filter { bare.preferences[it] != merged.preferences[it] }.toSet()
        val writtenFromWhatIsStored = merged.additions.keys +
            // merged with what is stored by the writer itself (applyFtutterBackup)
            setOf(FtutterKeys.READ_COUNTS, FtutterKeys.DRAFTS) +
            // a record of what was chosen at the import (the notice about the original goes once another is chosen)
            setOf(FTUTTER_IMPORT_SAVE_PATH_CHOSEN, FTUTTER_IMPORT_FONT_CHOSEN)
        assertTrue(FtutterKeys.HIDDEN_THREADS in dependent && FtutterKeys.NG_LIST in dependent, "the sample reaches no merge: $dependent")
        assertEquals(emptySet(), dependent - writtenFromWhatIsStored)
    }

    /**
     * The boards and the tabs of a plan are the file's alone: with other boards, stars, tabs and protections stored at the
     * pick, the plan names the same rows. (The tabs were let through the rule above as an exception, and the tabs open at
     * the pick came back after they were closed.)
     */
    @Test fun theBoardsAndTabsOfAPlanAreTheFilesAlone() {
        val other = BoardSummary("img", "二次元裏", "", "https://img.2chan.net/b/futaba.php", "", pinned = true)
        val same = BoardSummary("neko", "ねこ", "", "https://may.2chan.net/27/futaba.php", "", pinned = true)
        val unstarred = prefs + ("itaList" to FtutterPrefValue.Texts(listOf("""{"name":"ねこ","url":"https://may.2chan.net/27/"}""")))
        for ((file, starred) in listOf(prefs to true, unstarred to false)) for (stored in listOf(emptyMap(), storedAtThePick)) {
            val plan = ftutterBackupPlan(file, listOf(other, same), emptyList(), stored, now = 0)
            assertEquals(listOf("neko" to starred), plan.importedBoards.map { it.id to it.pinned })
            assertEquals(FtutterImportedTabs(listOf(thread), setOf(thread), thread), plan.importedTabs)
            assertEquals(emptySet(), plan.preferences.keys intersect setOf(FtutterKeys.TABS, FtutterKeys.PROTECTED, FtutterKeys.OPENING))
            // Confirmed after the other board was deleted and the star of the file's board was taken off.
            val now = ftutterMergeBackupBoards(listOf(same.copy(pinned = false)), plan.importedBoards)
            assertEquals(listOf("neko" to starred), now.map { it.id to it.pinned })
        }
    }

    /** Every row of the file that is not imported is counted, with the draft it held. */
    @Test fun aRowThatCannotBeReadOrPlacedIsCountedWithItsDraft() {
        val unknown = "https://www.example.com/x/res/5.htm"
        val broken = "https://may.2chan.net/27/res/6.htm"
        val plan = ftutterBackupPlan(prefs + mapOf(
            "itaList" to FtutterPrefValue.Texts(listOf("""{"name":"ねこ","url":"https://may.2chan.net/27/"}""", "{broken", """{"name":"URLなし"}""")),
            "rirekiUrlList" to FtutterPrefValue.Texts(listOf(thread, unknown, broken)),
            unknown to FtutterPrefValue.Text("""{"title":"x","kakikomiData":{"comment":"失う下書き"}}"""),
            broken to FtutterPrefValue.Text("{broken"),
        ), emptyList(), emptyList(), emptyMap(), now = 0)
        assertEquals(FtutterImportSkipped(boards = 2, threads = 2, drafts = 1, ng = 0, lists = 0, conflicts = 0), plan.skipped)
        assertTrue(plan.summary.contains(plan.skipped.notice!!), plan.summary)
        assertTrue(ftutterImportNotice(emptyList(), 0, skipped = plan.skipped).startsWith("一部を"))
    }

    /** Every NG row of the file is added, there already, refused or told as unreadable: none is only gone. */
    @Test fun everyNgRowOfTheFileIsAccountedFor() {
        fun rule(text: String, type: Int = 0, regex: Boolean = false) = """{"text":"$text","type":$type,"isReg":$regex,"isActive":true,"ita":null}"""
        val rows = listOf(rule("足す"), rule("前からの"), rule("[", regex = true), rule("種類", type = 9), rule(""), "{broken", "[]", "7")
        val plan = ftutterBackupPlan(prefs + ("NGList" to FtutterPrefValue.Texts(rows)), emptyList(), listOf(ngAtThePick), emptyMap(), now = 0)
        val there = 1
        assertEquals(1, plan.ngCount)
        assertEquals(1, plan.rejectedNg)
        assertEquals(5, plan.skipped.ng)
        assertEquals(rows.size, plan.ngCount + there + plan.rejectedNg + plan.skipped.ng)
        assertTrue("NG・ピックアップ 5件" in plan.skipped.notice!!, plan.summary)
    }

    /** A list that holds another form, and a draft that is no draft, are told too. */
    @Test fun aValueOfAnotherFormIsTold() {
        val plan = ftutterBackupPlan(prefs + mapOf(
            "hihyouji" to FtutterPrefValue.Text("x"), "NGList" to FtutterPrefValue.Conflicting,
            thread to FtutterPrefValue.Text("""{"title":"ねこスレ","kakikomiData":"壊れた"}"""),
        ), emptyList(), emptyList(), emptyMap(), now = 0)
        assertEquals(FtutterImportSkipped(boards = 0, threads = 0, drafts = 1, ng = 0, lists = 1, conflicts = 1), plan.skipped)
    }

    /**
     * Boards changed between the file's reading and the confirmation: each history row is under the board of its own
     * address, whether that board was added meanwhile under another id or another board took the planned id.
     */
    @Test fun aHistoryRowIsUnderTheStoredBoardOfItsAddress() {
        val plan = plan(emptyMap(), emptyList())
        val planned = plan.importedBoards.single()
        val sameAddress = planned.copy(id = "added-meanwhile")
        val sameId = BoardSummary(planned.id, "別の板", "", "https://img.2chan.net/b/futaba.php", "")
        for (stored in listOf(emptyList(), listOf(sameAddress), listOf(sameId), listOf(sameId, sameAddress), listOf(sameAddress, sameId))) {
            val boards = ftutterMergeBackupBoards(stored, plan.importedBoards)
            assertEquals(boards.size, boards.map { it.id }.toSet().size, "one id, one board: $boards")
            assertTrue(boards.map { it.id }.containsAll(stored.map { it.id }), "the stored boards keep their ids")
            for (row in ftutterHistoryOnStoredBoards(plan.history, boards)) {
                val board = boards.single { it.id == row.boardId }
                assertEquals(planned.url, board.url)
            }
        }
    }

    @Test fun anotherDraftOfTheSameThreadUnderAnotherAddressIsCounted() {
        val alias = "http://may.2chan.net/27/res/325098.htm"
        fun conflicts(text: String) = ftutterBackupPlan(prefs + mapOf(
            "rirekiUrlList" to FtutterPrefValue.Texts(listOf(thread, alias)),
            alias to FtutterPrefValue.Text("""{"title":"ねこスレ","kakikomiData":{"comment":"$text"}}"""),
        ), emptyList(), emptyList(), emptyMap(), now = 0)
        val other = conflicts("別の本文")
        assertEquals(1, other.draftImport!!.conflicting)
        assertTrue(other.draftImport!!.notice!!.contains("同じ宛先の別の下書き"))
        assertEquals(listOf("書きかけ"), other.importedDrafts.values.map { it.comment })
        assertEquals(0, conflicts("書きかけ").draftImport!!.conflicting)
    }

    @Test fun anNgAddedAndAThreadUnhiddenWhileConfirmingStay() {
        val plan = plan(storedAtThePick, listOf(ngAtThePick))
        val writer = ftutterImportAdditionsWriter(plan.additions)
        // Meanwhile: the thread hidden at the pick was unhidden, and an NG was added.
        val addedMeanwhile = FtutterNgRule("確認中に足した", 0)
        val hiddenNow = encodeFtutterList(emptyList())
        val ngNow = encodeFtutterNgList(listOf(ngAtThePick, addedMeanwhile))
        for (value in listOf(
            writer.edits.getValue(FtutterKeys.HIDDEN_THREADS)(hiddenNow)!!.value to writer.edits.getValue(FtutterKeys.NG_LIST)(ngNow)!!.value,
            writer.valueOnto(FtutterKeys.HIDDEN_THREADS, hiddenNow) to writer.valueOnto(FtutterKeys.NG_LIST, ngNow),
        )) {
            assertEquals(listOf("https://may.2chan.net/27/res/1.htm"), parseFtutterHiddenThreads(value.first))
            assertEquals(listOf(ngAtThePick, addedMeanwhile, FtutterNgRule("荒らし", 0)), parseFtutterNgList(value.second))
        }
        assertEquals(emptyList(), writer.leftOut())
    }
}
