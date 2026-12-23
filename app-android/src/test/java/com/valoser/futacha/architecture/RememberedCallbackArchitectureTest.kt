package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A callback made once and kept (`remember`) reads the state of the moment it is pressed. `currentX = { inputs.x }` reads
 * the value the callback was made with: 削除 chosen again on the board screen did not end the mode, and a dialog came back.
 * A value goes through `rememberUpdatedState`; a holder of state (`inputs.lazyListState.first…`) is read through itself.
 */
class RememberedCallbackArchitectureTest {
    private companion object {
        val OLD_VALUE = Regex("""\bcurrent[A-Z]\w* = \{ ?inputs\.\w+ ?\}""")
    }

    @Test fun aKeptCallbackNeverReadsThePlainValueItWasMadeWith() {
        val found = ProductionCode.files.flatMap { file ->
            OLD_VALUE.findAll(file.text).map { "${file.nameWithExtension}: ${it.value}" }
        }
        assertEquals(emptyList<String>(), found)
    }

    @Test fun theCheckSeesTheFormThatWasWrong() {
        assertEquals(true, OLD_VALUE.containsMatchIn("currentIsDeleteMode = { inputs.isDeleteMode },"))
        assertEquals(false, OLD_VALUE.containsMatchIn("currentIsDeleteMode = { latestInputs.isDeleteMode },"))
    }
}
