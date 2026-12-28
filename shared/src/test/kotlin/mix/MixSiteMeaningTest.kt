package com.valoser.futacha.shared.mix

import com.valoser.futacha.shared.model.*
import com.valoser.futacha.shared.site.BoardSite
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/** What each site's rows say in the まとめカタログ: every site of [BoardSite], so a new one has to be answered here too. */
class MixSiteMeaningTest {
    private val now = 1_789_400_000_000L
    private val boards = mapOf(
        BoardSite.FUTABA to BoardSummary("f", "f", "", "https://may.2chan.net/b/", ""),
        BoardSite.AIMOGE to BoardSummary("a", "a", "", "https://nijiurachan.net/b/aimg/", ""),
        BoardSite.FUTABOARD to BoardSummary("b", "b", "", "https://board.futakuro.com/may/", ""),
    )

    /** ふたボード's picture names are 17 digits and no time; the site states the times beside them. */
    private fun page(site: BoardSite) = CatalogPageContent(
        items = listOf(1L, 2L, 3L).map { n ->
            val name = if (site == BoardSite.FUTABA) "${now - n * 60_000}" else "${now - n * 60_000}1234"
            CatalogItem("$n", "${boards.getValue(site).url}res/$n.htm", "t$n", "${boards.getValue(site).url}thumb/${name}s.jpg", null, replyCount = 30 + n.toInt())
        },
        threadCreatedAtEpochMillis = if (site == BoardSite.FUTABA) emptyMap() else listOf(1L, 2L, 3L).associate { "$it" to now - it * 60_000 }
    )

    private fun rows(site: BoardSite, order: MixOrderKind) = runBlocking {
        val fetcher = MixCatalogFetcher(fetchPage = { _, _ -> page(site) }, loadPause = {}, nowMillis = { now }, createdAtOf = { it.threadCreatedAtEpochMillis })
        val board = boards.getValue(site)
        fetcher.fetch(ResolvedMix(MixDefinition("m", "m", listOf(board.url), order, 1), listOf(board), emptyMap()), 1).entries
    }

    @Test fun everySiteIsOrderedByAgeAndSaysIt() {
        assertEquals(BoardSite.entries.toSet(), boards.keys)
        for (site in BoardSite.entries) {
            assertEquals(listOf("1", "2", "3"), rows(site, MixOrderKind.NEW).map { it.item.id }, "$site")
            assertEquals(listOf("3", "2", "1"), rows(site, MixOrderKind.OLD).map { it.item.id }, "$site")
            assertEquals(listOf("1分", "2分", "3分"), rows(site, MixOrderKind.NEW).map { mixElapsedLabel(it.createdAtMillis, it.createdAtEstimated, now) }, "$site")
        }
    }

    /** Only Futaba puts the count of そうだね in the catalog: elsewhere the number is of the replies, and is kept as such. */
    @Test fun onlyFutabasSoOrderCountsSoudane() {
        for (site in BoardSite.entries) for (order in MixOrderKind.entries) {
            val soudane = site == BoardSite.FUTABA && order == MixOrderKind.SO
            for (row in rows(site, order)) {
                assertEquals(if (soudane) "そうだね${row.item.replyCount}" else null, mixCountOverride(row), "$site $order")
                assertEquals(if (soudane) null else row.item.replyCount, row.replyCountOrNull, "$site $order")
            }
        }
    }
}
