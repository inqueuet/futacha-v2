package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.network.http.HttpHeadersView
import com.valoser.futacha.shared.network.http.HttpMethodName
import com.valoser.futacha.shared.network.http.HttpRequestSpec
import com.valoser.futacha.shared.network.http.HttpResponseView
import com.valoser.futacha.shared.network.http.OkHttpFutachaHttp
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okio.Buffer
import okio.BufferedSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/**
 * A value OkHttp cannot send is never kept to be sent back, and a request it refuses is a failure "not sent", told apart
 * from a result not known: an ETag with obs-text failed every later refresh of its thread, and a post refused before it
 * was sent was told 「送信結果を確認できませんでした」.
 */
class RequestNotSentTest {
    private fun responseWith(vararg headers: Pair<String, String>) = object : HttpResponseView {
        override val status = 200
        override val headers = object : HttpHeadersView {
            override fun get(name: String) = headers.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second
            override fun values(name: String) = listOfNotNull(get(name))
            override val names = headers.map { it.first }.toSet()
        }
        override val finalUrl = "https://may.2chan.net/b/res/1.htm"
        override val contentLength: Long? = null
        override val body: BufferedSource = Buffer()
        override fun cancel() = Unit
    }

    @Test fun aValidatorThatCannotBeSentBackIsNotKept() {
        assertNull(responseWith("ETag" to "\"é123\"").conditionalValidatorsOrNull())
        assertNull(responseWith("ETag" to "\"a\u0001b\"").conditionalValidatorsOrNull())
        assertEquals("\"abc\"", responseWith("ETag" to "\"abc\"").conditionalValidatorsOrNull()?.etag)
    }

    @Test fun aRequestOkHttpRefusesIsNotSent() = runBlocking<Unit> {
        val http = OkHttpFutachaHttp(OkHttpClient())
        assertFailsWith<RequestNotSentException> {
            http.execute(HttpRequestSpec(HttpMethodName.GET, "https://may.2chan.net/b/", headers = listOf("Referer" to "https://may.2chan.net/板/"))) { }
        }
    }
}
