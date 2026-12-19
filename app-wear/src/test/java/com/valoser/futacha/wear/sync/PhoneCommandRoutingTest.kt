package com.valoser.futacha.wear.sync

import org.junit.Assert.assertEquals
import org.junit.Test

/** Pins where a watch command goes (Phase 9, 9-1). */
class PhoneCommandRoutingTest {
    @Test
    fun nearbyNodesArePreferred() {
        val nodes = listOf("far" to false, "near" to true)
        assertEquals(listOf("near" to true), pickWatchTargetNodes(nodes) { it.second })
        val farOnly = listOf("far" to false)
        assertEquals(farOnly, pickWatchTargetNodes(farOnly) { it.second })
        assertEquals(emptyList<Pair<String, Boolean>>(), pickWatchTargetNodes(emptyList<Pair<String, Boolean>>()) { it.second })
    }

    @Test
    fun everyRequestIsAMessageToAV2PhoneAndFailsAtOnceWithoutOne() {
        // The client and the part that finds the phone and sends (CommandSend) together.
        val source = listOf("PhoneCommandClient.kt", "CommandSend.kt").joinToString("\n") { name ->
            listOf(
                java.io.File("src/main/java/com/valoser/futacha/wear/sync/$name"),
                java.io.File("app-wear/src/main/java/com/valoser/futacha/wear/sync/$name")
            ).first { it.exists() }.readText()
        }
        // Nothing is queued as a DataItem any more, Refresh and the snapshot request included.
        listOf("putDataItem", "PutDataMapRequest", "WATCH_MESSAGE_FALLBACK_TIMEOUT_MILLIS").forEach {
            assertEquals(it, false, source.contains(it))
        }
        assertEquals(true, source.contains("getCapability(WATCH_PHONE_CAPABILITY, CapabilityClient.FILTER_REACHABLE)"))
        assertEquals(false, source.contains("connectedNodes"))
    }
}
