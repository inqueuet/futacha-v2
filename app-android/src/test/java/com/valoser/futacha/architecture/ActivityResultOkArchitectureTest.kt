package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Another app's answer is read only through StartForOkResult, which gives nothing unless the answer said RESULT_OK: two
 * pickers read the data of a cancel as a chosen file and folder. Persisted grants are taken, listed and released only by
 * their one owner (PersistedGrants.kt), which counts the holders of each folder.
 */
class ActivityResultOkArchitectureTest {
    @Test fun noAnswerIsReadWithoutItsResultCode() {
        val found = ProductionCode.files.filter { RAW_RESULT.containsMatchIn(blankCommentsAndStrings(it.text)) }.map { it.nameWithExtension }
        assertEquals("the plain result contracts, which hand on a cancel's data", ALLOWED.keys, found.toSet())
    }

    @Test fun grantsAreTakenListedAndReleasedOnlyByTheirOwner() {
        val found = ProductionCode.files.filter { GRANT_CALL.containsMatchIn(blankCommentsAndStrings(it.text)) }.map { it.nameWithExtension }.toSet()
        assertEquals(setOf("PersistedGrants.kt"), found)
    }

    @Test fun theChecksFindTheEarlierForms() {
        assertEquals(true, RAW_RESULT.containsMatchIn("contract = ActivityResultContracts.StartActivityForResult()"))
        assertEquals(true, RAW_RESULT.containsMatchIn("StartIntentSenderForResult()"))
        assertEquals(true, GRANT_CALL.containsMatchIn("context.contentResolver.persistedUriPermissions.any { it.uri == uri }"))
        assertEquals(true, GRANT_CALL.containsMatchIn("resolver.releasePersistableUriPermission(uri, WRITE_GRANT)"))
    }

    private companion object {
        /** Files that may read a raw answer, and why. */
        val ALLOWED = mapOf(
            // A debug activity of the device tests: it records the raw result code of the launcher gate it tests.
            "ProfileActivityResultGateTestActivities.kt" to "records the code, uses no data",
        )
        val RAW_RESULT = Regex("""\bStart(Activity|IntentSender)ForResult\s*\(""")
        val GRANT_CALL = Regex("""\b(takePersistableUriPermission|releasePersistableUriPermission|persistedUriPermissions)\b""")
    }
}
