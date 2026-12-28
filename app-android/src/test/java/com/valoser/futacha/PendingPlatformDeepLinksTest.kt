package com.valoser.futacha

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingPlatformDeepLinksTest {
    @Test
    fun recognizedChannelsAreLastWinsWithoutUnrelatedIntentClearingThem() {
        val first = PendingPlatformDeepLinks().withIncoming(
            ai = "futacha://ai?action=open_settings",
            thread = "https://may.2chan.net/b/res/100.htm"
        )
        val second = first.withIncoming(
            ai = null,
            thread = "https://may.2chan.net/b/res/200.htm"
        )
        val unrelated = second.withIncoming(ai = null, thread = null)

        assertEquals("futacha://ai?action=open_settings", unrelated.ai)
        assertEquals("https://may.2chan.net/b/res/200.htm", unrelated.thread)
    }

    @Test
    fun staleConsumptionCannotEraseANewerIntent() {
        val old = "https://may.2chan.net/b/res/100.htm"
        val current = "https://may.2chan.net/b/res/200.htm"
        val pending = PendingPlatformDeepLinks(thread = old)
            .withIncoming(ai = null, thread = current)

        assertEquals(pending, pending.consumeThread(old))
        assertNull(pending.consumeThread(current).thread)
    }

    @Test
    fun consumingOneChannelDoesNotEraseTheOther() {
        val ai = "futacha://ai?action=open_settings"
        val thread = "https://may.2chan.net/b/res/100.htm"
        val pending = PendingPlatformDeepLinks(ai = ai, thread = thread)

        val afterThread = pending.consumeThread(thread)
        assertEquals(ai, afterThread.ai)
        assertNull(afterThread.thread)
    }

    @Test
    fun deepLinkBoundaryRejectsLookalikeHostsAndOversizedPayloads() {
        assertTrue(isTrustedFutabaDeepLinkHost("may.2chan.net"))
        assertTrue(isTrustedFutabaDeepLinkHost("2chan.net"))
        assertTrue(isTrustedFutabaDeepLinkHost("board.futakuro.com"))
        // Only the boards: the archive and other names of the same site are not threads the app opens.
        for (host in listOf("futakuro.com", "kako.futakuro.com", "www.board.futakuro.com", "board.futakuro.com.example")) assertFalse(isTrustedFutabaDeepLinkHost(host))
        assertFalse(isTrustedFutabaDeepLinkHost("evil2chan.net"))
        assertFalse(isTrustedFutabaDeepLinkHost("2chan.net.example.com"))

        val oversized = "x".repeat(MAX_PLATFORM_DEEP_LINK_CHARS + 1)
        assertNull(oversized.boundedPlatformDeepLinkOrNull())
        assertEquals("ok", "ok".boundedPlatformDeepLinkOrNull())
    }

    @Test
    fun shortcutChannelIsLastWinsAndConsumedOnItsOwn() {
        val thread = "https://may.2chan.net/b/res/100.htm"
        val pending = PendingPlatformDeepLinks(thread = thread)
            .withIncoming(ai = null, thread = null, shortcut = "futacha://shortcut/new")
            .withIncoming(ai = null, thread = null, shortcut = "futacha://shortcut/saved")
        assertEquals("futacha://shortcut/saved", pending.shortcut)
        assertTrue(pending.hasAny)
        assertEquals(pending, pending.consumeShortcut("futacha://shortcut/new"))
        val consumed = pending.consumeShortcut("futacha://shortcut/saved")
        assertNull(consumed.shortcut)
        assertEquals(thread, consumed.thread)
        assertFalse(PendingPlatformDeepLinks(shortcut = "futacha://shortcut/new").consumeShortcut("futacha://shortcut/new").hasAny)
    }

    @Test
    fun onlyKnownShortcutLinksAreAccepted() {
        assertEquals("futacha://shortcut/new", "futacha://shortcut/new".platformShortcutLinkOrNull())
        assertEquals("futacha://shortcut/saved", "futacha://shortcut/saved/".platformShortcutLinkOrNull())
        assertNull("futacha://shortcut/other".platformShortcutLinkOrNull())
        assertNull("futacha://ai?action=open_settings".platformShortcutLinkOrNull())
        assertNull((null as String?).platformShortcutLinkOrNull())
    }

    // 12-8: the continue-reading post comes and goes with its thread link.
    @Test
    fun theContinueReadingPostComesAndGoesWithItsThread() {
        val thread = "https://may.2chan.net/b/res/100.htm"
        val withPost = PendingPlatformDeepLinks().withIncoming(ai = null, thread = thread, threadReadAloudPostId = "456")
        assertEquals("456", withPost.threadReadAloudPostId)
        // An unrelated intent keeps it; a new thread link replaces it, with or without a post.
        assertEquals("456", withPost.withIncoming(ai = "futacha://ai?action=open_settings", thread = null).threadReadAloudPostId)
        val other = withPost.withIncoming(ai = null, thread = "https://may.2chan.net/b/res/200.htm")
        assertNull(other.threadReadAloudPostId)
        assertNull(withPost.consumeThread(thread).threadReadAloudPostId)
        assertEquals(withPost, withPost.consumeThread("https://may.2chan.net/b/res/999.htm"))
        // Anything but a plain post id is dropped and the thread opens as without one.
        assertNull(PendingPlatformDeepLinks().withIncoming(ai = null, thread = thread, threadReadAloudPostId = "../x").threadReadAloudPostId)
    }

    @Test
    fun aLinkFromOutsideNamesOnlyItsHost() {
        // A user part or a backslash: Android's Uri reads may.2chan.net as the host, OkHttp reads evil.example.
        listOf(
            "https://evil.example\\@may.2chan.net/b/res/1.htm",
            "https://evil.example@may.2chan.net/b/res/1.htm",
            "https://user:pass@may.2chan.net/b/res/1.htm",
            "https://may.2chan.net\\b/res/1.htm",
        ).forEach { assertFalse(it, incomingLinkNamesOnlyItsHost(it)) }
        listOf(
            "https://may.2chan.net/b/res/1.htm",
            "https://may.2chan.net/b/res/1.htm?mail=a@b",
            "https://may.2chan.net/b/res/1.htm#a@b",
        ).forEach { assertTrue(it, incomingLinkNamesOnlyItsHost(it)) }
    }

    /** A host the manifest hands to the app and the app then refuses opens the app and shows nothing. */
    @Test
    fun everyHostTheManifestHandsOverIsTaken() {
        val manifest = java.io.File("src/main/AndroidManifest.xml").readText()
        val filter = manifest.split("<intent-filter").single { "android:host=\"*.2chan.net\"" in it }.substringBefore("</intent-filter>")
        val hosts = Regex("android:host=\"([^\"]+)\"").findAll(filter).map { it.groupValues[1].replace("*.", "may.") }.toList()
        assertEquals(listOf("may.2chan.net", "board.futakuro.com"), hosts)
        for (host in hosts) assertTrue(host, isTrustedFutabaDeepLinkHost(host))
    }
}
