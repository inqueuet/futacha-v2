package com.valoser.futacha.shared.classic

/*
 * What a write of the shared compatibility store did, as types the caller handles case by case (no `else`). Before
 * 2026-12-15 each was a Boolean the callers could drop: a body refused as older was taken as saved, and the tab was given
 * a revision no stored body had; a tab gone meanwhile was told as written.
 */

/** What saving a body by a thread's address did ([ClassicStore.saveSharedThreadSnapshot]). A failure throws. */
sealed interface SharedThreadSnapshotSave {
    /** Not written: the address is not a thread's (the shared save keys bodies by the thread's canonical address). */
    data object Unusable : SharedThreadSnapshotSave
}

/** What saving a thread's body did. A failure (the disk, a body over the limits) throws. */
sealed interface ThreadSnapshotSave : SharedThreadSnapshotSave {
    /** Written at [revision]. A tab of the thread points to it. */
    data class Saved(val revision: Long) : ThreadSnapshotSave

    /** Not written: the stored body is as new or newer, at [storedRevision]. A tab of the thread points to that one. */
    data class Stale(val storedRevision: Long) : ThreadSnapshotSave
}

/** What saving a catalog did. A failure throws. */
sealed interface CatalogSnapshotSave {
    data object Saved : CatalogSnapshotSave

    /** Not written: the stored catalog of the board and sort is as new or newer, at [storedRevision]. */
    data class Stale(val storedRevision: Long) : CatalogSnapshotSave
}

/**
 * What saving a catalog computed from the stored one did ([ClassicStore.saveCatalogSnapshotAfter]). A failure throws. The
 * store gives the revision, after the stored one: the device clock only dates the catalog for the screens.
 */
sealed interface CatalogSaveAfterRead {
    data class Saved(val revision: Long) : CatalogSaveAfterRead

    /** Not written: another catalog was saved after the one read ([storedRevision], null when none is stored now). */
    data class Changed(val storedRevision: Long?) : CatalogSaveAfterRead
}

/** What a change of one stored tab did ([ClassicStore.updateTabIfPresent]). A failure throws. */
sealed interface TabUpdate {
    data object Written : TabUpdate

    /** The change asked for nothing different. */
    data object Unchanged : TabUpdate

    /** No such tab: closed meanwhile. A tab is never made again by a change. */
    data object Gone : TabUpdate
}

/**
 * The reply count a body save writes into the thread's tab, decided by the caller each time (no default): the replies
 * counted from the page (without the opening post), or the tab's count kept. Before 2026-12-15 the save wrote the number of
 * stored posts, one more than the replies, and a later write put it right; when that write did not come, one reply too many
 * stayed unread.
 */
sealed interface TabReplyCount {
    data class Counted(val replies: Int) : TabReplyCount

    data object Kept : TabReplyCount
}
