package com.valoser.futacha.shared.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The text of a masked field (a password, an API key, a delete key) under a limit of [maxUnits]. An edit over the limit
 * is refused whole, never cut (as `fieldEdit`), and, because the person cannot see the masked text, the refusal is kept
 * and told ([refusal]) until the field is edited again within the limit: a refused paste left the earlier text in place,
 * unseen, and a save went on with it (an API key kept its old value). A screen saves nothing while [refused]. The text is
 * kept only in memory and is never logged or put into saved state.
 */
@Stable
internal class MaskedInput(val maxUnits: Int, initial: String = "") {
    var text: String by mutableStateOf(initial)
        private set

    /**
     * What the field shows: empty while [refused], so that entering anything, even the text kept before, is an edit
     * that ends the refusal (a field reports no edit when it is given the text it already shows, and the person,
     * who cannot see the masked text, would be left with a refusal no entry clears). [text] keeps what was there.
     */
    val shown: String get() = maskedShown(text, refused)

    /** True from a refused edit until the next edit within the limit, or [clear]. */
    var refused: Boolean by mutableStateOf(false)
        private set

    fun edit(edited: String) {
        val answer = maskedEdit(text, edited, maxUnits)
        text = answer.text
        refused = answer.refused
    }

    fun clear() {
        text = ""
        refused = false
    }

    /** What to show under the field while [refused]. */
    val refusal: String?
        get() = if (refused) maskedInputRefusal(maxUnits) else null
}

/** An edit of a masked field: the text to keep, and whether the edit was refused (to be told, see [MaskedInput]). */
internal data class MaskedEdit(val text: String, val refused: Boolean)

/** [edited] when it fits in [maxUnits], else [previous] and refused: for a masked field whose text is kept elsewhere. */
internal fun maskedEdit(previous: String, edited: String, maxUnits: Int): MaskedEdit =
    if (edited.length <= maxUnits) MaskedEdit(edited, refused = false) else MaskedEdit(previous, refused = true)

/** What a masked field shows: empty while its last edit is refused (see [MaskedInput.shown]). */
internal fun maskedShown(text: String, refused: Boolean): String = if (refused) "" else text

/** The notice of a refused edit of a masked field: the limit, and that nothing of it was taken. */
internal fun maskedInputRefusal(maxUnits: Int): String =
    "長すぎるため受け付けませんでした（${maxUnits}文字まで）。入力し直してください。"
