package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.network.ArchiveSearchItem
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** A post found in a thread is shown as found, and is neither the opened thread's title nor its picture. */
class FoundPostIsNoThreadTitleTest {
    @Test fun theOldThreadsSearchShowsTheFoundPostAndOpensTheThreadWithoutIt() = runBlocking {
        val found = mutableMapOf<String, String>()
        val item = ArchiveSearchItem(threadId = "123", server = "may", board = "b", htmlUrl = "https://may.2chan.net/b/res/123.htm",
            thumbUrl = "https://may.2chan.net/b/thumb/4s.jpg", foundPost = "No.4：見つかったレス")
        val rows = searchCompatCatalogCacheRemote(
            com.valoser.futacha.shared.network.http.testing.FakeHttp(com.valoser.futacha.shared.network.http.testing.HttpStack.OkHttp) { respondError(404) }.http,
            "https://may.2chan.net/b/", "見つかった", searchArchive = { _, _ -> listOf(item) }, searchLegacy = { Result.success(emptyList()) },
            onFoundPost = { id, line -> found[id] = line }
        ).getOrThrow()
        assertEquals(listOf(null to null), rows.map { it.title to it.thumbnailUrl })
        assertEquals(mapOf("123" to "No.4：見つかったレス"), found)
    }

    private val written = Regex("""(CatalogPreviewImage\(\s*)?\b(?:thumbnailUrl|fullImageUrl)\s*=\s*\w+\.thumbUrl\b""")

    /** Where a found picture's address is written, but for the picture drawn in the row of the results itself. */
    private fun handsOn(code: String) = written.findAll(code).any { it.groupValues[1].isEmpty() }

    /** `ArchiveSearchItem.threadThumbUrl` is the only picture that goes on to a thread. */
    @Test fun noScreenHandsTheFoundPicturesAddressToAThread() {
        assertTrue(handsOn("CatalogItem(id = item.threadId, title = item.title, thumbnailUrl = item.thumbUrl,"), "the earlier code")
        val files = File("src/main/kotlin/ui").walk().filter { it.extension == "kt" }.toList()
        assertTrue(files.size > 300)
        assertEquals(emptyList(), files.filter { handsOn(it.readText()) }.map { it.name })
    }
}
