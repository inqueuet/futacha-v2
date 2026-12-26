package com.valoser.futacha.shared.ui.board

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Audit 2026-12-08 G12: when the first of several chosen pictures could not be read, the next one moved up and became
 * the first (the attachment) with only 「添付ファイルが読み込めません」 said. The message now names the one used first.
 */
class MultiplePickReadMessageTest {
    @Test fun everyPictureReadSaysNothing() {
        assertNull(multiplePickReadMessage(listOf(true, true, true)))
    }

    @Test fun aLaterPictureNotReadIsToldAsBefore() {
        assertEquals(ATTACHMENT_LOAD_FAILURE_MESSAGE, multiplePickReadMessage(listOf(true, false, true)))
    }

    @Test fun aFirstPictureNotReadNamesTheOneUsedFirst() {
        assertEquals(
            "$ATTACHMENT_LOAD_FAILURE_MESSAGE。1枚目を読めなかったので、2枚目を1枚目として使います",
            multiplePickReadMessage(listOf(false, true, true))
        )
        assertEquals(
            "$ATTACHMENT_LOAD_FAILURE_MESSAGE。1枚目を読めなかったので、3枚目を1枚目として使います",
            multiplePickReadMessage(listOf(false, false, true))
        )
    }

    /** External review 2026-12-08: the notice the receiver puts before its own message (both parts kept). */
    @Test fun theNoticeJoinsTheReadMessageAndTheLimit() {
        assertNull(multiplePickNotice(listOf(true, true), chosen = 2, maxCount = 4))
        // Chosen before the app ended: only the first is taken, and whatever is left out is said.
        assertNull(multiplePickAfterTheEndNotice(firstRead = true, chosen = 1))
        assertEquals(true, multiplePickAfterTheEndNotice(firstRead = true, chosen = 3)?.contains("2枚目からは使いません"))
        assertEquals(ATTACHMENT_LOAD_FAILURE_MESSAGE, multiplePickAfterTheEndNotice(firstRead = false, chosen = 1))
        assertEquals(true, multiplePickAfterTheEndNotice(firstRead = false, chosen = 3)?.contains("もう一度選んで"))
        assertEquals("選べるのは2枚までです。先の2枚を使います", multiplePickNotice(listOf(true, true), chosen = 5, maxCount = 2))
        assertEquals(
            "$ATTACHMENT_LOAD_FAILURE_MESSAGE。1枚目を読めなかったので、2枚目を1枚目として使います。選べるのは2枚までです。先の2枚を使います",
            multiplePickNotice(listOf(false, true), chosen = 3, maxCount = 2)
        )
    }

    @Test fun noPictureReadIsToldAsBefore() {
        assertEquals(ATTACHMENT_LOAD_FAILURE_MESSAGE, multiplePickReadMessage(listOf(false, false)))
    }
}
