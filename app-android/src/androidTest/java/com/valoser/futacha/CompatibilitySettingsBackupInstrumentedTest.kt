package com.valoser.futacha

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.classic.decodeCompatSettingsBackup
import com.valoser.futacha.shared.classic.decodeCompatWatchNgBackup
import com.valoser.futacha.shared.classic.encodeCompatSettingsBackup
import com.valoser.futacha.shared.classic.encodeCompatWatchNgBackup
import com.valoser.futacha.shared.classic.settingsOnly
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CompatibilitySettingsBackupInstrumentedTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val databaseName = "compat_settings_backup_${System.currentTimeMillis()}.db"
    private lateinit var store: AndroidCompatibilityStore

    @Before
    fun prepare() = runBlocking {
        store = AndroidCompatibilityStore(context, databaseName = databaseName)
        store.initialize()
    }

    @After
    fun cleanUp() {
        if (::store.isInitialized) runBlocking { store.closeForTest() }
        context.deleteDatabase(databaseName)
    }

    @Test
    fun settingsBackupRoundTripIsBoundedAndTransactional() = runBlocking {
        val boardUrl = "https://may.2chan.net/b/"
        val boardKey = compatBoardKey(boardUrl)
        val tabUrl = "${boardUrl}res/123456.htm"
        val tabKey = compatTabKey(tabUrl)
        store.upsertBoard(ClassicBoard(boardKey, "mayb", boardUrl, boardUrl, 0))
        store.openTab(
            ClassicTab(
                key = tabKey,
                canonicalUrl = tabUrl,
                originalUrl = tabUrl,
                boardKey = boardKey,
                boardName = "mayb",
                threadNo = "123456",
                title = "backup test",
                insertedAtEpochMillis = 100L,
                contentUpdatedAtEpochMillis = 200L
            )
        )
        store.savePreference("compat.catalog.監視ワード", "foo\nbar")
        store.savePreference("compat.catalog.catalogGridViewTitleLength", "20文字")
        val rule = ClassicNgRule(
            id = "backup-rule",
            kind = ClassicNgKind.THREAD_WORD,
            scopeKey = tabKey,
            normalizedValue = "spoiler",
            createdAtEpochMillis = 300L,
            imageUrl = "https://may.2chan.net/b/src/reference.jpg",
            memo = "同じ構図の広告"
        )
        assertTrue(store.upsertNgRule(rule))

        val payload = store.exportSettingsBackup()
        assertTrue(payload.length < 2 * 1024 * 1024)

        store.savePreference("compat.catalog.監視ワード", "changed")
        val report = store.importSettingsBackup(payload)
        assertEquals(1, report.boardsImported)
        assertEquals(1, report.tabsImported)
        assertEquals(2, report.preferencesImported)
        assertEquals(1, report.ngRulesImported)
        assertEquals("foo\nbar", store.loadPreference("compat.catalog.監視ワード"))
        assertEquals(1, store.ngRules.first().size)
        assertEquals(
            "https://may.2chan.net/b/src/reference.jpg",
            store.ngRules.first().single().imageUrl
        )
        assertEquals("同じ構図の広告", store.ngRules.first().single().memo)
    }

    /** Plan B10: the marks come back into `compat_tab_view`, after the ones here now. */
    @Test
    fun aBackupBringsBackEachModesMarks() = runBlocking {
        val boardUrl = "https://may.2chan.net/b/"
        val boardKey = compatBoardKey(boardUrl)
        store.upsertBoard(ClassicBoard(boardKey, "may", boardUrl, boardUrl, 0))
        fun tab(no: Int): ClassicTab {
            val url = "${boardUrl}res/$no.htm"
            return ClassicTab(compatTabKey(url), url, url, boardKey, "may", "$no", "スレ$no",
                insertedAtEpochMillis = no.toLong(), contentUpdatedAtEpochMillis = no.toLong())
        }
        store.openSharedTab(tab(1), "futaber")
        store.openSharedTab(tab(2), "ftutter")
        val payload = store.exportSettingsBackup()
        assertEquals(2, decodeCompatSettingsBackup(payload).tabViews.size)
        store.closeTabs(setOf(tab(1).key, tab(2).key), 10L, emptyMap(), null)
        assertTrue(store.loadTabViews("futaber").isEmpty())
        store.openSharedTab(tab(3), "futaber")

        store.importSettingsBackup(payload, restoreUserSettings = true, restoreNgRules = false)

        assertEquals(listOf(tab(3).key, tab(1).key), store.loadTabViews("futaber").map { it.tabKey })
        assertEquals(listOf(tab(2).key), store.loadTabViews("ftutter").map { it.tabKey })
    }

    @Test
    fun ngOnlyRestoreDoesNotOverwriteUserPreferences() = runBlocking {
        val boardUrl = "https://img.2chan.net/b/"
        val boardKey = compatBoardKey(boardUrl)
        store.upsertBoard(ClassicBoard(boardKey, "imgb", boardUrl, boardUrl, 0))
        store.savePreference("compat.catalog.監視ワード", "keep-me")
        val payload = store.exportSettingsBackup()
        store.savePreference("compat.catalog.監視ワード", "still-keep-me")
        val report = store.importSettingsBackup(payload, restoreUserSettings = false, restoreNgRules = true)
        assertEquals(0, report.preferencesImported)
        assertEquals("still-keep-me", store.loadPreference("compat.catalog.監視ワード"))
    }

    @Test
    fun splitFilesRestoreOnlyTheirOwnVisibleSettings() = runBlocking {
        val boardUrl = "https://may.2chan.net/b/"
        val boardKey = compatBoardKey(boardUrl)
        store.upsertBoard(ClassicBoard(boardKey, "mayb", boardUrl, boardUrl, 0))
        store.savePreference("compat.catalog.監視ワード", "watch-before")
        store.savePreference("compat.design.designTheme", "モノクロ")
        assertTrue(
            store.upsertNgRule(
                ClassicNgRule(
                    id = "split-rule",
                    kind = ClassicNgKind.CATALOG_WORD,
                    scopeKey = boardKey,
                    normalizedValue = "ng-before",
                    createdAtEpochMillis = 500L
                )
            )
        )
        val combined = decodeCompatSettingsBackup(store.exportSettingsBackup())
        val settingsPayload = encodeCompatSettingsBackup(combined.settingsOnly())
        val wordsPayload = encodeCompatSettingsBackup(
            decodeCompatWatchNgBackup(encodeCompatWatchNgBackup(combined))
        )

        store.savePreference("compat.catalog.監視ワード", "watch-after")
        store.savePreference("compat.design.designTheme", "ブラック")
        store.importSettingsBackup(settingsPayload, restoreUserSettings = true, restoreNgRules = false)
        assertEquals("watch-after", store.loadPreference("compat.catalog.監視ワード"))
        assertEquals("モノクロ", store.loadPreference("compat.design.designTheme"))

        store.savePreference("compat.design.designTheme", "ブラック")
        store.importSettingsBackup(wordsPayload, restoreUserSettings = true, restoreNgRules = true)
        assertEquals("watch-before", store.loadPreference("compat.catalog.監視ワード"))
        assertEquals("ブラック", store.loadPreference("compat.design.designTheme"))
        assertTrue(store.ngRules.first().any { it.normalizedValue == "ng-before" })
    }
}
