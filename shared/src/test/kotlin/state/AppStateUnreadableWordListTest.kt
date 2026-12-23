package com.valoser.futacha.shared.state

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * L87: an NG / watch word list that is stored but cannot be read (damaged, or over the size limit) was shown as empty,
 * and the next edit saved that empty view with only the new entry, wiping every stored one.
 */
class AppStateUnreadableWordListTest {
    private val damaged = """["荒らし","晒""""
    private val tooLarge = "[" + (0 until 200_000).joinToString(",") { "\"word$it\"" } + "]"

    @Test
    fun anEditOfAnUnreadableListKeepsTheStoredOne() = runBlocking<Unit> {
        val storage = FakePlatformStateStorage()
        val store = AppStateStore(storage)
        storage.updateNgWordsJson(damaged)
        storage.updateNgHeadersJson(damaged)
        storage.updateCatalogNgWordsJson(damaged)
        storage.updateWatchWordsJson(tooLarge)
        assertTrue(tooLarge.length > APP_STATE_SETTINGS_JSON_MAX_CHARS)

        store.updateNgWords { it + "新しい語" }
        store.setNgWords(listOf("新しい語"))
        store.updateNgHeaders { it + "ID:abc" }
        store.setNgHeaders(listOf("ID:abc"))
        store.updateCatalogNgWords { it + "晒し" }
        store.setCatalogNgWords(listOf("晒し"))
        store.updateWatchWords { it + "猫" }
        store.setWatchWords(listOf("猫"))

        assertEquals(damaged, storage.ngWordsJson.first())
        assertEquals(damaged, storage.ngHeadersJson.first())
        assertEquals(damaged, storage.catalogNgWordsJson.first())
        assertEquals(tooLarge, storage.watchWordsJson.first())
        assertNotNull(store.lastStorageError.value)
    }

    /**
     * A reset whose read keeps failing answers "not reset" (the dialog stays open for another try) and writes nothing:
     * the failure went up to the dialog's button, where nothing took it, and the app ended.
     */
    @Test
    fun aResetWhoseReadFailsIsNotAResetAndDoesNotThrow() = runBlocking<Unit> {
        val fake = FakePlatformStateStorage()
        fake.updateNgWordsJson(damaged)
        // The real storage's own failure is a StorageException, no IOException: the catch of one let it through.
        val failing = kotlinx.coroutines.flow.flow<String?> { throw StorageException("storage busy", java.io.IOException("x")) }
        val storage = object : PlatformStateStorage by fake {
            override val ngHeadersJson = failing
            override val ngWordsJson = failing
            override val catalogNgWordsJson = failing
            override val watchWordsJson = failing
            override val boardWatchWordsJson = failing
        }
        val store = AppStateStore(storage)
        assertFalse(store.resetUnreadableWordList(AppStateWordList.NG_WORDS))
        assertEquals(damaged, fake.ngWordsJson.first())
        // Nor does an edit throw into the button that asked for it: it is told as not made.
        val add: (List<String>) -> List<String> = { it + "語" }
        assertEquals(WordListEdit.UNREADABLE, store.updateNgHeaders(add))
        assertEquals(WordListEdit.UNREADABLE, store.updateNgWords(add))
        assertEquals(WordListEdit.UNREADABLE, store.updateCatalogNgWords(add))
        assertEquals(WordListEdit.UNREADABLE, store.updateWatchWords(add))
        assertEquals(WordListEdit.UNREADABLE, store.updateBoardWatchWords("b", add))
        assertEquals(null, store.decideCatalogNgWords { null to true })
        assertEquals(damaged, fake.ngWordsJson.first())
    }

    /** A list longer than is read back is refused, and the stored one kept: it used to be saved, then read as empty. */
    @Test
    fun aListTooLongToReadBackIsNotSaved() = runBlocking<Unit> {
        val storage = FakePlatformStateStorage()
        val store = AppStateStore(storage)
        store.setNgWords(listOf("前の語"))
        val stored = storage.ngWordsJson.first()
        store.setNgWords((1..10_000).map { "語$it" + "あ".repeat(220) })
        assertEquals(stored, storage.ngWordsJson.first())
        assertEquals(listOf("前の語"), store.ngWords.first())

        store.setBoardWatchWords("b", listOf("猫"))
        val storedMap = storage.boardWatchWordsJson.first()
        val _ = runCatching { store.setBoardWatchWords("img", (1..10_000).map { "語$it" + "あ".repeat(220) }) }
        assertEquals(storedMap, storage.boardWatchWordsJson.first())
    }

    /** Every registered board keeps its own watch words: the boards after the 1,000th lost them on read. */
    @Test
    fun theWatchWordsOfManyBoardsAllReadBack() = runBlocking<Unit> {
        val storage = FakePlatformStateStorage()
        val store = AppStateStore(storage)
        (1..1_200).forEach { store.setBoardWatchWords("board$it", listOf("猫")) }
        val reread = AppStateStore(storage)
        assertEquals(listOf("猫"), reread.boardWatchWords.first()["board1200"])
    }

    @Test
    fun anEditOfAnUnreadableBoardWatchWordMapKeepsTheStoredOne() = runBlocking<Unit> {
        val storage = FakePlatformStateStorage()
        val store = AppStateStore(storage)
        val damagedMap = """{"b":["猫"],"img":["""
        storage.updateBoardWatchWordsJson(damagedMap)

        store.setBoardWatchWords("b", listOf("犬"))
        store.updateBoardWatchWords("img") { it + "犬" }
        assertEquals(WordListEdit.UNREADABLE, store.clearBoardWatchWordsOverride("b"))

        assertEquals(damagedMap, storage.boardWatchWordsJson.first())
        // A board without its own words starts from the global list: an unreadable global list is not edited from empty.
        storage.updateBoardWatchWordsJson("{}")
        storage.updateWatchWordsJson(damaged)
        store.updateBoardWatchWords("b") { it + "犬" }
        assertEquals("{}", storage.boardWatchWordsJson.first())
    }

    @Test
    fun anUnreadableListIsReportedAndCanBeResetToEditAgain() = runBlocking<Unit> {
        val storage = FakePlatformStateStorage()
        val store = AppStateStore(storage)
        storage.updateNgWordsJson(damaged)
        storage.updateBoardWatchWordsJson("""{"b":""")

        assertEquals(setOf(AppStateWordList.NG_WORDS, AppStateWordList.BOARD_WATCH_WORDS), store.unreadableWordLists.first())
        // A list that reads is never reset.
        assertFalse(store.resetUnreadableWordList(AppStateWordList.WATCH_WORDS))
        assertEquals(null, storage.watchWordsJson.first())

        assertTrue(store.resetUnreadableWordList(AppStateWordList.NG_WORDS))
        assertTrue(store.resetUnreadableWordList(AppStateWordList.BOARD_WATCH_WORDS))
        assertEquals(emptySet(), store.unreadableWordLists.first())
        assertEquals(emptyList(), store.ngWords.first())

        store.updateNgWords { it + "新しい語" }
        store.setBoardWatchWords("b", listOf("犬"))
        assertEquals(listOf("新しい語"), store.ngWords.first())
        assertEquals(mapOf("b" to listOf("犬")), store.boardWatchWords.first())
        assertFalse(store.resetUnreadableWordList(AppStateWordList.NG_WORDS))
        assertEquals(listOf("新しい語"), store.ngWords.first())
    }

    @Test
    fun readableAndAbsentListsAreEditedAsBefore() = runBlocking<Unit> {
        val storage = FakePlatformStateStorage()
        val store = AppStateStore(storage)
        store.updateNgWords { it + "一" }
        store.updateNgWords { it + "二" }
        store.setWatchWords(listOf("猫"))
        store.updateBoardWatchWords("b") { it + "犬" }
        assertEquals(listOf("一", "二"), store.ngWords.first())
        assertEquals(mapOf("b" to listOf("猫", "犬")), store.boardWatchWords.first())
        assertEquals(emptySet(), store.unreadableWordLists.first())
    }
}
