package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.classic.futaber.FutaberTabKey
import com.valoser.futacha.shared.classic.futaber.readFutaberTabs
import com.valoser.futacha.shared.ui.ftutter.FtutterNgRule
import com.valoser.futacha.shared.ui.ftutter.encodeFtutterNgList
import com.valoser.futacha.shared.ui.ftutter.readFtutterDrafts
import com.valoser.futacha.shared.ui.ftutter.readFtutterNgList
import com.valoser.futacha.shared.ui.futaber.FUTABER_DRAFT_MAX_COUNT
import com.valoser.futacha.shared.ui.futaber.FUTABER_MAX_FAVORITES
import com.valoser.futacha.shared.ui.futaber.FUTABER_PASTEBOARD_MAX_ITEMS
import com.valoser.futacha.shared.ui.futaber.FutaberDraft
import com.valoser.futacha.shared.ui.futaber.FutaberFavorite
import com.valoser.futacha.shared.ui.futaber.encodeFutaberDrafts
import com.valoser.futacha.shared.ui.futaber.encodeFutaberFavorites
import com.valoser.futacha.shared.ui.futaber.encodeFutaberTabs
import com.valoser.futacha.shared.ui.futaber.readFutaberDrafts
import com.valoser.futacha.shared.ui.futaber.readFutaberFavorites
import com.valoser.futacha.shared.ui.futaber.readFutaberPasteboard
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.builtins.serializer
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every stored list that is changed by reading it and writing it back says itself whether it read whole. A list that
 * lost a row on the way in (a row that does not decode, a repeat of a key with other content, a blank key, a row past
 * the count) is never "whole": the next change would write the shorter list over it without keeping the old one aside.
 * The separate checks this replaced said "whole" for repeats and for rows past the count (drafts 7 → 6, pasteboard
 * 41 → 40, two rows of one key → 1).
 *
 * What is expected comes from the rows the test made (what was asked), not from the readers' own filters.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class StoredListReadSweepTest {
    /** One reader and how to make its rows: [row] i is valid and different from every other; null when not possible. */
    private class Reader(
        val name: String,
        val read: (String?) -> StoredListRead<*>,
        val row: (Int) -> String,
        /** A row with the key of row i and other content. */
        val sameKeyOtherContent: ((Int) -> String)?,
        val broken: String?,
        val blankKey: String?,
        val limit: Int?,
        val assemble: (List<String>) -> String,
    )

    private fun jsonRows(rows: List<String>) = rows.joinToString(",", "[", "]")
    private fun stringRows(rows: List<String>) = jsonRows(rows.map { Json.encodeToString(String.serializer(), it) })
    private fun firstRow(encoded: String): String = (Json.parseToJsonElement(encoded) as JsonArray).single().let {
        (it as? kotlinx.serialization.json.JsonPrimitive)?.content ?: it.toString()
    }

    private fun favorite(i: Int, title: String = "t$i") =
        firstRow(encodeFutaberFavorites(listOf(FutaberFavorite("b", "$i", title, "", "板", i, i.toLong()))))

    private val readers = listOf(
        Reader(
            "futaber drafts", ::readFutaberDrafts,
            row = { firstRow(encodeFutaberDrafts(listOf(FutaberDraft("r:b:$it", comment = "c$it")))) },
            sameKeyOtherContent = { firstRow(encodeFutaberDrafts(listOf(FutaberDraft("r:b:$it", comment = "other $it")))) },
            broken = """{"key":"r:b:x","updatedAt":"x"}""",
            blankKey = """{"key":"","comment":"blank"}""",
            limit = FUTABER_DRAFT_MAX_COUNT,
            assemble = ::jsonRows,
        ),
        Reader(
            "futaber pasteboard", ::readFutaberPasteboard,
            row = { """{"id":"$it","text":"t$it"}""" },
            sameKeyOtherContent = { """{"id":"$it","text":"other $it"}""" },
            broken = """{"id":"x","text":5}""",
            blankKey = """{"id":"","text":"blank"}""",
            limit = FUTABER_PASTEBOARD_MAX_ITEMS,
            assemble = ::jsonRows,
        ),
        Reader(
            "futaber favorites", ::readFutaberFavorites,
            row = { favorite(it) },
            sameKeyOtherContent = { favorite(it, title = "other $it") },
            broken = "not a favorite",
            blankKey = favorite(0).replaceFirst("b", ""),
            limit = FUTABER_MAX_FAVORITES,
            assemble = ::stringRows,
        ),
        Reader(
            "futaber tabs", ::readFutaberTabs,
            row = { firstRow(encodeFutaberTabs(listOf(FutaberTabKey("b", "$it")))) },
            sameKeyOtherContent = null,
            broken = "not a tab",
            blankKey = firstRow(encodeFutaberTabs(listOf(FutaberTabKey("b", "1")))).replaceFirst("b", ""),
            limit = null,
            assemble = ::stringRows,
        ),
        Reader(
            "ftutter drafts", ::readFtutterDrafts,
            row = { """"res:$it":{"comment":"c$it"}""" },
            sameKeyOtherContent = null, // one key per object: the store cannot hold a repeat
            broken = """"res:x":{"comment":5}""",
            blankKey = null,
            limit = null,
            assemble = { rows -> rows.joinToString(",", "{", "}") },
        ),
        Reader(
            "ftutter NG", ::readFtutterNgList,
            row = { firstRow(encodeFtutterNgList(listOf(FtutterNgRule("w$it", type = it % 4)))) },
            sameKeyOtherContent = null, // rules have no key: two rules of one word are two rules
            broken = """{"type":"x"}""",
            blankKey = """{"text":"","type":0}""",
            limit = null,
            assemble = ::jsonRows,
        ),
    )

    /** What the test put in: the expected answer follows from these alone. */
    private enum class Kind { Valid, ExactRepeat, SameKeyOtherContent, Broken, BlankKey }

    private fun expectWhole(kinds: List<Kind>, valid: Int, limit: Int?): Boolean =
        kinds.none { it == Kind.SameKeyOtherContent || it == Kind.Broken || it == Kind.BlankKey } && (limit == null || valid <= limit)

    @Test
    fun theAuditsCasesAreNotWhole() {
        readers.forEach { r ->
            r.limit?.let { limit ->
                assertTrue(r.read(r.assemble((1..limit).map(r.row))) is StoredListRead.Whole, "${r.name}: just at the limit")
                val over = r.read(r.assemble((1..limit + 1).map(r.row)))
                assertTrue(over is StoredListRead.Partial, "${r.name}: one past the limit read as $over")
            }
            r.sameKeyOtherContent?.let { other ->
                assertTrue(r.read(r.assemble(listOf(r.row(1), other(1)))) is StoredListRead.Partial, "${r.name}: two rows of one key")
            }
            r.broken?.let { assertTrue(r.read(r.assemble(listOf(r.row(1), it))) is StoredListRead.Partial, "${r.name}: a row that does not read") }
            r.blankKey?.let { assertTrue(r.read(r.assemble(listOf(r.row(1), it))) is StoredListRead.Partial, "${r.name}: a blank key") }
            assertTrue(r.read(r.assemble(listOf(r.row(2), r.row(1)))) is StoredListRead.Whole, "${r.name}: another order loses nothing")
            // A list cut short (the NG list also has a rule-per-line form, so its cut form is the JSON list's).
            val cut = if (r.name == "ftutter NG") "[" + r.row(1) else "{" + r.row(1)
            assertEquals(StoredListRead.Unreadable, r.read(cut), "${r.name}: not a list")
            assertTrue(r.read(null) is StoredListRead.Whole, "${r.name}: nothing stored")
        }
    }

    /** Seeded random lists of every kind of row, at counts around each limit. */
    @Test
    fun randomListsReadWholeExactlyWhenNothingWasLost() {
        val random = Random(20261215)
        var partial = 0
        var whole = 0
        readers.forEach { r ->
            repeat(300) {
                val count = random.nextInt(0, (r.limit ?: 12) + 4)
                val kinds = mutableListOf<Kind>()
                val rows = mutableListOf<String>()
                var valid = 0
                repeat(count) {
                    val kind = Kind.entries.filter {
                        when (it) {
                            Kind.Valid -> true
                            Kind.ExactRepeat -> valid > 0 && r.name != "ftutter drafts"
                            Kind.SameKeyOtherContent -> valid > 0 && r.sameKeyOtherContent != null
                            Kind.Broken -> r.broken != null
                            Kind.BlankKey -> r.blankKey != null
                        }
                    }.let { allowed -> if (random.nextInt(4) == 0) allowed.random(random) else Kind.Valid }
                    kinds += kind
                    rows += when (kind) {
                        Kind.Valid -> r.row(++valid)
                        Kind.ExactRepeat -> r.row(random.nextInt(1, valid + 1))
                        Kind.SameKeyOtherContent -> r.sameKeyOtherContent!!(random.nextInt(1, valid + 1))
                        Kind.Broken -> r.broken!!
                        Kind.BlankKey -> r.blankKey!!
                    }
                }
                val read = r.read(r.assemble(rows))
                val expected = expectWhole(kinds, valid, r.limit)
                assertEquals(expected, read is StoredListRead.Whole, "${r.name}: $kinds read as $read")
                if (expected) whole++ else partial++
            }
        }
        // Zero is no pass: both answers were tried.
        assertTrue(whole > 100 && partial > 100, "whole $whole, partial $partial")
    }
}
