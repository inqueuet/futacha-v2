package com.valoser.futacha.shared.media

import com.valoser.futacha.shared.util.LatestChanges
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * What a picker is for, kept in saved state as its purpose (2026-12-15): a permit or a change number comes back only to
 * the holder that made it, and only while it still holds. A holder of an ended process starts its numbers over, so a
 * saved number equal to a new one is not the new one.
 */
class SavedPickPurposeTest {
    private val on = MediaFeatureSettings(videoEditorEnabled = true)

    @Test fun aPermitComesBackToItsGateWhileItIsCurrent() {
        val gate = MediaFeatureGate().apply { update(on) }
        val permit = assertNotNull(gate.permit(MediaFeature.VIDEO_EDITOR))
        val back = assertNotNull(gate.decode(gate.encode(permit)))
        assertEquals(MediaFeature.VIDEO_EDITOR, back.feature)
        // Turned off and on again meanwhile: the saved permit is stale.
        gate.update(MediaFeatureSettings.Disabled)
        gate.update(on)
        assertNull(gate.decode(gate.encode(permit)))
    }

    @Test fun aPermitOfAnotherGateIsNotTakenEvenWithTheSameGeneration() {
        val ended = MediaFeatureGate().apply { update(on) }
        val now = MediaFeatureGate().apply { update(on) }
        val saved = ended.encode(assertNotNull(ended.permit(MediaFeature.VIDEO_EDITOR)))
        assertNull(now.decode(saved))
        listOf(null, "", "x", "a:b", "${saved}:1", saved.replace("VIDEO_EDITOR", "NOPE")).forEach { assertNull(now.decode(it), it) }
    }

    /** A video or a photo picked behind an ended process is taken once the settings are read; "not read yet" is not "off". */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun whatWasPickedBehindAnEndedProcessWaitsForTheSettingsAndIsTaken() = runTest {
        val ended = MediaFeatureGate().apply { update(on) }
        val saved = ended.encode(assertNotNull(ended.permit(MediaFeature.VIDEO_EDITOR)))
        val now = MediaFeatureGate()
        val taken = async { now.permitForPicked(saved, MediaFeature.VIDEO_EDITOR) }
        runCurrent()
        assertEquals(false, taken.isCompleted)
        now.update(on)
        assertEquals(true, now.isCurrent(assertNotNull(taken.await())))
        // Off by the person's choice: nothing is taken, and the caller is told so (null).
        val off = MediaFeatureGate().apply { update(MediaFeatureSettings.Disabled) }
        assertNull(off.permitForPicked(saved, MediaFeature.VIDEO_EDITOR))
        // Turned off and on in this same process: the earlier pick stays refused.
        val stale = now.encode(assertNotNull(now.permit(MediaFeature.VIDEO_EDITOR)))
        now.update(MediaFeatureSettings.Disabled)
        now.update(on)
        assertNull(now.permitForPicked(stale, MediaFeature.VIDEO_EDITOR))
        assertNull(now.permitForPicked(null, MediaFeature.VIDEO_EDITOR))
    }

    @Test fun aChangeNumberComesBackOnlyToItsHolder() {
        val ended = LatestChanges<String>()
        val now = LatestChanges<String>()
        val asked = ended.ask("font")
        // The same number (the first of each holder), made by the other holder.
        assertNull(now.decode("font", ended.encode(asked)))
        val mine = now.ask("font")
        assertEquals(ended.encode(asked).substringAfterLast(':'), now.encode(mine).substringAfterLast(':'))
        val back = assertNotNull(now.decode("font", now.encode(mine)))
        assertEquals(true, now.isLatest(back))
        // A later ask makes the saved one stale, as any earlier request.
        val _ = now.ask("font")
        assertEquals(false, now.isLatest(assertNotNull(now.decode("font", now.encode(mine)))))
        listOf(null, "", ":", "x:1", now.encode(mine).substringBefore(':') + ":x").forEach { assertNull(now.decode("font", it), it) }
    }

    /** A saved request that is not whole, or of another form, takes nothing back, whichever process made it. */
    @Test fun onlyAWholeSavedRequestOfThePlaceIsTakenBack() {
        val ended = LatestChanges<String>()
        val whole = ended.encode(ended.ask("draft"), "thread", afterTheEnd = true)
        val parts = whole.split(':')
        assertEquals(4, parts.size)
        val broken = listOf(
            null, "", ":::", "::${parts[2]}:take", ended.encode(ended.ask("draft")), parts.dropLast(1).joinToString(":"), "$whole:x",
            whole.replace(":${parts[1]}:", ":x:"), whole.replace(parts[2], "0"), whole.replace(":take", ":"), whole.replace(":take", ":tell"),
        )
        for (text in broken) {
            val now = LatestChanges<String>()
            assertNull(now.takeBack("draft", text, "thread"), "$text")
            // A refusal is no change of the person's: the whole one still comes in.
            assertNotNull(now.takeBack("draft", whole, "thread"), "after $text")
        }
        val now = LatestChanges<String>()
        val mine = now.encode(now.ask("draft"), "thread", afterTheEnd = false)
        assertEquals(false, assertNotNull(now.takeBack("draft", mine, "thread")).fromEndedProcess)
        assertNull(now.takeBack("draft", mine, "other"))
    }
}
