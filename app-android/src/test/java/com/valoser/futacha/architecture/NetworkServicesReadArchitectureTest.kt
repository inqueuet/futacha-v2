package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The network services are built on a background job after the application starts. The application read two of them
 * through getters that threw until then; a collector of the lock that read one on a cold start ended for the rest of the
 * process, and the lock's later changes no longer reached the watch, the notifications or the shortcuts. The
 * application now waits for them (`awaitWatchSyncManagerOrNull`, `awaitHistoryRefresherOrNull`) and reads no service
 * of [com.valoser.futacha.di.NetworkServices] at once, other than its state.
 */
class NetworkServicesReadArchitectureTest {
    private val application by lazy {
        blankCommentsAndStrings(ProductionCode.files.single { it.nameWithExtension == "FutachaApplication.kt" }.text)
    }

    /** What the application may read of the network services without waiting: their state and their start. */
    private val allowed = setOf("ready", "error", "start", "awaitWatchSyncManagerOrNull", "awaitHistoryRefresherOrNull", "close")

    private fun readsAtOnce(text: String): List<String> =
        Regex("""\bnetworkServices\s*\.\s*(\w+)""").findAll(text).map { it.groupValues[1] }.filter { it !in allowed }.toList()

    @Test fun theApplicationWaitsForTheNetworkServices() {
        assertEquals(emptyList<String>(), readsAtOnce(application))
        assertTrue("a getter that throws until the services are built", !Regex("""requireMainProcessValue\(\s*"\w+"\s*,\s*networkServices""").containsMatchIn(application))
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            val watchSyncManager: WatchSyncManager
                get() = requireMainProcessValue("watchSyncManager", networkServices.watchSyncManager)
        """.trimIndent()
        assertEquals(listOf("watchSyncManager"), readsAtOnce(earlier))
    }
}
