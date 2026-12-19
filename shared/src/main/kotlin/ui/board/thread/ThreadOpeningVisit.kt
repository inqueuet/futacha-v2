package com.valoser.futacha.shared.ui.board.thread

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
/**
 * One actual thread opening, retained by its host while a child screen is displayed. Its start is read once: the last
 * post is given as a function, called only by the first [initialize] (ftutter decoded its stored read boundaries, up
 * to 18,000 characters, on every recomposition only to have the value ignored).
 */
internal class ThreadOpeningVisit {
    var tracker: ThreadOpeningSummaryTracker? by mutableStateOf(null)
        private set

    fun initialize(postCount: Int?, lastPostId: () -> String?) {
        if (tracker == null) tracker = ThreadOpeningSummaryTracker(postCount, lastPostId())
    }
}
