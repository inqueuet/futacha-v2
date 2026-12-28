package com.valoser.futacha.shared.classic

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Text that opens the reply screen (a quick quote, a quote of chosen lines) never loses an unsent body: it goes after
 * it, and only the person's own choice ("上書き", 「消して引用だけにする」) takes it away. Before, the quick quote replaced the body and kept the
 * picture, so the words were gone and the picture meant for another reply went with the quote.
 */
class OpeningTextKeepsUnsentDraftTest {
    private val unsent = ClassicReplyDraft("tab", name = "名前", email = "sage", subject = "題", comment = "まだ送っていない本文",
        attachmentUri = "picture", attachmentIsHandwriting = false, deleteKey = "key", updatedAtEpochMillis = 5L)

    @Test
    fun aQuickQuoteGoesAfterTheUnsentBodyAndEveryOtherFieldStays() {
        val opened = classicDraftWithOpeningText(unsent, "tab", ">引用\n", ClassicOpeningTextPlacement.AFTER_UNSENT_TEXT, 9L)
        assertEquals(unsent.copy(comment = "まだ送っていない本文\n>引用\n", updatedAtEpochMillis = 9L), opened)
    }

    @Test
    fun withNoBodyTheTextIsTheBodyAndOnlyTheChoiceReplaces() {
        assertEquals(ClassicReplyDraft("tab", comment = ">引用\n", updatedAtEpochMillis = 9L),
            classicDraftWithOpeningText(null, "tab", ">引用\n", ClassicOpeningTextPlacement.AFTER_UNSENT_TEXT, 9L))
        val blank = unsent.copy(comment = " \n")
        assertEquals(">引用\n", classicDraftWithOpeningText(blank, "tab", ">引用\n", ClassicOpeningTextPlacement.AFTER_UNSENT_TEXT, 9L).comment)
        assertEquals(unsent.copy(comment = ">引用\n", updatedAtEpochMillis = 9L),
            classicDraftWithOpeningText(unsent, "tab", ">引用\n", ClassicOpeningTextPlacement.REPLACING_BY_THE_PERSONS_CHOICE, 9L))
    }

    @Test
    fun aNewWritingTakesNeitherTheTitleNorThePictureOfTheOldOne() {
        assertEquals(unsent.copy(subject = "", comment = ">引用\n", attachmentUri = null, updatedAtEpochMillis = 9L),
            classicDraftWithOpeningText(unsent.copy(attachmentIsHandwriting = true), "tab", ">引用\n", ClassicOpeningTextPlacement.NEW_WRITING_BY_THE_PERSONS_CHOICE, 9L))
    }
}
