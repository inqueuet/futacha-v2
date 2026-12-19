package com.valoser.futacha.shared.classic

import kotlinx.coroutines.flow.first

/**
 * A person's delete in the tests: the results of [url] a list showed at [shownAt] (read without the pruning write of
 * [ClassicWatcherRepository.load]), deleted at [now]. There is no delete by address alone in the app.
 */
internal suspend fun ClassicWatcherRepository.deleteShown(url: String, shownAt: Long, now: Long = shownAt) {
    deleteEachFound(observeShown { shownAt }.first().filter { it.history.canonicalUrl == url }.map { it.found }, now)
}

/** "すべて削除" in the tests: every result a list showed at [shownAt], deleted at [now]. */
internal suspend fun ClassicWatcherRepository.deleteEveryShown(shownAt: Long, now: Long = shownAt) {
    deleteEachFound(observeShown { shownAt }.first().map { it.found }, now)
}
