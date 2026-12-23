@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.TabUpdate
import kotlinx.coroutines.CancellationException

/** Retry against the current row, retaining edits and never recreating a tab closed in the meantime. */
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun persistFutachaGoneTab(store: ClassicStore, tabKey: String): Result<TabUpdate> = try {
    Result.success(store.updateTabIfPresent(tabKey) { it.copy(isDead = true) })
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: Exception) {
    Result.failure(failure)
}

internal fun futachaGoneTabSaveFailureReason(failure: Throwable): String =
    failure.message?.trim()?.takeIf(String::isNotEmpty)?.cutText(300) ?: "端末の記録処理に失敗しました"
