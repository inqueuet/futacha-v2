package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A platform dialog (`android.app.AlertDialog`, `android.app.Dialog`, a `PopupWindow`) is a window of its own that
 * takes nothing from the screen: below API 33 the app lock's FLAG_SECURE left it uncovered, a dialog shown on an ending
 * activity failed with BadTokenException, and one left showing leaked its window. The image picker's chooser was all
 * three. So a platform dialog is shown only through the shared part (`PlatformDialog`, util/PlatformDialogs.kt), which
 * checks the activity, copies FLAG_SECURE and dismisses it with its screen. A Compose window may not turn the inherited
 * protection off (`SecureFlagPolicy.SecureOff`).
 */
class PlatformDialogArchitectureTest {
    @Test fun aPlatformDialogIsShownOnlyThroughItsPart() {
        val part = ProductionCode.files.single { it.nameWithExtension == PART }
        assertTrue("the part builds the dialogs", PLATFORM.containsMatchIn(blankCommentsAndStrings(part.text)))
        val found = ProductionCode.files.filter { it.nameWithExtension != PART }.flatMap { file ->
            platformDialogs(file.text).map { "${file.nameWithExtension}: $it" }
        }
        assertEquals("platform dialogs outside their part, and protection turned off", emptyList<String>(), found)
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            AlertDialog.Builder(context)
                .setTitle("ファイル選択アプリを選択")
                .setItems(labels) { _, i -> }
                .show()
            val sheet = android.app.Dialog(context)
            Dialog(onDismissRequest = {}, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOff)) { }
        """.trimIndent()
        assertEquals(listOf("AlertDialog.Builder(", "android.app.Dialog(", "SecureFlagPolicy.SecureOff"), platformDialogs(earlier))
        val compose = """
            AlertDialog(onDismissRequest = {}, confirmButton = {}, text = { Text("x") })
            Dialog(onDismissRequest = {}) { }
            chooser.show(context) { builder -> builder.setTitle("x") }
        """.trimIndent()
        assertEquals(emptyList<String>(), platformDialogs(compose))
    }

    private companion object {
        const val PART = "PlatformDialogs.kt"
        val PLATFORM = Regex("""\bAlertDialog\.Builder\(|\bandroid\.app\.Dialog\(|\bPopupWindow\(|\bProgressDialog\(|SecureFlagPolicy\.SecureOff""")

        fun platformDialogs(source: String): List<String> =
            PLATFORM.findAll(blankCommentsAndStrings(source)).map { it.value }.toList()
    }
}
