package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A command from the watch is changed into its type once, right after it is read (receiveWatchCommand), and the phone
 * acts only on that type: no handler takes the raw [com.valoser.futacha.shared.watch.WatchCommand] (every field
 * optional) and looks for its fields again. The functions that take it are the receiver, the phone's check for a
 * repeated command (its id only) and the one that hands it to the receiver, and the watch's sender; a new one fails here.
 */
class WatchCommandArchitectureTest {
    private val allowed = mapOf(
        "ReceivedWatchCommand.kt: receiveWatchCommand" to "the receiver: changes it into its type",
        "WatchSyncManager.kt: handleCommand" to "hands it to the receiver and acts on what comes back",
        "WatchSyncManager.kt: isDuplicateCommand" to "reads only the command's id, before it is received",
        "PhoneCommandClient.kt: encodeWatchCommandWithinLimit" to "the watch's sender: writes it for the wire",
        "PhoneCommandClient.kt: sendCommand" to "the watch's sender: sends what the watch made",
        "PhoneCommandClient.kt: sendOpenCommandAndBringPhoneAppToFront" to "the watch's sender: sends an open and asks the phone to come forward",
    )

    @Test fun onlyTheReceiverTakesTheRawCommand() {
        val taking = ProductionCode.files.flatMap { file ->
            file.functions(includeNested = true, includeLocal = true)
                .filter { function -> function.parameters.any { it.type.name.substringAfterLast('.').removeSuffix("?") == "WatchCommand" } }
                .map { "${file.nameWithExtension}: ${it.name}" }
        }.toSortedSet()
        assertEquals("functions that take the raw watch command", allowed.keys.toSortedSet(), taking)
    }
}
