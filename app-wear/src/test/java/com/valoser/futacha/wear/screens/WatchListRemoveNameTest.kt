package com.valoser.futacha.wear.screens

import com.valoser.futacha.shared.watch.WatchListItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A screen reader tells the watch list's deletes apart: two threads whose titles start alike, or have none, get
 * different names, each naming its title, board and number. Before, the name was the shown label, the title's first 16
 * units, and the person heard the same delete twice.
 */
class WatchListRemoveNameTest {
    private fun item(id: String, title: String, board: String = "虹裏") =
        WatchListItem("https://may.2chan.net/b/res/$id.htm", "may-b", "https://may.2chan.net/b/", id, title, board, "猫", 1L, true)

    @Test fun twoLookalikeItemsHaveDifferentSpokenNames() {
        val sameStart = "ねこねこねこねこねこねこねこねこ"
        val a = item("1", sameStart + "A")
        val b = item("2", sameStart + "B")
        assertEquals("the shown labels are alike", watchListRemoveLabel(a), watchListRemoveLabel(b))
        assertNotEquals(watchListRemoveSpokenLabel(a), watchListRemoveSpokenLabel(b))
        assertEquals("消す：${sameStart}A、虹裏、No.1", watchListRemoveSpokenLabel(a))
        val untitled1 = item("3", "")
        val untitled2 = item("4", "", board = "二次元裏")
        assertNotEquals(watchListRemoveSpokenLabel(untitled1), watchListRemoveSpokenLabel(untitled2))
        assertTrue(watchListRemoveSpokenLabel(untitled1).startsWith("消す：題名なし、"))
    }

    @Test fun theListsDeleteIsGivenItsSpokenName() {
        val screen = java.io.File("src/main/java/com/valoser/futacha/wear/screens/WatchListScreen.kt").readText()
        assertTrue("spokenLabel = watchListRemoveSpokenLabel(item)" in screen)
    }
}
