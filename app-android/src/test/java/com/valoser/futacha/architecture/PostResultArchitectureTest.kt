package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every post entry of the four modes shows a post that was not accepted through the type of how it ended
 * ([com.valoser.futacha.shared.ui.board.PostFailure]: refused, or not known), never through its words. A post whose
 * result is not known (sent, then no answer, cut, unreadable, a server error, a page that says neither) was shown as a
 * failure in ふたちゃ and ふたばー風, with the words "failed", which invite a second send of what may already be posted.
 *
 * The entries are the files below the network and repository layers that send a post; each is in [entries] with the
 * files where its failure is shown, and each of those calls the type ([typed]). A new entry fails until it is listed.
 */
class PostResultArchitectureTest {
    private val sends = Regex("""\.(replyToThread|createThread)\s*\(|\bperformThreadReplyAction\s*\(""")

    /** The calls that show a failed post through its type: the part itself, and each mode's words built on it. */
    private val typed = Regex(
        """\b(postFailureOf|postFailureMessage|futachaReplyFailureMessage|buildCreateThreadFailureMessage|toshiakiPostFailureMessage|""" +
            """ftutterPostFailureToast|futaberPostFailureMessage|futaberPostFailedAwayNotice)\s*\(""",
    )

    /** Each post entry, with where its failure is shown (empty for a passage only, with why). */
    private val entries = mapOf(
        "ThreadScreenReplyExecutionSupport.kt" to listOf("ThreadScreenReplyExecutionSupport.kt"),
        // futacha's thread screen sends a reply only through its own submit above: a second way in the overlay's bindings
        // skipped the sending flag, the posting notice and the あいもげ extras, and put a dialog state computed before the
        // send over the draft.
        "CatalogScreenExecutionSupport.kt" to listOf("CatalogScreenExecutionSupport.kt", "CatalogScreenRuntimeBindingsSupport.kt"),
        "ToshiakiPostActions.kt" to listOf("ToshiakiPostActions.kt"),
        "FtutterAppActions.kt" to listOf("FtutterPost.kt"),
        "FutaberAppActions.kt" to listOf("FutaberAppActions.kt", "FutaberPostScreen.kt"),
        // Only passes a reply on (buildThreadReplyActionCallbacks, performThreadReplyAction): its callers are the entries.
        "ThreadActionRunnerSupport.kt" to emptyList(),
    )

    /** The words each mode shows are built on the type (PostResultUnknownTest checks what they say). */
    private val wordsOnTheType = listOf(
        "ThreadScreenReplyExecutionSupport.kt", "CatalogScreenSupport.kt", "ToshiakiPostScreen.kt", "FtutterPostSheet.kt",
        "FutaberPostSupport.kt",
    )

    private val belowTheScreens = Regex("""/(network|repo)/""")

    private val code by lazy {
        ProductionCode.files.byName { blankCommentsAndStrings(it) }
    }

    @Test fun everyPostEntryIsListed() {
        val found = ProductionCode.files
            .filter { !belowTheScreens.containsMatchIn(it.path) && sends.containsMatchIn(blankCommentsAndStrings(it.text)) }
            .map { it.nameWithExtension }
        assertEquals("post entries: new ones (list them with where their failure is shown), or listed ones gone", entries.keys.sorted(), found.sorted())
    }

    @Test fun everyEntryShowsItsFailureThroughTheType() {
        val untyped = entries.values.flatten().distinct().filter { name -> !typed.containsMatchIn(code[name].orEmpty()) }
        assertEquals("files that show a failed post without its type", emptyList<String>(), untyped)
        val notOnTheType = wordsOnTheType.filter { name -> !Regex("""\bpostFailure(Of|Message)\s*\(""").containsMatchIn(code[name].orEmpty()) }
        assertEquals("a mode's words for a failed post not built on the type", emptyList<String>(), notOnTheType)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            onFailure = { error -> showSnackbar(buildThreadActionFailureMessage("返信の送信に失敗しました", error)) }
            val id = repository.createThread(board, name, email, subject, comment, password, image, true)
            errorMessage = error.message ?: "送信に失敗しました"
        """.trimIndent()
        val blanked = blankCommentsAndStrings(earlier)
        assertTrue(sends.containsMatchIn(blanked))
        assertTrue(!typed.containsMatchIn(blanked))
        assertTrue(typed.containsMatchIn(blankCommentsAndStrings("errorMessage = futaberPostFailureMessage(error)")))
    }
}
