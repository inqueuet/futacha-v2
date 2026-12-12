package com.valoser.futacha.shared.classic.aimoge

import com.valoser.futacha.shared.network.PersistentCookieStorage
import com.valoser.futacha.shared.network.http.futabaUse
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.FakeHttpScope
import com.valoser.futacha.shared.network.http.testing.FakeRequest
import com.valoser.futacha.shared.network.http.testing.FakeResponse
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * AM-B0: records every request the Futaba client sends to the Futaba hosts, as text, for the request goldens.
 * 10-9: the client is the Futaba use of the OkHttp root over a [FakeHttp] (was a MockEngine client with HttpCookies);
 * the line is taken from the OkHttp request as it leaves the app's interceptors (header names as sent, in order).
 *
 * The text is deterministic: multipart boundaries are replaced by `BOUNDARY`, the posting environment's
 * `pthc` (the current epoch millis, PostingBrowser.applyLegacyPostingEnvironment) by `<now>`, and bytes outside
 * printable ASCII are written as `%XX` (Shift_JIS bodies stay byte-exact without guessing an encoding).
 */
internal class FutabaRequestRecorder(
    private val respond: suspend FakeHttpScope.(FakeRequest) -> FakeResponse = { futabaFixtureResponse(it) }
) {
    // Parallel requests (supplement asks two archives at once on the IO dispatcher) append from two threads, and a
    // plain ArrayList can drop one of the two lines.
    private val recorded = mutableListOf<String>()
    val lines: List<String> get() = synchronized(recorded) { recorded.toList() }
    val cookieStorage = PersistentCookieStorage(InMemoryFileSystem(), "private/cookies/am-b0.json")

    val fake: FakeHttp = FakeHttp(HttpStack.OkHttp, okHttp = {
        futabaUse(cookieStorage)
        // After the Futaba use's own interceptor (cookies, hops), right before the fake answers.
        addInterceptor(Interceptor { chain ->
            val (line, request) = render(chain.request())
            synchronized(recorded) { recorded += line }
            chain.proceed(request)
        })
    }) { request -> respond(request) }

    /** The app's port over the fake. */
    val http get() = fake.http

    /** Renders [request]; the body is read once and handed on as bytes. */
    private fun render(request: Request): Pair<String, Request> {
        val original = request.body
        val bytes = original?.let { b -> okio.Buffer().also { b.writeTo(it) }.readByteArray() } ?: ByteArray(0)
        val contentType = original?.contentType()?.toString()
        val boundary = contentType?.substringAfter("boundary=", "")?.trim('"')?.takeIf { it.isNotEmpty() }
        var body = escape(bytes)
        var type = contentType
        if (boundary != null) {
            body = body.replace(boundary, "BOUNDARY")
            type = type!!.replace(boundary, "BOUNDARY")
        }
        body = PTHC.replace(body) { "${it.groupValues[1]}<now>" }
        val names = request.headers.names().let { set -> request.headers.map { it.first }.distinct().filter { it in set } }
        val headers = names
            // As the Ktor request the goldens were taken from: the body's type is the `type=` column (not a header), and
            // the port's default `User-Agent: ktor-client` was the engine's, not part of the request (10-9).
            .filter { !it.equals("Content-Length", true) && !it.equals("Content-Type", true) }
            .filterNot { it.equals("User-Agent", true) && request.headers.values(it) == listOf("ktor-client") }
            .joinToString(", ") { k ->
                val v = request.headers.values(k)
                // The cookie store's order differs by platform (iOS hashes); compare the cookies as a sorted set.
                val value = if (k.equals("Cookie", true)) v.flatMap { it.split("; ") }.sorted().joinToString("; ") else v.joinToString("|")
                "$k=$value"
            }
        val line = "${request.method} ${request.url} [$headers] type=$type body=$body"
        val rebuilt = if (original == null) request else request.newBuilder().method(request.method, bytes.toRequestBody(original.contentType())).build()
        return line to rebuilt
    }

    fun close() = fake.close()

    companion object {
        private val PTHC = Regex("""(name="pthc"%0D%0A(?:[^%]*%0D%0A)*?%0D%0A)\d{13}""")
        fun escape(bytes: ByteArray): String = buildString {
            for (b in bytes) {
                val v = b.toInt() and 0xff
                if (v in 0x20..0x7e && v != '%'.code) append(v.toChar()) else {
                    append('%'); append("0123456789ABCDEF"[v shr 4]); append("0123456789ABCDEF"[v and 15])
                }
            }
        }
    }
}

internal const val FIXTURE_BOARD = "https://may.2chan.net/b/"
internal const val FIXTURE_THREAD_ID = "1439323740"

internal val FIXTURE_THREAD_HTML = """<html><head><title>テスト＠ふたば</title></head><body>
<div class="thre" data-res="1439323740"><span class="csb">無念</span>Name <span class="cnm">としあき</span> <span class="cnw">25/11/10(月)12:00:00 ID:abc</span> <span class="cno">No.1439323740</span>
<a href="/b/src/1762743600000.jpg" target="_blank"><img src="/b/thumb/1762743600000s.jpg" border="0" width="250" height="188"></a>
<blockquote>スレ本文</blockquote>
<table border="0"><tr><td class="rts">…</td><td class="rtd"><span id="delcheck1439323741" class="rsc">1</span>Name <span class="cnm">としあき</span> <span class="cnw">25/11/10(月)12:00:10</span> <span class="cno">No.1439323741</span><blockquote>レス</blockquote></td></tr></table>
</div>${fixtureFormHtml(FIXTURE_THREAD_ID)}</body></html>"""

internal val FIXTURE_CATALOG_HTML = """<html><body><table border="1" align="center" id="cattable"><tr>
<td><a href="res/1439323740.htm" target="_blank"><img src="/b/cat/1762743600000s.jpg" border="0" width="50" height="38"></a><br><small>スレ本文</small><br><font size="2">1</font></td>
</tr></table></body></html>"""

internal fun fixtureFormHtml(resto: String?) = """<form action="futaba.php?guid=on" method="POST" enctype="multipart/form-data" id="fm">
<input type="hidden" name="mode" value="regist"><input type="hidden" name="MAX_FILE_SIZE" value="8192000">
<input type="hidden" name="baseform" value=""><input type="hidden" name="pthb" value=""><input type="hidden" name="pthc" value="">
<input type="hidden" name="pthd" value=""><input type="hidden" name="ptua" value="1234567890"><input type="hidden" name="scsz" value="">
<input type="hidden" name="hash" value="1762743600000000-0123456789abcdef0123456789abcdef"><input type="hidden" name="js" value="off">
<input type="hidden" name="chrenc" value="文字">${if (resto != null) "<input type=\"hidden\" name=\"resto\" value=\"$resto\">" else ""}
<input name="name"><input name="email"><input name="sub"><textarea name="com"></textarea>
<input type="file" name="upfile"><input type="checkbox" name="textonly" value="on"><input type="password" name="pwd">
</form>"""

/** One fixed answer per Futaba endpoint; everything else (the archives) is a 404. */
internal fun FakeHttpScope.futabaFixtureResponse(request: FakeRequest): FakeResponse {
    val html = mapOf("Content-Type" to "text/html; charset=UTF-8")
    if (!request.host.endsWith(".2chan.net")) return respond("missing", 404)
    val path = request.encodedPath
    val mode = request.queryParameter("mode")
    return when {
        mode == "catset" -> respondHeaders("<html>ok</html>", 200, listOf(
            "Content-Type" to "text/html; charset=UTF-8",
            "Set-Cookie" to "posttime=1762743600000; path=/; domain=.2chan.net"))
        mode == "cat" -> respond(FIXTURE_CATALOG_HTML, 200, html)
        path.endsWith("/futaba.htm") -> respond("<html><body>${fixtureFormHtml(null)}</body></html>", 200, html)
        path.contains("/res/") -> respond(FIXTURE_THREAD_HTML, 200, html)
        path.endsWith("/sd.php") -> respond("1", 200, html)
        path.endsWith("/del.php") -> respond("<html>削除依頼を受け付けました</html>", 200, html)
        path.endsWith("/futaba.php") && mode == null ->
            respond("""{"status":"ok","jumpto":1439323742,"thisno":1439323742}""", 200,
                mapOf("Content-Type" to "application/json"))
        path.endsWith("/futaba.php") -> respond("<html>ok</html>", 200, html)
        else -> respond("missing", 404)
    }
}
