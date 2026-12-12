package com.valoser.futacha.shared.state.shareddata

import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.util.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.mergeCompatibilityBoards

/**
 * After a backup (or the old app's settings) was restored into the compatibility store, adds the boards it brought to the
 * boards of [appStateStore].
 *
 * ふたちゃ and ふたばー風 keep their boards in the AppStateStore, and the compatibility store only mirrors them: at the
 * next change of the board list the mirror drops every board the AppStateStore does not have. A restored board that lives
 * only in the compatibility store was dropped that way (taking the NG rules and tabs of the board with it). The boards
 * are merged in (the boards already there keep their place and are never removed); the replacing synchronisation of the
 * other direction is not used here. In としあき(仮), where the compatibility store is the owner, [appStateStore] is null
 * and nothing is done.
 *
 * The compatibility store is read before the AppStateStore is touched, so the store's lock is never held across both.
 * A failure is logged and leaves the restore's own result as it was.
 */
internal suspend fun mergeRestoredBoardsIntoAppState(store: ClassicStore, appStateStore: AppStateStore?) {
    val target = appStateStore ?: return
    try {
        val restored = store.boards.first()
        if (restored.isEmpty()) return
        if (!target.updateBoards { current -> mergeCompatibilityBoards(current, restored) }) {
            Logger.e("CompatRestoredBoardsSync", "The restored boards were not saved to the board list")
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        Logger.e("CompatRestoredBoardsSync", "Failed to add the restored boards to the board list", error)
    }
}
