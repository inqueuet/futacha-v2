package com.valoser.futacha.shared.ui

import com.valoser.futacha.shared.service.HistoryRefresher

/** A history refresh read only some of its threads: the rest show what they showed before. */
internal class HistoryRefreshPartlyFailedException(result: HistoryRefresher.RefreshResult) :
    IllegalStateException(historyRefreshPartlyFailedMessage(result))

internal fun historyRefreshPartlyFailedMessage(result: HistoryRefresher.RefreshResult): String =
    "履歴を更新しました" + result.leftAsTheyWere?.let { "（$it）" }.orEmpty()

/** What a run that ended normally did not refresh, in every mode's words; null when it read every thread it was to ask. */
internal val HistoryRefresher.RefreshResult.leftAsTheyWere: String?
    get() = listOfNotNull(
        failedThreads.takeIf { it > 0 }?.let { "${totalThreads}件中${it}件は取得できませんでした" },
        notReached.takeIf { it > 0 }?.let { "${it}件は確認できていません" }
    ).joinToString("、").ifEmpty { null }

/** What a screen of ふたちゃ says of a refresh that ended with [error]. */
internal fun historyRefreshFailureMessage(error: Throwable): String =
    if (error is HistoryRefreshPartlyFailedException) error.message.orEmpty()
    else "履歴の更新に失敗しました: ${error.message ?: "不明なエラー"}"
