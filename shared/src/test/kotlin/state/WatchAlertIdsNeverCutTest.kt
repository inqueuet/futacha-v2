package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.audio.SPEECH_VOICE_KEY
import com.valoser.futacha.shared.audio.speechSettingsFromPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * An id, a URL or a key is never cut (2026-12-15: the watch alert cut its thread id and board URL, and a cut id named
 * another thread). One over its limit is refused whole; only what is shown is cut, never inside a character.
 */
class WatchAlertIdsNeverCutTest {
    private fun match(
        threadId: String = "123",
        boardId: String = "may-b",
        boardUrl: String = "https://may.2chan.net/b/",
        title: String = "スレ",
        image: String = "https://may.2chan.net/b/thumb/1s.jpg",
        boardName: String = "二次元裏",
    ) = CatalogWatchAlertMatch.of(threadId, boardId, boardName, boardUrl, title, image, 3, 1L)

    @Test fun anIdOrAUrlJustWithinItsLimitIsKeptWhole() {
        val kept = match(
            threadId = "1".repeat(CatalogWatchAlertMatch.THREAD_ID_MAX_CHARS),
            boardId = "b".repeat(CatalogWatchAlertMatch.BOARD_ID_MAX_CHARS),
            boardUrl = "u".repeat(CatalogWatchAlertMatch.URL_MAX_CHARS),
        ) ?: error("an id and a URL at their limits were refused")
        assertEquals(CatalogWatchAlertMatch.THREAD_ID_MAX_CHARS, kept.threadId.length)
        assertEquals(CatalogWatchAlertMatch.BOARD_ID_MAX_CHARS, kept.boardId.length)
        assertEquals(CatalogWatchAlertMatch.URL_MAX_CHARS, kept.boardUrl.length)
    }

    @Test fun anIdOrAUrlOverItsLimitRefusesTheAlert() {
        assertNull(match(threadId = "1".repeat(CatalogWatchAlertMatch.THREAD_ID_MAX_CHARS + 1)))
        assertNull(match(boardId = "b".repeat(CatalogWatchAlertMatch.BOARD_ID_MAX_CHARS + 1)))
        assertNull(match(boardUrl = "u".repeat(CatalogWatchAlertMatch.URL_MAX_CHARS + 1)))
        assertNull(match(threadId = " "))
    }

    @Test fun anImageAddressOverItsLimitIsLeftOutNotCut() {
        assertEquals("", match(image = "i".repeat(CatalogWatchAlertMatch.URL_MAX_CHARS + 1))!!.titleImageUrl)
        val atLimit = "i".repeat(CatalogWatchAlertMatch.URL_MAX_CHARS)
        assertEquals(atLimit, match(image = atLimit)!!.titleImageUrl)
    }

    @Test fun theTitleIsCutNeverInsideACharacter() {
        val title = "あ".repeat(CatalogWatchAlertMatch.TITLE_MAX_CHARS - 1) + "🐱" + "い"
        assertEquals("あ".repeat(CatalogWatchAlertMatch.TITLE_MAX_CHARS - 1), match(title = title)!!.title)
        val name = "b".repeat(CatalogWatchAlertMatch.BOARD_NAME_MAX_CHARS - 1) + "👨‍👩‍👧"
        assertEquals("b".repeat(CatalogWatchAlertMatch.BOARD_NAME_MAX_CHARS - 1), match(boardName = name)!!.boardName)
    }

    @Test fun aLedgerKeyIsNeverCut() {
        val long = "k".repeat(8_193)
        val within = "w".repeat(8_192)
        val read = WatchAlertNotificationLedger.readEntries("1\t$long\n2\t$within\n3\tshort")
        assertEquals(listOf(within, "short"), read.map { it.key })
        assertEquals(listOf("short"), WatchAlertNotificationLedger.readEntries(null, setOf(long, "short")).map { it.key })
    }

    @Test fun aLedgerTooLongIsReadToItsLastWholeLine() {
        // Fewer lines than the read takes, and longer than the read keeps: the size limit falls inside a line.
        val lines = (1..15_000).map { "$it\tkey-$it-${"x".repeat(200)}-end" }
        val text = lines.joinToString("\n")
        val read = WatchAlertNotificationLedger.readEntries(text)
        // Every key read is one that was written: none is a cut one.
        val written = lines.map { it.substringAfter('\t') }.toSet()
        assertEquals(emptyList<String>(), read.map { it.key }.filterNot { it in written })
    }

    @Test fun aVoiceIdOverItsLimitIsNoChoiceNotACutOne() {
        assertEquals("", speechSettingsFromPreferences(mapOf(SPEECH_VOICE_KEY to "v".repeat(513))).voiceId)
        assertEquals("v".repeat(512), speechSettingsFromPreferences(mapOf(SPEECH_VOICE_KEY to "v".repeat(512))).voiceId)
    }
}
