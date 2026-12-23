@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.site.isSiteThreadId
import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.ai.AiBoardSelector
import com.valoser.futacha.shared.ai.boardSelector
import com.valoser.futacha.shared.ai.namedBoard
import com.valoser.futacha.shared.ai.orShown
import com.valoser.futacha.shared.ai.confirmTargetKind
import com.valoser.futacha.shared.ai.catalogModeParameter
import com.valoser.futacha.shared.ai.draftCommentParameter
import com.valoser.futacha.shared.ai.draftEmailParameter
import com.valoser.futacha.shared.ai.draftNameParameter
import com.valoser.futacha.shared.ai.draftPasswordParameter
import com.valoser.futacha.shared.ai.draftSubjectParameter
import com.valoser.futacha.shared.ai.threadIdParameter
import com.valoser.futacha.shared.ai.threadUrlParameter
import com.valoser.futacha.shared.site.CanonicalThreadUrl
import com.valoser.futacha.shared.classic.ClassicBoard
import com.valoser.futacha.shared.classic.ClassicCatalogSort
import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicHost
import com.valoser.futacha.shared.classic.ClassicReplyDraft
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicWorkspaceState
import com.valoser.futacha.shared.site.storeCanonicalBoardUrlOf
import com.valoser.futacha.shared.ui.AiNamedThread
import com.valoser.futacha.shared.ui.namedThread
import com.valoser.futacha.shared.site.canonicalizeSiteThreadUrlAsLegacy
import com.valoser.futacha.shared.site.siteThreadUrlOnBoard
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.compatTabKey
import com.valoser.futacha.shared.classic.ClassicStore
import kotlin.time.Clock

// Resolves the board, thread and catalog order named by a platform AI command
// against the compatibility workspace. Without a board selector the board on
// screen is used (toshiakiShownBoard).

/** The board the command is for: the one it names, else the one on screen; null for a name no board has. */
internal fun resolvePlatformAiBoard(
    command: FutachaAiCommand,
    state: ClassicWorkspaceState,
    boards: List<ClassicBoard>
): ClassicBoard? =
    // Read by the action's role: a search word, an author or a thread link of another command never names a board.
    command.namedBoard { selector -> matchPlatformAiBoard(selector, boards) }.orShown { toshiakiShownBoard(state, boards) }

private fun matchPlatformAiBoard(selector: AiBoardSelector, boards: List<ClassicBoard>): ClassicBoard? {
    val requested = selector.value
    val normalized = requested.trim().lowercase()
    val canonical = storeCanonicalBoardUrlOf(requested)
    return boards.firstOrNull { board ->
        board.key.equals(requested, ignoreCase = true) ||
            board.name.equals(requested, ignoreCase = true) ||
            board.originalUrl.equals(requested, ignoreCase = true) ||
            (canonical != null && board.canonicalUrl.equals(canonical, ignoreCase = true))
    } ?: if (selector !is AiBoardSelector.Loose) null else boards.firstOrNull { board ->
        board.name.lowercase().contains(normalized) || board.key.lowercase().contains(normalized)
    }
}

internal fun resolvePlatformAiThread(
    command: FutachaAiCommand,
    state: ClassicWorkspaceState,
    boards: List<ClassicBoard>
): Pair<CanonicalThreadUrl, ClassicBoard>? {
    if (command.namedThread() is AiNamedThread.Refused) return null
    val targetUrl = command.threadUrlParameter()
        ?: run {
            val board = resolvePlatformAiBoard(command, state, boards) ?: return@run null
            // A Futaba number, or on an あいもげ board its thread's UUID.
            val threadId = command.threadIdParameter()?.trim()?.takeIf { isSiteThreadId(board.canonicalUrl, it) } ?: return@run null
            siteThreadUrlOnBoard(board.canonicalUrl, threadId)
        }
        ?: return null
    val parsed = canonicalizeSiteThreadUrlAsLegacy(targetUrl) ?: return null
    val board = boards.firstOrNull { it.canonicalUrl.equals(parsed.canonicalBoardUrl, ignoreCase = true) }
        ?: ClassicBoard(
            key = compatBoardKey(parsed.canonicalBoardUrl),
            name = parsed.boardPath.substringAfterLast('/'),
            canonicalUrl = parsed.canonicalBoardUrl,
            originalUrl = parsed.canonicalBoardUrl,
            sortOrder = boards.size
        )
    return parsed to board
}

/** Where a thread-scoped platform AI command must be delivered. */
internal sealed interface ToshiakiPlatformAiThreadRoute {
    /** The active tab: deliver in place (showing the workspace first if another host is in front). */
    data class Active(val tab: ClassicTab) : ToshiakiPlatformAiThreadRoute
    /** A different thread that has to be opened (and recorded) first. */
    data class Open(val thread: CanonicalThreadUrl, val board: ClassicBoard) : ToshiakiPlatformAiThreadRoute
}

/**
 * Siri / Shortcuts / watch commands such as "一番上へ" usually carry no thread,
 * meaning the thread being shown. A named thread equal to the active tab must
 * not reopen it either: that would prepend the tab and rewrite its history time
 * on every watch tap. A named but unresolvable thread stays a failure instead
 * of silently acting on the active tab.
 */
internal fun resolvePlatformAiThreadRoute(
    command: FutachaAiCommand,
    state: ClassicWorkspaceState,
    boards: List<ClassicBoard>
): ToshiakiPlatformAiThreadRoute? {
    val active = state.activeTabKey?.let { key -> state.tabs.firstOrNull { it.key == key } }
    if (!platformAiCommandNamesThread(command)) {
        return active?.let { ToshiakiPlatformAiThreadRoute.Active(it) }
    }
    val (thread, board) = resolvePlatformAiThread(command, state, boards) ?: return null
    return if (active != null && compatTabKey(thread.canonicalUrl) == active.key) {
        ToshiakiPlatformAiThreadRoute.Active(active)
    } else {
        ToshiakiPlatformAiThreadRoute.Open(thread, board)
    }
}

/**
 * A thread on a board not in the list, waiting for the "未登録の板" answer.
 * [aiCommand] is a thread command (already in its forwarded form) to hand to
 * the thread screen once the thread is open, so a confirmed command finishes
 * instead of only opening the thread (C4-5).
 */
internal data class ToshiakiUnregisteredThreadRequest(
    val raw: String,
    val thread: CanonicalThreadUrl,
    val aiCommand: FutachaAiCommand? = null
)

/**
 * C4-6: the reply draft a "draft_reply" command leaves for the reply form,
 * like the modern mode: given values replace the stored ones, the rest (and
 * any attachment) stay. Null when the command carries no draft value.
 */
internal fun toshiakiPlatformAiReplyDraft(
    command: FutachaAiCommand,
    tabKey: String,
    stored: ClassicReplyDraft?,
    nowEpochMillis: Long
): ClassicReplyDraft? {
    val name = command.draftNameParameter()
    val email = command.draftEmailParameter()
    val subject = command.draftSubjectParameter()
    val comment = command.draftCommentParameter()
    val deleteKey = command.draftPasswordParameter()
    if (listOf(name, email, subject, comment, deleteKey).all { it == null }) return null
    val base = stored ?: ClassicReplyDraft(tabKey = tabKey, updatedAtEpochMillis = nowEpochMillis)
    return base.copy(
        name = name ?: base.name,
        email = email ?: base.email,
        subject = subject ?: base.subject,
        comment = comment ?: base.comment,
        deleteKey = deleteKey ?: base.deleteKey,
        updatedAtEpochMillis = nowEpochMillis
    )
}

/**
 * Stores [toshiakiPlatformAiReplyDraft] for [tabKey] before the reply form opens (the form reads the draft when it
 * starts). A failure to read or write the draft is the answer: the caller tells it and keeps the form shut, as the quote
 * does. Before, the failure was only logged and the form opened with the old body and picture, as if they were the
 * request's.
 */
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun persistCompatPlatformAiReplyDraft(
    store: ClassicStore,
    tabKey: String,
    command: FutachaAiCommand
): Result<Unit> = com.valoser.futacha.shared.util.resultCatching {
    // Read and written in one change: what the form wrote meanwhile is the base, never an older copy.
    val now = Clock.System.now().toEpochMilliseconds()
    val _ = store.editDraft(tabKey) { stored -> toshiakiPlatformAiReplyDraft(command, tabKey, stored, now) }
    Result.success(Unit)
}

/** What the thread screen says when the reply form cannot be opened with the request's draft. */
internal const val TOSHIAKI_AI_REPLY_DRAFT_FAILURE = "返信の下書きを保存できなかったので、返信画面を開きませんでした"

internal fun platformAiCommandNamesThread(command: FutachaAiCommand): Boolean =
    command.threadUrlParameter() != null || command.threadIdParameter() != null

internal fun resolvePlatformAiCatalogSort(command: FutachaAiCommand): ClassicCatalogSort? {
    val raw = command.catalogModeParameter()?.trim()?.lowercase() ?: return null
    return ClassicCatalogSort.entries.firstOrNull { sort ->
        sort.name.lowercase() == raw || sort.displayLabel.lowercase() == raw
    } ?: when (raw) {
        "catalog", "cat" -> ClassicCatalogSort.CATALOG
        "new", "newest", "newest_first" -> ClassicCatalogSort.NEW
        "old", "oldest", "oldest_first" -> ClassicCatalogSort.OLD
        "many", "most", "most_replies" -> ClassicCatalogSort.MANY
        "few", "least", "fewest_replies" -> ClassicCatalogSort.FEW
        "lively", "momentum", "speed" -> ClassicCatalogSort.LIVELY
        else -> null
    }
}

/**
 * Remembers the last platform AI command a thread screen started. The delivery
 * effect can restart before the command is consumed; a restarted run must
 * consume it instead of executing it again. Plain (non-snapshot) state: only
 * the effect reads it.
 */
internal class ToshiakiPlatformAiDeliveryGuard {
    private var handled: FutachaAiCommand? = null

    fun claim(command: FutachaAiCommand): Boolean {
        if (handled === command) return false
        handled = command
        return true
    }
}

// ---- deletes (AiDeleteTarget): decided before the confirmation, and only that target after OK ----

private fun ClassicBoard.toAiDeleteBoard() = com.valoser.futacha.shared.ui.AiDeleteBoard(setOf(key), name, canonicalUrl)

/**
 * The board on screen: the one a catalog or a new thread's form shows, else the active tab's. A thread tab stays active
 * behind a catalog, and the tab came first: a command on "this board" with another board's catalog on screen went to
 * the tab's board (opened its catalog, or refreshed and searched it).
 */
internal fun toshiakiShownBoard(state: ClassicWorkspaceState, boards: List<ClassicBoard>): ClassicBoard? {
    val hostBoard = when (val host = state.host) {
        is ClassicHost.Catalog -> host.boardKey
        is ClassicHost.PostBuild -> host.boardKey
        else -> null
    }
    hostBoard?.let { key -> return boards.firstOrNull { it.key == key } }
    val active = state.activeTabKey?.let { key -> state.tabs.firstOrNull { it.key == key } }
    return active?.let { tab -> boards.firstOrNull { it.key == tab.boardKey } }
}

/** The history row a delete names. A command that names no thread is refused, as this mode always did. */
internal fun toshiakiHistoryToDelete(
    command: FutachaAiCommand,
    histories: List<ClassicHistoryEntry>,
    boards: List<ClassicBoard>
): com.valoser.futacha.shared.ui.AiDeletePick<ClassicHistoryEntry> = com.valoser.futacha.shared.ui.pickAiDeleteTarget(
    command = command,
    rows = histories,
    rowOf = { entry ->
        com.valoser.futacha.shared.ui.AiDeleteRow(
            boardIds = setOf(entry.boardKey),
            // The thread's own address; the board key is made from the address too.
            boardUrl = com.valoser.futacha.shared.site.threadBoardUrlOf(entry.canonicalUrl) ?: boards.firstOrNull { it.key == entry.boardKey }?.canonicalUrl,
            boardName = entry.boardName,
            threadNo = entry.threadNo,
            title = entry.title
        )
    },
    boards = boards.map { it.toAiDeleteBoard() },
    shown = null,
    missing = "削除する履歴を特定できませんでした",
    ambiguous = "同じ条件の履歴が複数あります。板やスレのURLも指定してください"
)

/** The saved thread a delete names (the active tab's thread when it names none). */
internal fun toshiakiSavedToDelete(
    command: FutachaAiCommand,
    saved: com.valoser.futacha.shared.ui.AddressedSaves,
    state: ClassicWorkspaceState,
    boards: List<ClassicBoard>
): com.valoser.futacha.shared.ui.AiDeletePick<com.valoser.futacha.shared.model.SavedThread> =
    com.valoser.futacha.shared.ui.pickAiDeleteTarget(
        command = command,
        rows = saved.saves,
        rowOf = saved::rowOf,
        boards = boards.map { it.toAiDeleteBoard() },
        shown = toshiakiAiShownThread(state),
        missing = "削除する保存済みスレを特定できませんでした",
        ambiguous = "同じ条件の保存済みスレが複数あります。板やスレのURLも指定してください"
    )

/** The active tab's thread. */
internal fun toshiakiAiShownThread(state: ClassicWorkspaceState): com.valoser.futacha.shared.ui.AiShownThread? =
    state.activeTabKey?.let { key -> state.tabs.firstOrNull { it.key == key } }?.let {
        com.valoser.futacha.shared.ui.AiShownThread(setOf(it.boardKey), com.valoser.futacha.shared.site.threadBoardUrlOf(it.canonicalUrl).orEmpty(), it.threadNo)
    }

/** The board a board delete names exactly, or the board on screen when it names none. */
internal fun toshiakiBoardToDelete(
    command: FutachaAiCommand,
    state: ClassicWorkspaceState,
    boards: List<ClassicBoard>
): com.valoser.futacha.shared.ui.AiDeletePick<ClassicBoard> {
    val picked = com.valoser.futacha.shared.ui.pickAiBoardToDelete(
        command.boardSelector()?.value,
        boards.map { it.toAiDeleteBoard() },
        toshiakiShownBoard(state, boards)?.toAiDeleteBoard()
    )
    return when (picked) {
        is com.valoser.futacha.shared.ui.AiDeletePick.Refused -> picked
        is com.valoser.futacha.shared.ui.AiDeletePick.Found -> boards.firstOrNull { it.key in picked.row.ids }
            ?.let { com.valoser.futacha.shared.ui.AiDeletePick.Found(it, picked.found) }
            ?: com.valoser.futacha.shared.ui.AiDeletePick.Refused("削除する板を特定できませんでした")
    }
}

/**
 * What a confirmed command (not a delete) acts on, resolved as its run resolves it: the question carries it and the run
 * after OK goes on only on the same one ([com.valoser.futacha.shared.ai.AiConfirmTargetKind]).
 */
internal fun toshiakiPlatformAiConfirmTarget(
    command: FutachaAiCommand,
    state: ClassicWorkspaceState,
    boards: List<ClassicBoard>
): String = when (command.action.confirmTargetKind()) {
    com.valoser.futacha.shared.ai.AiConfirmTargetKind.Thread -> "thread:" + when (val route = resolvePlatformAiThreadRoute(command, state, boards)) {
        is ToshiakiPlatformAiThreadRoute.Active -> route.tab.key
        is ToshiakiPlatformAiThreadRoute.Open -> route.thread.canonicalUrl
        null -> "-"
    }
    com.valoser.futacha.shared.ai.AiConfirmTargetKind.Board -> "board:" + (resolvePlatformAiBoard(command, state, boards)?.key ?: "-")
    com.valoser.futacha.shared.ai.AiConfirmTargetKind.DeleteOne,
    com.valoser.futacha.shared.ai.AiConfirmTargetKind.Everything, null -> "everything"
}
