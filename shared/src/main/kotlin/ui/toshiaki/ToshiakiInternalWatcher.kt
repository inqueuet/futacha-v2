@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.*
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.flow.first
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

internal class ToshiakiInternalWatcher(private val store: ClassicStore) : ToshiakiExternalWatcher {
    private val repository = ClassicWatcherRepository(store)

    @OptIn(ExperimentalTime::class)
    override suspend fun load() = runSuspendCatchingPreservingCancellation {
        ToshiakiExternalWatcherSnapshot(
            installed = true, available = true, message = "アプリ内巡回の結果（7日間・最大500件）",
            entries = repository.load(Clock.System.now().toEpochMilliseconds()).map { result ->
                val entry = result.history
                ToshiakiExternalWatcherEntry(
                    key = entry.canonicalUrl, active = result.active, title = entry.title,
                    replyCount = entry.replyCount, threadUrl = entry.originalUrl,
                    thumbnailUrl = entry.thumbnailUrl, extractedKeyword = result.keyword,
                    boardKey = entry.boardKey, boardName = entry.boardName,
                    updatedAtEpochMillis = entry.contentUpdatedAtEpochMillis,
                    insertedAtEpochMillis = result.insertedAtEpochMillis
                )
            }
        )
    }

    override suspend fun delete(key: String) = runSuspendCatchingPreservingCancellation { repository.delete(key) }
    override suspend fun deleteAll() = runSuspendCatchingPreservingCancellation { repository.deleteAll() }
    override fun openManager(): Result<Unit> = Result.failure(UnsupportedOperationException("アプリ内の巡回管理を開いてください"))
}

/** Preserve optional Android provider access; use the built-in log by default. */
internal class ToshiakiSelectableWatcher(
    private val store: ClassicStore,
    private val external: ToshiakiExternalWatcher
) : ToshiakiExternalWatcher {
    private val local = ToshiakiInternalWatcher(store)
    private suspend fun selected() = if (store.preferences.first()[CLASSIC_WATCH_EXTERNAL_KEY] == "ON") external else local
    override suspend fun load() = selected().load()
    override suspend fun delete(key: String) = selected().delete(key)
    override suspend fun deleteAll() = selected().deleteAll()
    override fun openManager() = external.openManager()
}
