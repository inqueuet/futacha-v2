package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close

import com.valoser.futacha.shared.classic.*
import com.valoser.futacha.shared.model.*
import com.valoser.futacha.shared.testing.NeverCalled
import com.valoser.futacha.shared.util.JvmFileSystem
import com.valoser.futacha.shared.ui.futaber.*
import java.nio.file.Files
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlin.test.*
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import org.junit.Rule

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class ThreadFeedbackReportNgTest {
    @get:Rule val never = NeverCalled()

    private val board = BoardSummary("may", "虹裏", "二次元", "https://may.2chan.net/b/", "")
    private val url = "https://may.2chan.net/b/res/123.htm"
    private fun post(id: String) = Post(id = id, author = null, subject = null, timestamp = "", messageHtml = "本文", imageUrl = null, thumbnailUrl = null)

    @Test fun urlScopePersistsWithoutCreatingTabsAndOnlyHidesTheChosenPostInTheChosenThread() = runBlocking {
        val dir = Files.createTempDirectory("feedback-ng").toFile()
        val fs = JvmFileSystem(dir)
        var store = androidCompatibilityStore(fs)
        try {
            store.initialize()
            registerReportedThreadPostNg(store, board, "123", "456")
            assertTrue(store.tabs.first().isEmpty())
            assertNull(store.workspace.first().activeTabKey)
            val rules = store.ngRules.first()
            assertEquals(listOf(url), rules.map { it.scopeKey })
            val prepared = futaberNgPrepare(emptyList(), emptyList(), rules, compatTabKey(url), compatBoardKey(board.url))
            assertEquals(setOf("456"), futaberNgEvaluate(listOf(post("456"), post("789")), prepared))
            val other = futaberNgPrepare(emptyList(), emptyList(), rules, compatTabKey(url.replace("123", "124")), compatBoardKey(board.url))
            assertTrue(futaberNgEvaluate(listOf(post("456")), other).isEmpty())
            val otherBoard = futaberNgPrepare(emptyList(), emptyList(), rules, compatTabKey(url.replace("may.", "img.")), compatBoardKey("https://img.2chan.net/b/"))
            assertTrue(futaberNgEvaluate(listOf(post("456")), otherBoard).isEmpty())
            store.close()
            store = androidCompatibilityStore(fs)
            store.initialize()
            assertEquals(rules, store.ngRules.first())
            assertTrue(store.tabs.first().isEmpty())
            store.deleteBoard(compatBoardKey(board.url))
            assertTrue(store.ngRules.first().isEmpty())
        } finally { store.close(); dir.deleteRecursively() }
    }

    @Test fun urlScopeRequiresAnExistingBoardAndIsNotAllowedForOtherRuleKinds() {
        val boardKeys = setOf(compatBoardKey(board.url))
        assertTrue(isCompatNgScopeValid(ClassicNgKind.THREAD_POST_NO, url, boardKeys, emptySet()))
        assertFalse(isCompatNgScopeValid(ClassicNgKind.THREAD_POST_NO, url, emptySet(), emptySet()))
        assertFalse(isCompatNgScopeValid(ClassicNgKind.THREAD_WORD, url, boardKeys, emptySet()))
        assertFalse(isCompatNgScopeValid(ClassicNgKind.THREAD_POST_NO, "https://example.com/res/123.htm", boardKeys, emptySet()))
        assertFalse(isCompatNgScopeValid(ClassicNgKind.THREAD_POST_NO, "$url?x=1", boardKeys, emptySet()))
    }

    @Test fun uncheckedDoesNotRegisterAndPartialFailuresAreReportedSeparately() = runBlocking {
        var sent = 0; var registered = 0
        val unchecked = sendReportAndOptionalNg(false, { sent++ }, { registered++ })
        assertEquals(1, sent); assertEquals(0, registered); assertFalse(unchecked.contains("NG"))
        val failedSend = sendReportAndOptionalNg(true, { error("回線エラー") }, { registered++ })
        assertTrue(failedSend.contains("送信できません")); assertTrue(failedSend.contains("NGに登録しました")); assertEquals(1, registered)
        val failedNg = sendReportAndOptionalNg(true, {}, { error("保存エラー") })
        assertTrue(failedNg.contains("送信しました")); assertTrue(failedNg.contains("NGの登録に失敗"))
    }

    /** Owner 2026-12-09: ふたちゃ shows only a full success as a snackbar; any failed part keeps the dialog. */
    @Test fun onlyAFullSuccessCountsAsSucceeded() = runBlocking {
        assertTrue(sendReportAndOptionalNgOutcome(true, {}, {}).succeeded)
        assertTrue(sendReportAndOptionalNgOutcome(false, {}, { never("not asked") }).succeeded)
        assertFalse(sendReportAndOptionalNgOutcome(true, { error("回線エラー") }, {}).succeeded)
        assertFalse(sendReportAndOptionalNgOutcome(true, {}, { error("保存エラー") }).succeeded)
        assertEquals(sendReportAndOptionalNg(true, {}, {}), sendReportAndOptionalNgOutcome(true, {}, {}).text)
    }

    /** From the catalog the whole thread is hidden, so the words say the thread, not the post. */
    @Test fun aDelFromTheCatalogSaysTheThreadIsHidden() = runBlocking {
        assertEquals("削除依頼を送信しました。\nこのスレッドをNGに登録しました。", sendReportAndOptionalNgOutcome(true, {}, {}, ngOf = "このスレッド").text)
        assertTrue("NGスレッドに登録" in futachaReportConfirmationBody("1", alsoNgThread = true))
        assertFalse("NG" in futachaReportConfirmationBody("1"))
    }

    /** An answer that did not come is neither "sent" nor "could not be sent": the person would send it again. */
    @Test fun aReportWhoseResultIsNotKnownIsToldSo() = runBlocking {
        val outcome = sendReportAndOptionalNgOutcome(true, { throw com.valoser.futacha.shared.network.ActionResultUnknownException("時間切れ") }, {})
        assertFalse(outcome.succeeded)
        assertTrue(outcome.text.contains("結果を確認できませんでした"), outcome.text)
        assertFalse(outcome.text.contains("送信できません"), outcome.text)
        assertTrue(outcome.text.contains("NGに登録しました"), outcome.text)
    }

    @Test fun theNgOfAReportedAimogePostIsKept() = runBlocking {
        val dir = Files.createTempDirectory("feedback-ng-aimoge").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(dir))
        val before = com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled
        com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled = true
        try {
            store.initialize()
            val aimoge = BoardSummary("aimoge", "あいもげ", "", "https://nijiurachan.net/b/aimoge/", "")
            val thread = "0193b2c4-1a2b-7c3d-8e4f-5a6b7c8d9e0f"
            registerReportedThreadPostNg(store, aimoge, thread, "456")
            assertEquals(listOf("https://nijiurachan.net/b/aimoge/thread/$thread" to "456"), store.ngRules.first().map { it.scopeKey to it.normalizedValue })
        } finally {
            com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled = before
            store.close(); dir.deleteRecursively()
        }
    }

    @Test fun cancellationDoesNotRegisterNg() = runBlocking {
        var registered = false
        assertFailsWith<CancellationException> {
            sendReportAndOptionalNg(true, { throw CancellationException() }, { registered = true })
        }
        assertFalse(registered)
    }
}
