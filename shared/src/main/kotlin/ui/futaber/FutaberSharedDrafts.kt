package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.shared.SharedKeys
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.classic.DraftMirrorClaim
import com.valoser.futacha.shared.classic.ModeDraftText
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.WorkQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import com.valoser.futacha.shared.classic.futaber.futaberNgScopeKey
import com.valoser.futacha.shared.classic.futaber.futaberCompatTabKey

/**
 * D-B6: the reply drafts of this mode, by the shared tab they would hang on, so the other modes' write screens can show
 * them. Only replies of official boards (the shared store has no place for the others); a draft with no text is not
 * shared. The attachment locator is this mode's own private file, so it is not passed on. The store decides what is
 * written ([ClassicStore.mirrorModeDrafts]).
 */
internal fun futaberSharedDraftsPlan(drafts: List<FutaberDraft>, boards: List<BoardSummary>): Map<String, ModeDraftText> {
    val result = LinkedHashMap<String, ModeDraftText>()
    drafts.forEach { draft ->
        if (draft.isEmpty || draft.comment.isBlank() && draft.subject.isBlank()) return@forEach
        val tabKey = futaberSharedTabKeyOf(draft.key, boards) ?: return@forEach
        val current = result[tabKey]
        if (current != null && current.updatedAtEpochMillis >= draft.updatedAt) return@forEach
        result[tabKey] = ModeDraftText(subject = draft.subject, comment = draft.comment, updatedAtEpochMillis = draft.updatedAt)
    }
    return result
}

/** The shared tab key of a reply draft's key `r:<board>:<thread>` on an official board, or null. */
internal fun futaberSharedTabKeyOf(draftKey: String, boards: List<BoardSummary>): String? {
    val parts = draftKey.split(":", limit = 3)
    if (parts.size != 3 || parts[0] != "r") return null
    val board = SharedKeys.boardOfFutaberStoredId(parts[1], boards)?.takeIf { futaberNgScopeKey(it) != null } ?: return null
    return futaberCompatTabKey(board, parts[2])
}

/** The mirror of every draft of this mode, decided by the store. */
internal suspend fun futaberMirrorSharedDrafts(store: ClassicStore, drafts: List<FutaberDraft>, boards: List<BoardSummary>) =
    store.mirrorModeDrafts(ExperienceProfile.FUTABER.persistedValue, futaberSharedDraftsPlan(drafts, boards), complete = true)

/**
 * After a post went out: the shared copy of its draft is taken off at once, from the send's own handling, and run to its
 * end by the app's owner of such work (before, a screen effect did it 1.8 seconds later and a mode switch in between left
 * the copy). Only a row this mode wrote goes ([classicDraftMirrorStep]); a failure is logged, and the next mirror of
 * every draft takes it off (the record is in the store).
 */
internal fun futaberWithdrawSharedDraft(
    store: ClassicStore?,
    target: FutaberPostTarget,
    boards: List<BoardSummary>,
    owner: FutaberSharedDraftWithdrawals = FutaberSharedDraftWithdrawals.shared,
) {
    if (store == null || target !is FutaberPostTarget.Reply) return
    val tabKey = boards.firstOrNull { it.id == target.boardId }?.takeIf { futaberNgScopeKey(it) != null }
        ?.let { futaberCompatTabKey(it, target.threadId) } ?: return
    owner.runToTheEnd {
        store.mirrorModeDrafts(ExperienceProfile.FUTABER.persistedValue, mapOf(tabKey to null), complete = false)
    }
}

/**
 * The app's one owner of the take-offs of sent posts' shared draft copies (the shared drafts are app-wide data): each runs
 * to its end on its own queue, one at a time and in order, past its commit from its first step, so no screen going stops
 * it; the asker's thread is free at once. A failure is logged and the next work goes on; a full queue refuses at once,
 * logged the same way (the next mirror of every draft takes the copy off).
 */
internal class FutaberSharedDraftWithdrawals(
    private val queue: WorkQueue = WorkQueue("futaber-shared-draft-withdrawals", maxRequests = MAX_WAITING),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val logFailure: (Throwable) -> Unit = { Logger.e(FUTABER_TAG, "Failed to take off the shared draft of a sent post", it) },
) {
    fun runToTheEnd(work: suspend () -> Unit) {
        scope.launch {
            queue.run(WorkQueue.CallerCancel.FreeAtOnce) { commit { work() } }.onFailure(logFailure)
        }
    }

    companion object {
        const val MAX_WAITING = 64
        val shared: FutaberSharedDraftWithdrawals by lazy { FutaberSharedDraftWithdrawals() }
    }
}

/** Takes over [seen], another mode's draft the writing opened with: this mode's own while it stays as seen. */
internal suspend fun futaberClaimSharedDraft(store: ClassicStore, tabKey: String, seen: ClassicReplyDraft) =
    store.mirrorModeDrafts(ExperienceProfile.FUTABER.persistedValue, emptyMap(), complete = false, claims = listOf(DraftMirrorClaim(tabKey, seen)))

/**
 * D-B6 (J5): the text to start a reply from when another mode left a draft for the thread and this mode has none of its
 * own (and nothing typed yet). Null when there is nothing to take over. A draft this mode itself shared has the same
 * text as its own, so it never gets here.
 */
internal fun futaberSharedDraftToAdopt(
    own: FutaberDraft?,
    shared: ClassicReplyDraft?,
    currentSubject: String,
    currentComment: String
): FutaberPostStart? {
    if (shared == null || own?.isEmpty == false) return null
    if (currentSubject.isNotBlank() || currentComment.isNotBlank()) return null
    if (shared.comment.isBlank() && shared.subject.isBlank()) return null
    return FutaberPostStart(shared.subject, shared.comment)
}
