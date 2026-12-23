package com.valoser.futacha.shared.ui.toshiaki

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What a person is told of a deletion follows the board's answer, never what this device did after it. */
class ToshiakiPostDeletionTest {
    private fun run(sendFails: Boolean, markFails: Boolean): List<String> = runBlocking {
        val steps = mutableListOf<String>()
        runToshiakiPostDeletion(
            imageOnly = false,
            send = { if (sendFails) error("refused"); steps += "sent" },
            tell = { steps += it },
            markDeleted = { if (markFails) error("disk full"); steps += "marked" },
            reload = { steps += "reload" },
        )
        steps
    }

    @Test fun anAcceptedDeletionIsToldAsSentWhateverTheDeviceDoesAfterIt() {
        assertEquals(listOf("sent", "削除を送信しました", "marked", "reload"), run(sendFails = false, markFails = false))
        assertEquals(listOf("sent", "削除を送信しました", "reload"), run(sendFails = false, markFails = true))
    }

    @Test fun aRefusedDeletionMarksAndReloadsNothing() {
        val steps = run(sendFails = true, markFails = false)
        assertEquals(1, steps.size, "$steps")
        assertTrue("送信しました" !in steps.single(), steps.single())
    }
}
