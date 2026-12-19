package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * An AI command's id is read only through FutachaAiCommand.id(), which knows every way of writing its name and refuses
 * an id it cannot remember. Two checks of a command delivered twice each looked up the exact name `commandId`: a link
 * with `command_id` had no id for them and ran each time it came.
 */
class AiCommandIdArchitectureTest {
    private val lookup = Regex("""(?:parameters\s*\[|\bparameter\(|\.get\(|getValue\()\s*"command_?[iI]d"""")

    private fun withoutComments(text: String) = text.lines().joinToString("\n") { it.substringBefore("//") }

    @Test fun noCommandIdIsLookedUpByName() {
        val found = ProductionCode.files.flatMap { file ->
            lookup.findAll(withoutComments(file.text)).map { "${file.nameWithExtension}:${it.value}" }.toList()
        }
        assertEquals(emptyList<String>(), found)
    }

    /**
     * Only the command's own file tells which parameter is its id (`"commandid"` after normalizing the name): the App
     * Functions service had a reading of its own, which turned an id the command cannot use into a new random one, so a
     * retry with it ran twice.
     */
    @Test fun onlyTheCommandItselfTellsWhichParameterIsItsId() {
        val found = ProductionCode.files.filter { it.nameWithExtension != "FutachaAiCommand.kt" }.flatMap { file ->
            idName.findAll(withoutComments(file.text)).map { "${file.nameWithExtension}:${it.value}" }.toList()
        }
        assertEquals(emptyList<String>(), found)
        assertEquals(1, idName.findAll("""return normalized == "commandid"""").count())
    }

    private val idName = Regex("\"commandid\"")

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            val commandId = command.parameters["commandId"]
            val id = command.parameters["commandId"]
            val other = command.parameter("command_id")
        """
        assertEquals(3, lookup.findAll(earlier).count())
        assertEquals(0, lookup.findAll("""ids.filter { (key, _) -> key.normalizedAiIdentifier() == "commandid" }""").count())
    }
}
