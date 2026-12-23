package com.valoser.futacha.shared.ui.board

import androidx.compose.material3.SnackbarHostState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import com.valoser.futacha.shared.ui.board.thread.ThreadReplyActionCallbacks
import com.valoser.futacha.shared.ui.board.thread.runUnlessPosting
import com.valoser.futacha.shared.ui.board.thread.ThreadReplyDialogState
import com.valoser.futacha.shared.ui.board.thread.ThreadReplyDraft
import com.valoser.futacha.shared.ui.board.thread.ThreadScreenActionBindings
import com.valoser.futacha.shared.ui.board.thread.ThreadScreenActionDependencies
import com.valoser.futacha.shared.ui.board.thread.ThreadScreenActionStateBindings
import com.valoser.futacha.shared.ui.board.thread.ThreadScreenReplySubmitDependencies
import com.valoser.futacha.shared.ui.board.thread.handleThreadScreenReplySubmit

class PostingNavigationGuardTest {
    @Test
    fun runUnlessPosting_holdsNavigationOnlyWhilePosting() {
        var navigated = 0
        var blocked = 0
        val whilePosting = runUnlessPosting(true, { blocked++ }, false) { navigated++; true }
        assertFalse(whilePosting)
        assertEquals(0, navigated)
        assertEquals(1, blocked)

        val afterPosting = runUnlessPosting(false, { blocked++ }, false) { navigated++; true }
        assertTrue(afterPosting)
        assertEquals(1, navigated)
        assertEquals(1, blocked)
    }

    @Test
    fun replySubmit_reportsSendingUntilTheRequestFinishes() = runBlocking {
        var dialogState = ThreadReplyDialogState(
            isVisible = true,
            draft = ThreadReplyDraft(comment = "本文", password = "key")
        )
        var actionInProgress = false
        var busyNoticeAt = 0L
        val sendingChanges = mutableListOf<Boolean>() // in flight (an attempt) or not
        var attempt: FutachaSendAttempt? = null
        val replyStarted = CompletableDeferred<Unit>()
        val replyResponse = CompletableDeferred<String?>()
        val submit = {
            handleThreadScreenReplySubmit(
                ThreadScreenReplySubmitDependencies(
                    sendRecord = com.valoser.futacha.shared.ui.board.FutachaSendRecord(),
                    replyDialogBinding = ThreadReplyDialogStateBinding(
                        currentState = { dialogState },
                        setState = { dialogState = it }
                    ),
                    effectiveBoardUrl = "https://may.2chan.net/b/",
                    threadId = "123",
                    boardId = "may-b",
                    coroutineScope = this,
                    lastingWork = com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(this),
                    stateStore = null,
                    updateLastUsedDeleteKey = {},
                    actionBindings = ThreadScreenActionBindings(
                        lastingWork = com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(this),
                        stateBindings = ThreadScreenActionStateBindings(
                            currentActionInProgress = { actionInProgress },
                            setActionInProgress = { actionInProgress = it },
                            currentLastBusyNoticeAtMillis = { busyNoticeAt },
                            setLastBusyNoticeAtMillis = { busyNoticeAt = it }
                        ),
                        dependencies = ThreadScreenActionDependencies(
                            currentTimeMillis = { 0L },
                            busyNoticeIntervalMillis = 1_000L,
                            showMessage = {},
                            onDebugLog = {},
                            onInfoLog = {},
                            onErrorLog = { _, _ -> }
                        )
                    ),
                    threadReplyActionCallbacks = ThreadReplyActionCallbacks(
                        replyToThread = {
                            replyStarted.complete(Unit)
                            replyResponse.await()
                        }
                    ),
                    refreshThread = {},
                    snackbarHostState = SnackbarHostState(),
                    onOpenCookieManager = null,
                    showMessage = {},
                    onSendingChanged = { sendingChanges += (it != null); if (it != null) attempt = it }
                )
            )
        }
        submit()
        // Typed after the press, while the form is still open (the notice setting is being read): it is kept as a draft.
        dialogState = dialogState.copy(draft = dialogState.draft.copy(comment = "本文と追記"))
        replyStarted.await()
        yield()
        assertEquals(listOf(true), sendingChanges)
        // The attempt holds what was sent: the form showing it is not kept as a draft, an edited one is.
        assertTrue(attempt!!.isStillShownBy(FutachaDraftFields(comment = "本文")))
        assertFalse(attempt!!.isStillShownBy(FutachaDraftFields(comment = "本文と追記")))
        assertFalse(dialogState.isVisible)
        assertEquals("本文と追記", dialogState.draft.comment)

        // A second send while the first is in flight is refused, and the first keeps its mark (it was cleared).
        dialogState = ThreadReplyDialogState(isVisible = true, draft = ThreadReplyDraft(comment = "二通目", password = "key"))
        submit()
        repeat(5) { yield() }
        assertEquals(listOf(true), sendingChanges, "the send in flight is still marked")
        assertTrue(attempt!!.isStillShownBy(FutachaDraftFields(comment = "本文")))

        replyResponse.complete("456")
        while (sendingChanges.size < 2) yield()
        assertEquals(listOf(true, false), sendingChanges)
    }
}
