package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The saved state holds what a person typed once. A value worked out from it (the search text after the debounce, the
 * trimmed query) is remembered and worked out again from the restored input, never saved beside it: a long text pasted
 * into the thread search was saved twice and could fail the Activity's save (the Binder limit). The Lint check
 * UnboundedSavedState limits what is saved; this one keeps a derived copy out of it.
 */
class SavedStateArchitectureTest {
    private val savedDerived = Regex("""(?i)\b(debounced\w*)\s*(=|by)\s*(androidx\.compose\.runtime\.saveable\.)?rememberSaveable\b""")

    @Test fun noDebouncedValueIsSaved() {
        val found = ProductionCode.files.flatMap { file ->
            val text = AttachmentSanitizationArchitectureTest.blankCommentsAndStrings(file.text)
            savedDerived.findAll(text).map { "${file.nameWithExtension}:${it.groupValues[1]}" }.toList()
        }
        assertEquals(emptyList<String>(), found)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            var debouncedThreadSearchQuery by rememberSaveable(threadId) { mutableStateOf("") }
            debouncedSearchQuery = rememberSaveable(saveableKey) { mutableStateOf("") },
            var debouncedQuery by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
        """
        assertEquals(listOf("debouncedThreadSearchQuery", "debouncedSearchQuery", "debouncedQuery"),
            savedDerived.findAll(earlier).map { it.groupValues[1] }.toList())
    }
}
