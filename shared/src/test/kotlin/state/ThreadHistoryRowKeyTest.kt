package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.model.historyThreadUrl
import com.valoser.futacha.shared.site.AimogeAvailability
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The presence of a thread in the histories and the deletions of history rows name a row's thread by one identity
 * ([historyThreadUrl]). Before, the presence read the board field as a board only: a row holding the thread's own URL
 * there (as the visit record writes it, and older versions did) was in no history, so its deletion was never told to
 * the continue-reading shortcut. Every form of a row, on both sites, gives both the same key.
 */
class ThreadHistoryRowKeyTest {
    private val aimogeUuid = "0193b2c4-1a2b-7c3d-8e4f-5a6b7c8d9e0f"

    private fun row(threadId: String, boardUrl: String) =
        ThreadHistoryEntry(threadId, "b", "スレ", "", "may", boardUrl, lastVisitedEpochMillis = 1L, replyCount = 1)

    private fun <T> withAimoge(block: () -> T): T {
        val before = AimogeAvailability.sitesEnabled
        AimogeAvailability.sitesEnabled = true
        try { return block() } finally { AimogeAvailability.sitesEnabled = before }
    }

    @Test fun everyFormOfARowGivesThePresenceTheKeyTheDeletionsMatchBy() = withAimoge {
        val futaba = "https://may.2chan.net/b/"
        val aimoge = "https://nijiurachan.net/b/aimoge/"
        val rows = listOf(
            "futaba board page" to row("123", "${futaba}futaba.php"),
            "futaba board" to row("123", futaba),
            "futaba thread URL in the board field" to row("123", "${futaba}res/123.htm"),
            "futaba thread URL, old damaged double" to row("123", "${futaba}res/123.htm/res/123.htm"),
            "aimoge board" to row(aimogeUuid, aimoge),
            "aimoge thread URL in the board field" to row(aimogeUuid, "${aimoge}thread/$aimogeUuid"),
        )
        var withAKey = 0
        for ((form, entry) in rows) {
            val deletionKey = entry.historyThreadUrl()?.let(::threadHistoryKey)
            assertEquals(setOfNotNull(deletionKey), appStateHistoryThreadUrls(listOf(entry)), form)
            if (deletionKey != null) withAKey++
        }
        // Each site's forms name one thread: the old damaged double too (read as the thread it repeats, never as a
        // thread on a board named after the first one).
        val futabaKeys = rows.take(4).map { it.first to it.second.historyThreadUrl()?.let(::threadHistoryKey) }
        assertEquals(1, futabaKeys.mapNotNull { it.second }.toSet().size, "$futabaKeys")
        assertEquals(1, rows.drop(4).mapNotNull { it.second.historyThreadUrl()?.let(::threadHistoryKey) }.toSet().size)
        assertEquals(rows.size, withAKey, "every form is a thread of a site")
    }

    @Test fun aRowOfNoSiteOrNoThreadIsNoKeyInEither() {
        for (entry in listOf(row("", "https://may.2chan.net/b/"), row("123", "https://example.com/b/"), row("abc", "https://may.2chan.net/b/"))) {
            assertEquals(null, entry.historyThreadUrl()?.let(::threadHistoryKey))
            assertEquals(emptySet(), appStateHistoryThreadUrls(listOf(entry)))
        }
    }
}
