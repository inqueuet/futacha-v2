package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Whether a file is there is asked of the storage (`FileSystem.presence`, `isKnownMissingAt`), never read from the text
 * of an error: another failure can carry the same words, and a folder that was still there was then taken for deleted.
 */
class MissingFileByErrorTextArchitectureTest {
    private val byText = Regex("""contains\(\s*"(?:not found|no such file|does not exist|cannot find|enoent)[^"]*"""", RegexOption.IGNORE_CASE)

    @Test fun noFileIsTakenForMissingByAnErrorText() {
        val found = ProductionCode.files.filter { it.extension == "kt" && byText.containsMatchIn(it.text) }.map { it.path }
        assertEquals("a file taken for missing by the text of an error", emptyList<String>(), found)
    }

    @Test fun theRuleSeesTheForms() {
        assertEquals(true, byText.containsMatchIn("message.contains(\"No such file\", ignoreCase = true)"))
        assertEquals(false, byText.containsMatchIn("message.contains(\"timeout\")"))
    }
}
