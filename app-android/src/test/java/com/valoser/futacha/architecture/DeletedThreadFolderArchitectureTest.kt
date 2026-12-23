package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * After the deletion of a thread, the folders found for it by name or by a scan are removed only by the one part that
 * looks at each of them under its lock first (`removeFolderOfDeletedThread`): whether the index lists it now (a save
 * after the deletion, or another thread's), whose thread its metadata names, and whether that save began after the
 * deletion. A purge that deleted the names it guessed took a number-only folder of another board's thread, and a folder
 * a new save of the same thread had just written.
 *
 * The rule: no function of the saved-thread repository named for a purge (`purge…`), other than the whole-root purge,
 * deletes a path itself.
 */
class DeletedThreadFolderArchitectureTest {
    @Test fun thePurgesOfThreadsDeleteFoldersOnlyThroughTheCheckedRemoval() {
        val file = ProductionCode.files.single { it.nameWithExtension == "SavedThreadRepository.kt" }
        val purges = purgeFunctions(blankCommentsAndStrings(file.text))
        assertTrue("the purges are seen", purges.keys.containsAll(listOf("purgeThreadStorage", "purgeIndexedThreadsStorage")))
        assertEquals("purges that delete a folder themselves", emptyList<String>(), purges.filterValues(::deletesItself).keys.toList())
        assertTrue("the checked removal is there", Regex("""\bfun\s+removeFolderOfDeletedThread\b""").containsMatchIn(file.text))
    }

    @Test fun theCheckFindsTheEarlierForm() {
        val earlier = """
            suspend fun purgeThreadStorage(threadId: String, boardId: String? = null): Result<Unit> =
                runSuspendCatchingNonCancellation {
                    candidates.forEach { storageId ->
                        ThreadStorageLockRegistry.withStorageLock(storageLockKey(storageId)) {
                            deletePath(storageId).exceptionOrNull()?.let { error -> }
                        }
                    }
                }
            suspend fun purgeAllStorage(): Result<Unit> = runSuspendCatchingNonCancellation {
                val result = fileSystem.deleteRecursively(baseDirectory)
            }
        """.trimIndent().prependIndent("    ").let { "\n" + it }
        assertEquals(listOf("purgeThreadStorage"), purgeFunctions(earlier).filterValues(::deletesItself).keys.toList())
    }

    /**
     * A deletion of history rows the person asked for looks for every copy of each row, as the deletion of one row does:
     * the purges that look at the names alone are for the size limit's background clean-up.
     */
    @Test fun aDeletionOfSeveralRowsLooksForTheCopiesOfEachRow() {
        val file = ProductionCode.files.single { it.nameWithExtension == "HistoryDeletion.kt" }
        val code = blankCommentsAndStrings(file.text)
        assertTrue("the batch purge that looks for copies is used", Regex("""\.purgeThreadsStorage\(""").containsMatchIn(code))
        assertEquals("purges that look at the names alone", emptyList<String>(),
            Regex("""\.(purgeIndexedThreadsStorage|purgeIndexedThreadStorage)\(""").findAll(code).map { it.value }.toList())
    }

    private fun deletesItself(body: String) = Regex("""\b(deletePath|deleteRecursively|delete)\s*\(""").containsMatchIn(body)

    /** Each `purge…` function but the whole-root one, with its body up to the next function of the class. */
    private fun purgeFunctions(code: String): Map<String, String> {
        val starts = Regex("""\n {4}(?:[\w@.]+\s+)*fun\s+(\w+)""").findAll(code).toList()
        return starts.mapIndexedNotNull { index, match ->
            val name = match.groupValues[1]
            if (!name.startsWith("purge") || name == "purgeAllStorage") return@mapIndexedNotNull null
            val end = starts.getOrNull(index + 1)?.range?.first ?: code.length
            name to code.substring(match.range.last + 1, end)
        }.toMap()
    }
}
