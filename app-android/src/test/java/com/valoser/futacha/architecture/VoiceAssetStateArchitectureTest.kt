package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The voice data's state is shown only from inside the turn of the access part that decided it (`Turn.show`, which checks
 * the turn is still open), or as a failure (`showFailure`), which claims nothing about the data. An install showed "ready"
 * after its check's turn had ended, and a delete by another runtime could come between them.
 */
class VoiceAssetStateArchitectureTest {
    private val write = Regex("""\bmutableState\s*\.\s*(value\s*=(?!=)|update\b|emit\b|tryEmit\b|compareAndSet\b)""")
    private val showing = Regex("""\bfun\s+(?:VoiceAssetAccess\.Turn\.show|showFailure)\s*\(""")

    /** The functions in [code] that write the state, by name. */
    private fun writers(code: String): List<String> {
        val functions = Regex("""\bfun\s+(?:[\w.]+\.)?(\w+)\s*\(""").findAll(code).toList()
        return write.findAll(code).map { found ->
            val owner = functions.lastOrNull { it.range.first < found.range.first }
            if (owner != null && showing.containsMatchIn(owner.value)) "allowed" else owner?.groupValues?.get(1) ?: "<top>"
        }.filter { it != "allowed" }.toList()
    }

    @Test fun theStateIsWrittenOnlyByTheTwoWaysOfShowingIt() {
        val store = ProductionCode.files.single { it.nameWithExtension == "VoiceAssetStore.kt" }
        val code = blankCommentsAndStrings(store.text)
        assertEquals(2, write.findAll(code).count())
        assertEquals(emptyList<String>(), writers(code))
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            suspend fun install() {
                val alreadyInstalled = voiceAssetAccess.inspect { verify(pack(current)) }
                if (alreadyInstalled) {
                    voiceAssetAccess.inspect { clearInvalid() }
                    mutableState.value = VoiceAssetState(VoiceAssetStage.READY)
                }
            }
        """
        assertEquals(listOf("install"), writers(earlier))
        val allowed = """
            private fun VoiceAssetAccess.Turn.show(shown: VoiceAssetState) { check(open); mutableState.value = shown }
            private fun showFailure(message: String) { mutableState.value = VoiceAssetState(VoiceAssetStage.FAILED) }
        """
        assertEquals(emptyList<String>(), writers(allowed))
    }
}
