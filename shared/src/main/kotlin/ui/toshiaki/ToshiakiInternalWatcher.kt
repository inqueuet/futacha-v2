@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.*
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

internal class ToshiakiInternalWatcher(private val store: ClassicStore) : ToshiakiExternalWatcher {
    private val repository = ClassicWatcherRepository(store)

    /**
     * The shown results on every change of the store, and again when one passes its 7 days with nothing written
     * ([ClassicWatcherRepository.observeShown]); before, a screen read them once and kept a result past its days, or
     * one deleted from the watch, until something else made it read again.
     */
    @OptIn(ExperimentalTime::class)
    override fun observe(): Flow<Result<ToshiakiExternalWatcherSnapshot>> =
        repository.observeShown { Clock.System.now().toEpochMilliseconds() }
            .map { shown ->
                Result.success(ToshiakiExternalWatcherSnapshot(
                    installed = true, available = true, message = "アプリ内巡回の結果（7日間・最大500件）",
                    entries = shown.map { result ->
                        val entry = result.history
                        ToshiakiExternalWatcherEntry(
                            key = entry.canonicalUrl, active = result.active, title = entry.title,
                            replyCount = entry.replyCount, threadUrl = entry.originalUrl,
                            thumbnailUrl = entry.thumbnailUrl, extractedKeyword = result.keyword,
                            boardKey = entry.boardKey, boardName = entry.boardName,
                            updatedAtEpochMillis = entry.contentUpdatedAtEpochMillis,
                            insertedAtEpochMillis = result.insertedAtEpochMillis,
                            shown = ShownPatrolResult.InApp(result.found)
                        )
                    }
                ))
            }
            .catch { failure -> emit(Result.failure(failure)) }

    @OptIn(ExperimentalTime::class)
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    override suspend fun delete(shown: ShownPatrolResult): Result<PatrolDeleteOutcome> = deleteShown(listOf(shown))

    @OptIn(ExperimentalTime::class)
    @com.valoser.futacha.shared.util.OutcomeOfARequest
    override suspend fun deleteShown(shown: List<ShownPatrolResult>): Result<PatrolDeleteOutcome> =
        runSuspendCatchingPreservingCancellation {
            val found = shown.map { row ->
                require(row is ShownPatrolResult.InApp) { "にじろぐ(仮) の結果は、アプリ内巡回から削除できません" }
                row.found
            }
            if (found.isEmpty()) return@runSuspendCatchingPreservingCancellation PatrolDeleteOutcome.NothingDeleted
            repository.deleteEachFound(found, Clock.System.now().toEpochMilliseconds())
            PatrolDeleteOutcome.Deleted
        }

    override fun openManager(): Result<Unit> = Result.failure(UnsupportedOperationException("アプリ内の巡回管理を開いてください"))
}

/**
 * Preserve optional Android provider access; use the built-in log by default. The list follows the setting
 * ("外部にじろぐの結果を表示"), the latest choice only; a delete goes to the source its row was read from, whatever is chosen
 * since (before, each delete read the setting again, so a row shown from one source could be deleted from the other).
 */
internal class ToshiakiSelectableWatcher(
    private val store: ClassicStore,
    private val external: ToshiakiExternalWatcher
) : ToshiakiExternalWatcher {
    private val local = ToshiakiInternalWatcher(store)

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observe(): Flow<Result<ToshiakiExternalWatcherSnapshot>> = store.preferences
        .map { it[CLASSIC_WATCH_EXTERNAL_KEY] == "ON" }
        .distinctUntilChanged()
        .flatMapLatest { fromNijilog -> if (fromNijilog) external.observe() else local.observe() }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    override suspend fun delete(shown: ShownPatrolResult): Result<PatrolDeleteOutcome> = deleteShown(listOf(shown))

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    override suspend fun deleteShown(shown: List<ShownPatrolResult>): Result<PatrolDeleteOutcome> {
        val inApp = shown.filterIsInstance<ShownPatrolResult.InApp>()
        val inNijilog = shown.filterIsInstance<ShownPatrolResult.InNijilog>()
        val outcomes = buildList {
            if (inApp.isNotEmpty()) add(local.deleteShown(inApp).getOrElse { return Result.failure(it) })
            if (inNijilog.isNotEmpty()) add(external.deleteShown(inNijilog).getOrElse { return Result.failure(it) })
        }
        return Result.success(
            if (PatrolDeleteOutcome.Deleted in outcomes) PatrolDeleteOutcome.Deleted else PatrolDeleteOutcome.NothingDeleted
        )
    }

    override fun openManager() = external.openManager()
}
