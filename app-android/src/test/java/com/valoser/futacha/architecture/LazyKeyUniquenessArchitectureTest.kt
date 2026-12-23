package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A lazy list or pager throws when two rows share a key, and rows from storage, a backup, another app or the network can
 * repeat: a word list with a repeated word ended the app as its sheet opened. Every keyed lazy list and pager takes a key
 * that is unique by its form:
 * - the row's index is part of the key (in the key's text, or as the whole key);
 * - a lookup into keys built through `uniqueLazyKeys` (directly, or by a function that returns through it);
 * - the key is the very expression the list was made distinct by (`rows.distinctBy { E }` with the key `E`, words around
 *   it allowed);
 * - otherwise `uniqueItems` / `uniqueItemsIndexed`, which make the keys unique.
 * A function given the index (`f(index, row)`) counts only when its text puts the index in the key.
 */
class LazyKeyUniquenessArchitectureTest {
    private data class Source(val name: String, val raw: String, val code: String)

    private val sources by lazy {
        ProductionCode.files.filter { it.extension == "kt" }.map { Source(it.nameWithExtension, it.text, blankCommentsAndStrings(it.text)) }
    }

    private fun closing(text: String, open: Int): Int {
        val pair = mapOf('(' to ')', '{' to '}', '[' to ']')
        val stack = ArrayDeque<Char>()
        for (i in open until text.length) {
            val c = text[i]
            if (c in pair) stack.addLast(pair.getValue(c))
            else if (stack.isNotEmpty() && c == stack.last()) {
                stack.removeLast()
                if (stack.isEmpty()) return i + 1
            }
        }
        return text.length
    }

    private val uniqueCall = Regex("""\buniqueLazy(?:Text)?Keys\(""")

    /** Functions whose text returns through uniqueLazyKeys. */
    private val uniqueBuilders by lazy {
        sources.flatMap { s ->
            Regex("""fun\s+(?:<[^>]*>\s*)?(?:[\w.]+\.)?(\w+)\s*\(""").findAll(s.code).mapNotNull { f ->
                val bodyStart = s.code.indexOfAny(charArrayOf('{', '='), closing(s.code, f.range.last))
                if (bodyStart < 0) return@mapNotNull null
                val end = if (s.code[bodyStart] == '{') closing(s.code, bodyStart) else minOf(s.code.length, s.code.indexOf("\n\n", bodyStart).let { if (it < 0) s.code.length else it })
                f.groupValues[1].takeIf { uniqueCall.containsMatchIn(s.code.substring(bodyStart, end)) }
            }.toList()
        }.toSet()
    }

    /** Functions whose single text puts their index parameter in the key (`"...$index..."`). */
    private fun putsIndexInKey(function: String, here: Source): Boolean = (sources + here).any { s ->
        Regex("""fun\s+$function\s*\(([^)]*)\)[^={\n]*=\s*\n?\s*([^\n]+)""").find(s.raw)?.let { m ->
            val index = Regex("""(\w+)\s*:\s*Int\b""").find(m.groupValues[1])?.groupValues?.get(1) ?: return@let false
            Regex("""\$\{?$index\b""").containsMatchIn(m.groupValues[2]) && !m.groupValues[2].trimStart().startsWith("if")
        } ?: Regex("""fun\s+$function\s*\(([^)]*)\)[^{]*\{\s*return\s+([^\n]+)""").find(s.raw)?.let { m ->
            val index = Regex("""(\w+)\s*:\s*Int\b""").find(m.groupValues[1])?.groupValues?.get(1) ?: return@let false
            Regex("""\$\{?$index\b""").containsMatchIn(m.groupValues[2])
        } ?: false
    }

    /** "file:line key" for each keyed lazy list or pager whose key is not unique by its form. */
    private fun found(s: Source): List<String> =
        Regex("""(?<![\w.])(items|itemsIndexed|gridItems|gridItemsIndexed|HorizontalPager|VerticalPager)\s*\(""").findAll(s.code).mapNotNull { call ->
            val argsOpen = call.range.last
            val argsEnd = closing(s.code, argsOpen)
            val args = s.code.substring(argsOpen + 1, argsEnd - 1)
            var depth = 0
            var keyAt = -1
            val keyArg = Regex("""\bkey\s*=\s*\{""")
            for (m in keyArg.findAll(args)) {
                val before = args.substring(0, m.range.first)
                depth = before.count { it == '(' || it == '{' || it == '[' } - before.count { it == ')' || it == '}' || it == ']' }
                if (depth == 0) { keyAt = m.range.last; break }
            }
            val name = call.groupValues[1]
            val line = s.code.substring(0, call.range.first).count { it == '\n' } + 1
            if (keyAt < 0) {
                // A function reference as the key (`key = ::selectionKey`): unique only when the function puts the index
                // the list hands it in its key (an indexed list, or a pager). It was not read at all.
                val reference = Regex("""\bkey\s*=\s*(?:[\w.]+)?::(\w+)""").findAll(args).firstOrNull { m ->
                    val before = args.substring(0, m.range.first)
                    before.count { it == '(' || it == '{' || it == '[' } == before.count { it == ')' || it == '}' || it == ']' }
                } ?: return@mapNotNull null
                val function = reference.groupValues[1]
                val indexed = name.endsWith("Pager") || name.endsWith("Indexed")
                return@mapNotNull if (indexed && putsIndexInKey(function, s)) null else "${s.name}:$line ::$function"
            }
            val lambdaOpen = argsOpen + 1 + keyAt
            val lambdaRaw = s.raw.substring(lambdaOpen + 1, closing(s.code, lambdaOpen) - 1)
            val params = Regex("""^\s*([\w_]+)\s*(?:,\s*([\w_()\s,]+?))?\s*->""").find(lambdaRaw)
            val body = (if (params != null) lambdaRaw.substring(params.range.last + 1) else lambdaRaw)
                .lines().joinToString(" ") { it.substringBefore("//") }.trim()
            val first = params?.groupValues?.get(1) ?: "it"
            val firstArg = s.raw.substring(argsOpen + 1, argsEnd - 1).substringBefore(",").trim()
            val indexParam = when {
                name.endsWith("Pager") || name.endsWith("Indexed") -> first
                Regex("""^(count\s*=|\d|.*\.size$|.*[cC]ount$)""").containsMatchIn(firstArg) -> first
                else -> null
            }?.takeIf { it != "_" }
            val where = "${s.name}:$line ${body.replace(Regex("""\s+"""), " ")}"
            if (uniqueByForm(s, body, indexParam, firstArg)) null else where
        }.toList()

    private fun uniqueByForm(s: Source, body: String, indexParam: String?, firstArg: String): Boolean {
        // The index as the whole key, or in the key's text.
        if (indexParam != null) {
            if (body == indexParam) return true
            if (Regex("""\$\{?$indexParam\b""").containsMatchIn(body) && !body.startsWith("if")) return true
            val call = Regex("""^(\w+)\((.*)\)$""").find(body)
            if (call != null && Regex("""\b$indexParam\b""").containsMatchIn(call.groupValues[2]) && putsIndexInKey(call.groupValues[1], s)) return true
        }
        // A lookup into unique keys (a fallback after `?:` only for a stale lookup).
        Regex("""^(\w+)(?:\[\s*\w+\s*\]|\.getOrNull\(\s*\w+\s*\))(?:\s*\?:.*)?$""").find(body)?.let { lookup ->
            val array = lookup.groupValues[1]
            // Built here, or (handed in as a parameter) where it is built.
            val here = Regex("""val\s+$array\b[^=\n]*=\s*""").findAll(s.code).map { s.code to it }.toList()
            val assigned = here.ifEmpty { sources.flatMap { o -> Regex("""val\s+$array\b[^=\n]*=\s*""").findAll(o.code).map { o.code to it } } }.map { (code, m) ->
                val start = m.range.last + 1
                code.substring(start, minOf(code.length, start + 400)).let { rhs ->
                    if (rhs.trimStart().startsWith("remember") || rhs.contains("{")) rhs.substring(0, closing(rhs, rhs.indexOf('{').coerceAtLeast(0)).coerceAtMost(rhs.length)) else rhs.substringBefore("\n")
                }
            }.toList()
            if (assigned.isNotEmpty() && assigned.all { rhs -> uniqueCall.containsMatchIn(rhs) || uniqueBuilders.any { Regex("""\b$it\(""").containsMatchIn(rhs) } }) return true
        }
        // The key is what the list was made distinct by.
        Regex("""\.distinctBy\s*\{\s*(.+?)\s*\}\s*$""").find(firstArg)?.let { d ->
            val distinct = d.groupValues[1].replace(Regex("""\s+"""), "")
            val rest = body.replace(Regex(""""[^"$]*""""), "").replace("+", "").replace(Regex("""\s+"""), "")
            if (rest == distinct) return true
        }
        return false
    }

    /**
     * "file:line key" for each reorderable row whose key is not the row's key that uniqueKeyedItems handed in: its moves
     * (`movedByKey`) are made by those keys, and a key of its own could repeat or disagree with them.
     */
    private fun reorderableFound(s: Source): List<String> =
        Regex("""(?<![\w.])ReorderableItem\s*\(""").findAll(s.code).mapNotNull { call ->
            val args = s.code.substring(call.range.last + 1, closing(s.code, call.range.last) - 1)
            val key = Regex("""\bkey\s*=\s*([^,)]+)""").find(args)?.groupValues?.get(1)?.trim() ?: return@mapNotNull null
            val before = s.code.substring(0, call.range.first)
            val handedIn = Regex("""uniqueKeyedItems\s*\(""").findAll(before).lastOrNull()?.let { keyed ->
                val content = Regex("""\)\s*\{\s*(\w+)\s*,\s*(\w+)\s*,\s*\w+\s*->""").find(before, keyed.range.last)
                content?.groupValues?.get(2)
            }
            val line = before.count { it == '\n' } + 1
            "${s.name}:$line $key".takeIf { handedIn == null || key != handedIn }
        }.toList()

    @Test fun everyReorderableRowUsesTheListsUniqueKey() {
        assertEquals(emptyList<String>(), sources.flatMap(::reorderableFound))
        fun check(text: String) = reorderableFound(Source("X.kt", text, blankCommentsAndStrings(text))).map { it.substringAfter(' ') }
        assertEquals(listOf("board.id"), check("items(boards, key = { it.id }) { board -> ReorderableItem(state, key = board.id) { } }"))
        assertEquals(emptyList<String>(), check("uniqueKeyedItems(boards, key = { it.id }) { _, rowKey, board -> ReorderableItem(state, key = rowKey) { } }"))
    }

    @Test fun everyKeyedLazyListHasUniqueKeys() {
        val all = sources.flatMap(::found)
        assertEquals("keyed lazy lists whose keys may repeat (use uniqueItems / uniqueItemsIndexed or uniqueLazyKeys)", emptyList<String>(), all)
        assertTrue("the shared part is used", sources.count { "uniqueItems" in it.code || "uniqueLazyKeys(" in it.code } >= 10)
    }

    @Test fun theRuleFindsTheEarlierForms() {
        fun check(text: String) = found(Source("X.kt", text, blankCommentsAndStrings(text))).map { it.substringAfter(' ') }
        // A plain key of a stored list (the watch words; the NG dialog).
        assertEquals(listOf("\"\$title:\$entry\""), check("""items(items = words, key = { entry -> "${'$'}title:${'$'}entry" }) { }"""))
        assertEquals(listOf("it"), check("items(current, key = { it }) { }"))
        // An index given to a function that adds it only for some rows.
        assertEquals(listOf("rowKey(index, row)"), check("""
            internal fun rowKey(index: Int, row: Row): String = if (row.mark) "m@${'$'}index" else row.key
            itemsIndexed(rows, key = { index, row -> rowKey(index, row) }) { _, _ -> }
        """))
        // A lookup into keys that were not made unique.
        assertEquals(listOf("keys[index]"), check("""
            val keys = remember(rows) { rows.map { it.id } }
            itemsIndexed(rows, key = { index, _ -> keys[index] }) { _, _ -> }
        """))
        // A function reference as the key (the history drawer, the archive search, the change log): not read before.
        assertEquals(listOf("::buildHistoryExportSelectionKey", "::id"), check("""
            items(items = displayedHistory, key = ::buildHistoryExportSelectionKey) { entry -> }
            items(filteredRules, key = ClassicNgRule::id) { rule -> }
        """))
        // Allowed forms.
        assertEquals(emptyList<String>(), check("""
            internal fun previewKey(post: Post, index: Int): String = "p-${'$'}{post.id}-${'$'}index"
            val keys = remember(rows) { uniqueLazyKeys(rows) { it.id } }
            itemsIndexed(rows, key = { index, _ -> keys[index] }) { _, _ -> }
            itemsIndexed(rows, key = { i, row -> "${'$'}{row.id}:${'$'}i" }) { _, _ -> }
            itemsIndexed(rows, key = { index, post -> previewKey(post, index) }) { _, _ -> }
            items(rows.distinctBy { it.url }, key = { "ng-" + it.url }) { }
            HorizontalPager(state = s, key = { it }) { }
        """))
    }
}
