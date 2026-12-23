package com.valoser.futacha

import com.valoser.futacha.shared.ai.FutachaAiCommand
import com.valoser.futacha.shared.ai.FutachaAiCommandId
import com.valoser.futacha.shared.ai.FutachaAiAction
import com.valoser.futacha.shared.ai.FutachaAiParameters
import com.valoser.futacha.shared.ai.acceptFutachaAiCommandParameters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** An App Function request's parameters are read whole and checked whole, as the service reads them. */
class AppFunctionParametersTest {
    private fun read(vararg properties: Pair<String, List<String>>): FutachaAiParameters {
        val given = properties.toMap()
        return when (val read = appFunctionParametersOf(given.keys.toList()) { given.getValue(it).filter(String::isNotBlank) }) {
            is AppFunctionParameters.Refused -> FutachaAiParameters.Refused(read.reason)
            is AppFunctionParameters.Read -> acceptFutachaAiCommandParameters(read.parameters)
        }
    }

    @Test fun aTextOf12000ThenAnEmojiIsRefusedNotCutToPass() {
        assertTrue(read("comment" to listOf("x".repeat(11_999) + "😀")) is FutachaAiParameters.Refused)
        assertEquals(FutachaAiParameters.Accepted(mapOf("comment" to "x".repeat(11_998) + "😀")),
            read("comment" to listOf("x".repeat(11_998) + "😀")))
    }

    @Test fun anIdAfterManySpacesIsNeverReadAsNoId() {
        // Cut first, then trimmed, it was empty: no id, and a new one made. Read whole and trimmed, it is the id.
        for (spaces in listOf(100, 12_000, 12_001, 20_000)) {
            val kept = read("commandId" to listOf(" ".repeat(spaces) + "id-1")) as FutachaAiParameters.Accepted
            assertEquals(FutachaAiCommandId.Id("id-1"), FutachaAiCommand(FutachaAiAction.OpenBoard, kept.parameters).id())
        }
    }

    @Test fun aParameterWithSeveralValuesIsRefused() {
        assertTrue(read("commandId" to listOf("a", "b")) is FutachaAiParameters.Refused)
        assertTrue(read("query" to listOf("a", "b")) is FutachaAiParameters.Refused)
        assertEquals(FutachaAiParameters.Accepted(mapOf("commandId" to "a")), read("commandId" to listOf("a", " ")))
    }
}
