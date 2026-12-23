package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the person wrote and has not sent (a draft's subject and body) is never cut to fit: ふたばー風 cut a body at
 * 2,500 characters and a subject at 100 when it saved the draft, though the field took the whole text, so the end was
 * gone only after the writing closed; ふたったー風 cut a body at 4,000 and pushed old drafts out,
 * and said so only when the sheet was closed by hand (14). A limit is a refusal the person is told of, or a field that
 * takes no more; never a cut on the way to the store.
 *
 * The rule: in the code that keeps and sends drafts and posts (a file named for a draft, a post or an あぷ小 upload), every
 * cut is listed in [allowed] with why it may lose text, whatever it cuts: the shared cuts (`cutText`, `cutTextMarked`,
 * `cutTextEnd`, `takeCharacters`) on any receiver, a raw `take` or `substring` of a subject, comment, title, name or
 * mail, and an input transformation that shortens what was typed (`replace(limit, length, "")`). A new one fails here.
 *
 * Before, the rule saw a cut only right after one of those five names, so toshiaki's `text.cutText(…)` (the comment,
 * also a restored draft and every addition), its `takeWithoutSplittingSurrogatePair(…)` (an alias of the cut, on the
 * name, mail and subject), its comment field's input transformation and the あぷ小 comment (not a "Draft" or "Post"
 * file) all passed with nothing listed. Aliases of the shared cut are forbidden (TextCutAliasArchitectureTest), so
 * the cut names here are all of them.
 */
class WrittenTextCutArchitectureTest {
    private val namedCut = Regex(
        """(?<![\w])(?:comment|subject|title|name|mail)\??\s*\.\s*(?:take|substring)\s*\(""",
        RegexOption.IGNORE_CASE
    )
    private val sharedCut = Regex("""\b(?:cutText|cutTextMarked|cutTextEnd|takeCharacters)\s*\(""")
    // After the blanking a string argument is spaces: `replace(limit, length, "")` reads `replace(limit, length,   )`.
    private val shorteningTransformation = Regex("""\breplace\s*\(\s*[\w.]+\s*,\s*length\s*,\s*\)""")

    private fun cuts(code: String): Int =
        listOf(namedCut, sharedCut, shorteningTransformation).sumOf { it.findAll(code).count() }

    /** File to the number of cuts there and why they may lose text. */
    private val allowed: Map<String, Pair<Int, String>> = mapOf(
        "PostModerationSupport.kt" to (8 to "what goes to the moderation model is a copy; the post itself is not changed"),
        "ClassicPostAttachmentFiles.kt" to (3 to "the stored copy's file name; the picture and its shown name are kept"),
        "FutaberPostSettingsScreen.kt" to (1 to "a mail preset put in the mail field, where the person sees it"),
        "ManualPostMarkControls.kt" to (1 to "a shown preview of a marked post"),
        "PostingFailureSupport.kt" to (4 to "the detail of a failure, shown"),
        "ToshiakiPostScreen.kt" to (1 to "a refusal names the start of the addition it did not add"),
        "ToshiakiPostRow.kt" to (1 to "a shown file name"),
        "ToshiakiPostPlatformActions.kt" to (2 to "the name of a preview file"),
        "ThreadScreenPostBindingsSupport.kt" to (1 to "a shown reply from another device, marked with …"),
        "ThreadAiPostFilterSupport.kt" to (1 to "a shown reason, marked with …"),
    )

    private val draftFiles by lazy {
        ProductionCode.files.filter { file -> listOf("Draft", "Post", "Ups").any { it in file.nameWithExtension } }
    }

    private fun found(code: String) = cuts(blankCommentsAndStrings(code))

    @Test
    fun aDraftsWordsAreCutOnlyWhereListed() {
        assertTrue("the draft code is in scope", draftFiles.any { it.nameWithExtension == "FutaberPostSupport.kt" })
        assertTrue("the あぷ小 upload is in scope", draftFiles.any { it.nameWithExtension == "ToshiakiUpsUpload.kt" })
        val found = draftFiles
            .map { file -> file.nameWithExtension to found(file.text) }
            .filter { it.second > 0 }
            .toMap()
        assertEquals(allowed.mapValues { it.value.first }, found)
    }

    @Test
    fun theRuleFindsTheEarlierCode() {
        assertEquals(1, found("""val limitedText = text.cutText(TOSHIAKI_POST_COMMENT_MAX_CHARS)"""))
        assertEquals(1, found("""toshiakiUpsShiftJisCommentBytes("${'$'}{comment.cutText(1000)} ${'$'}token")"""))
        assertEquals(1, found("""if (length > MAX) { replace(MAX, length, "") }"""))
        assertEquals(1, found("""val s = subject.take(100)"""))
        assertEquals(0, found("""if (length > MAX && length > originalText.length) revertAllChanges()"""))
    }
}
