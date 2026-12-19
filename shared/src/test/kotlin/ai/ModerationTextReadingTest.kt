package com.valoser.futacha.shared.ai

import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.util.htmlTagName
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What the post moderation reads: the same posts for the model's judge and the copy-paste check, a break with any HTML
 * white space before its attributes, and references decoded once into Unicode scalar values only.
 */
class ModerationTextReadingTest {
    private fun post(id: String, body: String, deleted: Boolean = false) =
        Post(id = id, author = null, subject = null, timestamp = "", messageHtml = body, imageUrl = null, thumbnailUrl = null, isDeleted = deleted)

    private val body = "これは三十文字を超える同じ本文です。これは三十文字を超える同じ本文です。"

    @Test fun aDeletedPostDoesNotMakeALaterOneARepeat() {
        assertEquals(emptyList(), detectCopyPastePosts(listOf(post("1", body, deleted = true), post("2", body))))
        assertEquals(listOf("3"), detectCopyPastePosts(listOf(post("1", body, deleted = true), post("2", body), post("3", body))).map { it.postId })
    }

    /** Whatever the posts, the copy-paste check marks only posts the model's judge reads. */
    @Test fun bothChecksReadTheSameSetOfPosts() {
        val random = Random(20261218)
        repeat(300) { round ->
            val posts = List(random.nextInt(1, 12)) { i ->
                post(id = if (random.nextInt(6) == 0) "x$i" else "$i", body = if (random.nextBoolean()) body else "別の本文 $i".repeat(8),
                    deleted = random.nextInt(3) == 0)
            }
            val targets = moderationTargetPosts(posts).map { it.id }.toSet()
            val marked = detectCopyPastePosts(posts).map { it.postId }.toSet()
            assertTrue(targets.containsAll(marked), "round $round: $marked not in $targets")
            val judged = buildPostModerationSourceText(PostModerationInput(threadId = "t", posts = posts)).lines().filter { it.isNotBlank() }.map { it.substringBefore('\t') }.toSet()
            assertEquals(targets.filter { id -> posts.first { it.id == id }.messageHtml.isNotBlank() }.toSet(), judged, "round $round")
        }
    }

    @Test fun aBreakEndsTheLineWithAnyHtmlWhiteSpaceBeforeItsAttributes() {
        for (space in listOf(" ", "\t", "\n", "\u000C", "\r")) {
            val case = "space=${space.codePointAt(0)}"
            assertEquals("before", buildPostModerationBody("before<br${space}class=\"x\">&gt;quote"), case)
            assertEquals("after", buildPostModerationBody("&gt;quote<br${space}/>after"), case)
            assertEquals("before", buildPostModerationBody("before</p${space}>&gt;quote"), case)
            assertEquals("br", htmlTagName("br${space}class=x /"), case)
        }
        assertEquals("bra", htmlTagName("bra"))
        assertEquals("/p", htmlTagName("/p"))
    }

    @Test fun referencesAreDecodedOnce() {
        assertEquals("&gt;literal", "&amp;gt;literal".decodeBasicHtmlEntities())
        assertEquals("&gt;literal", buildPostModerationBody("&amp;gt;literal"))
        assertEquals("", buildPostModerationBody("&#X3E;quote"))
        assertEquals("", buildPostModerationBody("&#x3e;quote"))
    }

    @Test fun onlyUnicodeScalarValuesAreMade() {
        assertEquals("퟿", "&#xD7FF;".decodeBasicHtmlEntities())
        assertEquals("&#xD800;", "&#xD800;".decodeBasicHtmlEntities())
        assertEquals("&#xDFFF;", "&#xDFFF;".decodeBasicHtmlEntities())
        assertEquals("&#55296;", "&#55296;".decodeBasicHtmlEntities())
        assertEquals("", "&#xE000;".decodeBasicHtmlEntities())
        assertEquals("😀", "&#x1F600;".decodeBasicHtmlEntities())
        val decoded = "&#xD800;&#x1F600;&#56320;".decodeBasicHtmlEntities()
        assertEquals(decoded, String(decoded.toByteArray(Charsets.UTF_8), Charsets.UTF_8), "round trip through UTF-8")
    }
}
