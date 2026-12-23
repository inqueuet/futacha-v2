@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import com.valoser.futacha.shared.classic.SharedThreadSnapshotSave
import com.valoser.futacha.shared.classic.TabReplyCount
import com.valoser.futacha.shared.classic.ThreadSnapshotSave
import com.valoser.futacha.shared.classic.ClassicTab
import com.valoser.futacha.shared.classic.ClassicThreadStatusFlags
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.TabUpdate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CoroutineStart

/*
 * The two places where ふたちゃ writes a whole tab of the shared tab list (compat_tab): the ★ of the tab list, and the
 * tab written after a thread page was accepted.
 */

/**
 * ★ of one tab in ふたちゃ's tab list, flipped on the stored tab inside the store's lock: a whole copy taken before the write
 * ([ClassicStore.updateTab]) brought a tab closed meanwhile back and rolled back the counts a background refresh
 * wrote meanwhile (D-B0, docs/futaber-evolution-data-2026-10-31.md §2.4). A tab that is gone stays gone.
 */
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun toggleFutachaTabFavorite(store: ClassicStore, tabKey: String): TabUpdate =
    store.updateTabIfPresent(tabKey) { it.copy(favorite = !it.favorite) }

/**
 * What an accepted thread page writes into its tab. [confirmedStatus] is the thread's state as the board told it now; null
 * for a device copy or an archive, which keep the stored state.
 */
internal data class FutachaThreadTabWrite(
    val tabKey: String,
    val sourceUrl: String,
    val boardKey: String,
    val boardName: String,
    val threadId: String,
    val title: String,
    /** Replies without the opening post ([com.valoser.futacha.shared.classic.classicReplyCount]). */
    val replyCount: Int,
    val thumbnailUrl: String?,
    val body: FutachaTabBody,
    val confirmedGone: Boolean,
    val confirmedStatus: ClassicThreadStatusFlags?,
    val nowEpochMillis: Long
)

/**
 * The body a thread's tab points to: only one the store keeps, as its save answered. Before 2026-12-15 a save refused as
 * older was taken as written, and the tab got a revision no stored body had.
 */
internal sealed interface FutachaTabBody {
    /** This page's body was saved now, at [revision]. */
    data class Written(val revision: Long) : FutachaTabBody

    /** The store keeps the body at [revision] (this page's text was the same, or the stored one is newer). */
    data class Stored(val revision: Long) : FutachaTabBody

    /** No body is stored for the thread. */
    data object None : FutachaTabBody
}

/**
 * Saves an accepted page's body ([snapshot]) into the shared cache when its text changed ([changed]; [stored] is the body
 * the store had), the thread's open tab given [replies]. Answers the body the tab is to point to: the one the store keeps,
 * as its save answered.
 */
internal suspend fun saveFutachaThreadBody(
    store: ClassicStore,
    sourceUrl: String,
    boardName: String,
    title: String,
    thumbnailUrl: String?,
    snapshot: ClassicThreadSnapshot,
    stored: ClassicThreadSnapshot?,
    changed: Boolean,
    replies: Int,
): FutachaTabBody {
    val kept = stored?.let { FutachaTabBody.Stored(it.revision) } ?: FutachaTabBody.None
    if (!changed) return kept
    return when (val saved = store.saveSharedThreadSnapshot(sourceUrl, sourceUrl, boardName, title, thumbnailUrl, snapshot,
        TabReplyCount.Counted(replies))) {
        is ThreadSnapshotSave.Saved -> FutachaTabBody.Written(saved.revision)
        is ThreadSnapshotSave.Stale -> FutachaTabBody.Stored(saved.storedRevision)
        SharedThreadSnapshotSave.Unusable -> kept
    }
}

/** [tab] with the page of [write]; the counts read are the counts loaded (the page was shown). */
internal fun ClassicTab.withFutachaThreadPage(write: FutachaThreadTabWrite, existing: ClassicTab?): ClassicTab {
    val updated = copy(
        title = write.title,
        replyCount = write.replyCount,
        checkedReplyCount = write.replyCount,
        snapshotRevision = when (val body = write.body) {
            is FutachaTabBody.Written -> body.revision
            is FutachaTabBody.Stored -> body.revision
            FutachaTabBody.None -> existing?.snapshotRevision ?: snapshotRevision
        },
        contentUpdatedAtEpochMillis = when (write.body) {
            is FutachaTabBody.Written -> write.nowEpochMillis
            is FutachaTabBody.Stored, FutachaTabBody.None -> existing?.contentUpdatedAtEpochMillis ?: write.nowEpochMillis
        },
        thumbnailUrl = write.thumbnailUrl
    )
    val status = write.confirmedStatus ?: return updated
    return updated.copy(
        isDead = write.confirmedGone,
        isIsolated = status.isIsolated,
        isDeleted = status.isDeleted,
        isExploded = status.isAdminDeleted
    )
}

/** A tab that is not in the list yet: the thread was opened. */
internal fun newFutachaThreadTab(write: FutachaThreadTabWrite): ClassicTab = ClassicTab(
    write.tabKey, write.sourceUrl, write.sourceUrl, write.boardKey, write.boardName,
    write.threadId, write.title, insertedAtEpochMillis = write.nowEpochMillis, contentUpdatedAtEpochMillis = write.nowEpochMillis
)

/** What [writeFutachaThreadTab] did. */
internal enum class FutachaThreadTabOutcome {
    /** The list had no tab of the thread: one was opened with the page. */
    OPENED,

    /** The page was written into the tab. */
    WRITTEN,

    /** The tab already held the page. */
    UNCHANGED,

    /** The tab was closed while the screen showed it (before the write or during it): nothing was written or opened. */
    CLOSED,
}

/**
 * Writes the accepted page into the thread's tab, opening the tab when the list has none. An existing tab is changed on
 * its stored value inside the store's lock (D-B0): the copy read before the write brought the tab back when it was closed
 * meanwhile, and rolled back a ★ or a scroll position written meanwhile. With [closedMemory], a tab closed while the
 * screen showed it is not opened again (Q9), also when it is closed between the look at the list and the write
 * (2026-12-15: that was told as written).
 */
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun writeFutachaThreadTab(
    store: ClassicStore,
    write: FutachaThreadTabWrite,
    closedMemory: FutachaClosedTabMemory? = null
): FutachaThreadTabOutcome {
    val existing = store.tabs.first().firstOrNull { it.key == write.tabKey }
    closedMemory?.observe(existing != null)
    if (existing == null) {
        // Q9: the tab was closed while this screen showed its thread; the next page does not open it again.
        if (closedMemory?.closedWhileShown == true) return FutachaThreadTabOutcome.CLOSED
        store.openTab(newFutachaThreadTab(write).withFutachaThreadPage(write, existing = null), select = true)
        closedMemory?.observe(true)
        return FutachaThreadTabOutcome.OPENED
    }
    return when (store.updateTabIfPresent(write.tabKey) { current -> current.withFutachaThreadPage(write, current).takeIf { it != current } }) {
        TabUpdate.Written -> FutachaThreadTabOutcome.WRITTEN
        TabUpdate.Unchanged -> FutachaThreadTabOutcome.UNCHANGED
        TabUpdate.Gone -> {
            closedMemory?.observe(false)
            FutachaThreadTabOutcome.CLOSED
        }
    }
}

/**
 * Plan B9, Q9 (audit L3): what one thread screen remembers of its tab. Once the screen saw its tab and the tab went
 * (closed in the tab list, in another mode, or trimmed), the pages that arrive later do not open it again while the
 * screen is there; the tab showing again (opened again anywhere) ends that. Nothing is kept past the screen.
 */
internal class FutachaClosedTabMemory {
    private var seen = false
    var closedWhileShown = false
        private set

    /** Told whether the tab is in the shared tabs now. */
    fun observe(present: Boolean) {
        if (present) {
            seen = true
            closedWhileShown = false
        } else if (seen) {
            closedWhileShown = true
        }
    }
}

private const val FUTACHA_THREAD_TAB_WRITES_MAX = 256

/**
 * The one queue of ふたちゃ's writes of a thread's page to its tab (the page's tab, and the mark of a thread gone), as long
 * as the app. Each runs on lasting work, so leaving the thread never cuts a write half way, and in the order asked, so a
 * page that a newer one replaced (its effect cancelled) never lands after the newer one's write.
 */
internal val futachaThreadTabWrites = com.valoser.futacha.shared.util.WorkQueue("futacha-thread-tabs", FUTACHA_THREAD_TAB_WRITES_MAX)

/**
 * [block] in its turn on [futachaThreadTabWrites], on [lastingWork]: it takes its place in the queue the moment it is
 * asked (so the order is the order asked), and the caller waits for its answer. A caller cancelled meanwhile stops waiting;
 * the write goes on. A failure of [block] is thrown to the caller, never inside the lasting work.
 */
internal suspend fun <T> inFutachaThreadTabTurn(
    lastingWork: com.valoser.futacha.shared.ui.LastingWork,
    @com.valoser.futacha.shared.util.OutlivesTheScreen block: suspend () -> T,
): T = lastingWork.async(start = CoroutineStart.UNDISPATCHED) {
    futachaThreadTabWrites.run(com.valoser.futacha.shared.util.WorkQueue.CallerCancel.KeepsItsAnswer) { block() }
}.await().getOrThrow()
