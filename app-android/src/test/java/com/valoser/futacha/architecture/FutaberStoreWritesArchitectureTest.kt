package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ふたばー風's writes of its settings and of its tab strip run in their turn on the mode's app-wide queues
 * (`futaberPreferenceWrites`, `futaberTabWrites`): a write never lands between another edit's read and its write, a
 * recreated screen shares the queue, and no lock is held over the database. Its screens make no Mutex of their own (one
 * made per composition held the database over each write and was not shared by the pages).
 */
class FutaberStoreWritesArchitectureTest {
    private val settingsWrite = Regex("""\.(savePreference|saveCatalogPreference)\s*\(""")
    private val tabWrite = Regex("""\btabWriter\.(apply|restore)\s*\(""")

    /**
     * Writes kept off the queue, each with its reason: the wallpaper's file key is written only by the wallpaper change's
     * own commit, which LatestChanges keeps in the order asked (a newer change stops an older one).
     */
    private val known = setOf("FutaberWallpaper:savePreference")

    private val screens get() = ProductionCode.files.filter { "/ui/futaber/" in it.path && it.extension == "kt" }

    @Test fun theModesScreensMakeNoMutex() {
        val made = screens.filter { Regex("""\bMutex\s*\(""").containsMatchIn(blankCommentsAndStrings(it.text)) }.map { it.name }
        assertEquals(emptyList<String>(), made)
    }

    @Test fun everySettingsAndTabWriteTakesItsTurn() {
        val found = screens.flatMap { file ->
            val code = blankCommentsAndStrings(file.text)
            outside(file.name, code, settingsWrite, "futaberPreferenceWrites") + outside(file.name, code, tabWrite, "futaberTabWrites")
        }
        assertTrue("no settings write found: the rule checks nothing", screens.any { settingsWrite.containsMatchIn(it.text) })
        assertEquals(emptyList<String>(), found.filterNot { it in known })
        assertEquals("a known write no longer there", emptyList<String>(), known.filterNot { it in found })
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            val writePreference: (String, String) -> Unit = { key, value ->
                scope.launch { preferenceMutex.withLock { store.savePreference(key, value) } }
            }
            val queued: (String, String) -> Unit = { key, value ->
                scope.launch { futaberPreferenceWrites.inTurn { store.savePreference(key, value) } }
            }
            fun restore() = scope.launch { tabWriteMutex.withLock { tabWriter.restore() } }
        """.trimIndent()
        assertEquals(listOf("Old:savePreference"), outside("Old", earlier, settingsWrite, "futaberPreferenceWrites"))
        assertEquals(listOf("Old:restore"), outside("Old", earlier, tabWrite, "futaberTabWrites"))
    }

    /** The [write]s of [code] not inside a `<queue>.inTurn { … }` block. */
    private fun outside(name: String, code: String, write: Regex, queue: String): List<String> = write.findAll(code).filterNot { m ->
        var depth = 0
        var i = m.range.first
        var inside = false
        while (--i >= 0) {
            when (code[i]) {
                '}' -> depth++
                '{' -> if (depth > 0) depth-- else if (Regex("""\b$queue\.inTurn\s*$""").containsMatchIn(code.substring(maxOf(0, i - 80), i))) {
                    inside = true
                    break
                }
            }
        }
        inside
    }.map { "$name:${it.groupValues[1]}" }.toList()
}
