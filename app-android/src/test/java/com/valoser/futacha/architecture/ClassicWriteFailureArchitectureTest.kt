package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The classic modes' store throws when a write fails (a full disk, a value too large). A launch of the screens' code that
 * writes to it catches the failure and tells it: an uncaught failure in a screen's launch ends the app. Before, the
 * picture list's settings page saved each change in a bare launch, and a failed write closed the app.
 */
class ClassicWriteFailureArchitectureTest {
    @Test fun aLaunchThatWritesToTheClassicStoreCatchesItsFailure() {
        val writes = classicWrites()
        val uncaught = ProductionCode.files.filter { "/ui/" in it.path }.flatMap { file ->
            uncaughtWrites(file.text, writes).map { "${file.nameWithExtension}:$it" }
        }
        assertEquals("launches that write to the classic store with no catch", emptyList<String>(), uncaught)
    }

    /**
     * A launcher of another file that tells its failures itself is not a `.launch`, so the rule above does not look into
     * its blocks: its own body must catch (`ToshiakiStoreWork.launchTold`, the toshiaki screens' store writes).
     */
    @Test fun aLauncherThatTellsItsFailuresCatchesThemItself() {
        val text = ProductionCode.files.single { it.nameWithExtension == "ToshiakiStoreWork.kt" }.text
        for (name in listOf("launchTold", "persist")) {
            val body = text.substringAfter("fun $name(", missingDelimiterValue = "").substringBefore("\n    }\n")
            assertTrue("$name is gone or catches nothing", Regex("""runSuspendCatching|catch\s*\(""").containsMatchIn(body))
        }
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val writes = classicWrites()
        val earlier = "onSettingChange = { key, value -> scope.launch { store.savePreference(key, value) } },"
        assertEquals(1, uncaughtWrites(earlier, writes).size)
        val now = "val _ = lasting.launch { try { store.savePreference(key, value) } catch (e: Exception) { tell(e) } }"
        assertEquals(0, uncaughtWrites(now, writes).size)
        // Through a wrapper of the same file: caught only when the wrapper's own body catches.
        val wrapper = "suspend fun safely(block: suspend () -> Unit) { try { block() } catch (e: Exception) { tell(e) } }\n"
        val plain = "suspend fun safely(block: suspend () -> Unit) { block() }\n"
        val launch = "val _ = scope.launch { safely { store.savePreference(key, value) } }"
        assertEquals(0, uncaughtWrites(wrapper + launch, writes).size)
        assertEquals(1, uncaughtWrites(plain + launch, writes).size)
    }

    private companion object {
        /** The suspending writes of the `ClassicStore` interface, read from it (a write added later is looked at too). */
        fun classicWrites(): Set<String> {
            val text = ProductionCode.files.first { it.path.endsWith("shared/src/main/kotlin/classic/ClassicStore.kt") }.text
            val body = text.substring(text.indexOf("interface ClassicStore {"))
            return Regex("""\n    suspend fun (\w+)\(""").findAll(body).map { it.groupValues[1] }
                .filter { WRITE.containsMatchIn(it) }.toSet()
        }

        private val WRITE = Regex("""^(save|delete|remove|update|set|clear|open|close|add|replace|import|restore|reorder|upsert|forget|move|mark|record|apply|register|prune|put)""")

        /** The lines of the launches in [source] whose block writes to the classic store and catches nothing. */
        fun uncaughtWrites(source: String, writes: Set<String>): List<Int> {
            val text = blankCommentsAndStrings(source)
            // A function of the same file whose own body catches (a wrapper such as `edit` in the common NG lists): a launch that
            // runs its writes inside a call to it catches them.
            val catchingWrappers = Regex("""\bfun\s+(\w+)\s*\(""").findAll(text).mapNotNull { fn ->
                val open = text.indexOf('{', fn.range.last).takeIf { it >= 0 } ?: return@mapNotNull null
                var depth = 0
                var end = open
                while (end < text.length) {
                    if (text[end] == '{') depth++
                    if (text[end] == '}' && --depth == 0) break
                    end++
                }
                fn.groupValues[1].takeIf { Regex("""catch\s*\(""").containsMatchIn(text.substring(open, minOf(end + 1, text.length))) }
            }.toSet()
            return Regex("""\.(launch|launchAlwaysCleaning)\b[^{\n]*\{""").findAll(text).mapNotNull { match ->
                val open = match.range.last
                var depth = 0
                var end = open
                while (end < text.length) {
                    if (text[end] == '{') depth++
                    if (text[end] == '}' && --depth == 0) break
                    end++
                }
                val block = text.substring(open, minOf(end + 1, text.length))
                val caught = Regex("""catch\s*\(|runCatching|runSuspendCatching|onFailure""").containsMatchIn(block) ||
                    catchingWrappers.any { Regex("""(?<![\w.])$it\s*[({]""").containsMatchIn(block) } ||
                    // ToshiakiStoreWork's waiting write, whose body catches (checked above).
                    Regex("""\bstoreWork\.persist\s*\(""").containsMatchIn(block)
                val writesToTheStore = writes.any { Regex("""\b(store|compatStore|classicStore|compatibilityStore)\??\.$it\(""").containsMatchIn(block) }
                (text.substring(0, match.range.first).count { it == '\n' } + 1).takeIf { writesToTheStore && !caught }
            }.toList()
        }
    }
}
