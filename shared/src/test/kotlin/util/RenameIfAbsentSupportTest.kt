package com.valoser.futacha.shared.util

import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.createTempDirectory
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Phase 14 stage 4 (11-S9): the four failures the plan names (the target made first, no hard links, the old name
 * not removable, a retry with both names present) and the plain case, over real files.
 */
@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class RenameIfAbsentSupportTest {
    private val dir: Path = createTempDirectory("rename-if-absent")
    private val from = dir.resolve("a.jpg.alt")
    private val to = dir.resolve("a.jpg")

    @AfterTest fun clean() = dir.deleteRecursively()

    private open inner class NioOps : RenameIfAbsentOps {
        val calls = mutableListOf<String>()
        override fun link(from: String, to: String): LinkOutcome = try {
            Files.createLink(Paths.get(to), Paths.get(from)); calls += "link"; LinkOutcome.LINKED
        } catch (_: FileAlreadyExistsException) {
            calls += "link exists"; LinkOutcome.TARGET_EXISTS
        }
        override fun remove(path: String): Boolean = Files.deleteIfExists(Paths.get(path)).also { calls += "remove ${Paths.get(path).fileName}" }
        override fun exists(path: String): Boolean = Files.exists(Paths.get(path))
        override fun sameFile(a: String, b: String): Boolean = Files.isSameFile(Paths.get(a), Paths.get(b))
        override fun renameReplacing(from: String, to: String): Boolean =
            java.io.File(from).renameTo(java.io.File(to)).also { calls += "rename" }
    }

    @Test fun theFileMovesToTheFreeName() {
        from.writeText("new")
        assertTrue(renameFileIfAbsent(from.toString(), to.toString(), NioOps()))
        assertEquals("new", to.readText())
        assertFalse(from.exists())
    }

    @Test fun aTargetMadeFirstIsNeverReplaced() {
        from.writeText("new"); to.writeText("someone else's")
        assertFalse(renameFileIfAbsent(from.toString(), to.toString(), NioOps()))
        assertEquals("someone else's", to.readText())
        assertEquals("new", from.readText())
    }

    @Test fun withoutHardLinksTheOldCheckThenRenameIsUsed() {
        val ops = object : NioOps() { override fun link(from: String, to: String) = LinkOutcome.UNSUPPORTED }
        from.writeText("new")
        assertTrue(renameFileIfAbsent(from.toString(), to.toString(), ops))
        assertEquals("new", to.readText()); assertFalse(from.exists())

        from.writeText("newer")
        assertFalse(renameFileIfAbsent(from.toString(), to.toString(), ops))
        assertEquals("new", to.readText()); assertEquals("newer", from.readText())
    }

    @Test fun anOldNameThatWillNotGoUndoesTheLink() {
        val ops = object : NioOps() {
            override fun remove(path: String): Boolean =
                if (path == from.toString()) false.also { calls += "remove refused" } else super.remove(path)
        }
        from.writeText("new")
        assertFalse(renameFileIfAbsent(from.toString(), to.toString(), ops))
        assertEquals(listOf("link", "remove refused", "remove a.jpg"), ops.calls)
        assertFalse(to.exists()); assertEquals("new", from.readText())
    }

    @Test fun whenNeitherNameCanBeRemovedTheFileCountsAsDone() {
        val ops = object : NioOps() { override fun remove(path: String) = false }
        from.writeText("new")
        assertTrue(renameFileIfAbsent(from.toString(), to.toString(), ops))
        assertEquals("new", to.readText())
    }

    @Test fun aRetryWithBothNamesOnTheOneFileFinishesTheRename() {
        from.writeText("new")
        Files.createLink(to, from) // a call cut off between the link and the removal
        assertTrue(renameFileIfAbsent(from.toString(), to.toString(), NioOps()))
        assertEquals("new", to.readText()); assertFalse(from.exists())
    }
}
