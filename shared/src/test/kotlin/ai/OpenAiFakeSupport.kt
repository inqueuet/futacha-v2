package com.valoser.futacha.shared.ai

import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.testing.FakeHttpScope
import com.valoser.futacha.shared.network.http.testing.FakeRequest
import com.valoser.futacha.shared.network.http.testing.FakeResponse
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.network.http.ResponseHeaders
import com.valoser.futacha.shared.network.http.headersOf

/** The OpenAI port on an in-process fake server (the app's stack); replaces `HttpClient(MockEngine { … })` (10-7). */
internal fun openAiFake(handler: suspend FakeHttpScope.(FakeRequest) -> FakeResponse): FutachaHttp =
    openAiFake(HttpStack.OkHttp, handler).http

/** MockEngine's `request.url.encodedPath`. */
internal val FakeRequest.encodedPath: String get() = java.net.URI(url).rawPath

/** MockEngine's `respond(text, status, headers)`, so the converted tests keep their values. */
internal fun FakeHttpScope.respond(body: String, status: Int, headers: ResponseHeaders = headersOf()): FakeResponse =
    respondHeaders(body, status, headers.entries().flatMap { (name, values) -> values.map { name to it } })

internal fun FakeHttpScope.respond(body: String, headers: ResponseHeaders): FakeResponse = respond(body, 200, headers)
