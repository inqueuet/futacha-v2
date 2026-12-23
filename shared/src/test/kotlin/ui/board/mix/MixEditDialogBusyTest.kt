package com.valoser.futacha.shared.ui.board.mix

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.mix.MIX_DEFINITIONS_KEY
import com.valoser.futacha.shared.mix.MixCreateResult
import com.valoser.futacha.shared.mix.MixDefinition
import com.valoser.futacha.shared.mix.MixLoadResult
import com.valoser.futacha.shared.mix.MixOrderKind
import com.valoser.futacha.shared.mix.MixStore
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.site.storeCanonicalBoardUrlOf
import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * The MIX edit dialog with its write held: while a save or a delete is under way nothing else in the dialog is taken (a
 * name typed or a board ticked was closed away by the earlier save's success, and 削除 could be pressed again). When
 * the write is refused, the dialog takes changes again.
 */
@RunWith(RobolectricTestRunner::class)
class MixEditDialogBusyTest {
    @get:Rule val compose = createComposeRule()

    private class HeldStore(val inner: ClassicStore) : ClassicStore by inner {
        @Volatile var gate: CompletableDeferred<Unit>? = null
        @Volatile var failure: Exception? = null
        @Volatile var writes = 0
        override suspend fun savePreference(key: String, value: String) {
            if (key == MIX_DEFINITIONS_KEY) {
                writes++
                gate?.await()
                failure?.let { throw it }
            }
            inner.savePreference(key, value)
        }
    }

    private val may = BoardSummary("may", "may", "", "https://may.2chan.net/b/", "")
    private val img = BoardSummary("img", "img", "", "https://img.2chan.net/b/", "")
    private lateinit var root: File
    private lateinit var base: AndroidCompatibilityStore
    private lateinit var store: HeldStore
    private var dismissed = 0
    private var deleted = 0

    @After fun tearDown() {
        if (::base.isInitialized) base.close()
        if (::root.isInitialized) root.deleteRecursively()
    }

    private fun show(): MixDefinition {
        val definition = runBlocking {
            root = Files.createTempDirectory("mix-edit-busy").toFile()
            base = androidCompatibilityStore(JvmFileSystem(root))
            base.initialize()
            assertIs<MixCreateResult.Created>(MixStore(base).create("Original", listOf(may.url), MixOrderKind.ALTERNATE, 1))
            (MixStore(base).load() as MixLoadResult.Ok).mixes.single()
        }
        store = HeldStore(base)
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            MixEditDialog(definition, listOf(may, img), store, onDismiss = { dismissed++ }, onDeleted = { deleted++ })
        }}
        compose.waitForIdle()
        return definition
    }

    private val imgRow get() = "mix-member-" + (storeCanonicalBoardUrlOf(img.url) ?: img.url)
    private fun stored() = runBlocking { (MixStore(base).load() as MixLoadResult.Ok).mixes }

    private fun assertNothingTaken() {
        for (tag in listOf("mix-edit-name", imgRow, "mix-edit-save", "mix-edit-delete", "mix-edit-cancel")) {
            compose.onNodeWithTag(tag).assertIsNotEnabled()
        }
    }

    @Test fun whileASaveIsWrittenNothingElseIsTakenAndWhatWasPressedIsSaved() {
        show()
        compose.onNodeWithTag("mix-edit-name").performTextReplacement("First")
        store.gate = CompletableDeferred()
        compose.onNodeWithTag("mix-edit-save").performClick()
        compose.waitUntil(5_000) { store.writes == 1 }
        assertNothingTaken()
        // A tick on a board while the write is held is not taken.
        compose.onNodeWithTag(imgRow).performClick()
        compose.onNodeWithTag("mix-edit-save").performClick()
        store.gate!!.complete(Unit)
        compose.waitUntil(5_000) { dismissed == 1 }
        compose.waitForIdle()
        assertEquals(1, store.writes)
        assertEquals(1, dismissed)
        val saved = stored().single()
        assertEquals("First", saved.name)
        assertEquals(listOf(may.url), saved.members)
    }

    @Test fun aDeleteRunsOnceAndHoldsTheDialog() {
        show()
        compose.onNodeWithTag("mix-edit-delete").performClick()
        compose.waitForIdle()
        store.gate = CompletableDeferred()
        compose.onNodeWithTag("mix-edit-delete-confirm").performClick()
        compose.waitUntil(5_000) { store.writes == 1 }
        compose.onNodeWithTag("mix-edit-delete-confirm").assertIsNotEnabled()
        assertNothingTaken()
        compose.onNodeWithTag("mix-edit-delete-confirm").performClick()
        store.gate!!.complete(Unit)
        compose.waitUntil(5_000) { deleted == 1 }
        compose.waitForIdle()
        assertEquals(1, store.writes)
        assertEquals(1, deleted)
        assertEquals(0, compose.onAllNodesWithText("まとめカタログが見つかりません", substring = true).fetchSemanticsNodes().size)
        assertEquals(emptyList(), stored())
    }

    @Test fun aRefusedSaveGivesTheDialogBackWithWhatWasTyped() {
        show()
        compose.onNodeWithTag("mix-edit-name").performTextReplacement("First")
        store.failure = IOException("disk full")
        compose.onNodeWithTag("mix-edit-save").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("保存できませんでした", substring = true).fetchSemanticsNodes().isNotEmpty() }
        for (tag in listOf("mix-edit-name", imgRow, "mix-edit-save", "mix-edit-delete", "mix-edit-cancel")) {
            compose.onNodeWithTag(tag).assertIsEnabled()
        }
        assertEquals(0, dismissed)
        assertEquals("Original", stored().single().name)
    }
}
