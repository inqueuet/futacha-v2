package com.valoser.futacha.shared.repo.futaboard

import com.valoser.futacha.shared.model.CatalogPageContent
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.model.ThreadPresence
import com.valoser.futacha.shared.network.ActionRefusedException
import com.valoser.futacha.shared.network.BoardPostingCapabilities
import com.valoser.futacha.shared.network.HttpBoardApi
import com.valoser.futacha.shared.network.NetworkException
import com.valoser.futacha.shared.network.RequestCookie
import com.valoser.futacha.shared.network.aimoge.AimogePromptRequest
import com.valoser.futacha.shared.network.aimoge.AimogePrompts
import com.valoser.futacha.shared.network.futaboard.FUTABOARD_CHECK_PAGE_URL
import com.valoser.futacha.shared.network.futaboard.FutaboardApi
import com.valoser.futacha.shared.network.futaboard.FutaboardPost
import com.valoser.futacha.shared.network.futaboard.FutaboardWriteAnswer
import com.valoser.futacha.shared.network.futaboard.decodeFutaboardCatalog
import com.valoser.futacha.shared.network.futaboard.decodeFutaboardThread
import com.valoser.futacha.shared.network.futaboard.futaboardPostingCapabilities
import com.valoser.futacha.shared.network.validateHttpBoardApiDeletionPassword
import com.valoser.futacha.shared.network.validateHttpBoardApiPostInput
import com.valoser.futacha.shared.network.withRequestCookie
import com.valoser.futacha.shared.repo.BoardRepository
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.site.FUTABOARD_HOST
import com.valoser.futacha.shared.site.canonicalizeBoardUrl
import com.valoser.futacha.shared.site.canonicalizeThreadUrl
import com.valoser.futacha.shared.site.isFutaboardUrl
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.SanitizedAttachment
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlin.time.Clock

internal const val FUTABOARD_CHECK_NOT_PASSED_MESSAGE = "ふたボードの認証が済んでいないため、送っていません"

/**
 * The [BoardRepository] of ふたボード ([com.valoser.futacha.shared.site.FUTABOARD_HOST]). [board] arguments are the site's
 * board addresses. Reads take the site's JSON and hold nothing between them.
 *
 * Writes: the site may first want its check of the person passed (a page with a CAPTCHA), and says so by refusing the
 * write. The check is a cookie of the WebView it was passed in, so each write carries the cookies the WebView has for the
 * site. When it is refused for the check, the page is shown ([AimogePromptRequest.FutaboardCheck]), and once the person
 * says it is passed the write is sent once more: only after that definite refusal, never after a result not known. With
 * no screen to show the page on, nothing is asked and nothing more is sent.
 */
class FutaboardRepository(
    /** The app's Futaba stack, which this repository does not own: closing it leaves [api] as it is. */
    private val api: HttpBoardApi,
    private val cookieRepository: CookieRepository?,
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : BoardRepository {
    private val site: FutaboardApi by lazy { api.futaboard() }

    private fun boardOf(board: String): String =
        board.takeIf(::isFutaboardUrl)?.let { canonicalizeBoardUrl(it) ?: canonicalizeThreadUrl(it)?.canonicalBoardUrl }
            ?.takeIf { it.removeSuffix("/").substringAfterLast('/') != FUTABOARD_HOST }
            ?: throw NetworkException("ふたボードの板のアドレスではありません")

    private fun numberOf(id: String): String =
        id.trim().takeIf { it.isNotEmpty() && it.length <= MAX_NUMBER_CHARS && it.all { c -> c in '0'..'9' } }
            ?: throw NetworkException("ふたボードのレスの番号ではありません")

    override suspend fun getPostingCapabilities(board: String, threadId: String?): BoardPostingCapabilities =
        futaboardPostingCapabilities(boardOf(board).removeSuffix("/").substringAfterLast('/'))

    override suspend fun getCatalog(board: String, mode: CatalogMode): List<CatalogItem> = getCatalogPage(board, mode).items

    /** With when each thread was made: the site says it, and its pictures' names do not (they are not Futaba's times). */
    override suspend fun getCatalogPage(board: String, mode: CatalogMode): CatalogPageContent {
        val boardUrl = boardOf(board)
        val body = site.catalog(boardUrl)
        return withContext(AppDispatchers.parsing) { decodeFutaboardCatalog(body, boardUrl, mode, nowMillis()) }
    }

    /** The opening picture is read with the thread; the site's catalog does not name it. */
    override suspend fun fetchOpImageUrl(board: String, threadId: String): String? = null

    override suspend fun getThread(board: String, threadId: String): ThreadPage {
        val boardUrl = boardOf(board)
        val number = numberOf(threadId)
        val body = site.thread(boardUrl, number)
        return withContext(AppDispatchers.parsing) { decodeFutaboardThread(body, boardUrl, number) }
    }

    override suspend fun getThreadByUrl(threadUrl: String): ThreadPage {
        val thread = threadUrl.takeIf(::isFutaboardUrl)?.let(::canonicalizeThreadUrl) ?: throw NetworkException("ふたボードのスレのアドレスではありません")
        return getThread(thread.canonicalBoardUrl, thread.threadNo)
    }

    /** The thread's own page answers a HEAD as Futaba's does (404 when it is gone); the JSON answers 200 for both. */
    override suspend fun probeThread(threadUrl: String): ThreadPresence {
        val thread = threadUrl.takeIf(::isFutaboardUrl)?.let(::canonicalizeThreadUrl) ?: return ThreadPresence.UNKNOWN
        return api.probeThread(thread.canonicalUrl)
    }

    // ---- Writes. ----

    /** Runs [send] with the cookies the WebView has for the site, or as it is when it has none. */
    private suspend fun <T> withPairs(pairs: List<Pair<String, String>>, send: suspend () -> T): T {
        val (name, value) = pairs.firstOrNull() ?: return send()
        return withRequestCookie(RequestCookie(name, value, host = FUTABOARD_HOST, path = "/")) { withPairs(pairs.drop(1), send) }
    }

    /** A device without a WebView has none: the write then goes as it is, and the site says when it wants more. */
    private suspend fun webViewPairs(): List<Pair<String, String>> =
        runSuspendCatchingPreservingCancellation { cookieRepository?.webViewPairsFor(FUTABOARD_CHECK_PAGE_URL).orEmpty() }
            .onFailure { failure -> Logger.w("FutaboardRepository", "The WebView's cookies were not read: ${failure::class.simpleName}") }
            .getOrDefault(emptyList())

    /** [send], with the site's check passed when it wants one; the text of the answer that took it. */
    private suspend fun write(post: Boolean, send: suspend () -> FutaboardWriteAnswer): String? {
        val page = when (val answer = withPairs(webViewPairs(), send)) {
            is FutaboardWriteAnswer.Taken -> return answer.text
            is FutaboardWriteAnswer.CheckNeeded -> answer.page
        }
        if (!AimogePrompts.ask(AimogePromptRequest.FutaboardCheck(page))) throw notPassed(post)
        // The site's own del page sends the del itself: the person did it there.
        if (page != FUTABOARD_CHECK_PAGE_URL) return null
        return when (val answer = withPairs(webViewPairs(), send)) {
            is FutaboardWriteAnswer.Taken -> answer.text
            is FutaboardWriteAnswer.CheckNeeded -> throw notPassed(post)
        }
    }

    private fun notPassed(post: Boolean): NetworkException =
        if (post) NetworkException(FUTABOARD_CHECK_NOT_PASSED_MESSAGE)
        else ActionRefusedException(FUTABOARD_CHECK_NOT_PASSED_MESSAGE, reason = FUTABOARD_CHECK_NOT_PASSED_MESSAGE)

    override suspend fun voteSaidane(board: String, threadId: String, postId: String) {
        val _ = voteSaidaneResponse(board, threadId, postId)
    }

    override suspend fun voteSaidaneResponse(board: String, threadId: String, postId: String): String {
        val boardUrl = boardOf(board)
        val thread = numberOf(threadId)
        val number = numberOf(postId)
        return write(post = false) { site.vote(boardUrl, thread, number) }.orEmpty()
    }

    override suspend fun requestDeletion(board: String, threadId: String, postId: String, reasonCode: String) {
        val _ = requestDeletionResponse(board, threadId, postId, reasonCode)
    }

    /** The site's del takes no reason ([reasonCode] is Futaba's). */
    override suspend fun requestDeletionResponse(board: String, threadId: String, postId: String, reasonCode: String): String {
        val boardUrl = boardOf(board)
        val thread = numberOf(threadId)
        val number = numberOf(postId)
        return write(post = false) { site.report(boardUrl, thread, number) }.orEmpty()
    }

    @com.valoser.futacha.shared.util.OutcomeOfARequest
    override suspend fun deleteByUser(board: String, threadId: String, postId: String, password: String, imageOnly: Boolean) {
        val _ = deleteByUserResponse(board, threadId, postId, password, imageOnly)
    }

    override suspend fun deleteByUserResponse(board: String, threadId: String, postId: String, password: String, imageOnly: Boolean): String {
        validateHttpBoardApiDeletionPassword(password)
        val boardUrl = boardOf(board)
        val thread = numberOf(threadId)
        val number = numberOf(postId)
        return write(post = false) { site.delete(boardUrl, thread, number, password, imageOnly) }.orEmpty()
    }

    override suspend fun replyToThread(
        board: String, threadId: String, name: String, email: String, subject: String, comment: String, password: String,
        attachment: SanitizedAttachment?, textOnly: Boolean
    ): String? {
        val _ = post(board, FutaboardPost(numberOf(threadId), name, email, subject, comment, password, attachment, textOnly))
        // The answer does not name the reply's own number.
        return null
    }

    override suspend fun createThread(
        board: String, name: String, email: String, subject: String, comment: String, password: String,
        attachment: SanitizedAttachment?, textOnly: Boolean
    ): String? = post(board, FutaboardPost(null, name, email, subject, comment, password, attachment, textOnly))

    private suspend fun post(board: String, post: FutaboardPost): String? {
        validateHttpBoardApiPostInput(post.name, post.email, post.subject, post.comment, post.password, post.attachment?.bytes)
        val boardUrl = boardOf(board)
        return write(post = true) { site.post(boardUrl, post) }
    }

    override fun close() = Unit
    override fun closeAsync(): Job = CompletableDeferred(Unit)
    override suspend fun clearOpImageCache(board: String?, threadId: String?) = Unit
    override suspend fun invalidateCookies(board: String) = Unit

    private companion object {
        const val MAX_NUMBER_CHARS = 18
    }
}
