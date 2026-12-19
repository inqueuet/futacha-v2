package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.jar.JarFile

/**
 * An icon that points a way (back, forward, send, undo, a list, a help mark) is drawn from `Icons.AutoMirrored`, so it
 * turns with a right-to-left layout (the app supports RTL). Every icon the library has a mirrored version of counts:
 * the names come from the library's own classes, not a hand-written list. The non-mirrored back arrows of toshiaki
 * pointed the wrong way in a right-to-left language.
 */
class AutoMirroredIconArchitectureTest {
    private val mirrored: Set<String> by lazy {
        listOf(
            "androidx.compose.material.icons.automirrored.filled.ArrowBackKt", // core
            "androidx.compose.material.icons.automirrored.filled.SortKt", // extended
        ).flatMap { name ->
            val jar = File(Class.forName(name).protectionDomain.codeSource.location.toURI())
            JarFile(jar).use { file ->
                file.entries().asSequence().mapNotNull { ENTRY.matchEntire(it.name)?.groupValues?.get(1) }.toList()
            }
        }.toSet()
    }

    @Test fun everyIconThatPointsAWayIsTheMirroredOne() {
        assertTrue("the library lists its mirrored icons (${mirrored.size})", mirrored.size > 100)
        val breaking = ProductionCode.files.flatMap { file ->
            breaches(file.text).map { "${file.nameWithExtension}: $it" }
        }
        assertEquals("icons with a mirrored version, used without it", emptyList<String>(), breaking)
    }

    @Test fun theCheckFindsTheEarlierForms() {
        val earlier = """
            import androidx.compose.material.icons.filled.ArrowBack
            Icon(Icons.Filled.ArrowBack, contentDescription = "戻る")
            FutaberMenuItem("cache-search", "過去スレ検索", androidx.compose.material.icons.Icons.Outlined.ManageSearch)
            ClassicToolbarGlyph.SEND -> Icons.Default.Send
        """
        assertEquals(4, breaches(earlier).size)
        val now = """
            import androidx.compose.material.icons.automirrored.filled.ArrowBack
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "戻る")
            Icon(Icons.Filled.Close, contentDescription = "閉じる")
        """
        assertEquals(emptyList<String>(), breaches(now))
    }

    private fun breaches(code: String): List<String> =
        (USE.findAll(code).map { it.groupValues[1] } + IMPORT.findAll(code).map { it.groupValues[1] })
            .filter { it in mirrored }.toList()

    private companion object {
        val ENTRY = Regex("""androidx/compose/material/icons/automirrored/\w+/(\w+)Kt\.class""")
        val USE = Regex("""\bIcons\.(?:Filled|Outlined|Rounded|Sharp|TwoTone|Default)\.(\w+)\b""")
        val IMPORT = Regex("""import androidx\.compose\.material\.icons\.(?:filled|outlined|rounded|sharp|twotone)\.(\w+)\b""")
    }
}
