package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * `AppStateStore.boards` and `history` give nothing while they cannot be read, so that a screen does not take an empty list for
 * the person's. A one-shot read of it therefore waited for ever: work that needs them once uses `readBoards()` or `readHistory()`,
 * which fails then. And a failure of work nobody asked for is told by `tellFailure`, which some screen of every mode shows
 * (`lastStorageError`, called "told" for months, had no reader left).
 */
class ReadBoardsArchitectureTest {
    private val oneShot = Regex("""\b(?:\w*[sS]tateStore|modern\w*|injectedAppStateStore)\s*\??\.\s*(?:boards|history)\s*\??\.\s*first\s*[({]""")

    private fun found(code: String) = oneShot.findAll(blankCommentsAndStrings(code)).count()

    @Test fun theBoardsAreReadOnceOnlyThroughReadBoards() {
        val all = ProductionCode.files.filter { it.extension == "kt" }.filter { found(it.text) > 0 }.map { it.path }
        assertEquals("a one-shot read of boards that waits for ever when they cannot be read", emptyList<String>(), all)
    }

    @Test fun aFailureToTellIsShownByTheActivityOfEveryMode() {
        val shown = ProductionCode.files.filter { it.extension == "kt" && "failureToTell.collect" in blankCommentsAndStrings(it.text) }
            .map { it.nameWithExtension }
        assertEquals(listOf("MainActivity.kt"), shown)
    }

    @Test fun theRuleSeesTheForms() {
        assertEquals(1, found("val b = stateStore.boards.first()"))
        assertEquals(1, found("val b = appStateStore.boards\n    .first { it.isNotEmpty() }"))
        assertEquals(1, found("val h = modernStore?.history?.first()"))
        assertEquals(1, found("val h = stateStore.history.first()"))
        assertEquals(0, found("val b = stateStore.readBoards()"))
        assertEquals(0, found("val h = modernStore?.readHistory()"))
        assertEquals(0, found("val b = compat.boards.first()"))
    }
}
