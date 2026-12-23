package com.valoser.futacha.shared.ui.board

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * ふたちゃ's form writes nothing over a stored draft it has not read: a read that fails is tried again, and what was typed
 * meanwhile goes after the stored body once it is read. A picture removed before the app ended stays removed.
 */
@RunWith(RobolectricTestRunner::class)
class FutachaDraftReadFailureTest {
    @get:Rule val compose = createComposeRule()

    private val boardUrl = "https://may.2chan.net/b/"
    private val threadUrl = "${boardUrl}res/1002.htm"
    private val tabKey = compatTabKey(threadUrl)
    private val boardKey = compatBoardKey(boardUrl)
    private val fieldsSaver = listSaver<FutachaDraftFields, String>(
        save = { listOf(it.name, it.email, it.subject, it.comment) },
        restore = { FutachaDraftFields(it[0], it[1], it[2], it[3]) }
    )

    private fun withStore(block: (com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore, JvmFileSystem) -> Unit) {
        val directory = Files.createTempDirectory("futacha-draft-read-failure").toFile()
        val fileSystem = JvmFileSystem(directory)
        val store = androidCompatibilityStore(fileSystem)
        try {
            runBlocking {
                store.initialize()
                store.upsertBoard(ClassicBoard(boardKey, "may/b", boardUrl, boardUrl, 0))
                store.openTab(ClassicTab(tabKey, threadUrl, threadUrl, boardKey, "may/b", "1002", "スレ",
                    insertedAtEpochMillis = 1L, contentUpdatedAtEpochMillis = 1L))
            }
            block(store, fileSystem)
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun anEditAfterAFailedReadIsJoinedToTheStoredDraftOnceItIsRead() = withStore { store, fileSystem ->
        runBlocking { store.saveDraft(ClassicReplyDraft(tabKey, comment = "保存した本文", deleteKey = "key", updatedAtEpochMillis = 1L)) }
        val failing = AtomicBoolean(true)
        val flaky = object : ClassicStore by store {
            override suspend fun loadDraft(tabKey: String): ClassicReplyDraft? =
                if (failing.get()) throw IOException("read failed for a moment") else store.loadDraft(tabKey)
        }
        val messages = mutableListOf<String>()
        var fields by mutableStateOf(FutachaDraftFields())
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            val form = remember { FutachaDraftFormBinding(sendRecord = FutachaSendRecord(), read = { fields }, isOpen = { true }, restore = { fields = it }, sending = { null }) }
            FutachaDraftPersistenceEffect(flaky, fileSystem, FutachaDraftOwner.Reply(tabKey), enabled = true, form = form,
                onMessage = { messages += it })
        }}
        compose.waitUntil(5_000) { FUTACHA_DRAFT_LOAD_FAILED_NOTICE in messages }
        fields = fields.copy(comment = "追記")
        // Well past the wait before a write: nothing was written over the draft that was not read.
        compose.mainClock.advanceTimeBy(3_000)
        compose.waitForIdle()
        runBlocking { FutachaDraftWriter.answer { } }
        assertEquals("保存した本文", runBlocking { store.loadDraft(tabKey) }?.comment)

        failing.set(false)
        compose.waitUntil(60_000) { fields.comment == "保存した本文\n追記" }
        compose.mainClock.advanceTimeBy(3_000)
        compose.waitForIdle()
        runBlocking { FutachaDraftWriter.answer { } }
        val written = assertNotNull(runBlocking { store.loadDraft(tabKey) })
        assertEquals("保存した本文\n追記", written.comment)
        assertEquals("key", written.deleteKey)
    }

    @Test
    fun aPictureRemovedBeforeTheAppEndedStaysRemoved() = withStore { store, fileSystem ->
        val owner = FutachaDraftOwner.Reply(tabKey)
        runBlocking {
            persistFutachaDraft(store, fileSystem, owner,
                FutachaDraftFields(comment = "本文", image = ImageData(byteArrayOf(1, 2, 3, 4), "a.png")),
                FutachaDraftSession().apply { storedDraftRead = true })
        }
        assertNotNull(runBlocking { store.loadDraft(tabKey) }?.attachmentUri)
        var enabled by mutableStateOf(true)
        var shown: FutachaDraftFields? = null
        var edit: ((FutachaDraftFields) -> Unit)? = null
        val restoration = StateRestorationTester(compose)
        restoration.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            var fields by rememberSaveable(stateSaver = fieldsSaver) { mutableStateOf(FutachaDraftFields()) }
            shown = fields
            edit = { fields = it }
            val form = remember { FutachaDraftFormBinding(sendRecord = FutachaSendRecord(), read = { fields }, isOpen = { true }, restore = { fields = it }, sending = { null }) }
            FutachaDraftPersistenceEffect(store, fileSystem, owner, enabled = enabled, form = form, onMessage = {})
        }}
        compose.waitUntil(5_000) { shown?.image != null }
        // The picture is removed, and the app ends before that is written (switched off: nothing is written on the way out).
        edit!!.invoke(shown!!.copy(image = null))
        compose.waitForIdle()
        enabled = false
        compose.waitForIdle()
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        assertNotNull(runBlocking { store.loadDraft(tabKey) }?.attachmentUri, "the stored draft still names the picture")
        enabled = true
        compose.waitForIdle()
        runBlocking { FutachaDraftWriter.answer { } }
        compose.waitForIdle()
        assertEquals("本文", shown?.comment)
        assertNull(shown?.image, "the removed picture came back")
    }
}
