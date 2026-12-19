package com.valoser.futacha

import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.ClassicWatchResult
import com.valoser.futacha.shared.classic.ClassicWatcherRepository
import com.valoser.futacha.shared.classic.FoundPatrolResult
import com.valoser.futacha.shared.classic.watchWordMatches
import com.valoser.futacha.shared.service.TitlesOutsideTheApp
import com.valoser.futacha.shared.watch.WatchListRemovals
import com.valoser.futacha.shared.watch.WatchListRemoveAnswer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow

/** What the watch's list is made of, as one value of the snapshot's inputs. */
data class WatchListInputs(
    val watchWordMatches: List<ClassicWatchResult>,
    val patrol: List<ClassicWatchResult>,
    val titlesHidden: Boolean,
    val removeAnswers: List<WatchListRemoveAnswer>,
)

/**
 * Where the watch's list comes from: the compatibility store (opened when first read) holds ふたちゃ's watch-word matches
 * and the patrol's results; the app lock says whether titles may leave the phone; [removals] the answers to the watch's
 * deletes. Each change of any of them is a new [inputs] value, so the watch gets the list again by itself.
 */
class WatchListSources(
    private val store: suspend () -> ClassicStore,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    val removals = WatchListRemovals(
        removeWatchWordMatch = { key, foundAt -> watchWordMatches(store()).deleteFound(FoundPatrolResult(key, foundAt), nowMillis()) },
        removePatrolResult = { key, foundAt -> ClassicWatcherRepository(store()).deleteFound(FoundPatrolResult(key, foundAt), nowMillis()) },
    )

    fun inputs(): Flow<WatchListInputs> = flow {
        val opened = store()
        emitAll(
            combine(
                watchWordMatches(opened).observeShown(nowMillis),
                ClassicWatcherRepository(opened).observeShown(nowMillis),
                TitlesOutsideTheApp.hidden,
                removals.answers,
            ) { words, patrol, hidden, answers -> WatchListInputs(words, patrol, hidden, answers) },
        )
    }.distinctUntilChanged()

    suspend fun current(): WatchListInputs = inputs().first()
}
