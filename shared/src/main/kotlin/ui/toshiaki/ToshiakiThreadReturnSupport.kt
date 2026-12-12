package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.ClassicHost

/**
 * Whether the thread screen of [tabKey] is shown again only because one of its own child screens closed: the image
 * viewer or gallery of that thread, or the settings, help or toolbar editor opened from it (also through the viewer).
 *
 * The child screens are separate hosts, so the thread screen is created again when they close. That is not opening
 * the thread, so "スレッドを開いた時に更新" must not fetch it again (2026-10-13 全体検証 7.6; the viewer return has not
 * fetched since 08-29). The post screen is not one of them: coming back from it keeps refreshing as before.
 *
 * [previousHost] is the host shown just before, and [lastThreadTabKey] the tab the thread workspace showed last: a
 * thread opened from such a child screen (a deep link) is another tab and is opened as usual.
 */
internal fun toshiakiThreadReturnsFromOwnChild(
    previousHost: ClassicHost?,
    lastThreadTabKey: String?,
    tabKey: String
): Boolean {
    if (lastThreadTabKey != tabKey) return false
    var host: ClassicHost = previousHost ?: return false
    // Settings / help / editor pages can be stacked; the depth is bounded by the hosts the user opened.
    repeat(MAX_CHILD_HOST_DEPTH) {
        host = when (val current = host) {
            is ClassicHost.Viewer -> return current.tabKey == tabKey
            is ClassicHost.Gallery -> return current.tabKey == tabKey
            is ClassicHost.Settings -> current.origin
            is ClassicHost.Help -> current.origin
            is ClassicHost.ToolbarEditor -> current.origin
            // Reached only through one of the pages above: the page was opened from this thread.
            is ClassicHost.ThreadWorkspace -> return previousHost !is ClassicHost.ThreadWorkspace
            else -> return false
        }
    }
    return false
}

private const val MAX_CHILD_HOST_DEPTH = 32

/**
 * The host shown last and the tab the thread workspace showed last, kept outside snapshot state: they are read once
 * when the thread screen is created and must not recompose the app when they change.
 */
internal class ToshiakiThreadReturnTracker {
    private val openingVisits = LinkedHashMap<String, com.valoser.futacha.shared.ui.board.thread.ThreadOpeningVisit>()
    var lastHost: ClassicHost? = null
    var lastThreadTabKey: String? = null

    fun openingVisit(tabKey: String): com.valoser.futacha.shared.ui.board.thread.ThreadOpeningVisit {
        val retained = if (returnsWithoutOpening(tabKey)) openingVisits[tabKey] else null
        val visit = retained ?: com.valoser.futacha.shared.ui.board.thread.ThreadOpeningVisit()
        openingVisits.remove(tabKey)
        openingVisits[tabKey] = visit
        while (openingVisits.size > 12) openingVisits.remove(openingVisits.keys.first())
        return visit
    }

    fun returnsFromOwnChild(tabKey: String): Boolean =
        toshiakiThreadReturnsFromOwnChild(lastHost, lastThreadTabKey, tabKey)

    /**
     * Shown again only because this thread's own child screen or its own post screen closed: not an opening, so the
     * history visit is not recorded again either (a history row deleted meanwhile stays deleted, audit2 S17A-01).
     * Read during composition, before the SideEffect that updates [lastThreadTabKey] and [lastHost].
     */
    fun returnsWithoutOpening(tabKey: String): Boolean = returnsFromOwnPost(tabKey) || returnsFromOwnChild(tabKey)

    private fun returnsFromOwnPost(tabKey: String): Boolean {
        if (lastThreadTabKey != tabKey) return false
        var parent = lastHost
        repeat(MAX_CHILD_HOST_DEPTH) {
            parent = when (val child = parent) {
                is ClassicHost.Post -> return child.tabKey == tabKey
                is ClassicHost.PostDrawing -> child.origin
                is ClassicHost.ToolbarEditor -> child.origin
                is ClassicHost.Settings -> child.origin
                is ClassicHost.Help -> child.origin
                else -> return false
            }
        }
        return false
    }
}
