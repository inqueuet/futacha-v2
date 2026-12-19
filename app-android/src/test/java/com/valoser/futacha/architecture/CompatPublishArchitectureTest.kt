package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The compatibility store shows the screens what its database holds, in the order its writes committed: each list the
 * screens see changes only in a `publish…` function, and each such function first checks that the store's lock is held
 * (`checkPublishing()`), so the change is shown under the lock, right after the commit that made it.
 *
 * Before 2026-12-15 two writes patched the lists after the call returned, outside the lock, on the caller's thread: a
 * caller that resumed late put an older list over a newer one (CompatPublishOrderTest).
 */
class CompatPublishArchitectureTest {
    private val store by lazy {
        val file = ProductionCode.files.single { it.nameWithExtension == "AndroidCompatibilityStore.kt" }
        blankCommentsAndStrings(file.text)
    }

    /** The store's own flows that carry no database state: the load's failure flag and the migrations' settle flag. */
    private val notShown = setOf("loadFailedState", "migrationsSettledFlow")

    private val assignment = Regex("""\b(\w+(?:State|Flow))\.value\s*=(?!=)""")
    private val function = Regex("""\bfun\s+(?:<[^>]*>\s*)?(\w+)\s*\(""")

    @Test fun everyListTheScreensSeeChangesOnlyInAPublishFunctionUnderTheLock() {
        val found = assignment.findAll(store)
            .filter { it.groupValues[1] !in notShown }
            .mapNotNull { match ->
                val name = enclosingFunction(match.range.first)
                when {
                    name == null -> "${match.groupValues[1]} outside any function"
                    !name.startsWith("publish") -> "${match.groupValues[1]} in $name"
                    else -> null
                }
            }
            .toList()
        assertEquals("lists the screens see, changed outside a publish function", emptyList<String>(), found)
    }

    @Test fun everyFunctionThatChangesAListChecksTheLockFirst() {
        val changers = assignment.findAll(store).filter { it.groupValues[1] !in notShown }
            .mapNotNull { enclosingFunction(it.range.first) }.toSet()
        assertTrue("the store changes its lists in several functions ($changers)", changers.size >= 4)
        val unchecked = changers.filterNot { name -> bodyOf(name).startsWith("checkPublishing()") }
        assertEquals("functions changing a list without checking the lock first", emptyList<String>(), unchecked)
    }

    /** The body of the function [name] declared in the store, from just after its `{`. */
    private fun bodyOf(name: String): String {
        val declared = Regex("""\bfun\s+$name\s*\(""").find(store) ?: return ""
        val open = store.indexOf('{', declared.range.last)
        return store.substring(open + 1).trimStart()
    }

    @Test fun theChecksFindWhatTheyLookFor() {
        val code = "class S {\n    fun write() {\n        tabsState.value = x\n    }\n    private fun publishTabs() {\n        checkPublishing()\n        tabsState.value = y\n    }\n}\n"
        val found = assignment.findAll(code).map { enclosingFunction(code, it.range.first) }.toList()
        assertEquals(listOf("write", "publishTabs"), found)
    }

    private fun enclosingFunction(at: Int): String? = enclosingFunction(store, at)

    /** The name of the innermost function whose body holds [at]. */
    private fun enclosingFunction(code: String, at: Int): String? =
        function.findAll(code).filter { it.range.first < at }.lastOrNull { match ->
            val open = code.indexOf('{', match.range.last)
            if (open < 0 || open > at) return@lastOrNull false
            var depth = 0
            var i = open
            while (i < code.length) {
                when (code[i]) {
                    '{' -> depth++
                    '}' -> { depth--; if (depth == 0) break }
                }
                i++
            }
            at < i
        }?.groupValues?.get(1)
}
