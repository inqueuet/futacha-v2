package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.text.REGEX_SPACE



private val toshiakiImgBoardUrl = Regex("^https?://img\\.2chan\\.net/b/", RegexOption.IGNORE_CASE)

private val toshiakiMayBoardUrl = Regex("^https?://may\\.2chan\\.net/b/", RegexOption.IGNORE_CASE)

private val toshiakiImgRoleWord = Regex("としあき|スレあき")

private val toshiakiEmptyJapaneseQuote = Regex("「[${REGEX_SPACE}　]*」")

/**
 * Optional destination-specific confirmation requested by the compatibility
 * report. The warning is deliberately opt-in because ordinary quoted text can
 * contain these words in legitimate discussions.
 */
internal fun toshiakiPostDestinationWarning(
    boardUrl: String,
    comment: String,
    enabled: Boolean
): String? {
    if (!enabled) return null
    val warnings = buildList {
        if (toshiakiImgBoardUrl.containsMatchIn(boardUrl) && toshiakiImgRoleWord.containsMatchIn(comment)) {
            add("img板で「としあき」「スレあき」を含む投稿です。投稿先を確認してください。")
        }
        if (toshiakiMayBoardUrl.containsMatchIn(boardUrl) && toshiakiEmptyJapaneseQuote.containsMatchIn(comment)) {
            add("may板で「」を含む投稿です。投稿先を確認してください。")
        }
    }
    return warnings.takeIf { it.isNotEmpty() }?.joinToString("\n")
}
