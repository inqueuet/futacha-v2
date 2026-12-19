package com.valoser.futacha.shared.classic.shared

import com.valoser.futacha.shared.classic.CLASSIC_SHARED_TAB_LIMIT_KEY
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicTabPlacement
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.classic.holdsUnsentContent
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.state.classicstore.persistCompatPostAttachment
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * An unsent reply draft (its words and its picture) is never lost with its tab unless the person closed the tab, and
 * then the undo brings it back. The draft row hangs on the tab row by a cascading foreign key: before, the limit's trim
 * removed a tab the person never closed together with its draft and picture, and a close kept no draft in its record,
 * so the undo brought the tab back empty.
 *
 * [removals] lists every way the store removes a tab; each one is tried with a draft holding a body and a picture.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class TabDraftSurvivalTest {
    private val may = SingleMode.may
    private val now = SingleMode.FIXTURE_NOW_MILLIS

    private class Fixture(var store: AndroidCompatibilityStore, val fileSystem: JvmFileSystem)

    private fun withStore(block: suspend Fixture.() -> Unit) = runBlocking<Unit> {
        val root = Files.createTempDirectory("tab-draft").toFile()
        try {
            val fileSystem = JvmFileSystem(root)
            val store = androidCompatibilityStore(fileSystem, nowMillis = { now })
            store.initialize()
            store.importModernBoards(listOf(may))
            Fixture(store, fileSystem).block()
        } finally {
            root.deleteRecursively()
        }
    }

    private fun tab(no: Int) = SingleMode.tab(may, "$no", insertedAt = no.toLong())

    private suspend fun Fixture.draftWithPicture(tab: ClassicTab, comment: String = "まだ送っていない本文"): ClassicReplyDraft {
        val locator = persistCompatPostAttachment(fileSystem, tab.key, ImageData(byteArrayOf(1, 2, 3, 4), "a.png")).getOrThrow()
        return ClassicReplyDraft(
            tabKey = tab.key, name = "名前", email = "sage", subject = "題", comment = comment,
            attachmentUri = locator, deleteKey = "key", updatedAtEpochMillis = 5L
        ).also { store.saveDraft(it) }
    }

    private suspend fun Fixture.assertDraftKept(draft: ClassicReplyDraft, how: String) {
        assertTrue(store.tabs.first().any { it.key == draft.tabKey }, "$how: the tab is there")
        assertEquals(draft, store.loadDraft(draft.tabKey), "$how: every field of the draft")
        assertTrue(fileSystem.exists(checkNotNull(draft.attachmentUri)), "$how: the picture's file")
    }

    private suspend fun Fixture.restart() {
        store.close()
        store = androidCompatibilityStore(fileSystem, nowMillis = { now }).also { it.initialize() }
    }

    /** Every way the store removes a tab without the person closing it: the limit's trim from each place it runs. */
    private val removals: List<Pair<String, suspend Fixture.() -> Unit>> = listOf(
        "openTab" to { (2..40).forEach { store.openTab(tab(it)) } },
        "openSharedTab" to {
            (2..40).forEach { store.openSharedTab(tab(it), profile = null, placement = ClassicTabPlacement.LAST, select = true, board = null) }
        },
        "the next start, after the limit was lowered" to {
            store.savePreferences(mapOf(CLASSIC_SHARED_TAB_LIMIT_KEY to "200"))
            (2..40).forEach { store.openTab(tab(it)) }
            store.savePreferences(mapOf(CLASSIC_SHARED_TAB_LIMIT_KEY to "20"))
            restart()
        },
        "an undo that brings tabs back past the limit" to {
            (2..19).forEach { store.openTab(tab(it)) }
            val batch = assertNotNull(store.closeTabs((2..19).map { tab(it).key }.toSet(), now))
            (20..38).forEach { store.openTab(tab(it)) }
            store.restoreClosedTabs(batch)
        },
    )

    @Test
    fun noTrimTakesATabHoldingAnUnsentDraft() = removals.forEach { (how, remove) ->
        withStore {
            store.savePreferences(mapOf(CLASSIC_SHARED_TAB_LIMIT_KEY to "20"))
            store.openTab(tab(1))
            val draft = draftWithPicture(tab(1))
            remove()
            // Tabs 1..40 at most were opened, the limit is 20: the trim ran and took tabs without drafts.
            assertTrue(store.tabs.first().size <= 30, "$how: the trim still ran (${store.tabs.first().size} tabs)")
            assertDraftKept(draft, how)
        }
    }

    @Test
    fun theTrimKeepsExactlyTheDraftsHoldingSomethingUnsent() = withStore {
        store.savePreferences(mapOf(CLASSIC_SHARED_TAB_LIMIT_KEY to "20"))
        val kinds = listOf(
            ClassicReplyDraft("", subject = "題", updatedAtEpochMillis = 1),
            ClassicReplyDraft("", comment = "本文", updatedAtEpochMillis = 1),
            ClassicReplyDraft("", comment = " ", updatedAtEpochMillis = 1),
            ClassicReplyDraft("", attachmentUri = "private/compat_post_attachments/x/a.png", updatedAtEpochMillis = 1),
            ClassicReplyDraft("", name = "名前", email = "sage", deleteKey = "key", updatedAtEpochMillis = 1),
            ClassicReplyDraft("", updatedAtEpochMillis = 1),
        )
        kinds.forEachIndexed { index, kind ->
            store.openTab(tab(index + 1))
            store.saveDraft(kind.copy(tabKey = tab(index + 1).key))
        }
        (100..140).forEach { store.openTab(tab(it)) }
        val kept = store.tabs.first().mapTo(HashSet(), ClassicTab::key)
        kinds.forEachIndexed { index, kind ->
            // The SQL the trim reads and the rule in Kotlin say the same of each kind.
            assertEquals(kind.holdsUnsentContent, tab(index + 1).key in kept, "kept exactly when it holds something unsent: $kind")
        }
    }

    @Test
    fun anUndoBringsBackTheDraftWithItsPicture() = withStore {
        store.openTab(tab(1))
        store.openTab(tab(2))
        val first = draftWithPicture(tab(1), "一つ目")
        val second = draftWithPicture(tab(2), "二つ目")
        val batch = assertNotNull(store.closeTabs(setOf(tab(1).key, tab(2).key), now))
        assertTrue(fileSystem.exists(checkNotNull(first.attachmentUri)), "the record keeps the picture while it can be undone")
        store.restoreClosedTabs(batch)
        assertDraftKept(first, "undo")
        assertDraftKept(second, "undo")
    }

    @Test
    fun anotherModesRestoreBringsBackTheDraftAfterARestart() = withStore {
        val futaber = ExperienceProfile.FUTABER.persistedValue
        store.openTab(tab(1))
        val draft = draftWithPicture(tab(1))
        assertNotNull(store.closeTabs(setOf(tab(1).key), now, closedBy = futaber))
        restart()
        assertNotNull(store.popClosedTabBatch(futaber, now))
        assertDraftKept(draft, "restore after a restart")
    }

    @Test
    fun aTabOpenedAgainKeepsTheDraftWrittenThereSince() = withStore {
        store.openTab(tab(1))
        draftWithPicture(tab(1), "閉じる前")
        val batch = assertNotNull(store.closeTabs(setOf(tab(1).key), now))
        store.openTab(tab(1))
        val newer = draftWithPicture(tab(1), "開き直して書いた")
        store.restoreClosedTabs(batch)
        assertDraftKept(newer, "the draft written since")
    }
}
