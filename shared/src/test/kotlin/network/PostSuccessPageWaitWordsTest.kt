package com.valoser.futacha.shared.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * External review 12-07: a non-ajax success page says 「書きこみました」 and also 「しばらくお待ち下さい」 or 「数秒」. Those words
 * are on the error list and were checked first, so the post was reported as failed (and might be sent again). A clear
 * success page now wins over them; a real refusal word still makes the page a failure.
 */
class PostSuccessPageWaitWordsTest {
    private val successPage = """
        <html><head><META HTTP-EQUIV="refresh" content="1;URL=res/123456.htm"></head>
        <body>書きこみました。<br>画面を切り替えるまでしばらくお待ち下さい。数秒で切り替わります</body></html>
    """.trimIndent()

    @Test fun aSuccessPageWithWaitWordsIsASuccess() {
        assertTrue(isHttpBoardApiClearSuccessPage(successPage))
        assertTrue(isSuccessfulHttpBoardApiPostResponse(successPage))
        assertNull(resolveHttpBoardApiPostResponseOrThrow(HttpBoardApiPostResponseMode.REPLY, successPage, "test"))
        assertEquals("123456", resolveHttpBoardApiPostResponseOrThrow(HttpBoardApiPostResponseMode.CREATE_THREAD, successPage, "test"))
    }

    @Test fun aSuccessKeywordWithoutTheRedirectIsASuccessToo() {
        val page = "<html><body>書き込みました。あと少しで表示されます</body></html>"
        assertTrue(isSuccessfulHttpBoardApiPostResponse(page))
    }

    @Test fun aRefusalWordStillMakesItAFailure() {
        listOf(
            """<html>エラー<meta http-equiv="refresh" content="0;URL=res/123.htm">しばらくお待ち下さい</html>""",
            "<html><body>書きこみました。<br>IP制限により あと3500秒書き込みができません</body></html>",
            "<html><body>書き込みました？ Cookieを有効にしてください</body></html>",
        ).forEach { page ->
            assertFalse(isHttpBoardApiClearSuccessPage(page), page)
            assertFalse(isSuccessfulHttpBoardApiPostResponse(page), page)
            assertFailsWith<NetworkException>(page) {
                resolveHttpBoardApiPostResponseOrThrow(HttpBoardApiPostResponseMode.REPLY, page, "test")
            }
        }
    }

    @Test fun aWaitPageWithoutASuccessWordIsStillAFailure() {
        val page = "<html><body>あと30秒お待ちください</body></html>"
        assertFalse(isHttpBoardApiClearSuccessPage(page))
        assertFalse(isSuccessfulHttpBoardApiPostResponse(page))
    }
}
