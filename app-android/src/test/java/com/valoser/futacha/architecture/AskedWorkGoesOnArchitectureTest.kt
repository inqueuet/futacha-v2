package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What a person asked to be saved, exported or imported runs to its end when the screen goes (`LastingWork`). Two ways it did
 * not: the screen's leaving cancelled the job it had started there, and a drawer started the work on the screen's scope.
 * Neither said anything: no file, and no message.
 */
class AskedWorkGoesOnArchitectureTest {
    private companion object {
        /** The save of a page, a picture or a video; an auto-save is the screen's own work, and goes with it. */
        val SAVE_CANCELLED = Regex("""\b\w*(?:[mM]anualSave|MediaSave)Job(?:\(\))?\??\.cancel\(""")
        val ON_THE_SCREENS_SCOPE = Regex("""coroutineScope\.launch \{\s*try \{\s*val message = (?:inputs\.)?onHistory(?:Export|Import)\w*""")
        /** A press that stops the save, and the start of a new one (its place is free by then). */
        val ALLOWED = mapOf("ThreadScreenSaveExecutionBindingsSupport.kt" to 1, "ThreadScreenInteractionUiAggregateSupport.kt" to 1)
    }

    @Test fun noScreenStopsASaveThePersonAskedFor() {
        val found = ProductionCode.files.byName { SAVE_CANCELLED.findAll(it).count() }.filterValues { it > 0 }
        assertEquals(ALLOWED, found)
    }

    @Test fun anExportOrImportNeverRunsOnAScreensScope() {
        assertEquals(emptyList<String>(), ProductionCode.files.filter { ON_THE_SCREENS_SCOPE.containsMatchIn(it.text) }.map { it.nameWithExtension })
    }

    /** Its end is told where every screen shows it: a screen's own snackbar host goes with the screen. */
    @Test fun aScreensOwnSnackbarHostIsNotHandedToItsWork() {
        val direct = Regex("""showSnackbar = \w*(?:\.\w+)*[sS]nackbarHostState::showSnackbar""")
        assertEquals(emptyList<String>(), ProductionCode.files.filter { direct.containsMatchIn(it.text) }.map { it.nameWithExtension })
    }

    @Test fun theChecksSeeTheFormsThatWereWrong() {
        assertEquals(true, SAVE_CANCELLED.containsMatchIn("            currentSingleMediaSaveJob()?.cancel()"))
        assertEquals(true, SAVE_CANCELLED.containsMatchIn("            singleMediaSaveJob?.cancel()"))
        assertEquals(false, SAVE_CANCELLED.containsMatchIn("            autoSaveJob?.cancel()"))
        assertEquals(true, ON_THE_SCREENS_SCOPE.containsMatchIn("inputs.coroutineScope.launch {\n  try {\n   val message = inputs.onHistoryImport()"))
    }
}
