package com.valoser.futacha.shared.ui.board.mix

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.mix.MixEntry
import com.valoser.futacha.shared.mix.MixEntryKey
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.site.storeCanonicalBoardUrlOf
import com.valoser.futacha.shared.ui.toshiaki.toshiakiCatalogPhashRequestUrl
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The MIX screen's work for its rows. Title completion starts no request while the screen is stopped (the ones already
 * asked end and are kept) and goes on where it stopped once shown; before, a stopped screen whose composition stayed
 * went on through every batch. The picture-rule planner reads the rules once, not once per row, and gives the same
 * plan as before for every mix of rules and boards.
 */
class MixWorkWhileShownTest {
    private fun row(board: String, id: String, image: String? = "$board$id.jpg") = MixEntry(
        BoardSummary(board, board, "", board, ""), CatalogItem(id, "${board}res/$id.htm", id, null, image, replyCount = 1),
        MixEntryKey(board, id), null, false, 0, 80)

    @Test fun aStoppedScreenStartsNoTitleRequestAndGoesOnWhenShown() = runBlocking<Unit> {
        val rows = (1..30).map { row("https://may.2chan.net/b/", "$it") }
        val done = LinkedHashMap<String, String>()
        val shown = mutableStateOf(true)
        val release = CompletableDeferred<Unit>()
        var started = 0
        val job = launch {
            completeMixHeadTitles(
                shown = shown,
                plan = { rows.filter { it.item.id !in done }.take(MIX_HEAD_BATCH_SIZE) },
                resolve = { e -> started++; release.await(); "title ${e.item.id}" },
                keep = { results -> results.forEach { (e, t) -> done[e.item.id] = t!! } },
            )
        }
        repeat(50) { yield() }
        assertEquals(MIX_HEAD_CONCURRENCY, started)
        shown.value = false
        Snapshot.sendApplyNotifications()
        release.complete(Unit)
        repeat(200) { yield() }
        // The two asked before the stop ended and were not asked again; nothing else started.
        assertEquals(MIX_HEAD_CONCURRENCY, started)
        shown.value = true
        Snapshot.sendApplyNotifications()
        job.join()
        assertEquals(rows.size, started)
        assertEquals(rows.map { it.item.id }.toSet(), done.keys)
        assertEquals("title 1", done["1"])
    }

    /** The plan of the earlier code: every rule read again for every row. */
    private fun earlierPlan(entries: List<MixEntry>, rules: List<ClassicNgRule>, boardOrder: List<String>, limit: Int): List<Pair<String, String>> {
        val queues = linkedMapOf<String, ArrayDeque<Pair<String, String>>>()
        boardOrder.forEach { val _ = queues.getOrPut(storeCanonicalBoardUrlOf(it) ?: it) { ArrayDeque() } }
        entries.forEach { entry ->
            val board = entry.key.boardUrl
            val scope = compatBoardKey(board)
            if (rules.none { it.kind == ClassicNgKind.CATALOG_IMAGE_PHASH && (it.scopeKey == "*" || it.scopeKey == scope) }) return@forEach
            val url = toshiakiCatalogPhashRequestUrl(entry.item) ?: return@forEach
            queues.getOrPut(board) { ArrayDeque() }.addLast(entry.key.asString() to url)
        }
        val result = mutableListOf<Pair<String, String>>()
        while (result.size < limit && queues.values.any { it.isNotEmpty() }) {
            for (queue in queues.values) {
                if (result.size >= limit) break
                queue.removeFirstOrNull()?.let(result::add)
            }
        }
        return result
    }

    @Test fun thePlanReadsTheRulesOnceAndIsTheEarlierPlan() {
        val boards = listOf("https://may.2chan.net/b/", "https://img.2chan.net/b/", "https://dat.2chan.net/b/")
        val random = Random(4703)
        repeat(200) { round ->
            val rows = (1..random.nextInt(0, 120)).map { i ->
                row(boards[random.nextInt(boards.size)], "$i", if (random.nextInt(5) == 0) null else "x$i.jpg")
            }
            val scopes = listOf("*", compatBoardKey(boards[0]), compatBoardKey(boards[1]), "other")
            val kinds = listOf(ClassicNgKind.CATALOG_IMAGE_PHASH, ClassicNgKind.CATALOG_IMAGE, ClassicNgKind.CATALOG_WORD)
            val rules = (0 until random.nextInt(0, 6)).map { i ->
                ClassicNgRule("r$i", kinds[random.nextInt(kinds.size)], scopes[random.nextInt(scopes.size)], "0000000000000000", 0L)
            }
            val order = boards.shuffled(random)
            val limit = listOf(1, 5, 256).random(random)
            assertEquals(earlierPlan(rows, rules, order, limit), planMixImageNgCandidates(rows, rules, order, limit), "round $round")
        }

        // Many rules that match no board: read once for the whole plan, not once per row.
        var reads = 0
        val many = (1..5_000).map { ClassicNgRule("r$it", ClassicNgKind.CATALOG_IMAGE_PHASH, "nowhere-$it", "0000000000000000", 0L) }
        val counted = object : AbstractList<ClassicNgRule>() {
            override val size get() = many.size
            override fun get(index: Int) = many[index]
            override fun iterator(): Iterator<ClassicNgRule> { reads++; return many.iterator() }
        }
        val rows = (1..2_000).map { row(boards[it % boards.size], "$it") }
        assertEquals(emptyList(), planMixImageNgCandidates(rows, counted, boards))
        assertEquals(1, reads)
    }
}
