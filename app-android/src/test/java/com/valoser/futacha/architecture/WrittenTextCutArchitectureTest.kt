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
 * The rule: in the code that keeps and sends drafts (a file named for a draft or a post), a cut (`cutText`, a mode's
 * `…TakeChars`, `take`, `substring`) of a subject, comment, title, name or mail is listed in [allowed] with why. A new
 * one fails here.
 */
class WrittenTextCutArchitectureTest {
    private val cut = Regex(
        """(?<![\w])(?:comment|subject|title|name|mail)\??\s*\.\s*(?:cutText|\w+TakeChars|take|substring)\s*\(""",
        RegexOption.IGNORE_CASE
    )

    /** File to the number of cuts there and why they may lose text. */
    private val allowed: Map<String, Pair<Int, String>> = emptyMap()

    private val draftFiles by lazy {
        ProductionCode.files.filter { file -> listOf("Draft", "Post").any { it in file.nameWithExtension } }
    }

    @Test
    fun aDraftsWordsAreCutOnlyWhereListed() {
        assertTrue("the draft code is in scope", draftFiles.any { it.nameWithExtension == "FutaberPostSupport.kt" })
        val found = draftFiles
            .map { file -> file.nameWithExtension to cut.findAll(blankCommentsAndStrings(file.text)).count() }
            .filter { it.second > 0 }
            .toMap()
        assertEquals(allowed.mapValues { it.value.first }, found)
    }
}
