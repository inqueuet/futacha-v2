package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.classic.ftutter.encodeFtutterList
import com.valoser.futacha.shared.classic.ftutter.readFtutterList
import com.valoser.futacha.shared.classic.futaber.FutaberTabKey
import com.valoser.futacha.shared.classic.futaber.readFutaberTabs
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.ui.ftutter.FtutterDraft
import com.valoser.futacha.shared.ui.ftutter.FtutterNgRule
import com.valoser.futacha.shared.ui.ftutter.encodeFtutterDraftsForStore
import com.valoser.futacha.shared.ui.ftutter.encodeFtutterNgList
import com.valoser.futacha.shared.ui.ftutter.readFtutterDrafts
import com.valoser.futacha.shared.ui.ftutter.readFtutterHiddenThreads
import com.valoser.futacha.shared.ui.ftutter.readFtutterNgList
import com.valoser.futacha.shared.ui.futaber.FUTABER_MAX_FAVORITES
import com.valoser.futacha.shared.ui.futaber.FUTABER_PASTEBOARD_DIRECTORY
import com.valoser.futacha.shared.ui.futaber.FUTABER_PASTEBOARD_MAX_ITEMS
import com.valoser.futacha.shared.ui.futaber.FUTABER_PASTEBOARD_MAX_TEXT_CHARS
import com.valoser.futacha.shared.ui.futaber.FutaberDraft
import com.valoser.futacha.shared.ui.futaber.FutaberPasteItem
import com.valoser.futacha.shared.ui.futaber.FutaberThreadRef
import com.valoser.futacha.shared.ui.futaber.encodeFutaberDrafts
import com.valoser.futacha.shared.ui.futaber.encodeFutaberFavorites
import com.valoser.futacha.shared.ui.futaber.encodeFutaberPasteboard
import com.valoser.futacha.shared.ui.futaber.encodeFutaberTabs
import com.valoser.futacha.shared.ui.futaber.futaberFavoriteFor
import com.valoser.futacha.shared.ui.futaber.futaberPasteboardPicturesToDelete
import com.valoser.futacha.shared.ui.futaber.readFutaberDrafts
import com.valoser.futacha.shared.ui.futaber.readFutaberFavorites
import com.valoser.futacha.shared.ui.futaber.readFutaberPasteboard
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What the app writes reads back whole and the same, for every stored list ([formats]: a new reader must be added, see
 * StoredFormatRoundTripArchitectureTest). The values are made as the app makes them, from a seeded generator that takes
 * the shapes the formats allow (folders older than their rows, pictures, texts at the length limit, quotes, newlines,
 * characters outside the BMP), not the shapes the readers expect. The reader-side sweep (StoredListReadSweepTest) fed
 * hand-made bad rows to the readers; a list the writer itself wrote and the reader then cut (a folder pushed out before its
 * rows) passed it.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class StoredFormatRoundTripTest {
    /** One stored list: [write] what the app keeps of [make]'s values, [read] it back, [kept] what the writer said it kept. */
    private class Format<T>(
        val reader: String,
        val make: (Random) -> List<T>,
        val write: (List<T>) -> Pair<String, List<T>>,
        val read: (String?) -> StoredListRead<T>,
    )

    private val alphabet = listOf("a", "Z", "0", " ", "あ", "ｷﾀ", "😀", "\"", "\\", "\n", "\t", ",", "{", "]", "<b>", "&amp;", "　")
    private fun Random.text(max: Int): String = buildString {
        val target = if (nextInt(6) == 0) max else nextInt(1, maxOf(2, minOf(max, 60)))
        while (length < target) append(alphabet.random(this@text))
    }.let { if (it.length > max) it.substring(0, max).let { cut -> if (cut.last().isHighSurrogate()) cut.dropLast(1) else cut } else it }
        .ifEmpty { "a" }

    private fun pasteboard(random: Random): List<FutaberPasteItem> {
        val count = random.nextInt(0, FUTABER_PASTEBOARD_MAX_ITEMS + 12)
        val folders = (0 until count).filter { random.nextInt(5) == 0 }.map { "f$it" }.toSet()
        return (0 until count).map { i ->
            val id = if ("f$i" in folders) "f$i" else "p$i"
            val folder = folders.filter { it != id }.takeIf { it.isNotEmpty() && random.nextBoolean() && id !in folders }?.random(random)
            when {
                id in folders -> FutaberPasteItem(id = id, folderName = random.text(20).replace("\n", " ").ifBlank { "f" })
                random.nextInt(3) == 0 -> FutaberPasteItem(id = id, imageLocator = "$FUTABER_PASTEBOARD_DIRECTORY/$id.png", imageName = "$id.png", folder = folder)
                else -> FutaberPasteItem(id = id, text = random.text(FUTABER_PASTEBOARD_MAX_TEXT_CHARS).ifBlank { "t" }, folder = folder)
            }
        }
    }

    private fun favorites(random: Random): List<com.valoser.futacha.shared.ui.futaber.FutaberFavorite> =
        (0 until random.nextInt(0, FUTABER_MAX_FAVORITES + 10)).map { i ->
            val board = BoardSummary(id = "b${i % 3}", name = random.text(30), category = "", url = "https://may.2chan.net/b/", description = "")
            futaberFavoriteFor(
                board,
                FutaberThreadRef(boardId = board.id, threadId = "${1000 + i}", title = random.text(200), thumbnailUrl = "https://may.2chan.net/b/thumb/$i.jpg", replyCount = random.nextInt(-3, 2000)),
                nowEpochMillis = random.nextLong(0, 4_000_000_000_000)
            )
        }

    private val formats: List<Format<*>> = listOf(
        Format("readFutaberPasteboard", ::pasteboard, { items -> encodeFutaberPasteboard(items).let { (encoded, out) -> encoded to items.filterNot { it in out } } }, ::readFutaberPasteboard),
        Format("readFutaberFavorites", ::favorites, { items ->
            val encoded = encodeFutaberFavorites(items)
            encoded to items.take(FUTABER_MAX_FAVORITES).take(readFutaberFavorites(encoded).items.size)
        }, ::readFutaberFavorites),
        Format("readFutaberDrafts", { r -> (0 until r.nextInt(0, 12)).map { FutaberDraft("r:b:$it", subject = r.text(150), comment = r.text(3_000), updatedAt = r.nextLong(0, 1L shl 42)) } },
            { items -> encodeFutaberDrafts(items) to items }, ::readFutaberDrafts),
        Format("readFutaberTabs", { r -> (0 until r.nextInt(0, 30)).map { FutaberTabKey("b${it % 4}", "${2000 + it}") } }, { items -> encodeFutaberTabs(items) to items }, ::readFutaberTabs),
        Format("readFtutterHiddenThreads", { r ->
            (0 until r.nextInt(0, 40)).map { if (it % 5 == 4) "https://nijiurachan.net/b/news/thread/0190f3a2-7c1e-7d4f-8a2b-${(100000000000L + it)}" else "https://${listOf("may", "img", "dat").random(r)}.2chan.net/${listOf("b", "27", "jun").random(r)}/res/${3000 + it}.htm" }
        }, { items -> encodeFtutterList(items) to items }, ::readFtutterHiddenThreads),
        Format("readFtutterList", { r -> (0 until r.nextInt(0, 30)).map { "https://may.2chan.net/b/res/${4000 + it}.htm" } }, { items -> encodeFtutterList(items) to items }, ::readFtutterList),
        Format("readFtutterNgList", { r -> (0 until r.nextInt(0, 30)).map { FtutterNgRule(r.text(40).ifBlank { "w" } + it, type = it % 4) } }, { items -> encodeFtutterNgList(items) to items }, ::readFtutterNgList),
        Format("readFtutterDrafts", { r -> (0 until r.nextInt(0, 12)).map { "res:${5000 + it}" to FtutterDraft(title = r.text(40), comment = r.text(1_000)) } },
            { items -> encodeFtutterDraftsForStore(items.toMap()) to items }, ::readFtutterDrafts),
    )

    /** The readers this table covers, for StoredFormatRoundTripArchitectureTest. */
    internal val readers: List<String> get() = formats.map { it.reader }

    @Test
    fun whatTheAppWritesReadsBackWholeAndTheSame() {
        val random = Random(20261217)
        formats.forEach { format ->
            @Suppress("UNCHECKED_CAST")
            val f = format as Format<Any?>
            var nonEmpty = 0
            repeat(200) { run ->
                val made = f.make(random)
                val (stored, kept) = f.write(made)
                val read = f.read(stored)
                assertTrue(read is StoredListRead.Whole, "${f.reader} run $run: ${made.size} made, read as ${read::class.simpleName}")
                assertEquals(kept, read.items, "${f.reader} run $run")
                if (kept.isNotEmpty()) nonEmpty++
            }
            assertTrue(nonEmpty > 50, "${f.reader}: $nonEmpty runs kept something")
        }
    }

    /** The audit's pasteboard: one folder, then 40 different texts put in it; the folder is the oldest row. */
    @Test
    fun aFolderStaysWithItsRowsWhenTheListIsFull() {
        val folder = FutaberPasteItem(id = "f", folderName = "folder")
        val items = (1..FUTABER_PASTEBOARD_MAX_ITEMS).map { FutaberPasteItem(id = "t$it", text = "text $it", folder = "f") } + folder
        val (encoded, out) = encodeFutaberPasteboard(items)
        val read = readFutaberPasteboard(encoded)
        assertTrue(read is StoredListRead.Whole, "read as $read")
        assertTrue(folder in read.items)
        assertEquals(listOf("t40"), out.map { it.id })
        assertTrue(read.items.filter { it.folderName == null }.all { it.folder == "f" })
    }

    /** Rows that are not one kind are not whole: a text with a file that is not this mode's, a blank folder name with a text. */
    @Test
    fun aRowOfNoSingleKindIsNotWhole() {
        val good = """{"id":"1","text":"abc"}"""
        listOf(
            """{"id":"2","text":"abc","imageLocator":"bad"}""",
            """{"id":"2","text":"abc","folderName":""}""",
            """{"id":"2","imageLocator":"$FUTABER_PASTEBOARD_DIRECTORY/a.png","text":"x"}""",
            """{"id":"2"}""",
        ).forEach { row -> assertTrue(readFutaberPasteboard("[$good,$row]") is StoredListRead.Partial, row) }
    }

    @Test
    fun aPictureStillNamedByAnotherRowIsNotDeleted() {
        val shared = "$FUTABER_PASTEBOARD_DIRECTORY/same.png"
        val a = FutaberPasteItem(id = "a", imageLocator = shared, imageName = "a")
        val b = FutaberPasteItem(id = "b", imageLocator = shared.replace('/', '\\'), imageName = "b")
        val c = FutaberPasteItem(id = "c", imageLocator = "$FUTABER_PASTEBOARD_DIRECTORY/c.png", imageName = "c")
        val whole = StoredListRead.Whole(listOf(a, b, c))
        assertEquals(emptyList(), futaberPasteboardPicturesToDelete(whole, gone = listOf(a), kept = listOf(b, c)))
        assertEquals(listOf(shared), futaberPasteboardPicturesToDelete(whole, gone = listOf(a, b), kept = listOf(c)))
        // A row that did not read may name it too: nothing goes until the list reads whole.
        val inPart = readFutaberPasteboard(
            """[{"id":"a","imageLocator":"$shared","imageName":"a"},{"id":"x","imageLocator":"$shared","text":"t"}]"""
        )
        assertTrue(inPart is StoredListRead.Partial, "read as $inPart")
        assertEquals(emptyList(), futaberPasteboardPicturesToDelete(inPart, gone = listOf(a), kept = emptyList()))
    }

    /** A count or a time that is no number the writer writes is not whole; a stored 0 is. */
    @Test
    fun aFavoritesNumberThatIsNoNumberIsNotWhole() {
        fun row(replies: String, added: String) = """["b\n1\nt\nu\n板\n$replies\n$added"]"""
        assertTrue(readFutaberFavorites(row("0", "0")) is StoredListRead.Whole)
        listOf("?" to "0", "0" to "?", "" to "0", "-1" to "0", "0" to "-5", "99999999999" to "0", "0" to "999999999999999999999").forEach { (r, a) ->
            val read = readFutaberFavorites(row(r, a))
            assertTrue(read is StoredListRead.Partial, "$r / $a read as $read")
            assertEquals(1, read.items.size, "the favourite is still shown")
        }
    }

    /** A line that is no thread's address is not whole; an あいもげ thread is a thread whether あいもげ is on or not. */
    @Test
    fun aHiddenLineThatIsNoThreadIsNotWhole() {
        val futaba = "https://may.2chan.net/b/res/1.htm"
        assertTrue(readFtutterHiddenThreads(encodeFtutterList(listOf(futaba, "not a URL"))) is StoredListRead.Partial)
        assertTrue(readFtutterHiddenThreads(encodeFtutterList(listOf(futaba, "https://may.2chan.net/b/futaba.php"))) is StoredListRead.Partial)
        val aimoge = "https://nijiurachan.net/b/news/thread/0190f3a2-7c1e-7d4f-8a2b-123456789012"
        listOf(true, false).forEach { on ->
            val before = com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled
            com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled = on
            try {
                assertEquals(StoredListRead.Whole(listOf(futaba, aimoge)), readFtutterHiddenThreads(encodeFtutterList(listOf(futaba, aimoge))), "あいもげ on: $on")
            } finally {
                com.valoser.futacha.shared.site.AimogeAvailability.sitesEnabled = before
            }
        }
    }
}
