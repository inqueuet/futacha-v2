package com.valoser.futacha.shared.ui.board

import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.network.PostKind
import com.valoser.futacha.shared.network.PostResultUnknownException
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.ui.board.thread.ThreadActionRunResult
import com.valoser.futacha.shared.ui.picker.PostNotSent
import com.valoser.futacha.shared.ui.picker.PostSendKey
import com.valoser.futacha.shared.ui.picker.PostSendRun
import com.valoser.futacha.shared.ui.picker.PostSendsInThisProcess
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A screen made again while its post is on its way: whatever the stage and however the post ends, the new form ends up
 * empty and told once when the post went (typed over since: kept), and with its text and told when it did not. Before,
 * the end went to the screen that was gone: the new form showed the sent text, unsaid, ready to be posted twice.
 */
@RunWith(RobolectricTestRunner::class)
class FutachaFormSendsTest {
    @get:Rule val compose = createComposeRule()

    private val boardUrl = "https://may.2chan.net/b/"
    private val threadUrl = "${boardUrl}res/1001.htm"
    private val tabKey = compatTabKey(threadUrl)
    private val owner = FutachaDraftOwner.Reply(tabKey)
    private val sendKey = PostSendKey.futacha(isReply = true, ownerKey = tabKey)
    private val sent = FutachaDraftFields(name = "名前", subject = "題", comment = "送る本文")
    private val typed = FutachaDraftFields(comment = "別の返信")
    private val sends = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private enum class Remade { WhileSending, AfterTheEnd }
    private enum class End { Taken, Refused, Unknown }

    @After fun end() {
        sends.cancel()
        PostSendsInThisProcess.asInANewProcessForTest()
        FutachaFormSends.asInANewProcessForTest()
    }

    /** One screen: its own form and record, as every made screen has. */
    private inner class Form(start: FutachaDraftFields) {
        var fields by mutableStateOf(start)
        var sending by mutableStateOf<FutachaSendAttempt?>(null)
        val record = FutachaSendRecord()
        val messages = mutableListOf<String>()
        val binding = FutachaDraftFormBinding(sendRecord = record, read = { fields }, isOpen = { true }, restore = { fields = it }, sending = { sending })
    }

    @Test fun aScreenMadeAgainDuringASendTakesItsEnd() {
        val directory = Files.createTempDirectory("futacha-form-sends").toFile()
        val fileSystem = JvmFileSystem(directory)
        val store = androidCompatibilityStore(fileSystem)
        var shown by mutableStateOf<Form?>(null)
        var enabled by mutableStateOf(true)
        fun settle() {
            compose.waitForIdle()
            runBlocking { FutachaDraftWriter.answer { } }
            compose.waitForIdle()
        }
        try {
            runBlocking {
                store.initialize()
                store.upsertBoard(ClassicBoard(compatBoardKey(boardUrl), "may/b", boardUrl, boardUrl, 0))
                store.openTab(ClassicTab(tabKey, threadUrl, threadUrl, compatBoardKey(boardUrl), "may/b", "1001", "スレ",
                    insertedAtEpochMillis = 1L, contentUpdatedAtEpochMillis = 1L))
            }
            compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
                shown?.let { form ->
                    key(form) {
                        FutachaDraftPersistenceEffect(store, fileSystem, owner, enabled = enabled, form = form.binding, onMessage = { form.messages += it })
                    }
                }
            }}
            var tried = 0
            for (kept in listOf(true, false)) for (remade in Remade.entries) for (end in End.entries) for (typedSince in listOf(false, true)) {
                val case = "kept=$kept remade=$remade end=$end typed=$typedSince"
                PostSendsInThisProcess.asInANewProcessForTest()
                FutachaFormSends.asInANewProcessForTest()
                shown = null
                settle()
                runBlocking { store.deleteDraft(tabKey); store.saveSharedData(mapOf(sendKey.storageKey to null)) }
                enabled = kept
                val first = Form(sent)
                shown = first
                settle()
                val answer = CompletableDeferred<ThreadActionRunResult<String?>>()
                val started = CompletableDeferred<Unit>()
                val run = CompletableDeferred<PostSendRun<ThreadActionRunResult<String?>>>()
                val attempt = FutachaSendAttempt(sent)
                sends.launch { run.complete(first.record.whileSending(attempt, { "送れませんでした" }) { started.complete(Unit); answer.await() }) }
                runBlocking { started.await() }
                first.sending = attempt
                settle()
                fun remake() = Form(if (kept) FutachaDraftFields() else sent).also { shown = null; settle(); shown = it; settle() }
                fun finish() {
                    answer.complete(when (end) {
                        End.Taken -> ThreadActionRunResult.Success("1002")
                        End.Refused -> ThreadActionRunResult.Failure(IllegalStateException("no"))
                        End.Unknown -> ThreadActionRunResult.Failure(PostResultUnknownException(PostKind.Reply, "cut off"))
                    })
                    runBlocking { run.await() }
                }
                val second: Form
                if (remade == Remade.WhileSending) {
                    second = remake()
                    compose.waitUntil(5_000) { second.fields == sent }
                    // The send of the form that is gone still goes: the same form sends nothing meanwhile.
                    val again = runBlocking { second.record.whileSending(attempt, { "" }) { ThreadActionRunResult.Success("twice") } }
                    assertEquals(PostSendRun.NotSent(PostNotSent.AlreadySending), again, case)
                    if (typedSince) second.fields = typed
                    settle()
                    finish()
                } else {
                    // The first screen goes just as the post ends, before it cleared itself.
                    shown = null
                    settle()
                    finish()
                    second = remake()
                    if (typedSince) { compose.waitUntil(5_000) { second.messages.isNotEmpty() }; second.fields = typed }
                }
                settle()
                compose.waitUntil(5_000) { second.messages.isNotEmpty() }
                val expected = when {
                    typedSince -> typed.comment
                    end == End.Taken -> ""
                    else -> sent.comment
                }
                assertEquals(expected, second.fields.comment, case)
                assertEquals(listOf(if (end == End.Taken) FUTACHA_SENT_FROM_EARLIER_SCREEN_NOTICE else "送れませんでした"), second.messages, case)
                assertNull(FutachaFormSends.ended(sendKey), case)
                shown = null
                settle()
                assertEquals(if (kept) expected.ifEmpty { null } else null, runBlocking { store.loadDraft(tabKey)?.comment }, case)
                val record = runBlocking { store.loadSharedData()[sendKey.storageKey] }
                assertEquals(if (kept && end == End.Unknown) "unknown" else null, record, case)
                tried++
            }
            assertEquals(24, tried)
        } finally {
            shown = null
            compose.waitForIdle()
            store.close()
            directory.deleteRecursively()
        }
    }

    /** The screen the send began in clears and tells by itself: it is told nothing twice, and a later screen nothing at all. */
    @Test fun aScreenThatStayedTakesItsOwnEndInSilence() {
        val first = Form(sent)
        var shown by mutableStateOf<Form?>(first)
        val attempt = FutachaSendAttempt(sent)
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { shown?.let { form -> key(form) {
            androidx.compose.runtime.DisposableEffect(form) { form.record.keptBy(null, sendKey); onDispose { form.record.keptBy(null, null) } }
            FutachaSendEndTaken(sendKey, form.binding, ready = { true }) { form.messages += it }
        } } } }
        compose.waitForIdle()
        val _ = runBlocking { first.record.whileSending(attempt, { "no" }) { ThreadActionRunResult.Success("1002") } }
        compose.waitForIdle()
        assertTrue(FutachaFormSends.ended(sendKey) != null, "still shows what went: a screen made now would take it")
        first.fields = FutachaDraftFields(name = "名前")
        compose.waitForIdle()
        assertNull(FutachaFormSends.ended(sendKey))
        val later = Form(FutachaDraftFields(comment = "次の返信"))
        shown = later
        compose.waitForIdle()
        assertEquals(emptyList(), first.messages + later.messages)
        assertEquals("次の返信", later.fields.comment)
    }

    /** Ends nobody takes are bounded, and a new send of the form makes the old end nothing. */
    @Test fun theEndsNobodyTookAreBounded() {
        val record = FutachaSendRecord()
        val keys = List(FutachaFormSends.MAX_ENDS + 5) { PostSendKey("form-$it") }
        for (key in keys) {
            record.keptBy(null, key)
            val _ = runBlocking { record.whileSending(FutachaSendAttempt(sent), { "no" }) { ThreadActionRunResult.Success("1") } }
        }
        assertEquals(keys.takeLast(FutachaFormSends.MAX_ENDS), keys.filter { FutachaFormSends.ended(it) != null })
        val last = keys.last()
        assertTrue(FutachaFormSends.begin(last, record, FutachaSendAttempt(typed)) != null)
        assertNull(FutachaFormSends.ended(last))
        assertNull(FutachaFormSends.begin(last, record, FutachaSendAttempt(typed)))
    }
}
