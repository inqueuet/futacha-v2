package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a screen shows of a result belongs to that result, and a gesture follows the settings of when it began. */
class ShownResultArchitectureTest {
    private val ui = ProductionCode.files.filter { it.extension == "kt" && "/ui/" in it.path }
        .map { it.nameWithExtension to blankCommentsAndStrings(it.text) }

    /** The share button kept the file of an earlier save beside a later message: the file is a part of the message's state. */
    private val savedFileApart = Regex("""mutableStateOf<[^>]*SavedMediaFile[^>]*>""")

    /** Kept inside `awaitEachGesture` before the finger comes down: the value of the last gesture's end, not of this one's start. */
    private val readBeforeFinger = Regex("""awaitEachGesture\s*\{([^{}]*?)\bawaitFirstDown\b""")
    private val stateRead = Regex("""\bval\s+\w+\s*=\s*[^\n]*(?:\.value\b|\blatest\w*\b|\bcurrent[A-Z]\w*\b)""")

    private fun early(code: String) = readBeforeFinger.findAll(code).count { stateRead.containsMatchIn(it.groupValues[1]) }

    @Test fun aSavedFileIsNotKeptApartFromItsMessage() =
        assertEquals(emptyList<String>(), ui.filter { savedFileApart.containsMatchIn(it.second) }.map { it.first })

    /** An unconfirmed report or deletion comes as `ActionResultUnknownException`; its text read by a screen was taken for a refusal. */
    @Test fun anUnconfirmedActionIsReadByItsType() {
        assertEquals(emptyList<String>(), ui.filter { "HTTP_BOARD_API_ACTION_RESULT_UNCONFIRMED" in it.second }.map { it.first })
        assertTrue(ui.any { "actionResultIsUnknown" in it.second })
    }

    @Test fun aGestureReadsItsSettingsOnceTheFingerIsDown() =
        assertEquals(emptyList<String>(), ui.filter { early(it.second) > 0 }.map { it.first })

    @Test fun theRulesSeeTheForms() {
        assertTrue(savedFileApart.containsMatchIn("var f by remember { mutableStateOf<SavedMediaFile?>(null) }"))
        assertEquals(1, early("awaitEachGesture {\n val s = settings.value\n val down = awaitFirstDown()\n}"))
        assertEquals(1, early("awaitEachGesture {\n val s = latestSettings\n val down = awaitFirstDown()\n}"))
        assertEquals(0, early("awaitEachGesture {\n val down = awaitFirstDown()\n val s = settings.value\n}"))
    }
}
