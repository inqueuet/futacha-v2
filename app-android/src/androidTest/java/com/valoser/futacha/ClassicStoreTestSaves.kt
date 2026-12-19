package com.valoser.futacha

import com.valoser.futacha.shared.classic.CatalogSnapshotSave
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.ClassicThreadSnapshot
import com.valoser.futacha.shared.classic.SharedThreadSnapshotSave
import com.valoser.futacha.shared.classic.TabReplyCount
import com.valoser.futacha.shared.classic.TabUpdate
import com.valoser.futacha.shared.classic.ThreadSnapshotSave

/**
 * Tests that set up a stored body: saved as the store did before 2026-12-15, the tab's reply count set to the number of
 * posts stored. True when saved. The tests of the reply count itself use [ClassicStore.saveThreadSnapshot].
 */
suspend fun ClassicStore.saveThreadSnapshotCountingPosts(snapshot: ClassicThreadSnapshot): Boolean =
    when (saveThreadSnapshot(snapshot, TabReplyCount.Counted(snapshot.posts.size))) {
        is ThreadSnapshotSave.Saved -> true
        is ThreadSnapshotSave.Stale -> false
    }

/** Tests written for the Boolean these saves answered before 2026-12-15: true when saved. */
fun CatalogSnapshotSave.isSaved(): Boolean = when (this) {
    CatalogSnapshotSave.Saved -> true
    is CatalogSnapshotSave.Stale -> false
}

/** Tests written for the Boolean these saves answered before 2026-12-15: true when saved. */
fun SharedThreadSnapshotSave.isSaved(): Boolean = when (this) {
    is ThreadSnapshotSave.Saved -> true
    is ThreadSnapshotSave.Stale, SharedThreadSnapshotSave.Unusable -> false
}

/** Tests written for the Boolean this change answered before 2026-12-15: true when the tab was written. */
fun TabUpdate.isWritten(): Boolean = when (this) {
    TabUpdate.Written -> true
    TabUpdate.Unchanged, TabUpdate.Gone -> false
}
