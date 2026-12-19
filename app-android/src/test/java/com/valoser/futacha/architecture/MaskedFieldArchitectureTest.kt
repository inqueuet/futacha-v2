package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A masked field (a password, an API key, a delete key) takes its edits through `MaskedInput` or `maskedEdit`, which
 * tell a refused edit: `fieldEdit` refused an over-long paste silently, and the person, who cannot see masked text,
 * saved the text that was there before (an API key kept its old value). In a file that masks a field
 * (`PasswordVisualTransformation`, or a futaber table row with `secret = true`) a visible field says so with
 * `visibleFieldEdit`, so `fieldEdit` never appears there. A new masked field falls under this by itself.
 */
class MaskedFieldArchitectureTest {
    private val masking = Regex("""PasswordVisualTransformation|\bsecret\s*=\s*true""")
    private val bareFieldEdit = Regex("""(?<![A-Za-z_])fieldEdit\s*\(""")

    private val maskingFiles by lazy {
        ProductionCode.files.filter { masking.containsMatchIn(it.text) }
            .associate { it.nameWithExtension to blankCommentsAndStrings(it.text) }
    }

    @Test fun noMaskedFieldTakesItsEditsSilently() {
        assertTrue("the rule looks at nothing", "OpenAiApiManagementScreen.kt" in maskingFiles && "FutaberPostSettingsScreen.kt" in maskingFiles)
        val silent = maskingFiles.filter { (_, code) -> bareFieldEdit.containsMatchIn(code) }.keys.sorted()
        assertEquals("files that mask a field and edit with fieldEdit (use MaskedInput, or visibleFieldEdit for a shown field)",
            emptyList<String>(), silent)
    }

    @Test fun theRuleFindsTheFormItForbids() {
        assertTrue(bareFieldEdit.containsMatchIn("key = fieldEdit(key, it, 1024)"))
        assertTrue(!bareFieldEdit.containsMatchIn("name = visibleFieldEdit(name, it, 60)"))
        assertTrue(masking.containsMatchIn("value = key, secret = true, last = true"))
    }
}
