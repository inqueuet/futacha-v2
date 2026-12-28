package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.network.ArchiveSearchScope
import com.valoser.futacha.shared.network.ArchiveSearchItem
import com.valoser.futacha.shared.network.offersOtherArchives

internal fun normalizePastThreadSearchQuery(query: String): String = query.trim()

internal fun buildPastThreadSearchDialogInitialQuery(
    archiveSearchQuery: String,
    searchQuery: String
): String {
    return archiveSearchQuery.ifBlank { searchQuery }
}

internal data class PastThreadSearchStartState(
    val normalizedQuery: String,
    val scope: ArchiveSearchScope?,
    val shouldShowDialog: Boolean = false,
    val shouldShowSheet: Boolean = true
)

internal fun buildPastThreadSearchStartState(
    query: String,
    scope: ArchiveSearchScope?
): PastThreadSearchStartState {
    return PastThreadSearchStartState(
        normalizedQuery = normalizePastThreadSearchQuery(query),
        scope = scope
    )
}

internal data class PastThreadSearchSheetState(
    val nextGeneration: Long,
    val shouldShowSheet: Boolean = false,
    val shouldClearRunningJob: Boolean = true
)

internal fun dismissPastThreadSearchSheet(currentGeneration: Long): PastThreadSearchSheetState {
    return PastThreadSearchSheetState(nextGeneration = currentGeneration + 1L)
}

internal data class PastThreadSearchSelectionState(
    val sheetState: PastThreadSearchSheetState,
    val selectedCatalogItem: CatalogItem
)

internal fun selectPastThreadSearchItem(
    currentGeneration: Long,
    item: ArchiveSearchItem
): PastThreadSearchSelectionState {
    return PastThreadSearchSelectionState(
        sheetState = dismissPastThreadSearchSheet(currentGeneration),
        selectedCatalogItem = archiveSearchItemToCatalogItem(item)
    )
}

internal fun buildPastThreadSearchErrorMessage(error: Throwable): String {
    return error.message ?: "検索に失敗しました"
}

internal fun buildPastThreadSearchIdleMessage(): String {
    return "スレタイまたはスレNo.を入力するとここに候補が表示されます。"
}

internal fun buildPastThreadSearchEmptyMessage(): String {
    return "一致する過去スレが見つかりません"
}

internal fun buildPastThreadSearchNoticeTitle(): String {
    return "過去ログ検索の注意"
}

/**
 * What a past-log answer shows, the same in every mode (`PastThreadSearchAnswerTableTest` tries each mode from one
 * table): found rows with a note when some places did not answer, "none found" only when every place answered, and
 * otherwise a message with a retry.
 */
internal sealed interface PastThreadSearchShown {
    data class Rows(val items: List<ArchiveSearchItem>, val note: String?) : PastThreadSearchShown
    data object NoneFound : PastThreadSearchShown
    data class Retry(val message: String) : PastThreadSearchShown
}

internal fun pastThreadSearchShown(answer: com.valoser.futacha.shared.network.ArchiveSearchAnswer): PastThreadSearchShown =
    when (answer) {
        is com.valoser.futacha.shared.network.ArchiveSearchAnswer.Found -> PastThreadSearchShown.Rows(
            answer.items,
            answer.unanswered.takeIf { it.isNotEmpty() }?.let { "問い合わせできなかった保存先があります（${it.joinToString("、")}）" }
        )
        com.valoser.futacha.shared.network.ArchiveSearchAnswer.NoneFound -> PastThreadSearchShown.NoneFound
        is com.valoser.futacha.shared.network.ArchiveSearchAnswer.Unknown -> PastThreadSearchShown.Retry(
            "見つかりませんでしたが、問い合わせできなかった保存先があります（${answer.unanswered.joinToString("、")}）"
        )
        is com.valoser.futacha.shared.network.ArchiveSearchAnswer.Failed -> PastThreadSearchShown.Retry(
            if (answer.error is kotlin.coroutines.cancellation.CancellationException) "過去ログ検索がタイムアウトしました"
            else buildPastThreadSearchErrorMessage(answer.error)
        )
    }

/** The notice of a board's past-log search: an あいもげ board asks only its own archive, so it tells only that. */
internal fun pastThreadSearchNoticeMessages(scope: ArchiveSearchScope?): List<String> =
    if (scope.offersOtherArchives()) buildPastThreadSearchNoticeMessages() else listOf(AIMOGE_PAST_SEARCH_NOTICE)

internal const val AIMOGE_PAST_SEARCH_NOTICE = "あいもげの公式過去ログを検索します。"

private fun buildPastThreadSearchNoticeMessages(): List<String> {
    return listOf(
        "対応板は限られています。",
        "レス数100未満のスレは保存されません（見つからない時は、ふたポ・ふたばフォレストの結果を補います）。",
        "保存時刻や反映時間は保証されません。",
        "見つからない場合は未保存または未対応の可能性があります。"
    )
}

internal fun archiveSearchItemToCatalogItem(item: ArchiveSearchItem): CatalogItem {
    return CatalogItem(
        id = item.threadId,
        threadUrl = item.htmlUrl,
        title = item.title,
        thumbnailUrl = item.threadThumbUrl,
        fullImageUrl = item.threadThumbUrl,
        replyCount = item.replyCount
    )
}
