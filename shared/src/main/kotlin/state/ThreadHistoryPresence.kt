package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.classic.ClassicHistoryEntry
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.site.canonicalizeSiteThreadUrl
import com.valoser.futacha.shared.model.historyThreadUrl
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

/**
 * 12-8: the one place that asks every mode's history whether a thread is still in it, by the thread's canonical URL.
 * ふたちゃ, ふたばー風 and ふたったー風 keep their history in the AppState store (its file or Room tables, whichever
 * the store reads), としあき(仮) in the compatibility store; each mode is listed with the history it reads, so a mode
 * given a history of its own later is one more line here. It reads through the stores, never their files or tables.
 */
class ThreadHistoryPresence(private val modes: Map<ExperienceProfile, Flow<Set<String>>>) {
    init {
        require(modes.keys == ExperienceProfile.entries.toSet()) { "every mode's history is asked: ${modes.keys}" }
    }

    /** The threads in at least one mode's history. A history read by several modes is read once. */
    val threadUrls: Flow<Set<String>> = modes.values.distinct().let { sources ->
        combine(sources) { sets -> sets.fold(emptySet<String>()) { union, set -> union + set } }
    }.distinctUntilChanged()

    /** Whether [threadUrl] is in any mode's history now. */
    suspend fun isInAnyHistory(threadUrl: String): Boolean {
        val key = threadHistoryKey(threadUrl) ?: return false
        return key in threadUrls.first()
    }

    /**
     * The threads that were in some mode's history and are now in none, each time the histories change (a clear, a
     * deletion, a board's history going with the board). The first reading only sets what is there: a thread that was
     * never in a history (a saved thread read aloud, say) is not reported.
     */
    val leftEveryHistory: Flow<Set<String>> get() = leftEveryHistory {}

    /** [leftEveryHistory], calling [onBaseline] once the first reading is in. */
    internal fun leftEveryHistory(onBaseline: () -> Unit): Flow<Set<String>> = flow {
        var before: Set<String>? = null
        threadUrls.collect { now ->
            val previous = before
            before = now
            if (previous == null) {
                onBaseline()
            } else {
                val left = previous - now
                if (left.isNotEmpty()) emit(left)
            }
        }
    }

    companion object {
        /** The four modes over today's two stores. */
        fun of(appState: AppStateStore, compat: ClassicStore): ThreadHistoryPresence {
            val appStateThreads = appState.observedHistory.map(::appStateHistoryThreadUrls)
            val compatThreads = compat.history.map(::compatHistoryThreadUrls)
            return ThreadHistoryPresence(
                ExperienceProfile.entries.associateWith { mode ->
                    when (mode) {
                        ExperienceProfile.FUTACHA, ExperienceProfile.FUTABER, ExperienceProfile.FTUTTER -> appStateThreads
                        ExperienceProfile.TOSHIAKI_COMPAT -> compatThreads
                    }
                }
            )
        }
    }
}

/** The key the histories are compared by: the canonical thread URL (Futaba or あいもげ), or null for anything else. */
fun threadHistoryKey(threadUrl: String): String? = canonicalizeSiteThreadUrl(threadUrl)?.canonicalUrl

/**
 * The rows' threads by the one identity the deletions match by ([historyThreadUrl]): a row whose board field holds the
 * thread's own URL (as the visit record writes it, and older versions did) is the same thread. Before, this read the
 * board field as a board only, so such rows were in no history here and their deletion was never seen.
 */
internal fun appStateHistoryThreadUrls(entries: List<ThreadHistoryEntry>): Set<String> =
    entries.mapNotNullTo(HashSet()) { entry -> entry.memo.threadKey { entry.historyThreadUrl()?.let(::threadHistoryKey) } }

internal fun compatHistoryThreadUrls(entries: List<ClassicHistoryEntry>): Set<String> =
    entries.mapNotNullTo(HashSet()) { entry ->
        entry.memo.threadKey { threadHistoryKey(entry.canonicalUrl) ?: threadHistoryKey(entry.originalUrl) }
    }
