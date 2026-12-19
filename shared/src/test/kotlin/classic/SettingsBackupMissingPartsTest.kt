package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/**
 * A settings file's missing part is "nothing from the file", never the initial state. A file holding only its export
 * time was accepted, and its workspace (the one part a restore replaces) came out as the initial selection, which the
 * restore applied over the person's selected tab.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class SettingsBackupMissingPartsTest {
    private val boardUrl = "https://may.2chan.net/b/"
    private val key = compatBoardKey(boardUrl)
    private val board = ClassicBoard(key, "虹裏", boardUrl, boardUrl, 0)
    private fun url(no: Int) = "https://may.2chan.net/b/res/$no.htm"
    private fun tab(no: Int) = ClassicTab(compatTabKeyFor(no), url(no), url(no), key, "虹裏", "$no", "スレ$no",
        insertedAtEpochMillis = 1L, contentUpdatedAtEpochMillis = 1L)
    private fun compatTabKeyFor(no: Int) = com.valoser.futacha.shared.site.compatTabKey(url(no))
    private val workspace = ClassicWorkspaceRecord(activeTabKey = compatTabKeyFor(2), mainSelectorOpen = true, generation = 3)

    private val full: JsonObject = Json.parseToJsonElement(encodeCompatSettingsBackup(ClassicSettingsBackup(
        exportedAtEpochMillis = 1L,
        boards = listOf(board),
        tabs = listOf(tab(2)),
        history = listOf(ClassicHistoryEntry(url(2), url(2), key, "虹裏", "2", "スレ2", contentUpdatedAtEpochMillis = 1L)),
        preferences = mapOf("compat.catalog.catalogEco" to "ON"),
        workspace = workspace,
    ))).jsonObject

    private fun without(vararg keys: String) = JsonObject(full.filterKeys { it !in keys })
    private fun with(key: String, value: kotlinx.serialization.json.JsonElement) = JsonObject(full + (key to value))

    @Test fun everyPartLeftOutIsNothingFromTheFile() {
        val parts = full.keys - setOf("schemaVersion", "exportedAtEpochMillis")
        assertEquals(SETTINGS_BACKUP_CONTENT_KEYS.toSet() - "siteBoards", parts, "every part of the file is in the list")
        for (part in parts) {
            val decoded = decodeCompatSettingsBackup(without(part).toString())
            when (part) {
                "workspace" -> assertNull(decoded.workspace, "absent keeps the current selection")
                "boards" -> assertEquals(emptyList(), decoded.boards)
                "tabs" -> assertEquals(emptyList(), decoded.tabs)
                "history" -> assertEquals(emptyList(), decoded.history)
                "preferences" -> assertEquals(emptyMap(), decoded.preferences)
                else -> Unit
            }
            if (part != "workspace") assertEquals(workspace, decoded.workspace, "without $part")
        }
        assertNull(decodeCompatSettingsBackup(with("workspace", JsonNull).toString()).workspace, "null keeps it too")
    }

    @Test fun aFileWithNothingToRestoreIsRefused() {
        for (file in listOf(
            without(*SETTINGS_BACKUP_CONTENT_KEYS.toTypedArray()),
            buildJsonObject { put("exportedAtEpochMillis", 1L) },
            buildJsonObject { put("schemaVersion", 1); put("exportedAtEpochMillis", 1L) },
        )) {
            val error = assertFailsWith<IllegalArgumentException> { decodeCompatSettingsBackup(file.toString()) }
            assertEquals("バックアップに復元できる内容がありません", error.message)
        }
    }

    @Test fun aWorkspaceMissingAFieldIsAnIncompleteFile() {
        val written = full.getValue("workspace").jsonObject
        assertEquals(SETTINGS_BACKUP_WORKSPACE_KEYS.toSet(), written.keys, "every field the file writes is required")
        assertEquals(SETTINGS_BACKUP_WORKSPACE_KEYS.toSet(), ClassicWorkspaceRecord.serializer().descriptor.elementNamesForTest(),
            "a field added to the workspace is decided here: required only if every older file has it")
        for (field in written.keys + "") {
            val partial = JsonObject(written.filterKeys { it != field && field != "" })
            assertFailsWith<IllegalArgumentException>("without $field") { decodeCompatSettingsBackup(with("workspace", partial).toString()) }
        }
        assertFailsWith<IllegalArgumentException> { decodeCompatSettingsBackup(with("workspace", kotlinx.serialization.json.JsonPrimitive(1)).toString()) }
    }

    /** Absent, null and present against a store with a selected tab: only a present workspace changes it. */
    @Test fun onlyAWorkspaceInTheFileReplacesTheSelection() = runBlocking {
        for (case in listOf("absent", "null", "present")) {
            val directory = Files.createTempDirectory("backup-missing").toFile()
            val store = androidCompatibilityStore(JvmFileSystem(directory))
            try {
                store.initialize()
                store.upsertBoard(board)
                store.openTab(tab(1), null, select = true)
                store.openTab(tab(2), null, select = false)
                assertEquals(compatTabKeyFor(1), store.workspace.first().activeTabKey)
                val file = when (case) {
                    "absent" -> without("workspace")
                    "null" -> with("workspace", JsonNull)
                    else -> full
                }
                store.importSettingsBackup(file.toString())
                val expected = if (case == "present") compatTabKeyFor(2) else compatTabKeyFor(1)
                assertEquals(expected, store.workspace.first().activeTabKey, case)
            } finally { store.close(); directory.deleteRecursively() }
        }
    }

    private fun kotlinx.serialization.descriptors.SerialDescriptor.elementNamesForTest() = (0 until elementsCount).map(::getElementName).toSet()
}
