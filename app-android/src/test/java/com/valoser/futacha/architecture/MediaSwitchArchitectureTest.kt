package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The settings a screen draws by are a stand-in ("all off") until the stored ones are read. An edit in progress was closed,
 * and its kept copy deleted, for that stand-in each time a screen was made again. So nothing is decided from "not
 * enabled": what ends or removes something asks the gate, whose answer tells "not read" from "off".
 */
class MediaSwitchArchitectureTest {
    private val decidedByWhatIsDrawn = Regex("""!\s*(?:enabled|\w*[sS]ettings\w*\.\w+Enabled)\b""")

    @Test fun noEditIsGivenUpForSettingsNotRead() {
        val found = ProductionCode.files.filter { "LocalMediaFeatureSettings.current" in it.text }.flatMap { file ->
            val code = AttachmentSanitizationArchitectureTest.blankCommentsAndStrings(file.text).lines()
            code.mapIndexedNotNull { at, line ->
                if (!decidedByWhatIsDrawn.containsMatchIn(line)) return@mapIndexedNotNull null
                val follows = code.subList(at, minOf(at + 7, code.size)).joinToString("\n")
                val ends = Regex("""onDismiss\(\)|\bclose\(\)|endSession\(\)|\.end\b|delete""").containsMatchIn(follows)
                if (ends && "rememberMediaFeatureSwitch" !in follows) "${file.nameWithExtension}:${at + 1}" else null
            }
        }
        assertEquals(emptyList<String>(), found)
    }

    @Test fun theEditScreensAskTheGate() {
        val asking = ProductionCode.files.filter { Regex("""(?<!fun )rememberMediaFeatureSwitch\(""").containsMatchIn(it.text) }.map { it.nameWithExtension }.toSet()
        assertTrue(asking.toString(), asking.containsAll(setOf("ImageEditActions.kt", "VideoEditActions.kt", "ImageEditorDialog.kt")))
    }

    /** The stand-in is made in the places that show it, and handed to no gate. */
    @Test fun theStandInReachesNoGate() {
        val found = ProductionCode.files.filter { Regex("""[gG]ate\w*\.update\([^)]*Disabled""").containsMatchIn(it.text) }.map { it.nameWithExtension }
        assertEquals(emptyList<String>(), found)
    }
}
