package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore

import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close

import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.testing.NeverCalled
import com.valoser.futacha.shared.ui.toshiaki.FUTACHA_DRAFT_PERSIST_PREFERENCE_KEY
import com.valoser.futacha.shared.ui.toshiaki.FUTACHA_DRAFT_PERSIST_STORAGE_KEY
import com.valoser.futacha.shared.ui.toshiaki.toshiakiBooleanPreferenceSummary
import com.valoser.futacha.shared.ui.toshiaki.toshiakiIsBooleanPreference
import com.valoser.futacha.shared.ui.toshiaki.toshiakiSettingsGroups
import com.valoser.futacha.shared.ui.toshiaki.futachaDraftPersistEnabled
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.JvmFileSystem
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.valoser.futacha.shared.ui.board.thread.ThreadReplyDialogState
import com.valoser.futacha.shared.ui.board.thread.ThreadReplyDraft
import com.valoser.futacha.shared.ui.board.thread.clearThreadReplyDraftAfterSubmit
import org.junit.Rule

/**
 * ふたちゃの「下書きを端末に保存」（機能そろえ バッチ4）：空の判定、タブ・板が共有ストアにある時だけ書くこと、
 * 送信後（空）に記録と添付ファイルが消えること、読み込みに失敗した画面では消さないこと、設定の行がふたちゃの
 * 表示にだけ出ること。
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class FutachaDraftPersistenceTest {
    @get:Rule val never = NeverCalled()

    private val boardUrl = "https://may.2chan.net/b/"
    private val threadUrl = "${boardUrl}res/1001.htm"
    private val tabKey = compatTabKey(threadUrl)
    private val boardKey = compatBoardKey(boardUrl)

    private fun <T> withStore(block: suspend (AndroidCompatibilityStore, JvmFileSystem, File) -> T): T = runBlocking {
        val directory = Files.createTempDirectory("futacha-draft").toFile()
        val fileSystem = JvmFileSystem(directory)
        val store = androidCompatibilityStore(fileSystem)
        try {
            store.initialize()
            block(store, fileSystem, directory)
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }

    private suspend fun openTab(store: AndroidCompatibilityStore) {
        store.upsertBoard(ClassicBoard(boardKey, "may/b", boardUrl, boardUrl, 0))
        store.openTab(ClassicTab(tabKey, threadUrl, threadUrl, boardKey, "may/b", "1001", "スレ",
            insertedAtEpochMillis = 1L, contentUpdatedAtEpochMillis = 1L))
    }

    private fun attachmentFiles(directory: File): List<File> =
        File(directory, "private/compat_post_attachments").walkTopDown().filter { it.isFile }.toList()

    @Test
    fun aNameAMailOrAnAutofilledDeleteKeyAloneIsNotADraft() {
        assertFalse(FutachaDraftFields().hasDraftContent())
        assertFalse(FutachaDraftFields(name = "としあき", email = "sage").hasDraftContent())
        assertFalse(FutachaDraftFields(comment = "  \n").hasDraftContent())
        assertTrue(FutachaDraftFields(comment = "本文").hasDraftContent())
        assertTrue(FutachaDraftFields(subject = "題名").hasDraftContent())
        assertTrue(FutachaDraftFields(image = ImageData(byteArrayOf(1), "a.png")).hasDraftContent())
        // What is left after a successful reply (subject, comment, password and picture cleared) is empty.
        val sent = clearThreadReplyDraftAfterSubmit(ThreadReplyDraft("としあき", "sage", "題", "本文", "key", com.valoser.futacha.shared.util.SanitizedAttachment.forTest(ImageData(byteArrayOf(1), "a.png")), pendingInput = ImageData(byteArrayOf(2), "b.png")))
        assertFalse(FutachaDraftFields(sent.name, sent.email, sent.subject, sent.comment, sent.pendingInput ?: sent.imageData?.image).hasDraftContent())
    }

    @Test
    fun nothingIsWrittenWhileTheTabOrTheBoardIsNotInTheStore() = withStore { store, fs, directory ->
        val session = FutachaDraftSession().apply { storedDraftRead = true }
        val fields = FutachaDraftFields(comment = "本文", image = ImageData(byteArrayOf(1, 2, 3), "a.png"))
        assertEquals(FutachaDraftWrite.NoOwner, persistFutachaDraft(store, fs, FutachaDraftOwner.Reply(tabKey), fields, session))
        assertEquals(FutachaDraftWrite.NoOwner, persistFutachaDraft(store, fs, FutachaDraftOwner.Build(boardKey), fields, session))
        assertNull(store.loadDraft(tabKey))
        assertNull(store.loadBuildDraft(boardKey))
        assertTrue(attachmentFiles(directory).isEmpty())
    }

    @Test
    fun aReplyDraftAndItsPictureAreKeptRestoredAndGoneAfterTheReplyIsSent() = withStore { store, fs, directory ->
        openTab(store)
        val owner = FutachaDraftOwner.Reply(tabKey)
        val picture = ImageData(byteArrayOf(9, 8, 7), "photo.png", isHandwriting = true)
        val session = FutachaDraftSession().apply { storedDraftRead = true }
        val fields = FutachaDraftFields("としあき", "sage", "題", "本文", picture)
        assertEquals(FutachaDraftWrite.Saved, persistFutachaDraft(store, fs, owner, fields, session, nowEpochMillis = 5L))
        val stored = assertNotNull(store.loadDraft(tabKey))
        assertEquals("本文", stored.comment)
        assertEquals("", stored.deleteKey)
        assertTrue(stored.attachmentIsHandwriting)
        assertEquals(1, attachmentFiles(directory).size)
        // The same picture is not written again.
        persistFutachaDraft(store, fs, owner, fields.copy(comment = "本文2"), session)
        assertEquals(1, attachmentFiles(directory).size)

        // Another screen (a fresh session) restores the text and the picture.
        val reopened = FutachaDraftSession().apply { storedDraftRead = true }
        val restored = assertNotNull(loadFutachaDraft(store, fs, owner, reopened))
        assertEquals("本文2", restored.fields.comment)
        assertEquals(listOf<Byte>(9, 8, 7), restored.fields.image?.bytes?.toList())
        assertEquals(true, restored.fields.image?.isHandwriting)
        assertFalse(restored.attachmentLost)

        // A replaced picture leaves one file; after the reply only the name and the mail remain: record and file go.
        persistFutachaDraft(store, fs, owner, restored.fields.copy(image = ImageData(byteArrayOf(1), "b.png")), reopened)
        assertEquals(1, attachmentFiles(directory).size)
        val sent = clearThreadReplyDraftAfterSubmit(ThreadReplyDraft("としあき", "sage", "題", "本文2", "", null))
        assertEquals(FutachaDraftWrite.Deleted, persistFutachaDraft(store, fs, owner,
            FutachaDraftFields(sent.name, sent.email, sent.subject, sent.comment, sent.imageData?.image), reopened))
        assertNull(store.loadDraft(tabKey))
        assertTrue(attachmentFiles(directory).isEmpty())
    }

    /** Reading the picture fails once: the text edited since is saved, the picture stays, and the next screen has both. */
    @Test
    fun aPictureNotReadThisTimeStaysWithTheDraftWhateverIsWrittenMeanwhile() = withStore { store, fs, directory ->
        openTab(store)
        val owner = FutachaDraftOwner.Reply(tabKey)
        val picture = ImageData(byteArrayOf(9, 8, 7), "photo.png", isHandwriting = true)
        val first = FutachaDraftSession().apply { storedDraftRead = true }
        persistFutachaDraft(store, fs, owner, FutachaDraftFields(comment = "本文", image = picture), first)
        val notNow = object : com.valoser.futacha.shared.util.FileSystem by fs {
            override suspend fun <T> readByteStream(path: String, block: suspend (com.valoser.futacha.shared.util.FileReadSource) -> T): Result<T> =
                Result.failure(java.io.IOException("not now"))
        }
        for (edited in listOf(FutachaDraftFields(comment = "書き足し"), FutachaDraftFields())) {
            val session = FutachaDraftSession()
            val restored = assertNotNull(loadFutachaDraft(store, notNow, owner, session))
            assertNull(restored.fields.image)
            assertTrue(restored.attachmentLost)
            assertEquals(FutachaDraftWrite.Saved, persistFutachaDraft(store, notNow, owner, edited, session))
            val again = assertNotNull(loadFutachaDraft(store, fs, owner, FutachaDraftSession()))
            assertEquals(edited.comment, again.fields.comment)
            assertEquals(listOf<Byte>(9, 8, 7), again.fields.image?.bytes?.toList())
            assertEquals(true, again.fields.image?.isHandwriting)
        }
        // Another picture chosen takes its place.
        val session = FutachaDraftSession()
        loadFutachaDraft(store, notNow, owner, session)
        persistFutachaDraft(store, notNow, owner, FutachaDraftFields(image = ImageData(byteArrayOf(1), "b.png")), session)
        assertEquals(1, attachmentFiles(directory).size)
        // A file that is gone is let go of.
        attachmentFiles(directory).forEach { it.delete() }
        val gone = FutachaDraftSession()
        assertTrue(assertNotNull(loadFutachaDraft(store, fs, owner, gone)).attachmentLost)
        assertEquals(FutachaDraftWrite.Deleted, persistFutachaDraft(store, fs, owner, FutachaDraftFields(), gone))
    }

    @Test
    fun aDraftOfToshiakiKeepsItsDeleteKeyAndAFailedReadDeletesNothing() = withStore { store, fs, _ ->
        openTab(store)
        store.saveDraft(ClassicReplyDraft(tabKey, comment = "としあき側", deleteKey = "own", updatedAtEpochMillis = 1L))
        val owner = FutachaDraftOwner.Reply(tabKey)
        val session = FutachaDraftSession().apply { storedDraftRead = true }
        assertEquals("としあき側", loadFutachaDraft(store, fs, owner, session)?.fields?.comment)
        persistFutachaDraft(store, fs, owner, FutachaDraftFields(comment = "ふたちゃ側"), session)
        assertEquals("own", store.loadDraft(tabKey)?.deleteKey)

        val unreadable = FutachaDraftSession()
        assertEquals(FutachaDraftWrite.Skipped, persistFutachaDraft(store, fs, owner, FutachaDraftFields(), unreadable))
        assertEquals("ふたちゃ側", store.loadDraft(tabKey)?.comment)
    }

    @Test
    fun aNewThreadDraftIsKeptPerBoard() = withStore { store, fs, _ ->
        store.upsertBoard(ClassicBoard(boardKey, "may/b", boardUrl, boardUrl, 0))
        val owner = FutachaDraftOwner.Build(boardKey)
        val session = FutachaDraftSession().apply { storedDraftRead = true }
        persistFutachaDraft(store, fs, owner, FutachaDraftFields(subject = "スレ題", comment = "スレ本文"), session)
        assertEquals("スレ題", store.loadBuildDraft(boardKey)?.subject)
        val restored = assertNotNull(loadFutachaDraft(store, fs, owner, FutachaDraftSession().apply { storedDraftRead = true }))
        assertEquals("スレ本文", restored.fields.comment)
        persistFutachaDraft(store, fs, owner, FutachaDraftFields(name = "としあき"), session)
        assertNull(store.loadBuildDraft(boardKey))
    }

    @Test
    fun theSwitchIsOffByDefaultAndOnlyInFutachasControlPage() {
        assertFalse(futachaDraftPersistEnabled(emptyMap()))
        assertTrue(futachaDraftPersistEnabled(mapOf(FUTACHA_DRAFT_PERSIST_STORAGE_KEY to "ON")))
        assertEquals("compat.control.controlFutachaDraftPersist", FUTACHA_DRAFT_PERSIST_STORAGE_KEY)
        fun keys(modern: Boolean, appState: Boolean) = toshiakiSettingsGroups("control", modern, appState)
            .single { it.first == "ふたちゃ拡張" }.second.map { it.preferenceKey }
        val futacha = keys(modern = true, appState = false)
        assertEquals(listOf("controlCloseToastDuration", "controlPostDestinationConfirm", "controlThreadEdgeSwipeBack", "controlViewerDoubleTapZoom", FUTACHA_DRAFT_PERSIST_PREFERENCE_KEY, "controlFutachaFlatMediaSave", "controlFutachaSwipeToCatalog"), futacha)
        assertFalse(FUTACHA_DRAFT_PERSIST_PREFERENCE_KEY in keys(modern = false, appState = true))
        assertFalse(FUTACHA_DRAFT_PERSIST_PREFERENCE_KEY in keys(modern = false, appState = false))
        val entry = toshiakiSettingsGroups("control", true, false).flatMap { it.second }.single { it.preferenceKey == FUTACHA_DRAFT_PERSIST_PREFERENCE_KEY }
        assertEquals("OFF", entry.summary)
        assertTrue(toshiakiIsBooleanPreference("control", entry))
        assertTrue(toshiakiBooleanPreferenceSummary(FUTACHA_DRAFT_PERSIST_PREFERENCE_KEY).contains("としあき(仮)"))
    }

    /** 監査L31：読み込み待ちの間に打った本文と、保存されていた下書きの両方を残す。 */
    @Test
    fun typedTextIsAddedAfterTheStoredDraft() {
        val stored = FutachaDraftFields("としあき", "", "題", "保存の本文", null)
        val typed = FutachaDraftFields("", "sage", "", "打った本文", null)
        val merged = mergeFutachaDraftFields(stored, FutachaFormAtRead.TypedWhileReading(typed))
        assertEquals("保存の本文\n打った本文", merged.comment)
        assertEquals("題", merged.subject)
        assertEquals("としあき", merged.name)
        assertEquals("sage", merged.email)
    }

    /** 再監査L31：プロセスの終了から戻った画面は、保存された本文に続けて打った本文を持つ。二重にしない。 */
    @Test
    fun aRestoredFormThatAlreadyHoldsTheStoredTextIsNotDoubled() {
        val stored = FutachaDraftFields("", "", "", "abc", null)
        val typed = FutachaDraftFields("", "", "", "abcd", null)
        for (form in listOf(FutachaFormAtRead.Restored(typed), FutachaFormAtRead.TypedWhileReading(typed))) {
            assertEquals("abcd", mergeFutachaDraftFields(stored, form).comment)
        }
        assertEquals("abc", mergeFutachaDraftFields(stored, FutachaFormAtRead.Restored(stored)).comment)
        assertEquals("abc", mergeFutachaDraftFields(stored, FutachaFormAtRead.TypedWhileReading(stored)).comment)
    }

    /**
     * A form back from the saved state holds the stored draft and every edit since, so it is taken as it is: an edit in the
     * middle of the text (which starts neither with the stored text nor the other way round) was joined after the stored
     * text and the text doubled; an emptied subject came back. Each kind of edit is tried.
     */
    @Test
    fun aRestoredFormIsTakenAsItIsWhateverTheEdit() {
        val stored = FutachaDraftFields("としあき", "sage", "題名", "一行目\n二行目", null)
        val edits = listOf(
            stored.copy(comment = "一行目\n変えた二行目"),
            stored.copy(comment = "二行目"),
            stored.copy(comment = ""),
            stored.copy(subject = ""),
            stored.copy(subject = "別の題"),
            stored.copy(name = "", email = ""),
            stored.copy(comment = "一行目\n二行目\n三行目"),
        )
        for (edited in edits) {
            assertEquals(edited, mergeFutachaDraftFields(stored, FutachaFormAtRead.Restored(edited)), edited.toString())
        }
    }

    /**
     * A screen whose read of the stored draft failed writes nothing over it, an edit neither (the body and the delete key
     * stay); once the read goes through, what was typed is joined after the stored body and written with its delete key.
     */
    @Test
    fun aScreenWhoseReadFailedWritesNothingOverTheStoredDraftUntilItIsRead() = withStore { store, fs, _ ->
        openTab(store)
        store.saveDraft(ClassicReplyDraft(tabKey = tabKey, name = "", email = "", subject = "", comment = "としあきの本文",
            attachmentUri = null, attachmentIsHandwriting = false, deleteKey = "key123", updatedAtEpochMillis = 1L))
        val owner = FutachaDraftOwner.Reply(tabKey)
        val session = FutachaDraftSession()
        assertEquals(FutachaDraftWrite.Skipped, persistFutachaDraft(store, fs, owner, FutachaDraftFields(comment = "ふたちゃの本文"), session))
        assertEquals("としあきの本文", store.loadDraft(tabKey)?.comment)
        assertEquals("key123", store.loadDraft(tabKey)?.deleteKey)

        val stored = assertNotNull(loadFutachaDraft(store, fs, owner, session))
        val merged = mergeFutachaDraftFields(stored.fields, FutachaFormAtRead.TypedWhileReading(FutachaDraftFields(comment = "ふたちゃの本文")))
        persistFutachaDraft(store, fs, owner, merged, session)
        assertEquals("としあきの本文\nふたちゃの本文", store.loadDraft(tabKey)?.comment)
        assertEquals("key123", store.loadDraft(tabKey)?.deleteKey)
    }

    /** A picture the person removed before the app ended stays removed; one the saved state could not carry comes back. */
    @Test
    fun aRemovedPictureStaysRemovedAfterTheAppEnds() {
        val picture = ImageData(byteArrayOf(1, 2, 3), "a.png")
        val stored = FutachaDraftFields(comment = "本文", image = picture)
        val form = FutachaDraftFields(comment = "本文")
        assertEquals(null, mergeFutachaDraftFields(stored, FutachaFormAtRead.Restored(form, heldPicture = false)).image)
        assertEquals(picture, mergeFutachaDraftFields(stored, FutachaFormAtRead.Restored(form, heldPicture = true)).image)
    }

    @Test
    fun aFailedReadIsTriedAgainEverMoreSlowly() {
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L), (1..7).map(::futachaDraftReadRetryMillis))
    }

    /**
     * SanitizedAttachment step 5 (design 4-2): a restored picture waits as the form's pending input (the form removes its
     * place and moves it to the attachment). (d) A picture the form already processed (picked while the draft was still
     * read) stays as it is: the merge hands it back, and it does not go back to the pending input.
     */
    @Test
    fun aRestoredPictureWaitsAsTheInputAndOneTheFormProcessedStays() {
        var state = ThreadReplyDialogState()
        val form = futachaReplyDraftFormBinding(ThreadReplyDialogStateBinding({ state }, { state = it }), sending = { null }, sendRecord = FutachaSendRecord())
        val stored = ImageData(byteArrayOf(1), "stored.jpg")
        form.restore(FutachaDraftFields(comment = "本文", image = stored))
        assertNull(state.draft.imageData)
        assertTrue(state.draft.pendingInput === stored)
        assertTrue(form.read().image === stored, "kept in the draft until the form took it")

        val picked = com.valoser.futacha.shared.util.SanitizedAttachment.forTest(ImageData(byteArrayOf(2), "picked.jpg"))
        state = ThreadReplyDialogState(draft = ThreadReplyDraft(comment = "打った", imageData = picked))
        form.restore(mergeFutachaDraftFields(FutachaDraftFields(comment = "本文", image = stored), FutachaFormAtRead.TypedWhileReading(form.read())))
        assertTrue(state.draft.imageData === picked, "the processed picture stays")
        assertNull(state.draft.pendingInput)
        assertEquals("本文\n打った", state.draft.comment)

        // The new-thread form of the catalog: the same.
        var image: com.valoser.futacha.shared.util.SanitizedAttachment? = null
        var pending: ImageData? = null
        var draft = CreateThreadDraft()
        val build = futachaCreateThreadDraftFormBinding({ draft }, { image }, { pending }, { draft = it }, { image = it }, { pending = it }, { true }, sending = { null }, sendRecord = FutachaSendRecord())
        build.restore(FutachaDraftFields(comment = "本文", image = stored))
        assertNull(image)
        assertTrue(pending === stored)
        image = picked
        pending = null
        build.restore(mergeFutachaDraftFields(FutachaDraftFields(comment = "本文", image = stored), FutachaFormAtRead.TypedWhileReading(build.read())))
        assertTrue(image === picked)
        assertNull(pending)
    }

    /** Audit 2026-12-08 G10: after a failed write the close saw the same fields and did not try again. */
    @Test fun aFailedWriteIsForgottenSoTheCloseWritesTheSameTextAgain() = runBlocking {
        val session = FutachaDraftSession().apply { storedDraftRead = true }
        val fields = FutachaDraftFields(comment = "まだ書いてる")
        session.lastEnqueued = fields
        var told: Throwable? = null
        writeEnqueuedFutachaDraft(session, fields, write = { throw IllegalStateException("disk full") }) { told = it }
        assertEquals("disk full", told?.message)
        assertNull(session.lastEnqueued, "the same fields are written again")

        // A newer text handed over meanwhile is kept as it is.
        val newer = FutachaDraftFields(comment = "もっと書いた")
        session.lastEnqueued = newer
        writeEnqueuedFutachaDraft(session, fields, write = { throw IllegalStateException("disk full") }) {}
        assertEquals(newer, session.lastEnqueued)

        session.lastEnqueued = fields
        writeEnqueuedFutachaDraft(session, fields, write = { FutachaDraftWrite.Saved }) { never("no failure") }
        assertEquals(fields, session.lastEnqueued)
    }
}
