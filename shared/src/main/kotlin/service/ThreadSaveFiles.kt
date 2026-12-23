package com.valoser.futacha.shared.service

/** What became of the page's own HTML in a save. Without it a save that asked for it and got none looks like any other. */
sealed interface ThreadSaveHtmlOutcome {
    data object NotAsked : ThreadSaveHtmlOutcome

    /** Fetched and written by this save, under [path]. */
    data class Saved(val path: String) : ThreadSaveHtmlOutcome

    /**
     * The thread had fallen, so there is nothing to fetch any more; that is no failure of the save. [earlierPath] is the
     * page an earlier save of the thread left, older than the posts this save wrote.
     */
    data class ThreadGone(val earlierPath: String?) : ThreadSaveHtmlOutcome

    /** It could not be fetched or written; [earlierPath] as above. */
    data class Failed(val earlierPath: String?) : ThreadSaveHtmlOutcome
}

/** The page an earlier save left and this one could not renew; null when there is none or it was renewed. */
internal val ThreadSaveHtmlOutcome.earlierPageKept: String?
    get() = when (this) {
        ThreadSaveHtmlOutcome.NotAsked, is ThreadSaveHtmlOutcome.Saved -> null
        is ThreadSaveHtmlOutcome.ThreadGone -> earlierPath
        is ThreadSaveHtmlOutcome.Failed -> earlierPath
    }

/** The files of one save, as its caller needs them: the media it asked for (paths in the save's folder), and the page. */
class ThreadSaveFiles(val mediaPaths: Set<String>, val html: ThreadSaveHtmlOutcome)
