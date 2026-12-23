package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.ui.SameInstance
import com.valoser.futacha.shared.ui.futaber.futaberNgPrepare
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** The rows of a thread and "are they ready" go by one comparison, and the reports' NG is in the rows from the first. */
class FtutterViewInputTest {
    private val url = "https://may.2chan.net/b/"
    private fun post(id: String) = Post(id, author = null, subject = null, timestamp = "", messageHtml = "本文$id", imageUrl = null, thumbnailUrl = null)
    private val posts = listOf(post("100"), post("101"), post("102"))
    private val matcher = FtutterNgMatcher(emptyList(), url)
    private val settings = FtutterThreadSettings()
    private fun prepared(vararg reported: String) = futaberNgPrepare(emptyList(), emptyList(),
        reported.map { ClassicNgRule(it, ClassicNgKind.THREAD_POST_NO, "tab", it, 0L) }, "tab", "board")
    private val nothing = prepared()
    private fun input(of: List<Post> = posts, reported: com.valoser.futacha.shared.ui.futaber.FutaberNgPrepared = nothing, pictures: Set<String> = emptySet(), ai: Set<String> = emptySet()) =
        FtutterViewInput(SameInstance(of), settings, FtutterThreadFilter(), 0, matcher, emptyList(), emptyList(), reported, pictures, ai, ngChain = false)

    /** A refresh that changes only the page's expiry brings an equal list: the rows were never made of it, and a jump waited for ever. */
    @Test fun anEqualListOfARefreshIsMadeAgain() = runBlocking {
        val work = FtutterThreadWork()
        val before = work.view(input()) {}
        val again = input(of = posts.map { it.copy() })
        assertEquals(posts, again.posts.value)
        assertNotEquals(before.input, again, "the key that makes the rows again tells the two apart")
        val made = work.view(again) {}
        assertEquals(again, made.input)
        assertTrue(made.view.posts === again.posts.value)
    }

    /** No rows, and so no summary, are made of a report or a rule that was not looked at. */
    @Test fun aReportedPostIsHiddenInTheFirstRowsMadeWithIt() = runBlocking {
        val work = FtutterThreadWork()
        val before = work.view(input()) {}
        assertEquals(emptySet(), before.view.hiddenByRules)
        val reported = input(reported = prepared("101"))
        assertNotEquals(before.input, reported, "rows made before the report are not the ones of now")
        assertEquals(setOf("101"), work.view(reported) {}.view.hiddenByRules)
        val together = work.view(input(reported = prepared("101"), pictures = setOf("100"), ai = setOf("101", "102"))) {}.view
        assertEquals(setOf("100", "101"), together.hiddenByRules, "the AI's own part is left out of what the summary goes by")
        assertEquals(setOf(0, 1, 2), posts.indices.filter(together.hidden::isHidden).toSet())
    }

    /** A popup worked out from a list that lost an earlier post names the posts that were asked for. */
    @Test fun aPopupNamesPostsNotPlaces() = runBlocking {
        val items = ftutterPopupItems(posts, listOf(1, 2, 7))
        assertEquals(listOf("101" to 0, "102" to 0), items)
        assertEquals(false, ftutterPostsOnlyGrew(posts, posts.drop(1)), "a list with a post gone drops what was worked out for the earlier one")
        assertEquals(true, ftutterPostsOnlyGrew(posts, posts + post("103")))
    }
}
