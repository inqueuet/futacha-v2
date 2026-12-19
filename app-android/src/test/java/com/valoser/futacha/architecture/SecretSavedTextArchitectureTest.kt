package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A password or a delete key put into the saved state goes through the secret role (SecretSavedText, secretSavedText):
 * the never-cut role writes a long text to a file, and the cuttable role cuts it. A line of production code that names a
 * secret together with another saved-text role, or a rememberSaveable of a secret without the secret role, fails here.
 */
class SecretSavedTextArchitectureTest {
    private val secret = Regex("""(?i)(password|deleteKey|delete_key|\bpwd\b|passcode)""")
    private val otherRole = Regex("""\b(BoundedSavedText|BoundedSavedNullableText|boundedSavedText|restoredText|CuttableSavedText|cuttableSavedText|restoredCuttableText)\b""")
    private val secretRole = Regex("""\b(SecretSavedText|secretSavedText|restoredSecretText)\b""")

    private fun breaks(line: String): Boolean {
        if (!secret.containsMatchIn(line)) return false
        return otherRole.containsMatchIn(line) || ("rememberSaveable" in line && !secretRole.containsMatchIn(line))
    }

    private fun isCode(line: String) = line.trimStart().let { !it.startsWith("//") && !it.startsWith("*") && !it.startsWith("/*") }

    @Test fun everySavedSecretGoesThroughTheSecretRole() {
        val found = ProductionCode.files.flatMap { file ->
            file.text.lineSequence().withIndex()
                .filter { (_, line) -> isCode(line) && breaks(line) }
                .map { (index, line) -> "${file.path}:${index + 1}: ${line.trim()}" }
                .toList()
        }
        assertEquals(emptyList<String>(), found)
    }

    /** The secrets saved today; a new one is found by the rule above, a gone one shows here. */
    @Test fun theSecretsSavedTodayUseTheSecretRole() {
        val uses = ProductionCode.files.sumOf { file -> file.text.lineSequence().count { isCode(it) && secret.containsMatchIn(it) && secretRole.containsMatchIn(it) } }
        assertEquals(5, uses) // the new-thread draft's key (save and restore), two fallback delete keys, the reply's key
    }

    @Test fun theRuleFindsEachWayOfSavingASecretWrongly() {
        assertTrue(breaks("replyPassword = rememberSaveable(boardId, stateSaver = BoundedSavedText) { mutableStateOf(\"\") },"))
        assertTrue(breaks("return listOf(draft.name, draft.password).map(::boundedSavedText)"))
        assertTrue(breaks("password = restoredText(saved.getOrNull(4)) ?: \"\""))
        assertTrue(breaks("var deleteKey by rememberSaveable { mutableStateOf(\"\") }"))
        assertTrue(breaks("var fallbackDeleteKey by rememberSaveable(stateSaver = CuttableSavedText) { mutableStateOf(\"\") }"))
        assertFalse(breaks("var fallbackDeleteKey by rememberSaveable(stateSaver = SecretSavedText) { mutableStateOf(\"\") }"))
        assertFalse(breaks("replyComment = rememberSaveable(boardId, stateSaver = BoundedSavedText) { mutableStateOf(\"\") },"))
    }
}
