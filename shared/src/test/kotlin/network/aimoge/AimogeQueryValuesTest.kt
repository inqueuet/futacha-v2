package com.valoser.futacha.shared.network.aimoge

import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.site.AimogeAvailability
import com.valoser.futacha.shared.ui.aimoge.AimogeCalendarRow
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * Every value the app puts into an あいもげ query reaches the server as that one value: `&`, `#`, `=`, `+` and `?` in a
 * search word or a time are escaped, so they neither start another parameter, cut the URL, nor become a space. Before,
 * they were sent as they were (`q=a&scope=b` became two parameters; `+09:00` became a space).
 *
 * The table is every builder of an あいもげ query; `QueryValueArchitectureTest` keeps every query value of the code
 * escaped as a parameter.
 */
class AimogeQueryValuesTest {
    private val originalSites = AimogeAvailability.sitesEnabled

    @BeforeTest fun on() { AimogeAvailability.sitesEnabled = true }
    @AfterTest fun restore() { AimogeAvailability.sitesEnabled = originalSites }

    private val value = "a&scope=b#c=d+e?f g/h:i"

    private class Case(val name: String, val expected: Map<String, String>, val call: suspend (AimogeApi, FakeHttp) -> Unit)

    private val cases = listOf(
        Case("catalog", mapOf("sort" to value, "limit" to "300")) { api, _ -> api.catalog("aimg", value) },
        Case("events", mapOf("from" to value, "to" to value, "b" to "aimg")) { api, _ -> api.events(value, value, "aimg") },
        Case("board summary", mapOf("ids" to "$value,x")) { api, _ -> api.boardSummary("aimg", listOf(value, "x")) },
        Case("live search", mapOf("q" to value, "scope" to "all")) { api, _ -> searchAimogeLiveThreads(api, "aimg", value) },
        Case("archive search", mapOf("q" to value, "page" to "1", "limit" to "20")) { api, _ -> searchAimogeArchiveThreads(api, "aimg", value) },
        Case("post search", mapOf("q" to value, "scope" to "all")) { _, client -> searchAimogePostRowsWithOwnClient("aimg", value, http = { client.http }) },
    )

    @Test fun everyQueryValueReachesTheServerAsItWas() = runTest {
        cases.forEach { case ->
            var url = ""
            val client = FakeHttp(HttpStack.OkHttp) { request ->
                url = request.url
                respond("{}", 200, mapOf("Content-Type" to "application/json"))
            }
            // The answer is not what a search gives; only the request is looked at.
            val _ = runCatching { case.call(AimogeApi(client.http), client) }
            val parsed = url.toHttpUrl()
            assertEquals(case.expected, parsed.queryParameterNames.associateWith { parsed.queryParameter(it).orEmpty() }, "${case.name}: $url")
        }
    }

    @Test fun anEventsTimeReachesItsPagesAsItWas() {
        val row = AimogeCalendarRow(
            eventId = "e1", slug = "aimg", boardUrl = "https://nijiurachan.net/b/aimg/", title = "t", body = "b",
            thumbnailUrl = null, startsAt = Instant.fromEpochMilliseconds(0), startsAtRaw = "2026-12-20T10:00:00+09:00&x=1",
            durationMinutes = null, state = "open", reason = null, interestCount = 0, threadId = null, threadUrl = null,
        )
        listOf(row.icsUrl, row.webUrl).forEach { url ->
            val parsed = url.toHttpUrl()
            assertEquals(mapOf("at" to row.startsAtRaw), parsed.queryParameterNames.associateWith { parsed.queryParameter(it).orEmpty() }, url)
        }
    }
}
