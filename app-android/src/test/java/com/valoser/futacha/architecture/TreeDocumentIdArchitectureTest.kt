package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A file in a folder the person chose is found by asking the folder's provider (`FileSystem.resolveSavedFile`): a
 * provider may give its documents ids that say nothing of their folder, so an id built from the folder's id and the
 * path opened nothing (a saved thread's pictures in such a folder could not be shown). Only the file system part builds
 * a document's address, from the ids the provider answered.
 */
class TreeDocumentIdArchitectureTest {
    @Test
    fun onlyTheFileSystemPartMakesADocumentsAddress() {
        val pattern = Regex("""/document/|buildDocumentUriUsingTree""")
        val sites = ProductionCode.files
            .filter { file -> pattern.containsMatchIn(file.text) }
            .map { it.nameWithExtension }
            .sorted()
        assertEquals(listOf("AndroidFileSystem.kt"), sites)
    }
}
