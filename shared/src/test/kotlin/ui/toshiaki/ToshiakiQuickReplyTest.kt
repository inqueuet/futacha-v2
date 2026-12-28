package com.valoser.futacha.shared.ui.toshiaki

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.valoser.futacha.shared.testing.NeverCalled
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.state.classicstore.persistCompatPostAttachment
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.JvmFileSystem
import com.valoser.futacha.shared.ui.ScreenMoves
import com.valoser.futacha.shared.ui.WithTestLastingWork
import com.valoser.futacha.shared.ui.rememberLastingWork
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 「クイック」: the reply screen opens with the quote, and a writing not sent yet goes only where the person said. */
@RunWith(RobolectricTestRunner::class)
class ToshiakiQuickReplyTest {
    @get:Rule val never = NeverCalled()
    @get:Rule val compose = createComposeRule()

    private val files = JvmFileSystem(Files.createTempDirectory("quick").toFile())
    private val settings = mutableStateMapOf<String, String>()
    private val moves = ScreenMoves()
    private val told = mutableListOf<String>()
    private var opened = 0
    private var draft: ClassicReplyDraft? = null
    private lateinit var quick: (String) -> Unit

    private val store = object : ClassicStore by (java.lang.reflect.Proxy.newProxyInstance(
        javaClass.classLoader, arrayOf(ClassicStore::class.java)
    ) { _, method, _ -> never("the store for a quick quote: ${method.name}") } as ClassicStore) {
        override suspend fun editDraft(tabKey: String, edit: (ClassicReplyDraft?) -> ClassicReplyDraft?): ClassicReplyDraft? =
            edit(draft)?.also { draft = it }
        override suspend fun savePreference(key: String, value: String) { settings[key] = value }
    }

    private fun screen() = compose.setContent { WithTestLastingWork {
        val work = ToshiakiStoreWork(rememberLastingWork(), "test", "") { told += it }
        quick = rememberToshiakiQuickReply("tab", settings.toMap(), store, work, files, moves) { opened++ }
    } }
    private fun press(text: String = ">引用\n") { compose.runOnIdle { quick(text) }; compose.waitForIdle() }
    private fun tap(label: String) { compose.onNodeWithText(label).performClick(); compose.waitForIdle() }

    private val picture = runBlocking { persistCompatPostAttachment(files, "tab", ImageData(byteArrayOf(1, 2, 3), "a.png")).getOrThrow() }
    private val unsent = ClassicReplyDraft("tab", name = "名前", email = "sage", subject = "題", comment = "前の書きかけ", attachmentUri = picture, deleteKey = "key", updatedAtEpochMillis = 1L)
    private fun pictureIsThere() = runBlocking { files.exists(picture) }
    private fun fields() = draft?.let { listOf(it.name, it.email, it.subject, it.comment, it.attachmentUri, it.deleteKey) }

    @Test fun withNothingUnsentTheReplyOpensAtOnce() {
        screen()
        press()
        assertEquals(1, opened); assertEquals(">引用\n", draft?.comment)
        draft = unsent.copy(subject = "", comment = " \n", attachmentUri = null)
        press(">次\n")
        assertEquals(2, opened)
        assertEquals(listOf("名前", "sage", "", ">次\n", null, "key"), fields(), "spaces are no writing; the fields filled in stay")
    }

    @Test fun aWritingNotSentIsAskedAboutAndNothingChangesBefore() {
        screen()
        for (one in listOf(unsent, unsent.copy(subject = "", comment = ""), unsent.copy(comment = "", attachmentUri = null))) {
            draft = one
            press()
            compose.onNodeWithText("書きかけがあります").assertExists()
            assertEquals(0, opened); assertEquals(one, draft)
            tap("やめる")
            compose.onNodeWithText("書きかけがあります").assertDoesNotExist()
            assertEquals(0, opened); assertEquals(one, draft); assertTrue(pictureIsThere())
        }
    }

    @Test fun theQuoteAloneTakesTheWholeWritingAway() {
        draft = unsent
        screen()
        press()
        tap("消して引用だけにする")
        assertEquals(1, opened)
        assertEquals(listOf("名前", "sage", "", ">引用\n", null, "key"), fields())
        assertEquals(false, pictureIsThere(), "no draft names it any more")
        assertTrue(settings.isEmpty(), "nothing is kept unasked")
        draft = unsent.copy(attachmentUri = null)
        press()
        compose.onNodeWithText("次からも同じにする").assertIsOff()
        compose.onNodeWithText("消して引用だけにする").assertExists()
    }

    @Test fun theQuoteAfterTheWritingKeepsAllOfIt() {
        draft = unsent
        screen()
        press()
        tap("続きに引用を足す")
        assertEquals(1, opened)
        assertEquals(listOf("名前", "sage", "題", "前の書きかけ\n>引用\n", picture, "key"), fields())
        assertTrue(pictureIsThere())
    }

    @Test fun whatIsKeptIsNotAskedAgain() {
        screen()
        for (choice in listOf(QuickReplyUnsent.QUOTE_ONLY, QuickReplyUnsent.APPEND)) {
            settings.clear(); draft = unsent.copy(attachmentUri = null); opened = 0
            press()
            tap("次からも同じにする")
            tap(choice.label)
            assertEquals(mapOf(TOSHIAKI_QUICK_REPLY_UNSENT_STORAGE_KEY to choice.stored), settings.toMap())
            press(">次\n")
            compose.onNodeWithText("書きかけがあります").assertDoesNotExist()
            assertEquals(2, opened)
            assertEquals(if (choice == QuickReplyUnsent.QUOTE_ONLY) ">次\n" else "前の書きかけ\n>引用\n\n>次\n", draft?.comment)
        }
    }

    /** The form left before writes (or removes) its draft last: the quote put in before that was lost, or came after words being sent. */
    @Test fun theFormLeftBeforeEndsFirst() {
        val leaving = Job()
        screen()
        draft = unsent
        ToshiakiPostWork.leave("tab", leaving)
        press()
        compose.onNodeWithText("前の書き込みの処理が終わるのを待っています…").assertExists()
        assertEquals(0, opened); assertEquals(unsent, draft)
        draft = null
        leaving.complete()
        compose.waitUntil(5_000) { opened == 1 }
        assertEquals(">引用\n", draft?.comment)
        compose.onNodeWithText("前の書き込みの処理が終わるのを待っています…").assertDoesNotExist()
    }

    @Test fun aWaitGivenUpOrLeftBehindChangesNothing() {
        screen()
        for (leave in listOf<() -> Unit>({ tap("やめる") }, { compose.runOnIdle { moves.moved() } })) {
            val leaving = Job()
            draft = unsent
            settings[TOSHIAKI_QUICK_REPLY_UNSENT_STORAGE_KEY] = "quote"
            ToshiakiPostWork.leave("tab", leaving)
            press()
            leave()
            leaving.complete()
            compose.waitForIdle()
            compose.onNodeWithText("前の書き込みの処理が終わるのを待っています…").assertDoesNotExist()
            assertEquals(0, opened); assertEquals(unsent, draft); assertTrue(pictureIsThere())
        }
    }

    @Test fun theSettingIsInTheModesPageAndEveryChoiceIsReadBack() {
        val entry = assertNotNull(toshiakiSettingsGroups("control", modernPresentation = false, includeAppStateEntries = true)
            .flatMap { it.second }.singleOrNull { it.preferenceKey == TOSHIAKI_QUICK_REPLY_UNSENT_PREFERENCE_KEY })
        assertEquals(QuickReplyUnsent.entries.map { it.label }, toshiakiPreferenceOptions("control", entry))
        for (option in toshiakiPreferenceOptions("control", entry)) {
            val stored = toshiakiPreferenceStoredValue(TOSHIAKI_QUICK_REPLY_UNSENT_PREFERENCE_KEY, option)
            assertEquals(option, QuickReplyUnsent.chosen(mapOf(TOSHIAKI_QUICK_REPLY_UNSENT_STORAGE_KEY to stored)).label)
            assertEquals(option, toshiakiPreferenceDisplayValue(TOSHIAKI_QUICK_REPLY_UNSENT_PREFERENCE_KEY, stored))
        }
        for (unknown in listOf(null, "", "x")) assertEquals(QuickReplyUnsent.ASK, QuickReplyUnsent.of(unknown))
        // Not in the other modes' pages: their quick quote does not read it.
        assertNull(toshiakiSettingsGroups("control", modernPresentation = true, includeAppStateEntries = false)
            .flatMap { it.second }.firstOrNull { it.preferenceKey == TOSHIAKI_QUICK_REPLY_UNSENT_PREFERENCE_KEY })
    }
}
