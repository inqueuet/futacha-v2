package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Each field of a screen's state bundle (the thread's, the catalog's, the board list's, the settings') is either saved (`rememberSaveable`, kept across the process
 * ending) or listed here with why it is not. A dialog's open flag, the filters chosen and the gallery's switch were plain
 * `remember`: the process ending took them while the reply's text, saved, came back without its dialog. Rotation does
 * not recreate the screen (MainActivity handles its configuration changes); the process ending does.
 */
class ScreenStateSaveArchitectureTest {
    @Test fun everyFieldOfTheScreenStateIsSavedOrSaysWhyNot() {
        // Found by its form, not named: the board list's state was in neither the list of files nor the saved state.
        val files = ProductionCode.files.filter { Regex("""return\s+\w+MutableStateBundle\(""").containsMatchIn(it.text) }
        assertTrue("the state bundles were found: ${files.map { it.nameWithExtension }}", files.size >= 4)
        val found = files.flatMap { file -> unsavedFields(file.text).map { "${file.nameWithExtension}#$it" } }
        assertTrue("the fields were found: ${found.size}", found.size >= 10)
        assertEquals("unsaved fields with no reason", emptyList<String>(), found.filterNot { it in RUNTIME_ONLY })
        assertEquals("stale entries", emptyList<String>(), RUNTIME_ONLY.keys.filterNot { it in found })
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            return ThreadScreenMutableStateBundle(
                isReplyDialogVisible = remember { mutableStateOf(defaults.isReplyDialogVisible) },
                selectedThreadSortOption = rememberSaveable { mutableStateOf(defaults.selectedThreadSortOption) },
                threadFilterCache = remember(threadId) { linkedMapOf() },
            )
        """.trimIndent()
        assertEquals(listOf("isReplyDialogVisible", "threadFilterCache"), unsavedFields(earlier))
    }

    private companion object {
        private const val RUNNING = "work of this process (a job, a running flag, a progress): it ends with the process"
        private const val DERIVED = "worked out again from what is saved or read again"
        private const val READ_AGAIN =
            "points into posts read again after the process ends; restored, it could name another post or picture"
        private const val ATTACHMENT =
            "an attachment's bytes, which never go into saved state (UnboundedSavedState): KeptAttachment keeps them in a " +
                "private folder of their own and saves only its id"
        private const val PENDING =
            "a picked file still being checked; it becomes the attachment, which is kept (KeptAttachment)"

        val RUNTIME_ONLY = mapOf(
            "ThreadScreenMutableStateSupport.kt#readAloudJob" to RUNNING,
            "ThreadScreenMutableStateSupport.kt#readAloudStatus" to RUNNING,
            "ThreadScreenMutableStateSupport.kt#sheetOverlayState" to READ_AGAIN,
            "ThreadScreenMutableStateSupport.kt#readAloudCancelRequestedByUser" to RUNNING,
            "ThreadScreenMutableStateSupport.kt#autoSaveJob" to RUNNING,
            "ThreadScreenMutableStateSupport.kt#manualSaveJob" to RUNNING,
            "ThreadScreenMutableStateSupport.kt#singleMediaSaveJob" to RUNNING,
            "ThreadScreenMutableStateSupport.kt#isManualSaveInProgress" to RUNNING,
            "ThreadScreenMutableStateSupport.kt#isSingleMediaSaveInProgress" to RUNNING,
            "ThreadScreenMutableStateSupport.kt#lastAutoSavePosts" to DERIVED,
            "ThreadScreenMutableStateSupport.kt#actionInProgress" to RUNNING,
            "ThreadScreenMutableStateSupport.kt#lastBusyActionNoticeAtMillis" to RUNNING,
            "ThreadScreenMutableStateSupport.kt#saidaneOverrides" to "a そうだね count shown until the thread is read again",
            "ThreadScreenMutableStateSupport.kt#postOverlayState" to READ_AGAIN,
            "ThreadScreenMutableStateSupport.kt#threadFilterCache" to DERIVED,
            "ThreadScreenMutableStateSupport.kt#replyImageData" to ATTACHMENT,
            "ThreadScreenMutableStateSupport.kt#replyPendingInput" to PENDING,
            "ThreadScreenMutableStateSupport.kt#isHistoryRefreshing" to RUNNING,
            "ThreadScreenMutableStateSupport.kt#saveProgress" to RUNNING,
            "ThreadScreenMutableStateSupport.kt#hasRestoredInitialScroll" to "the scroll is restored again from its saved position",
            "ThreadScreenMutableStateSupport.kt#currentSearchResultIndex" to DERIVED,
            "ThreadScreenMutableStateSupport.kt#mediaPreviewState" to READ_AGAIN,
            "CatalogScreenStateSupport.kt#isHistoryRefreshing" to RUNNING,
            "CatalogScreenStateSupport.kt#debouncedSearchQuery" to DERIVED,
            "CatalogScreenStateSupport.kt#createThreadImage" to ATTACHMENT,
            "CatalogScreenStateSupport.kt#createThreadPendingImage" to PENDING,
            "CatalogScreenStateSupport.kt#pastSearchRuntimeState" to RUNNING,
            "BoardManagementRuntimeSupport.kt#isMenuExpanded" to "a menu open for one touch",
            "BoardManagementRuntimeSupport.kt#isHistoryRefreshing" to RUNNING,
            "GlobalSettingsRuntimeSupport.kt#autoSavedCount" to DERIVED,
            "GlobalSettingsRuntimeSupport.kt#autoSavedSize" to DERIVED,
        )

        private val FIELD = Regex("""(?m)^\s+(\w+)\s*=\s*remember\s*[({]""")

        /** The fields of a state bundle made with plain `remember`. */
        fun unsavedFields(source: String): List<String> =
            FIELD.findAll(blankCommentsAndStrings(source)).map { it.groupValues[1] }.toList()
    }
}
