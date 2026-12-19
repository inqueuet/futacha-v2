package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.network.HttpBoardApi
import com.valoser.futacha.shared.network.NetworkException
import com.valoser.futacha.shared.network.PostKind
import com.valoser.futacha.shared.network.PostResultUnknownException
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.FakeHttpScope
import com.valoser.futacha.shared.network.http.testing.FakeResponse
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.repo.aimoge.AimogeUnconfirmedWriteException
import com.valoser.futacha.shared.ui.board.catalog.buildCreateThreadFailureMessage
import com.valoser.futacha.shared.ui.board.thread.buildThreadActionFailureMessage
import com.valoser.futacha.shared.ui.board.thread.futachaReplyFailureMessage
import com.valoser.futacha.shared.ui.ftutter.ftutterPostFailureToast
import com.valoser.futacha.shared.ui.futaber.futaberPostFailedAwayNotice
import com.valoser.futacha.shared.ui.futaber.futaberPostFailureMessage
import com.valoser.futacha.shared.ui.toshiaki.toshiakiPostFailureMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A Futaba post whose result is not known (sent, then no answer, cut, unreadable, a server error, or a page that says
 * neither yes nor no) is sent once, comes back as [PostResultUnknownException], and every mode shows that it is not
 * known (never that it failed, never the cookie offer); a refusal, a failed preparation and an acceptance are not taken
 * for it. Over the real [HttpBoardApi] and an in-process server; nothing reaches a real site.
 */
class PostResultUnknownTest {
    private val form = """<form id="fm"><input name="resto" value="123"><input name="mode" value="regist"><input name="chrenc" value="UTF-8"><input name="hash" value="server-hash"><input name="ptua" value="1"><input name="email"><textarea name="com"></textarea><input name="pwd"></form>"""

    private enum class Ending { Accepted, Refused, Unknown }

    /** One answer of the server to the post (or to its preparation), and how the post must end. */
    private class Answer(val what: String, val ending: Ending, val posts: Int, val prepare: Boolean = true, val toPost: FakeHttpScope.() -> FakeResponse)

    private val answers = listOf(
        Answer("the connection cut after the request", Ending.Unknown, 1) { fail(IOException("connection reset")) },
        Answer("a body cut part way", Ending.Unknown, 1) { respondStream(failingSource(IOException("connection lost")), status = 200) },
        Answer("HTTP 500", Ending.Unknown, 1) { respond("<html><body>Internal Server Error</body></html>", status = 500) },
        Answer("HTTP 502", Ending.Unknown, 1) { respond("Bad Gateway", status = 502) },
        // Its words would offer the cookie screen, were it taken for a refusal.
        Answer("HTTP 500 whose page speaks of cookies", Ending.Unknown, 1) {
            respond("<html><body>Cookieを有効にしてください</body></html>", status = 500)
        },
        Answer("HTTP 503", Ending.Unknown, 1) { respondError(503) },
        Answer("HTTP 504", Ending.Unknown, 1) { respondError(504) },
        Answer("a page with neither a success nor a refusal", Ending.Unknown, 1) { respond("<html><body><p>hello</p></body></html>") },
        Answer("a refusal", Ending.Refused, 1) {
            respond("""{"status":"error","message":"書き込み規制中です"}""", headers = mapOf("Content-Type" to "application/json; charset=UTF-8"))
        },
        Answer("HTTP 403", Ending.Refused, 1) { respond("Forbidden", status = 403) },
        Answer("a failed preparation", Ending.Refused, 0, prepare = false) { respondError(503) },
        Answer("an acceptance", Ending.Accepted, 1) {
            respond("""{"status":"ok","thisno":124,"resto":"123"}""", headers = mapOf("Content-Type" to "application/json; charset=UTF-8"))
        },
    )

    private val unknownTexts = setOf(FUTABA_REPLY_RESULT_UNKNOWN_MESSAGE, FUTABA_NEW_THREAD_RESULT_UNKNOWN_MESSAGE)

    /** What each mode shows for [error] (ふたったー風 and ふたばー風 wrap the failure as they do when they send). */
    private fun shown(error: Throwable, kind: PostKind): Map<String, String> {
        val prefix = if (kind == PostKind.Reply) "返信の送信に失敗しました" else "スレッド作成に失敗しました"
        val wrapped = IllegalStateException(buildThreadActionFailureMessage(prefix, error), error)
        return buildMap {
            if (kind == PostKind.Reply) put("ふたちゃ (reply)", futachaReplyFailureMessage(error))
            else put("ふたちゃ (new thread)", buildCreateThreadFailureMessage(error))
            put("としあき", toshiakiPostFailureMessage(error, isBuild = kind == PostKind.NewThread))
            put("ふたったー風", ftutterPostFailureToast(wrapped).text)
            put("ふたばー風", futaberPostFailureMessage(wrapped))
            put("ふたばー風 (screen gone)", futaberPostFailedAwayNotice(wrapped))
        }
    }

    @Test fun everyAnswerEndsAsItMustInEveryMode() = runBlocking {
        val met = HashMap<Ending, Int>()
        for (answer in answers) for (kind in PostKind.entries) {
            var posts = 0
            val fake = FakeHttp(HttpStack.OkHttp) { request ->
                if (request.method == "GET") {
                    if (answer.prepare) respond(form, headers = mapOf("Content-Type" to "text/html; charset=UTF-8")) else answer.toPost(this)
                } else {
                    posts++
                    answer.toPost(this)
                }
            }
            val where = "${answer.what}, $kind"
            val error = try {
                val api = HttpBoardApi(fake.http)
                if (kind == PostKind.NewThread) api.createThread("https://may.2chan.net/b/", "", "", "", "draft", "key", null, true)
                else api.replyToThread("https://may.2chan.net/b/", "123", "", "", "", "draft", "key", null, true)
                null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                failure
            } finally {
                fake.close()
            }
            // Sent once at most: a post is never sent again by itself.
            assertEquals(answer.posts, posts, "$where: posts")
            val ending = when {
                error == null -> Ending.Accepted
                postFailureOf(error) is PostFailure.Unknown -> Ending.Unknown
                else -> Ending.Refused
            }
            assertEquals(answer.ending, ending, "$where: ${error?.let { "${it::class.simpleName}: ${it.message}" }}")
            met.merge(ending, 1, Int::plus)
            if (error == null) continue
            assertTrue(error is NetworkException, "$where: ${error::class}")
            val unknown = error as? PostResultUnknownException
            if (ending == Ending.Unknown) assertEquals(kind, unknown?.kind, where)
            val expected = when (kind) {
                PostKind.Reply -> FUTABA_REPLY_RESULT_UNKNOWN_MESSAGE
                PostKind.NewThread -> FUTABA_NEW_THREAD_RESULT_UNKNOWN_MESSAGE
            }
            for ((mode, text) in shown(error, kind)) {
                if (ending == Ending.Unknown) {
                    assertEquals(expected, text, "$where in $mode")
                } else {
                    assertFalse(text in unknownTexts, "$where in $mode: a refusal shown as unknown")
                }
            }
            // Nothing in the cookies to set right for a post that was not refused.
            if (ending == Ending.Unknown) assertFalse(shouldOfferCookieManagerForPostingFailure(error), where)
        }
        // Zero is not a pass: each ending was met.
        assertEquals(Ending.entries.toSet(), met.keys, "endings met: $met")
    }

    @Test fun aimogesUnconfirmedWriteIsUnknownInItsOwnWords() {
        val error = AimogeUnconfirmedWriteException("書き込みの結果を確認できませんでした（再送しても二重になりません）")
        assertEquals(PostFailure.Unknown(error, error.message.orEmpty()), postFailureOf(error))
        val wrapped = IllegalStateException("返信の送信に失敗しました", error)
        assertEquals(error.message, futaberPostFailureMessage(wrapped))
        assertEquals(error.message, toshiakiPostFailureMessage(error, isBuild = false))
    }

    @Test fun anUnknownResultIsFoundDeepInItsCauses() {
        var error: Throwable = PostResultUnknownException(PostKind.Reply, "x")
        repeat(10) { error = IllegalStateException("wrapped $it", error) }
        assertTrue(postFailureOf(error) is PostFailure.Unknown)
        assertTrue(postFailureOf(IllegalStateException("x", NetworkException("refused"))) is PostFailure.Refused)
    }

    private fun failingSource(error: Throwable) = object : okio.Source {
        override fun read(sink: okio.Buffer, byteCount: Long): Long = throw error
        override fun timeout() = okio.Timeout.NONE
        override fun close() {}
    }
}
