package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every place that takes a file another app hands over in a share (EXTRA_STREAM) asks receivedShareReadable before it
 * reads it: the app reads its own provider with its own rights, so a share naming its own provider could otherwise
 * attach a never-shared picture. And it hands the share to IncomingSharedAttachment.receive, which waits for the unlock.
 */
class ReceivedShareArchitectureTest {
    private val takes = Regex("""get(Parcelable|ParcelableArrayList)Extra\s*(<[^>]*>)?\s*\(\s*(Intent\.)?EXTRA_STREAM""")

    private val asks = Regex("""(?<!fun )\bsharedAttachmentOf\(""")

    /** File → why it takes a share. */
    private val receivers = mapOf("MainActivity.kt" to "a picture or a video shared to a post")

    /** The extra is read in one place, whose answer tells no share, one that cannot be read and a file apart. */
    @Test fun theStreamIsTakenFromAShareInOnePlace() {
        assertEquals(listOf("SharedAttachment.kt"), ProductionCode.files.filter { takes.containsMatchIn(it.text) }.map { it.nameWithExtension })
    }

    @Test fun everyReceiverIsListedAndAsksBeforeItReads() {
        val found = ProductionCode.files.filter { asks.containsMatchIn(it.text) }
        assertEquals(receivers.keys, found.map { it.nameWithExtension }.toSet())
        found.forEach { file ->
            assertTrue(file.path, file.text.contains("receivedShareReadable(") && file.text.contains("IncomingSharedAttachment.receive("))
            assertTrue("${file.path} waits for the unlock", waitsForTheUnlock.containsMatchIn(file.text))
        }
    }

    private val waitsForTheUnlock = Regex("""untilShownUnlocked\s*=\s*\{[^}]*AppShownUnlocked\.awaitShownUnlocked\(\)""")

    @Test fun theRuleFindsAReceiverThatDoesNotWait() {
        assertTrue(!waitsForTheUnlock.containsMatchIn("receive(untilShownUnlocked = {}, allowed = { true })"))
        assertTrue(waitsForTheUnlock.containsMatchIn("untilShownUnlocked = { com.x.AppShownUnlocked.awaitShownUnlocked() },"))
    }

    @Test fun theRuleFindsEveryWayOfTakingAStream() {
        assertTrue(takes.containsMatchIn("incoming.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)"))
        assertTrue(takes.containsMatchIn("incoming.getParcelableExtra<android.os.Parcelable>(Intent.EXTRA_STREAM)"))
        assertTrue(takes.containsMatchIn("getParcelableArrayListExtra(EXTRA_STREAM)"))
    }
}
