package com.valoser.futacha.shared.repo.aimoge

import com.valoser.futacha.shared.model.CatalogMode
import com.valoser.futacha.shared.classic.classicCatalogFetchSettings
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.FakeRequest
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class AimogeCatalogPaginationTest {
    @Test fun countAboveThreeHundredUsesBoundedPagesAndHonorsTheRequestedTotal() = runTest {
        val seed = Json.parseToJsonElement(AimogeFixtures.CATALOG).jsonObject.getValue("threads").jsonArray.first().jsonObject
        val pages = mutableListOf<Int>()
        val client = FakeHttp(HttpStack.OkHttp) { request ->
            val page = request.queryParameter("page")?.toInt() ?: 1
            pages += page
            assertEquals("300", request.queryParameter("limit"))
            val rows = (1..300).map { n ->
                JsonObject(seed + ("id" to JsonPrimitive("01a1ab6e-57e8-755b-a01c-" + (n + (page - 1) * 300).toString().padStart(12, '0'))))
            }
            respond(buildJsonObject {
                put("threads", JsonArray(rows))
                put("pagination", buildJsonObject { put("hasNextPage", page < 2) })
            }.toString(), 200, mapOf("Content-Type" to "application/json"))
        }
        val repo = AimogeBoardRepository(client.http)
        try {
            val result = repo.getCatalogPageWithSettings("https://nijiurachan.net/b/ai2/", CatalogMode.Catalog, classicCatalogFetchSettings(500))
            assertEquals(listOf(1, 2), pages)
            assertEquals(500, result.items.size)
            assertEquals(500, result.items.map { it.id }.toSet().size)
        } finally { repo.close(); client.close() }
    }

    @Test fun noNextPageStopsWithoutTryingToInventMissingThreads() = runTest {
        var calls = 0
        val client = FakeHttp(HttpStack.OkHttp) { calls++; respond(AimogeFixtures.CATALOG, 200, mapOf("Content-Type" to "application/json")) }
        val repo = AimogeBoardRepository(client.http)
        try {
            val page = repo.getCatalogPageWithSettings("https://nijiurachan.net/b/ai2/", CatalogMode.Catalog, classicCatalogFetchSettings(2000))
            assertEquals(1, calls)
            assertTrue(page.items.size < 2000)
        } finally { repo.close(); client.close() }
    }
}
