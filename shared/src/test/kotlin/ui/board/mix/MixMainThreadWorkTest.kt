package com.valoser.futacha.shared.ui.board.mix

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.valoser.futacha.shared.mix.*
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.CatalogPageContent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The まとめカタログ's heavy work stays off the main thread and stops while the screen is stopped: the saved list is
 * decoded off it and only for its own key, the search normalizes the titles off it once per rows and shows only the
 * latest query, and the fetched pages are put together off the caller's thread.
 */
@RunWith(RobolectricTestRunner::class)
class MixMainThreadWorkTest {
    @get:Rule val compose = createComposeRule()

    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private fun mixJson(vararg ids: String) = ids.joinToString(",", """{"version":$MIX_FORMAT_VERSION,"mixes":[""", "]}") { id ->
        """{"id":"$id","name":"$id","members":["https://may.2chan.net/b/","https://img.2chan.net/b/"],"createdAt":1}"""
    }

    @Test fun theListIsDecodedOffTheMainThreadForItsOwnKeyAndNotWhileStopped() {
        val owner = Owner().apply { registry.currentState = Lifecycle.State.RESUMED }
        val loaded = MutableStateFlow(true)
        val prefs = MutableStateFlow(mapOf(MIX_DEFINITIONS_KEY to mixJson("a"), "other" to "1"))
        val decodes = AtomicInteger()
        val decodedOn = ConcurrentLinkedQueue<Thread>()
        var shown: List<MixDefinition>? = null
        val main = Thread.currentThread()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                shown = rememberMixDefinitionsWhileShown(loaded, prefs) { raw ->
                    decodes.incrementAndGet(); decodedOn += Thread.currentThread(); mixDefinitionsOnRead(raw)
                }
            }
        }}
        compose.waitUntil(5_000) { shown != null }
        assertEquals(listOf("a"), shown!!.map { it.id })
        assertEquals(1, decodes.get())

        // Another setting changes: the list is not decoded again.
        prefs.value = prefs.value + ("other" to "2")
        compose.waitForIdle()
        assertEquals(1, decodes.get(), "an unrelated setting decoded the list")

        // Stopped: neither an unrelated nor a list change is processed; the shown list stays.
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.CREATED }
        compose.waitForIdle()
        prefs.value = prefs.value + ("other" to "3")
        compose.waitForIdle()
        assertEquals(1, decodes.get(), "decoded while stopped")
        prefs.value = prefs.value + (MIX_DEFINITIONS_KEY to mixJson("a", "b"))
        compose.waitForIdle()
        assertEquals(1, decodes.get(), "decoded while stopped")
        assertEquals(listOf("a"), shown!!.map { it.id })

        // Back on screen: the changed list is decoded once.
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.waitUntil(5_000) { shown?.size == 2 }
        assertEquals(2, decodes.get())

        // Stopped and back with nothing changed: not decoded again.
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.CREATED }
        compose.waitForIdle()
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.waitForIdle()
        assertEquals(2, decodes.get(), "an unchanged list was decoded again on return")
        assertTrue(decodedOn.none { it === main }, "decoded on the main thread")
    }

    @Test fun theListIsNullUntilTheStoreHasLoaded() {
        val owner = Owner().apply { registry.currentState = Lifecycle.State.RESUMED }
        val loaded = MutableStateFlow(false)
        val prefs = MutableStateFlow(mapOf(MIX_DEFINITIONS_KEY to mixJson("a")))
        var shown: List<MixDefinition>? = emptyList()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) { shown = rememberMixDefinitionsWhileShown(loaded, prefs) }
        }}
        compose.waitForIdle()
        assertEquals(null, shown)
        loaded.value = true
        compose.waitUntil(5_000) { shown?.size == 1 }
    }

    private fun row(i: Int, title: String) = MixEntry(
        BoardSummary("https://may.2chan.net/b/", "b", "c", "https://may.2chan.net/b/", ""),
        CatalogItem("$i", "https://may.2chan.net/b/res/$i.htm", title, null, null, replyCount = 1),
        MixEntryKey("https://may.2chan.net/b/", "$i"), null, false, i, 800,
    )

    @Test fun theSearchNormalizesOffTheMainThreadOncePerRowsAndShowsTheLatestQuery() {
        val rows = (0 until 800).map { row(it, if (it % 2 == 0) "ウマ娘スレ $it" else "猫の画像 $it") }
        val normalizedOn = ConcurrentLinkedQueue<Thread>()
        val normalized = AtomicInteger()
        var query by androidx.compose.runtime.mutableStateOf("")
        var found: List<MixEntry> = emptyList()
        val main = Thread.currentThread()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            found = rememberMixSearch(rows, query, MixModePolicy.FUTACHA, emptyMap()) {
                normalized.incrementAndGet(); normalizedOn += Thread.currentThread()
                normalizeMixSearchText(it, MixModePolicy.FUTACHA)
            }
        }}
        compose.waitUntil(5_000) { normalized.get() == 800 }
        assertEquals(rows, found)
        // Typed one keystroke after another: the titles are not normalized again, and the latest query wins.
        for (typed in listOf("ｳ", "ウマ", "猫", "猫の", "ウマ娘")) compose.runOnIdle { query = typed }
        // The last keystroke's change is applied by an idle wait (waitUntil alone does not compose it).
        compose.waitForIdle()
        compose.waitUntil(5_000) { found.size == 400 && found.all { "ウマ" in it.item.title.orEmpty() } }
        assertEquals(800, normalized.get(), "the titles were normalized again for a query")
        assertTrue(normalizedOn.none { it === main }, "normalized on the main thread")
        compose.runOnIdle { query = "" }
        compose.waitForIdle()
        compose.waitUntil(5_000) { found === rows }
    }

    @Test fun theFetchedPagesArePutTogetherOffTheCallersThread() = runBlocking {
        val combinedOn = ConcurrentLinkedQueue<Thread>()
        // A site that states the times: its table is read where the pages are put together.
        val board = BoardSummary("https://board.futakuro.com/may/", "b", "c", "https://board.futakuro.com/may/", "")
        val page = CatalogPageContent((1..80).map { CatalogItem("$it", "${board.url}res/$it.htm", "t$it", null, null, replyCount = it) })
        val fetcher = MixCatalogFetcher(
            fetchPage = { _, _ -> page }, loadPause = {}, nowMillis = { 1_730_000_000_000L },
            createdAtOf = { combinedOn += Thread.currentThread(); emptyMap() },
        )
        val caller = Thread.currentThread()
        val definition = MixDefinition("m", "m", listOf(board.url), order = MixOrderKind.MANY, createdAt = 1)
        val result = fetcher.fetch(ResolvedMix(definition, listOf(board), emptyMap()), 1)
        assertEquals(80, result.entries.size)
        assertEquals("80", result.entries.first().item.id)
        assertTrue(combinedOn.isNotEmpty() && combinedOn.none { it === caller }, "put together on the caller's thread")
    }
}
