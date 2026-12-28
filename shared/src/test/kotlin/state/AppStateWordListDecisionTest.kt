package com.valoser.futacha.shared.state

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The atomic forms the app's own word-list edits use instead of reading a list and writing it whole afterwards. */
class AppStateWordListDecisionTest {
    private val damaged = """["荒らし","晒""""

    @Test fun aDecisionIsMadeOnTheLatestStoredListAndKeepsWhatWasAddedBefore() = runBlocking<Unit> {
        val store = AppStateStore(FakePlatformStateStorage())
        store.setCatalogNgWords(listOf("前"))
        // Seen by a screen as ["前"], then another screen adds a word, then this one decides.
        store.updateCatalogNgWords { it + "別の画面" }
        val told = store.decideCatalogNgWords { current -> (current + "題名") to current.size }
        assertEquals(2, told)
        assertEquals(listOf("前", "別の画面", "題名"), store.catalogNgWords.first())
    }

    @Test fun aRefusingDecisionWritesNothingAndAnUnreadableListIsNeverDecidedOn() = runBlocking<Unit> {
        val storage = FakePlatformStateStorage()
        val store = AppStateStore(storage)
        store.setCatalogNgWords(listOf("前"))
        val before = storage.catalogNgWordsJson.first()
        assertEquals("いいえ", store.decideCatalogNgWords { null to "いいえ" })
        assertEquals(before, storage.catalogNgWordsJson.first())

        storage.updateCatalogNgWordsJson(damaged)
        var asked = false
        assertNull(store.decideCatalogNgWords { asked = true; listOf("新") to Unit })
        assertTrue(!asked)
        assertEquals(damaged, storage.catalogNgWordsJson.first())
    }

    @Test fun aWatchWordGoesToTheCommonListAndToTheBoardsOwnOnceEach() = runBlocking<Unit> {
        val storage = FakePlatformStateStorage()
        val store = AppStateStore(storage)
        val own = BoardSettingKeys("own", null)
        store.setWatchWords(listOf("Cat"))
        store.setBoardWatchWords(own, listOf("板"))
        assertEquals(WordListEdit.SAVED, store.addWatchWord(" cat ", own))
        assertEquals(WordListEdit.SAVED, store.addWatchWord("猫", BoardSettingKeys("none", null)))
        assertEquals(WordListEdit.SAVED, store.addWatchWord("犬", null))
        assertEquals(WordListEdit.SAVED, store.addWatchWord("  ", own))
        assertEquals(listOf("Cat", "猫", "犬"), store.watchWords.first())
        assertEquals(mapOf("own" to listOf("板", "cat")), store.boardWatchWords.first().filterValues { it.isNotEmpty() })

        storage.updateWatchWordsJson(damaged)
        assertEquals(WordListEdit.UNREADABLE, store.addWatchWord("鳥", null))
        assertEquals(damaged, storage.watchWordsJson.first())
    }

    @Test fun aBoardsOwnListIsEditedOnlyWhenTheBoardHasOne() = runBlocking<Unit> {
        val store = AppStateStore(FakePlatformStateStorage())
        store.setWatchWords(listOf("全体"))
        val own = BoardSettingKeys("own", null)
        val none = BoardSettingKeys("none", null)
        store.setBoardWatchWords(own, listOf("板"))
        store.updateOwnBoardWatchWords(own) { it + "猫" }
        store.updateOwnBoardWatchWords(none) { it + "猫" }
        val lists = store.boardWatchWords.first()
        assertEquals(listOf("板", "猫"), lists["own"])
        assertTrue("none" !in lists, "no list of its own is made from the global one")
    }
}
