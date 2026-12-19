package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.ClassicReplyDraft
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A form that could not read its stored draft saves only the fields the person edited, over what is stored now. */
class ToshiakiDraftOverUnreadStoredTest {
    private val stored = ClassicReplyDraft(
        tabKey = "t", name = "名前", email = "sage", subject = "件名", comment = "保存してあった本文",
        attachmentUri = "compat/attachment/a.png", attachmentIsHandwriting = true, deleteKey = "key", updatedAtEpochMillis = 1L
    )
    private val form = ClassicReplyDraft(tabKey = "t", name = "新しい名前", updatedAtEpochMillis = 2L)

    @Test fun oneEditedFieldReplacesOnlyItself() {
        val merged = toshiakiDraftOverUnreadStored(stored, form, setOf(ToshiakiPostDraftField.NAME))
        assertEquals(stored.copy(name = "新しい名前", updatedAtEpochMillis = 2L), merged)
        // Saved again and again: the same draft.
        assertEquals(merged, toshiakiDraftOverUnreadStored(merged, form, setOf(ToshiakiPostDraftField.NAME)))
    }

    @Test fun everyFieldIsTheFormsOnlyWhenEdited() {
        val full = ClassicReplyDraft(tabKey = "t", name = "n", email = "e", subject = "s", comment = "c",
            attachmentUri = "compat/attachment/b.png", attachmentIsHandwriting = false, deleteKey = "d", updatedAtEpochMillis = 3L)
        for (field in ToshiakiPostDraftField.entries) {
            // The body typed before the stored one was read goes after it; the others replace the stored field.
            val merged = toshiakiDraftOverUnreadStored(stored, full, setOf(field))
            val changed = buildList {
                if (merged.name != stored.name) add(ToshiakiPostDraftField.NAME)
                if (merged.email != stored.email) add(ToshiakiPostDraftField.EMAIL)
                if (merged.subject != stored.subject) add(ToshiakiPostDraftField.SUBJECT)
                if (merged.comment != stored.comment) add(ToshiakiPostDraftField.COMMENT)
                if (merged.deleteKey != stored.deleteKey) add(ToshiakiPostDraftField.DELETE_KEY)
                if (merged.attachmentUri != stored.attachmentUri || merged.attachmentIsHandwriting != stored.attachmentIsHandwriting) {
                    add(ToshiakiPostDraftField.ATTACHMENT)
                }
            }
            assertEquals(listOf(field), changed, field.name)
        }
    }

    @Test fun aBodyTypedBeforeTheReadGoesAfterTheStoredOne() {
        val typed = form.copy(comment = "追記")
        assertEquals("保存してあった本文\n追記", toshiakiDraftOverUnreadStored(stored, typed, setOf(ToshiakiPostDraftField.COMMENT)).comment)
        // A form that already holds the stored body (and more) is taken as it is.
        val whole = form.copy(comment = "保存してあった本文\n追記")
        assertEquals(whole.comment, toshiakiDraftOverUnreadStored(stored, whole, setOf(ToshiakiPostDraftField.COMMENT)).comment)
    }

    @Test fun nothingStoredTakesTheFormAndAnEmptyDraftIsNotKept() {
        assertEquals(form, toshiakiDraftOverUnreadStored(null, form, setOf(ToshiakiPostDraftField.NAME)))
        assertFalse(ClassicReplyDraft(tabKey = "t", updatedAtEpochMillis = 1L).holdsAnything())
        assertTrue(ClassicReplyDraft(tabKey = "t", attachmentUri = "compat/attachment/a.png", updatedAtEpochMillis = 1L).holdsAnything())
    }
}
