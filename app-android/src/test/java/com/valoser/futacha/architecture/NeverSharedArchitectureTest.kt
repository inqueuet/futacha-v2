package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The provider's `files-path futacha/` cannot be narrowed, so the app's own places are refused by a table
 * (`NEVER_SHARED_DIRECTORIES` and `NEVER_SHARED_NAME_PREFIXES` in FutachaShareUris.kt). Every `private/...` place the
 * code names is in that table: seven were not (the favourites, the pasteboard, the wallpaper and the font of the frozen
 * modes, the MHT cache and its tab media, the history's set-aside deletions), so a crafted share could hand them out.
 *
 * And an own provider is told by the authority without its user part: `content://0@<package>.fileprovider/...` named
 * the app's own provider under another authority and was handed out as someone else's.
 */
class NeverSharedArchitectureTest {
    private val files get() = ProductionCode.files

    private val table by lazy {
        val text = files.single { it.nameWithExtension == "FutachaShareUris.kt" }.text
        fun list(name: String) = (Regex("""val $name = listOf\(([\s\S]*?)\n\)""").find(text) ?: Regex("""val $name = listOf\(([^\n]*)\)""").find(text))
            ?.groupValues?.get(1)
            ?.let { body -> Regex(""""([^"]+)"""").findAll(body.lines().filterNot { it.trimStart().startsWith("//") }.joinToString("\n")).map { m -> m.groupValues[1] }.toList() }.orEmpty()
        list("NEVER_SHARED_DIRECTORIES") to list("NEVER_SHARED_NAME_PREFIXES")
    }

    /** Every literal `private/...` place in the app's code (the app maps `private/` to `files/futacha/`). */
    private val privatePlaces by lazy {
        files.flatMap { f -> Regex(""""private/([^"$]+)"""").findAll(f.text).map { it.groupValues[1].trimEnd('/') }.toList() }
            .filter { Regex("""[\w.-]+(/[\w.-]+)*""").matches(it) && ".." !in it }.toSet()
    }

    @Test fun thePlacesAndTheTableAreFound() {
        assertTrue("the table: ${table.first}", table.first.size >= 10)
        assertTrue("the places: $privatePlaces", privatePlaces.size >= 15)
    }

    @Test fun everyPrivatePlaceIsNeverShared() {
        val (directories, prefixes) = table
        val open = privatePlaces.filterNot { place ->
            val path = "futacha/$place"
            directories.any { path == it || path.startsWith("$it/") } ||
                prefixes.any { prefix -> path.substringBeforeLast('/') == prefix.substringBeforeLast('/') && path.substringAfterLast('/').startsWith(prefix.substringAfterLast('/')) }
        }.sorted()
        assertEquals("private places a share can hand out (add them to NEVER_SHARED_DIRECTORIES)", emptyList<String>(), open)
    }

    @Test fun aUrisAuthorityIsReadWithoutItsUserPart() {
        val raw = files.flatMap { f ->
            val code = blankCommentsAndStrings(f.text)
            Regex("""\.authority\b""").findAll(code).filterNot { m ->
                code.substring(maxOf(0, m.range.first - 60), m.range.first).contains("contentProviderAuthority(")
            }.map { m -> "${f.nameWithExtension}:${code.substring(0, m.range.first).count { it == '\n' } + 1}" }.toList()
        }
        assertEquals("authorities read with their user part (use contentProviderAuthority)", emptyList<String>(), raw)
    }
}
