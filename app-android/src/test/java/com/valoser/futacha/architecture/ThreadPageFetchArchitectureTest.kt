package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The screens of ftutter and futaber take a thread page only through `fetchShownThreadPage`, which fills it in from the
 * archives and says whether the site answered it as fallen (あいもげ's archived page). Before, ftutter's 「タブを全て更新」
 * fetched the raw page itself: a fallen あいもげ thread was recorded alive, and its tab showed the page unfilled.
 */
class ThreadPageFetchArchitectureTest {
    private val fetch = Regex("""\b(getThreadContent|getThreadContentByUrl|getThread|getThreadByUrl|getThreadIfModified)\(""")

    /** Calls that are no screen's fetch, each with why. */
    private val allowed = mapOf(
        // Repositories that stand in for another: they pass the call on.
        "FutaberSavedBoxSupport.kt" to "a saved box's repository passes other threads on to the real one",
        "FutaberOpenRefresh.kt" to "the tutorial repository's delay passes the call on",
        // The catalog's opener fetches ahead; the thread screen takes that page through fetchShownThreadPage(handed =).
        "FutaberAppLayout.kt" to "the catalog opener's fetch ahead, handed to the thread screen's loader",
    )

    private fun fetchesIn(text: String, name: String): List<String> =
        AttachmentSanitizationArchitectureTest.blankCommentsAndStrings(text).lines().mapIndexedNotNull { index, line ->
            if (fetch.containsMatchIn(line) && !Regex("""\bfun\s+(getThread\w*)\(""").containsMatchIn(line)) "$name:${index + 1}" else null
        }

    private val frozenScreens get() = ProductionCode.files.filter { file ->
        val path = file.path.replace('\\', '/')
        "/ui/ftutter/" in path || "/ui/futaber/" in path
    }

    @Test fun theFrozenModesTakeAThreadPageOnlyThroughTheSharedLoader() {
        val found = frozenScreens.filter { it.nameWithExtension !in allowed }.flatMap { fetchesIn(it.text, it.nameWithExtension) }
        assertEquals(emptyList<String>(), found)
        // Each allowed file still has the call it is allowed for (a stale line would silently stop meaning anything).
        for (name in allowed.keys) {
            val file = frozenScreens.single { it.nameWithExtension == name }
            assertTrue("$name no longer fetches a thread page: remove it from the list", fetchesIn(file.text, name).isNotEmpty())
        }
        // Both modes' thread screens (futaber's reading aloud asks its screen's) and ftutter's tab refresh take it from the loader.
        val loads = frozenScreens.sumOf { Regex("""\bfetchShownThreadPage\(""").findAll(it.text).count() }
        assertTrue("only $loads fetches go through the loader", loads >= 3)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            fetch = { target ->
                repo.getThreadContent(board.url, target.threadId).page.also { threadMemory.put(target.url, it) }.posts
            },
        """.trimIndent()
        assertEquals(1, fetchesIn(earlier, "FtutterAppActions.kt").size)
        assertEquals(0, fetchesIn("override suspend fun getThreadContent(board: String, threadId: String) = page", "X.kt").size)
    }
}
