package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Whether the line is unmetered is asked at the moment of the work, never kept: screens follow it
 * (`rememberUnmeteredNetwork`), and only work that asks right before each of its turns reads it once.
 */
class UnmeteredNetworkArchitectureTest {
    /** Loops and services that ask at the start of each turn, not while a screen is drawn. */
    private val askEachTurn = setOf(
        "AutoSaveNetworkPolicy.kt", "FutaberHistoryAndTabCheck.kt", "FutachaSharedFeatures.kt", "ToshiakiForegroundRefreshLoop.kt",
    )

    /** The part that reads the system's answer, and the one the screens use. */
    private val parts = setOf("CompatNetworkState.kt", "UnmeteredNetwork.kt")

    private val readsOnce = Regex("""\b(isCompatWifiConnected|compatUnmeteredNetworkState)\s*\(""")

    /** A plan or a request that is given the state of the line, as the picture plans were. */
    private val keepsTheLine = Regex("""\bclass \w*(Plan|Request)\b[^{]*?\bval (allowNetwork|\w*[uU]nmetered\w*|\w*[wW]ifi\w*): Boolean""")

    @Test fun onlyWorkThatAsksEachTurnReadsTheLineOnce() {
        val users = ProductionCode.files.filter { readsOnce.containsMatchIn(blankCommentsAndStrings(it.text)) }
            .map { it.nameWithExtension }.toSet()
        assertEquals("follow the line with rememberUnmeteredNetwork(), or list the work with the reason", askEachTurn + parts, users)
    }

    @Test fun noPlanKeepsTheStateOfTheLine() {
        // OriginalMediaRequest says whether the caller's one request, made at once, may use the network at all.
        val keepers = ProductionCode.files.flatMap { file ->
            keepsTheLine.findAll(blankCommentsAndStrings(file.text)).map { it.value.substringAfter("class ").substringBefore("(") }
        }.toSet()
        assertEquals(setOf("OriginalMediaRequest"), keepers)
    }

    @Test fun theRulesFindTheEarlierCode() {
        assertTrue(readsOnce.containsMatchIn("val wifiConnected = isCompatWifiConnected(LocalPlatformContext.current)"))
        assertTrue(keepsTheLine.containsMatchIn("data class HighQualityThumbnailPlan(\n    val url: String,\n    val allowNetwork: Boolean,\n"))
    }
}
