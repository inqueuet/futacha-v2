package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.util.JvmFileSystem
import java.nio.file.Files
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/** audit2 S17A-02: としあき(仮)'s 「タブに追加する」 adds the tab without selecting it. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class CompatAddTabKeepsSelectionTest {
    private fun tab(no: String) = "https://may.2chan.net/b/res/$no.htm".let { url ->
        ClassicTab(
            key = "tab-$no",
            canonicalUrl = url,
            originalUrl = url,
            boardKey = "may-b",
            boardName = "虹裏",
            threadNo = no,
            title = "スレ$no",
            insertedAtEpochMillis = no.toLong(),
            contentUpdatedAtEpochMillis = no.toLong()
        )
    }

    @Test
    fun addingATabWithoutSelectingKeepsTheSelectedTab() = runBlocking {
        val directory = Files.createTempDirectory("add-tab-keeps-selection").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(directory))
        try {
            store.initialize()
            store.upsertBoard(ClassicBoard("may-b", "虹裏", "https://may.2chan.net/b/", "https://may.2chan.net/b/", 0))
            store.openTab(tab("1"))
            assertEquals("tab-1", store.workspace.first().activeTabKey)

            store.openTab(tab("2"), historyEntry = null, select = false)

            assertEquals("tab-1", store.workspace.first().activeTabKey)
            assertEquals(setOf("tab-1", "tab-2"), store.tabs.first().map { it.key }.toSet())
            // Opening it still selects it.
            store.openTab(tab("2"))
            assertEquals("tab-2", store.workspace.first().activeTabKey)
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }
}
