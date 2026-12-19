package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Patrol results are deleted the same way in every mode (CLAUDE.md, ownership 1 and asynchronous 3):
 *
 * - A delete names a result as a list showed it ([FoundPatrolResult] / [ShownPatrolResult]: its source, and its address
 *   and found time, or にじろぐ's key). There is no delete by address alone and no "delete everything": before, a list left
 *   open removed a result found after it, "すべて削除" removed results nobody saw, and a delete read the source setting
 *   again and went to the other source.
 * - A screen reads the results as they change (`observe` / `observeShown`), never once: a one-time read kept a result past
 *   its 7 days, or one deleted from the watch, and a slow read could end after a newer one.
 * - A delete sent to another app (a content provider) names its rows by equality: `strKey != ''` asked にじろぐ to remove
 *   every row it had.
 */
class PatrolDeleteArchitectureTest {
    private val files by lazy { ProductionCode.files.map { Triple(it.path, it.nameWithExtension, it.text) } }

    @Test fun everyDeleteOfPatrolResultsNamesAShownResult() {
        val owners = files.filter { (_, name, text) ->
            name == "ClassicWatcherRepository.kt" || Regex(""":\s*ToshiakiExternalWatcher\b""").containsMatchIn(text) ||
                name == "PatrolResults.kt"
        }
        assertTrue("the patrol result owners are seen", owners.size >= 4)
        val unnamed = owners.flatMap { (_, name, text) -> deletesWithoutAShownResult(blankCommentsAndStrings(text)).map { "$name: $it" } }
        assertEquals("patrol deletes that do not take a shown result", emptyList<String>(), unnamed)
    }

    @Test fun screensReadPatrolResultsAsTheyChange() {
        val screens = files.filter { (path, _, text) ->
            "/ui/" in path && Regex("""\b(ClassicWatcherRepository|watchWordMatches|ToshiakiExternalWatcher)\b""").containsMatchIn(text)
        }
        assertTrue("the screens are seen", screens.any { it.second == "FutaberApp.kt" } && screens.any { it.second == "FtutterExtensions.kt" })
        val once = screens.flatMap { (_, name, text) -> oneTimeReads(blankCommentsAndStrings(text)).map { "$name: $it" } }
        assertEquals("patrol results read once on a screen (observe them)", emptyList<String>(), once)
    }

    @Test fun aDeleteSentToAnotherAppNamesItsRows() {
        val sent = files.flatMap { (_, name, text) -> negatedResolverDeletes(text).map { "$name: $it" } }
        assertEquals("content provider deletes by a negated selection", emptyList<String>(), sent)
    }

    @Test fun theChecksFindWhatTheyLookFor() {
        assertEquals(listOf("delete(url: String, now: Long)"), deletesWithoutAShownResult(
            "suspend fun delete(url: String, now: Long) = x\nsuspend fun deleteFound(found: FoundPatrolResult, now: Long) = y\n"))
        assertEquals(listOf("deleteAll()"), deletesWithoutAShownResult("override suspend fun deleteAll() = z\n"))
        assertEquals(emptyList<String>(), deletesWithoutAShownResult("suspend fun deleteShown(shown: List<ShownPatrolResult>) = z\n"))
        assertEquals(listOf("watcher.load("), oneTimeReads("value = watcher.load(now)\n"))
        assertEquals(emptyList<String>(), oneTimeReads("watcher.observeShown { now }.collect { }\n"))
        assertEquals(1, negatedResolverDeletes("""context.contentResolver.delete(providerUri, " strKey != ?", arrayOf(""))""").size)
        assertEquals(1, negatedResolverDeletes("""resolver.delete(uri, "a <> ?", args)""").size)
        assertEquals(0, negatedResolverDeletes("""context.contentResolver.delete(providerUri, nijilogKeySelection(n), keys)""").size)
    }

    private companion object {
        /** Declarations of `delete…` functions whose parameters name no shown result. */
        fun deletesWithoutAShownResult(code: String): List<String> =
            Regex("""\bfun\s+(delete\w*)\s*\(([^)]*)\)""").findAll(code)
                .filterNot { "FoundPatrolResult" in it.groupValues[2] || "ShownPatrolResult" in it.groupValues[2] }
                .map { "${it.groupValues[1]}(${it.groupValues[2]})" }.toList()

        /** One-time reads of the list: `.load(` calls (the provider's own `load()` inside its observe is no call on a value). */
        fun oneTimeReads(code: String): List<String> = Regex("""\b\w+\.load\(""").findAll(code).map { it.value }.toList()

        /** Resolver deletes whose call text has a negated selection. */
        fun negatedResolverDeletes(code: String): List<String> =
            Regex("""\b(contentResolver|resolver)\.delete\(([^\n]*)""").findAll(code)
                .filter { Regex("""!=|<>|\bNOT\b""", RegexOption.IGNORE_CASE).containsMatchIn(it.groupValues[2]) }
                .map { it.value.trim() }.toList()
    }
}
