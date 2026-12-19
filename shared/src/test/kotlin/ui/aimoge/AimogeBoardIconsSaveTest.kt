package com.valoser.futacha.shared.ui.aimoge

import com.valoser.futacha.shared.classic.AimogeBoardIcons
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.MAX_COMPAT_PREFERENCE_VALUE_CHARS
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.repo.aimoge.AimogeBoardInfo
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The あいもげ icon table: one save per new list, bounded, never saved over icons it could not read, saved again after a failure. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class AimogeBoardIconsSaveTest {
    @AfterTest fun reset() = AimogeBoardIcons.resetForTest()

    private fun board(i: Int, icon: Boolean = true) = AimogeBoardInfo(
        "b$i", "B$i", "https://nijiurachan.net/b/b$i/", iconUrl = if (icon) "https://nijiurachan.net/i/b$i.png" else null)

    private class Counting(real: ClassicStore) : ClassicStore by real {
        var saves = 0
        var saveFails = false
        var readFails = false
        private val inner = real
        override suspend fun savePreference(key: String, value: String) {
            check(!saveFails) { "disk full" }
            saves++
            inner.savePreference(key, value)
        }
        override suspend fun loadPreference(key: String): String? { check(!readFails) { "locked" }; return inner.loadPreference(key) }
    }

    private fun withStore(block: suspend (Counting) -> Unit) = runBlocking {
        AimogeBoardIcons.resetForTest()
        val root = Files.createTempDirectory("aimoge-icons").toFile()
        val real = androidCompatibilityStore(JvmFileSystem(root))
        try {
            real.initialize()
            block(Counting(real))
        } finally {
            real.close()
            root.deleteRecursively()
        }
    }

    @Test fun tenBoardsAskedAboutSaveTheListOnceAndTheSameListNeverAgain() = withStore { store ->
        val list = (1..10).map(::board)
        repeat(10) { AimogeBoardIcons.learnAndSave(store, list) }
        assertEquals(1, store.saves)
        AimogeBoardIcons.learnAndSave(store, list + board(11))
        assertEquals(2, store.saves)
    }

    @Test fun theTableFollowsTheListAndAlwaysFitsTheStoredValue() = withStore { store ->
        AimogeBoardIcons.learnAndSave(store, (1..5).map(::board))
        AimogeBoardIcons.learnAndSave(store, listOf(board(1, icon = false)))
        assertNull(AimogeBoardIcons.icons.value["https://nijiurachan.net/b/b1/"], "a board that has no icon now loses it")

        val many = (1..2_000).map { i ->
            AimogeBoardInfo("b$i", "B$i", "https://nijiurachan.net/b/board-with-a-long-name-$i/",
                iconUrl = "https://nijiurachan.net/i/a-long-icon-path-for-board-$i.png")
        }
        many.chunked(50).forEach { AimogeBoardIcons.learnAndSave(store, it) }
        val saved = assertNotNull(store.loadPreference(AimogeBoardIcons.PREFERENCE_KEY))
        assertTrue(saved.length <= MAX_COMPAT_PREFERENCE_VALUE_CHARS)
        assertTrue(AimogeBoardIcons.icons.value.size <= AimogeBoardIcons.MAX_ICONS)
        assertNotNull(AimogeBoardIcons.icons.value[many.last().url], "the newest list is kept")
        assertTrue(many.last().url in saved)
    }

    @Test fun iconsThatCouldNotBeReadAreNotSavedOverAndAFailedSaveIsTriedAgain() = withStore { store ->
        store.savePreference(AimogeBoardIcons.PREFERENCE_KEY, """{"https://nijiurachan.net/b/old/":"https://nijiurachan.net/i/old.png"}""")
        store.saves = 0
        store.readFails = true
        AimogeBoardIcons.learnAndSave(store, listOf(board(1)))
        assertEquals(0, store.saves, "nothing is saved over icons that were not read")
        store.readFails = false
        store.saveFails = true
        AimogeBoardIcons.learnAndSave(store, listOf(board(1)))
        assertEquals(0, store.saves)
        store.saveFails = false
        AimogeBoardIcons.learnAndSave(store, listOf(board(1)))
        assertEquals(1, store.saves, "the failed save is made at the next list")
        val saved = store.loadPreference(AimogeBoardIcons.PREFERENCE_KEY)!!
        assertTrue("old.png" in saved && "b1.png" in saved)
        assertFalse("evil" in saved)
    }
}
