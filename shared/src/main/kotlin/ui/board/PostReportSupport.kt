package com.valoser.futacha.shared.ui.board

import androidx.compose.runtime.compositionLocalOf
import com.valoser.futacha.shared.classic.*
import com.valoser.futacha.shared.model.Post
import com.valoser.futacha.shared.network.isInqueuetArchiveUrl
import com.valoser.futacha.shared.ui.toshiaki.toCompatUserMessage
import kotlinx.coroutines.CancellationException
import kotlin.time.Clock

internal val LocalDelPostAndNg = compositionLocalOf<((Post) -> Unit)?> { null }

/** A local post-only rule never hides every post by the same person. */
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun registerReportedPostNg(store: ClassicStore, tabKey: String, postNo: String) {
    require(tabKey.isNotBlank() && tabKey != "*") { "対象のスレッドを確認できませんでした" }
    val kind = ClassicNgKind.THREAD_POST_NO
    check(store.upsertNgRule(ClassicNgRule(id = classicNgRuleId(kind, tabKey, postNo), kind = kind,
        scopeKey = tabKey, normalizedValue = postNo, createdAtEpochMillis = Clock.System.now().toEpochMilliseconds()))) {
        "このレスのNGを保存できませんでした"
    }
}

/** No wildcard and no implicit tab creation: the canonical thread URL is an independently validated post-only scope. */
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun registerReportedThreadPostNg(
    store: ClassicStore, board: com.valoser.futacha.shared.model.BoardSummary, threadId: String, postNo: String
) {
    // Futaba's and あいもげ's alike: read as Futaba's only, the NG of an あいもげ post was always refused after its report.
    val url = com.valoser.futacha.shared.site.storeCanonicalBoardUrlOf(board.url)
        ?.let { com.valoser.futacha.shared.site.siteThreadUrlOnBoard(it, threadId) }
        ?.let { com.valoser.futacha.shared.site.canonicalizeSiteThreadUrl(it)?.canonicalUrl }
        ?: error("対象のスレッドを確認できませんでした")
    require(postNo.isNotBlank() && postNo.all(Char::isDigit)) { "対象のレスを確認できませんでした" }
    store.importModernBoards(listOf(board))
    registerReportedPostNg(store, url, postNo)
}

@com.valoser.futacha.shared.util.OutcomeOfARequest
internal suspend fun sendReportAndOptionalNg(
    alsoNg: Boolean,
    send: suspend () -> Unit,
    registerNg: suspend () -> Unit
): String = sendReportAndOptionalNgOutcome(alsoNg, send, registerNg).text

/** The report's words, and whether everything asked for succeeded (ふたちゃ shows a success as a snackbar). */
internal class ReportOutcome(val text: String, val succeeded: Boolean)

@com.valoser.futacha.shared.util.OutcomeOfARequest
internal suspend fun sendReportAndOptionalNgOutcome(
    alsoNg: Boolean,
    send: suspend () -> Unit,
    registerNg: suspend () -> Unit,
    /** What the NG hides, in the words of the outcome. */
    ngOf: String = "このレス"
): ReportOutcome {
    suspend fun result(block: suspend () -> Unit): Throwable? = try { block(); null }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { error }
    val sendError = result(send)
    val registered = if (alsoNg) result(registerNg) == null else false
    val sendLabel = "削除依頼"
    return ReportOutcome(succeeded = sendError == null && (!alsoNg || registered), text = buildString {
        if (sendError == null) {
            append("${sendLabel}を送信しました。")
        } else if (com.valoser.futacha.shared.network.actionResultIsUnknown(sendError)) {
            // Perhaps taken: told as "could not be sent", the person sent it again.
            append("${sendLabel}を送信しましたが、結果を確認できませんでした。スレッドを再読み込みして確認してください。")
        } else {
            // Keep the specific reason (404/410, timeout, offline) like the report-only path does.
            val base = "${sendLabel}を送信できませんでした"
            val reason = sendError.toCompatUserMessage(base)
            append(if (reason.startsWith(base)) "$reason。" else "$base（$reason）。")
        }
        if (alsoNg) append(if (registered) "\n${ngOf}をNGに登録しました。" else "\nNGの登録に失敗しました。")
    })
}

/** The DEL confirmation's body. */
internal fun futachaReportConfirmationBody(postNo: String, alsoNgThread: Boolean = false): String =
    "No.$postNo をふたば☆ちゃんねるの掲示板管理者へ削除依頼します。" +
        if (alsoNgThread) "\n同時にNGスレッドに登録し、この板のカタログで隠します。" else ""

internal enum class DelAndNgGate { PROCEED, BUSY, ARCHIVE_READ_ONLY }

/** "DEL依頼＋NG" must pass the same gates as the plain DEL request (writable board, no other action running). */
internal fun resolveDelAndNgGate(boardUrl: String, actionInProgress: Boolean): DelAndNgGate = when {
    isInqueuetArchiveUrl(boardUrl) -> DelAndNgGate.ARCHIVE_READ_ONLY
    actionInProgress -> DelAndNgGate.BUSY
    else -> DelAndNgGate.PROCEED
}
