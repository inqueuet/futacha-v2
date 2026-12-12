package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.model.Post
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class FutaberNgSupportTest {
    private fun post(id: String, html: String, author: String? = null, poster: String? = null) = Post(
        id = id, author = author, subject = null, timestamp = "25/10/05(日)12:00:00", posterId = poster,
        messageHtml = html, imageUrl = null, thumbnailUrl = null
    )

    private val posts = listOf(
        post("100", "普通の話"),
        post("101", "ここに禁止ワードがある"),
        post("102", "別の話", author = "荒らし", poster = "ID:bad001"),
        post("103", "また普通")
    )

    private fun rule(kind: ClassicNgKind, value: String, scope: String = "*") =
        ClassicNgRule("r-$kind-$value", kind, scope, value, 0L)

    @Test
    fun sharedNgAloneNeverRunsTheWholeThreadSynchronously() {
        val matcher = com.valoser.futacha.shared.ui.ftutter.FtutterNgMatcher(
            listOf(com.valoser.futacha.shared.ui.ftutter.FtutterNgRule("hidden", com.valoser.futacha.shared.ui.ftutter.FtutterNgType.WORD.stored)), null
        )
        val prepared = futaberNgPrepare(emptyList(), emptyList(), emptyList(), "tab", "board", matcher)
        val posts = listOf(com.valoser.futacha.shared.model.Post(id = "1", author = null, subject = null, timestamp = "", messageHtml = "hidden", imageUrl = null, thumbnailUrl = null))
        val quick = futaberNgQuick(null, posts, prepared)
        kotlin.test.assertFalse(quick.complete)
        assertTrue(quick.hold)
        assertEquals(setOf("1"), futaberNgResolve(null, posts, prepared))
    }

    /** Audit PST-02: a regular expression among the thread rules is matched off the main thread; what is hidden stays. */
    @Test
    fun aRegexThreadRuleIsNeverMatchedOnTheMainThreadAndHidesTheSame() {
        val plain = rule(ClassicNgKind.THREAD_POST_NO, "103", scope = "tab")
        val regex = ClassicNgRule("r-regex", ClassicNgKind.THREAD_WORD, "*", "禁止.+ある", 0L, isRegex = true)
        val prepared = futaberNgPrepare(emptyList(), emptyList(), listOf(plain, regex), "tab", "board")
        val quick = futaberNgQuick(null, posts, prepared)
        kotlin.test.assertFalse(quick.complete, "a four-post thread still goes to the worker")
        assertTrue(quick.hold)
        assertEquals(setOf("101", "103"), futaberNgResolve(null, posts, prepared))
        assertEquals(setOf("101", "103"), futaberNgHiddenIds(posts, emptyList(), emptyList(), listOf(plain, regex), "tab", "board"))
        // Appended posts with a regex rule wait for the worker too, and plain rules alone stay on the main thread.
        val earlier = FutaberNgSnapshot(posts.take(2), prepared, futaberNgResolve(null, posts.take(2), prepared))
        kotlin.test.assertFalse(futaberNgQuick(earlier, posts, prepared).complete)
        val plainOnly = futaberNgPrepare(emptyList(), emptyList(), listOf(plain), "tab", "board")
        assertTrue(futaberNgQuick(null, posts, plainOnly).complete)
    }

    /** Owner decision 2026-12-06 (audit PST-02): regex thread rules apply also when they are the only rules. */
    @Test
    fun regexThreadRulesAloneHideTheirPostsOffTheMainThread() {
        val regex = ClassicNgRule("r-regex", ClassicNgKind.THREAD_WORD, "*", "禁止.+ある", 0L, isRegex = true)
        val prepared = futaberNgPrepare(emptyList(), emptyList(), listOf(regex), "tab", "board")
        kotlin.test.assertFalse(prepared.isEmpty)
        kotlin.test.assertFalse(futaberNgQuick(null, posts, prepared).complete, "matched by the worker")
        assertEquals(setOf("101"), futaberNgResolve(null, posts, prepared))
        assertEquals(setOf("101"), futaberNgHiddenIds(posts, emptyList(), emptyList(), listOf(regex), "tab", "board"))
        // A regex rule of another thread still hides nothing here.
        val elsewhere = ClassicNgRule("r-regex-b", ClassicNgKind.THREAD_WORD, "tab-B", "禁止.+ある", 0L, isRegex = true)
        assertTrue(futaberNgHiddenIds(posts, emptyList(), emptyList(), listOf(elsewhere), "tab", "board").isEmpty())
    }

    @Test
    fun nothingIsHiddenWithoutRules() {
        assertTrue(futaberNgHiddenIds(posts, emptyList(), emptyList(), emptyList(), "tab", "board").isEmpty())
        assertTrue(futaberNgHiddenIds(emptyList(), listOf("x"), emptyList(), emptyList(), "tab", "board").isEmpty())
        assertTrue(futaberNgHiddenIds(posts, listOf("  "), listOf(""), emptyList(), "tab", "board").isEmpty())
    }

    @Test
    fun theSharedWordAndHeaderListsHidePostsByBodyAndByName() {
        assertEquals(setOf("101"), futaberNgHiddenIds(posts, listOf("禁止ワード"), emptyList(), emptyList(), "t", "b"))
        assertEquals(setOf("102"), futaberNgHiddenIds(posts, emptyList(), listOf("荒らし"), emptyList(), "t", "b"))
        assertEquals(setOf("101", "102"), futaberNgHiddenIds(posts, listOf("禁止"), listOf("bad001"), emptyList(), "t", "b"))
    }

    @Test
    fun threadRulesFromOtherModesHideByNumberAndByPosterOnlyForTheirThread() {
        val byNumber = rule(ClassicNgKind.THREAD_POST_NO, "103", scope = "tab-A")
        assertEquals(setOf("103"), futaberNgHiddenIds(posts, emptyList(), emptyList(), listOf(byNumber), "tab-A", "b"))
        // The same rule does not touch another thread.
        assertTrue(futaberNgHiddenIds(posts, emptyList(), emptyList(), listOf(byNumber), "tab-B", "b").isEmpty())
        // A global ("*") word rule applies everywhere.
        val global = rule(ClassicNgKind.THREAD_WORD, "禁止ワード")
        assertEquals(setOf("101"), futaberNgHiddenIds(posts, emptyList(), emptyList(), listOf(global), "tab-B", "b"))
    }

    @Test
    fun addingTrimsRefusesDuplicatesAndBoundsTheList() {
        val one = futaberAddNgEntry(emptyList(), "  語  ")
        assertEquals(listOf("語"), one)
        assertSame(one, futaberAddNgEntry(one, "語"))
        assertSame(one, futaberAddNgEntry(one, "   "))
        assertEquals(listOf("abc"), futaberAddNgEntry(emptyList(), "abc"))
        assertEquals(1, futaberAddNgEntry(listOf("ABC"), "abc").size)
        assertEquals(FUTABER_NG_MAX_LENGTH, futaberAddNgEntry(emptyList(), "あ".repeat(FUTABER_NG_MAX_LENGTH + 500)).single().length)
        val full = (1..FUTABER_NG_MAX_ENTRIES).map { "w$it" }
        assertSame(full, futaberAddNgEntry(full, "new"))
        assertEquals(listOf("b"), futaberRemoveNgEntry(listOf("a", "b"), "a"))
    }

    @Test
    fun aFullListSaysSoAndTheWordLimitDoesNotCutAnEmoji() {
        assertEquals(null, futaberNgFullMessage(emptyList()))
        assertEquals(null, futaberNgFullMessage((1 until FUTABER_NG_MAX_ENTRIES).map { "w$it" }))
        assertTrue(futaberNgFullMessage((1..FUTABER_NG_MAX_ENTRIES).map { "w$it" })!!.contains("$FUTABER_NG_MAX_ENTRIES"))
        val emoji = "\uD83D\uDE00"
        val added = futaberAddNgEntry(emptyList(), "a".repeat(FUTABER_NG_MAX_LENGTH - 1) + emoji).single()
        assertEquals(FUTABER_NG_MAX_LENGTH - 1, added.length)
    }

    @Test
    fun theLimitsAreTheOnesTheStoreKeepsSoAListFilledInFutachaStillTakesAnAddition() {
        // ふたちゃ can fill a list up to the store's limits; a lower limit here refused additions to such a list.
        assertEquals(com.valoser.futacha.shared.state.APP_STATE_STRING_LIST_MAX_ENTRIES, FUTABER_NG_MAX_ENTRIES)
        assertEquals(com.valoser.futacha.shared.state.APP_STATE_STRING_ENTRY_MAX_CHARS, FUTABER_NG_MAX_LENGTH)
        val filledInFutacha = (1..(FUTABER_NG_MAX_ENTRIES - 1)).map { "w$it" }
        assertEquals(FUTABER_NG_MAX_ENTRIES, futaberAddNgEntry(filledInFutacha, "new").size)
        assertTrue(filledInFutacha.size > 200)
    }
}
