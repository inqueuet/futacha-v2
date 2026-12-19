package com.valoser.futacha.shared.util

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** New local files never take the place of one that is there, and a failed write removes only its own file. */
class LocalNewFileTest {
    private val folder = Files.createTempDirectory("local-new-file").toFile()

    @AfterTest fun clean() { folder.deleteRecursively() }

    @Test fun aNameThatIsTakenIsLeftAsItIsAndTheNextFreeOneIsUsed() {
        File(folder, "a-1.png").writeText("there")
        File(folder, "a-1-2.png").writeText("there too")
        val made = LocalNewFile.write(folder, "a-1", ".png") { it.write("new".encodeToByteArray()) }
        assertEquals("a-1-3.png", made.name)
        assertEquals("there", File(folder, "a-1.png").readText())
        assertEquals("there too", File(folder, "a-1-2.png").readText())
        assertEquals("new", made.readText())
    }

    @Test fun everyNumberedNameTakenGivesANameOfItsOwn() {
        File(folder, "a.mp4").writeText("x")
        (2..8).forEach { File(folder, "a-$it.mp4").writeText("x") }
        val made = LocalNewFile.reserve(folder, "a", ".mp4")
        assertTrue(made.name.startsWith("a-w") && made.name.endsWith(".mp4") && made.length() == 0L, made.name)
    }

    @Test fun aFailedWriteRemovesOnlyItsOwnFile() {
        File(folder, "a.txt").writeText("there")
        assertFailsWith<IOException> { LocalNewFile.write(folder, "a", ".txt") { it.write(1); throw IOException("disk full") } }
        assertEquals(listOf("a.txt"), folder.list()!!.sorted())
        assertEquals("there", File(folder, "a.txt").readText())
    }

    @Test fun aMoveNeverGoesOverAFileThatIsThere() {
        val from = File(folder, "from").apply { writeText("moving") }
        val to = File(folder, "to").apply { writeText("kept") }
        assertFalse(LocalNewFile.moveIfAbsent(from, to))
        assertEquals("kept", to.readText())
        assertEquals("moving", from.readText())
        assertTrue(LocalNewFile.moveIfAbsent(from, File(folder, "free")))
    }

    @Test fun aFreePrefixIsOneUnderWhichNoneOfTheNamesIsTaken() {
        assertEquals("500-", LocalNewFile.freePrefix(folder, "500-", listOf("x.db", "x.db-wal")))
        File(folder, "500-x.db-wal").writeText("earlier")
        val free = LocalNewFile.freePrefix(folder, "500-", listOf("x.db", "x.db-wal"))
        assertTrue(free.startsWith("500-w") && free.endsWith("-"), free)
        val restore = LocalNewFile.freePrefix(folder.also { File(it, "x.db-before-restore-7").writeText("") }, "x.db-before-restore-7", listOf(""))
        assertTrue(restore.startsWith("x.db-before-restore-7-w"), restore)
    }
}
