package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What waits for another app without a limit of its own is listed here. Every other call of `outsideCall` says how long
 * it waits (the parameter has no default): the pick of an MHT file and the window of a saved page waited for ever for an
 * app that had stopped answering. And the form that waits for the end of its work (`outsideWork`) is only for work that
 * must not overlap the next: the imports of a model and of a video used it to take a document in, so one stuck read kept
 * the person from picking again; they take it through `outsideRead`.
 */
class OutsideWaitArchitectureTest {
    @Test fun onlyTheListedWaitWithoutALimit() {
        val found = ProductionCode.files.filter { it.nameWithExtension != "OutsideDocuments.kt" }
            .flatMap { file -> unlimited(file.text).map { "${file.nameWithExtension}: $it" } }.groupingBy { it }.eachCount()
        assertEquals("calls of another app without a limit", KEPT, found)
    }

    @Test fun theRuleFindsTheEarlierImports() {
        val earlier = """
            active = scope.launch {
                val _ = com.valoser.futacha.shared.util.outsideWork {
                    request.store.import(request.model, request.permit) { open(resolver, uri) }
                }.getOrThrow()
            }
            val picked = outsideCall(OutsideWait.UntilCancelled) { read(resolver, uri) { it.readBytes() } }
            // outsideWork { in a comment }
            val asked = outsideCall(OUTSIDE_QUESTION_WAIT) { query(resolver, uri, null) { it.count } }
        """.trimIndent()
        assertEquals(listOf("outsideWork", "UntilCancelled"), unlimited(earlier))
    }

    private companion object {
        /** The files that may, and why. */
        val KEPT = mapOf(
            // One copy of a video into the gallery, shown as being saved; the row it makes is removed or kept at its end.
            "PhotoLibrary.kt: outsideWork" to 1,
            // The replacing of a document the person chose, and the rescue of its earlier content: the next one must not
            // begin before the record of this one is ended.
            "ChosenDocumentAndroid.kt: outsideWork" to 2,
        )

        private val WAITS = Regex("""\b(outsideWork)\s*(?:<[^>]*>)?\s*[({]|\b(UntilCancelled)\b""")

        fun unlimited(source: String): List<String> =
            WAITS.findAll(blankCommentsAndStrings(source)).map { it.groupValues[1].ifEmpty { it.groupValues[2] } }.toList()
    }
}
