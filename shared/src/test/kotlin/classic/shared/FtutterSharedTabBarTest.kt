package com.valoser.futacha.shared.classic.shared

import kotlinx.coroutines.runBlocking
import kotlin.test.assertFailsWith
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore

import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close

import com.valoser.futacha.shared.classic.CLASSIC_SHARED_TAB_LIMIT_KEY
import com.valoser.futacha.shared.classic.ClassicSharedTabView
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.classic.classicSharedTabLimit
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.classic.shared.SingleMode.img
import com.valoser.futacha.shared.classic.shared.SingleMode.may
import com.valoser.futacha.shared.classic.ftutter.FTUTTER_TABS_CONSUMED_KEY
import com.valoser.futacha.shared.classic.ftutter.FTUTTER_TAB_PROFILE
import com.valoser.futacha.shared.classic.ftutter.FtutterKeys
import com.valoser.futacha.shared.ui.ftutter.FtutterSyncTabBar
import com.valoser.futacha.shared.ui.ftutter.FtutterImportParts
import com.valoser.futacha.shared.ui.ftutter.FtutterImportedTabs
import com.valoser.futacha.shared.ui.ftutter.FtutterImportedTabsResult
import com.valoser.futacha.shared.ui.ftutter.FtutterStoredWrite
import com.valoser.futacha.shared.ui.ftutter.FtutterTabRestore
import com.valoser.futacha.shared.ui.ftutter.ftutterImportNotice
import com.valoser.futacha.shared.classic.ftutter.decodeFtutterList
import com.valoser.futacha.shared.classic.ftutter.encodeFtutterList
import com.valoser.futacha.shared.classic.ftutter.ftutterConsumedTabs
import com.valoser.futacha.shared.ui.ftutter.ftutterImportTabs
import com.valoser.futacha.shared.ui.ftutter.ftutterStarLimitNotice
import com.valoser.futacha.shared.ui.ftutter.ftutterTabSnapshot
import kotlinx.coroutines.flow.first
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.valoser.futacha.shared.state.shareddata.runSharedDataMigrations

/**
 * Plan B7a: ふたったー風's tab bar is a view of the shared tabs. Its old rows (`compat.ftutter.tabs` / `protected`) are
 * taken in once by the migration stage `tabs-ftutter-v1` and then only read for the threads with no shared place.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class FtutterSharedTabBarTest {
    private fun url(threadId: String) = SingleMode.threadUrl(may, threadId)
    private val outside = "https://www.example.com/t/res/5.htm"

    @Test fun theBarShowsOtherModesTabsFirstThenItsOrderThenTheOldRows() {
        val tabs = listOf(SingleMode.tab(may, "1", 1), SingleMode.tab(may, "2", 2), SingleMode.tab(may, "3", 3), SingleMode.tab(img, "4", 4))
        val views = listOf(
            ClassicSharedTabView(compatTabKey(url("2")), FTUTTER_TAB_PROFILE, 0, 1),
            ClassicSharedTabView(compatTabKey(url("1")), FTUTTER_TAB_PROFILE, 1, 1),
            ClassicSharedTabView(compatTabKey(url("3")), ExperienceProfile.FUTABER.persistedValue, 0, 1)
        )
        val snapshot = ftutterTabSnapshot(
            tabs, views, legacyTabs = listOf(outside, url("1"), url("9")), legacyProtected = setOf(outside, url("9")), consumed = setOf(url("9"))
        )
        assertEquals(listOf(SingleMode.threadUrl(img, "4"), url("3"), url("2"), url("1")), snapshot.shared, "tabs without this mode's mark newest first")
        assertEquals(listOf(outside), snapshot.legacy, "an old row already shared or taken in is not shown twice")
        assertEquals(setOf(outside), snapshot.protected)
    }

    @Test fun theStageTakesTheOldRowsInOnceAndAClosedTabDoesNotComeBack() = SingleMode.withStores { compat, state ->
        compat.savePreference(FtutterKeys.TABS, encodeFtutterList(listOf(url("1"), outside, url("2"))))
        compat.savePreference(FtutterKeys.PROTECTED, encodeFtutterList(listOf(url("2"), outside)))
        runSharedDataMigrations(state, compat)
        assertTrue(compat.sharedMigrationsSettled.value)
        val tabs = compat.tabs.first()
        assertEquals(setOf(url("1"), url("2")), tabs.mapTo(HashSet()) { it.canonicalUrl })
        assertTrue(tabs.single { it.canonicalUrl == url("2") }.favorite, "the protection is the ★")
        assertEquals(listOf(compatTabKey(url("1")), compatTabKey(url("2"))), compat.loadTabViews(FTUTTER_TAB_PROFILE).map { it.tabKey })
        assertEquals(setOf(url("1"), url("2")), ftutterConsumedTabs(compat.loadSharedData()))
        val bar = FtutterSyncTabBar(compat, SingleMode.boards, rows = mutableMapOf(
            FtutterKeys.TABS to compat.loadPreference(FtutterKeys.TABS)!!, FtutterKeys.PROTECTED to compat.loadPreference(FtutterKeys.PROTECTED)!!
        )).start()
        assertEquals(listOf(url("1"), url("2"), outside), bar.state.urls, "a thread with no shared place stays from the old row")
        assertTrue(outside in bar.state.protected)
        bar.state.close(listOf(url("1")))
        bar.settle()
        assertEquals(listOf(outside, url("2")), decodeFtutterList(bar.rows[FtutterKeys.TABS]), "closing a shared tab takes it out of the old row (audit L1)")
        compat.savePreference(FtutterKeys.TABS, encodeFtutterList(listOf(url("1"), outside, url("2"), url("3"))))
        runSharedDataMigrations(state, compat)
        assertEquals(setOf(url("2"), url("3")), compat.tabs.first().mapTo(HashSet()) { it.canonicalUrl }, "only the new row is taken in")
    }

    @Test fun closingAThreadOnlyInTheOldRowEditsTheRow() = SingleMode.withStores { compat, _ ->
        val bar = FtutterSyncTabBar(compat, SingleMode.boards, rows = mutableMapOf(
            FtutterKeys.TABS to encodeFtutterList(listOf(outside)), FtutterKeys.PROTECTED to encodeFtutterList(listOf(outside))
        )).start()
        bar.state.open(url("1"))
        bar.settle()
        bar.state.close(listOf(outside))
        bar.settle()
        assertEquals(listOf(url("1")), bar.state.urls)
        assertEquals(emptyList(), decodeFtutterList(bar.rows[FtutterKeys.TABS]).orEmpty())
        assertEquals(emptyList(), decodeFtutterList(bar.rows[FtutterKeys.PROTECTED]).orEmpty())
        assertEquals(1, compat.tabs.first().size, "the shared tab stays")
    }

    @Test fun manyOldTabsRaiseTheSharedLimitSoNoneIsTrimmed() = SingleMode.withStores { compat, state ->
        val urls = (1..250).map { url("$it") }
        compat.savePreference(FtutterKeys.TABS, encodeFtutterList(urls))
        runSharedDataMigrations(state, compat)
        assertEquals("250", compat.loadPreference(CLASSIC_SHARED_TAB_LIMIT_KEY))
        assertEquals(250, compat.tabs.first().size)
        assertEquals(250, compat.loadTabViews(FTUTTER_TAB_PROFILE).size)
    }

    @Test fun theStarIsRefusedAtTheCap() = SingleMode.withStores { compat, _ ->
        compat.savePreference(CLASSIC_SHARED_TAB_LIMIT_KEY, "20")
        val bar = FtutterSyncTabBar(compat, SingleMode.boards).start()
        (1..11).forEach { bar.state.open(url("$it")); bar.settle() }
        (1..10).forEach { bar.state.toggleProtect(url("$it")); bar.settle() }
        assertEquals(10, compat.tabs.first().count { it.favorite })
        bar.state.toggleProtect(url("11"))
        bar.settle()
        assertEquals(listOf(ftutterStarLimitNotice(10)), bar.notices)
        assertFalse(url("11") in bar.state.protected, "the refused ★ is not shown")
        assertEquals(10, compat.tabs.first().count { it.favorite })
    }

    @Test fun aBackupsTabsGoToTheSharedTabsAndTheRestToTheRows() = SingleMode.withStores { compat, state ->
        val rows = mutableMapOf<String, String>()
        rows[FtutterKeys.OPENING] = ""
        val imported = FtutterImportedTabs(listOf(url("1"), outside), setOf(url("1"), outside), opening = outside)
        val result = ftutterImportTabs(compat, state.boards.first(), emptyList(), imported, historyLimit = null, nowEpochMillis = 5) { key, edit ->
            edit(rows[key])?.let { rows[key] = it.value; FtutterStoredWrite.Written } ?: FtutterStoredWrite.Unchanged
        }
        assertEquals(FtutterImportedTabsResult(0, 0, 0, openingNotSaved = false), result)
        assertEquals(outside, rows[FtutterKeys.OPENING], "none was open: the file's open tab is taken")
        assertTrue(compat.tabs.first().single().favorite)
        assertEquals(listOf(outside), decodeFtutterList(rows[FtutterKeys.TABS]))
        assertEquals(listOf(outside), decodeFtutterList(rows[FtutterKeys.PROTECTED]))
        assertNull(compat.loadSharedData()[FTUTTER_TABS_CONSUMED_KEY], "an import is not the migration's record")
    }

    /** Each row an import writes, refused or failed: what was not written is told, and the open tab stays the person's. */
    @Test fun everyTabRowAnImportCouldNotWriteIsTold() = SingleMode.withStores { compat, state ->
        val imported = FtutterImportedTabs(listOf(outside), setOf(outside), opening = outside)
        val expected = mapOf(
            FtutterKeys.TABS to FtutterImportedTabsResult(0, 1, 0, openingNotSaved = false),
            FtutterKeys.PROTECTED to FtutterImportedTabsResult(0, 0, 1, openingNotSaved = false),
            FtutterKeys.OPENING to FtutterImportedTabsResult(0, 0, 0, openingNotSaved = true),
        )
        for ((failing, result) in expected) for (answer in listOf(FtutterStoredWrite.Refused, FtutterStoredWrite.Failed)) {
            val told = ftutterImportTabs(compat, state.boards.first(), emptyList(), imported, historyLimit = null, nowEpochMillis = 5) { key, edit ->
                if (key == failing) answer else if (edit(null) == null) FtutterStoredWrite.Unchanged else FtutterStoredWrite.Written
            }
            assertEquals(result, told, "$failing: $answer")
            assertTrue(ftutterImportNotice(emptyList(), 0, tabs = told).startsWith("一部を"))
        }
        val open = mutableMapOf(FtutterKeys.OPENING to url("9"))
        val told = ftutterImportTabs(compat, state.boards.first(), emptyList(), imported, historyLimit = null, nowEpochMillis = 5) { key, edit ->
            edit(open[key])?.let { open[key] = it.value; FtutterStoredWrite.Written } ?: FtutterStoredWrite.Unchanged
        }
        assertNull(told.notice)
        assertEquals(url("9"), open[FtutterKeys.OPENING])
    }

    @Test fun aPartOfAnImportThatFailsIsNamedAndTheNextOnesStillRun() = runBlocking<Unit> {
        val parts = FtutterImportParts()
        var ran = false
        parts.run("履歴") { error("disk") }
        parts.run("タブ") { ran = true }
        assertTrue(ran)
        assertEquals(listOf("履歴"), parts.failed)
        assertTrue(ftutterImportNotice(emptyList(), 0, failedParts = parts.failed).let { it.startsWith("一部を") && it.contains("履歴") })
        assertFailsWith<kotlinx.coroutines.CancellationException> { parts.run("タブ") { throw kotlinx.coroutines.CancellationException("end") } }
    }

    @Test fun aClosedThreadWithNoSharedPlaceComesBackAtItsPlaceInThisSession() = SingleMode.withStores { compat, _ ->
        val other = "https://www.example.com/t/res/6.htm"
        val bar = FtutterSyncTabBar(compat, SingleMode.boards, rows = mutableMapOf(FtutterKeys.TABS to encodeFtutterList(listOf(outside, other)))).start()
        bar.state.open(url("1"))
        bar.settle()
        bar.state.close(listOf(url("1")))
        bar.settle()
        bar.state.close(listOf(outside))
        bar.settle()
        assertEquals(1, bar.state.legacyClosedCount)
        val back = mutableListOf<String?>()
        bar.state.restore { back += (it as? FtutterTabRestore.Back)?.url }
        bar.settle()
        bar.state.restore { back += (it as? FtutterTabRestore.Back)?.url }
        bar.settle()
        assertEquals(listOf<String?>(outside, url("1")), back, "the newest close first")
        assertEquals(listOf(url("1"), outside, other), bar.state.urls)
        assertEquals(0, bar.state.legacyClosedCount)
    }

    /** A write the store does not take leaves both sides as they were: the closed tab can still be brought back, the open one is not "closed". */
    @Test fun aRowThatIsNotSavedChangesNeitherTheTabNorWhatCanBeBroughtBack() = SingleMode.withStores { compat, _ ->
        val bar = FtutterSyncTabBar(compat, SingleMode.boards, rows = mutableMapOf(
            FtutterKeys.TABS to encodeFtutterList(listOf(outside)), FtutterKeys.PROTECTED to encodeFtutterList(listOf(outside)))).start()
        bar.refusing = true
        bar.state.close(listOf(outside))
        bar.settle()
        assertEquals(listOf(outside), bar.state.urls)
        assertEquals(setOf(outside), bar.state.protected, "the protection stays with the open tab")
        assertEquals(0, bar.state.legacyClosedCount)

        bar.refusing = false
        bar.state.close(listOf(outside))
        bar.settle()
        assertEquals(1, bar.state.legacyClosedCount)

        val answers = mutableListOf<FtutterTabRestore>()
        for (refusing in listOf(true, true, false, false)) {
            bar.refusing = refusing
            bar.state.restore { answers += it }
            bar.settle()
        }
        assertEquals(listOf(FtutterTabRestore.NotSaved, FtutterTabRestore.NotSaved, FtutterTabRestore.Back(outside, null), FtutterTabRestore.Nothing), answers)
        assertEquals(listOf(outside), bar.state.urls)
    }

    /** The B4 test's continuation: 195 tabs taken in from ふたったー風, then ふたちゃ opens ten. */
    /** Plan B7b: the tabs taken in are trimmed like the others (the old row exempts nothing), and most stay. */
    @Test fun tabsTakenInAreTrimmedLikeTheOthersWhenAnotherModeOpensTen() = SingleMode.withStores { compat, state ->
        compat.savePreference(FtutterKeys.TABS, encodeFtutterList((1..195).map { url("$it") }))
        runSharedDataMigrations(state, compat)
        assertEquals(200, classicSharedTabLimit(compat.preferences.first()), "the limit is raised to fit them")
        (1001..1010).forEach { compat.openTab(SingleMode.tab(may, "$it", insertedAt = System.currentTimeMillis() + it)) }
        val kept = compat.tabs.first().mapTo(HashSet()) { it.canonicalUrl }
        assertTrue(kept.size in 100..200, "at least 100 left and within the limit: ${kept.size}")
        assertTrue((1001..1010).all { SingleMode.threadUrl(may, "$it") in kept }, "the new tabs are not the ones that go")
        assertTrue((1..195).count { url("$it") in kept } >= 100, "most of ふたったー風's tabs stay")
    }

    @Test fun aDragKeepsTheOrderOfSharedTabsAndOfThreadsOnlyInTheOldRow() = SingleMode.withStores { compat, _ ->
        val other = "https://www.example.com/t/res/6.htm"
        val bar = FtutterSyncTabBar(compat, SingleMode.boards, rows = mutableMapOf(FtutterKeys.TABS to encodeFtutterList(listOf(outside, other)))).start()
        listOf("2", "1").forEach { bar.state.open(url(it)); bar.settle() }
        assertEquals(listOf(url("1"), url("2"), outside, other), bar.state.urls)
        bar.state.move(3, 0)
        bar.settle()
        assertEquals(listOf(url("1"), url("2"), other, outside), bar.state.urls, "shared tabs first, then the old row in its new order")
        bar.state.move(1, 0)
        bar.settle()
        assertEquals(listOf(url("2"), url("1"), other, outside), bar.state.urls)
        assertEquals(listOf(url("2"), url("1")), compat.loadTabViews(FTUTTER_TAB_PROFILE).map { v -> compat.tabs.first().single { it.key == v.tabKey }.canonicalUrl })
        assertEquals(listOf(other, outside), decodeFtutterList(bar.rows[FtutterKeys.TABS]), "the old row's order follows the drag")
    }
}
