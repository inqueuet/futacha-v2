package com.valoser.futacha.shared.ui.futaber.mht

import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.model.PostAttachment
import com.valoser.futacha.shared.model.QuoteReference
import com.valoser.futacha.shared.model.ThreadPage
import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A page written and read again has every fact of the thread and of its posts. The facts are taken from the classes
 * themselves: a field added to one of them, and not to the file, fails here (the あいもげ id, number and times were read
 * as nothing from a file that had been saved with them).
 */
class MhtKeepsEveryFactTest {
    private val post = Post(
        id = "18", order = 3, author = "名&前", subject = "題\"名\"", timestamp = "26/08/31(月)07:49:43", posterId = "ID:<aaa>",
        messageHtml = "本文<br>&gt;引用", imageUrl = "https://example.invalid/1.png", thumbnailUrl = "https://example.invalid/1s.png",
        saidaneLabel = "そうだねx2", isDeleted = true, isIsolated = true, referencedCount = 5,
        quoteReferences = listOf(QuoteReference(">引用", listOf("17"), isDirectReply = false, replyTargetPostIds = listOf("16"))),
        mail = "sage", thumbnailWidth = 120, thumbnailHeight = 90, imageFileSizeBytes = 12_345L, quoteReferencesParsed = true,
        attachments = listOf(PostAttachment("https://example.invalid/1.png", "https://example.invalid/1s.png", 1, 2, 3, 4, 5L, "image/png")),
        siteUuid = "0f8fad5b-d9cb-469f-a165-70867728950e", displayNumber = 7
    )
    private val page = ThreadPage(
        threadId = "324989", boardTitle = "題", expiresAtLabel = "12:34頃消えます", deletedNotice = "削除\"あり\"", posts = listOf(post),
        isTruncated = true, truncationReason = "長すぎます", quoteReferencesComplete = false, expiresAtEpochMillis = 11L,
        closedAtEpochMillis = 12L, isPermanent = true, archived = true, allowImageReplies = false,
        threadNgWords = listOf("a\"b", "<c>", "日本"), maxSeq = 99L
    )
    private val plainPost = Post(id = "1", author = null, subject = null, timestamp = "t", messageHtml = "x", imageUrl = null, thumbnailUrl = null)
    private val plainPage = ThreadPage("324989", null, null, null, listOf(plainPost))

    private fun facts(of: Any): Map<String, Any?> = of.javaClass.declaredFields
        .filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic }
        .associate { it.isAccessible = true; it.name to it.get(of) }

    private fun readBack(page: ThreadPage): ThreadPage {
        val html = FutaberMhtThreadHtml.build("題", "https://may.2chan.net/27/res/324989.htm", "板", page.posts, FutaberMhtPageInfo.of(page))
        return FutaberMhtThreadHtml.pageInfo(html).toPage("324989", "題", FutaberMhtThreadHtml.parse(html))
    }

    @Test
    fun everyFactIsReadBack() {
        // Every one of them differs from what a page without it has, or the case below would show nothing.
        val same = facts(post).filter { (name, value) -> facts(plainPost)[name] == value }.keys +
            (facts(page).filter { (name, value) -> facts(plainPage)[name] == value }.keys - "threadId")
        assertEquals(emptySet(), same, "facts this case leaves as they are without being told")
        val read = readBack(page)
        assertEquals(facts(post), facts(read.posts.single()))
        assertEquals(facts(page), facts(read))
        assertEquals(true, readBack(page.copy(allowImageReplies = true)).allowImageReplies)
        assertEquals(0, readBack(page.copy(posts = listOf(post.copy(displayNumber = 0)))).posts.single().displayNumber)
    }

    /** A page from before these facts were kept says none of them, and is read as one that has none. */
    @Test
    fun aPageOfAnEarlierVersionIsReadWithoutThem() {
        val html = "<html><body data-futaber-mht=\"1\">\n<article class=\"res\" data-no=\"1\" data-order=\"0\" data-ts=\"t\">\n<header>0 t No.1</header>\n" +
            FutaberMhtThreadHtml.build("", "", "", listOf(plainPost)).substringAfter("</header>\n")
        assertEquals(listOf(plainPost.copy(order = 0)), FutaberMhtThreadHtml.parse(html))
        assertEquals(FutaberMhtPageInfo(), FutaberMhtThreadHtml.pageInfo(html))
        // And a page of Futaba, which has none of them, is written as it was.
        val futaba = FutaberMhtThreadHtml.build("題", "u", "板", listOf(plainPost))
        for (added in listOf("data-uuid", "data-seq", "data-quotes-parsed", "data-max-seq", "data-permanent", "data-ng-words")) {
            assertFalse(added in futaba, added)
        }
    }

    /** What stands in a file in place of an id or a number is not taken for one. */
    @Test
    fun aFactThatIsNoneIsLeftOut() {
        val html = FutaberMhtThreadHtml.build("題", "u", "板", listOf(post))
            .replace("data-uuid=\"${post.siteUuid}\"", "data-uuid=\"../../x\"").replace("data-seq=\"7\"", "data-seq=\"-7\"")
        val read = FutaberMhtThreadHtml.parse(html).single()
        assertEquals(null, read.siteUuid)
        assertEquals(null, read.displayNumber)
        assertTrue(read.quoteReferencesParsed)
    }
}
