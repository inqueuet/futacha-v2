package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.ui.board.ATTACHMENT_LOAD_FAILURE_MESSAGE
import com.valoser.futacha.shared.util.ImageData
import com.valoser.futacha.shared.util.TextEncoding
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import com.valoser.futacha.shared.state.classicstore.cleanupCompatPostAttachmentLocators
import com.valoser.futacha.shared.state.classicstore.classicPostAttachmentLocator
import com.valoser.futacha.shared.state.classicstore.deleteCompatPostAttachment
import com.valoser.futacha.shared.state.classicstore.isCompatPostAttachmentLocator
import com.valoser.futacha.shared.state.classicstore.loadCompatPostAttachment
import com.valoser.futacha.shared.state.classicstore.persistCompatDrawingCopy
import com.valoser.futacha.shared.state.classicstore.persistCompatPostAttachment

class CompatPostPlatformActionsTest {
    @Test
    fun speechResultUsesTargetPunctuationRules() {
        assertEquals("一行目\n二行目三行目\n四行目", normalizeCompatSpeechResult("一行目。二行目、三行目改行四行目"))
        assertEquals("先頭\n末尾", appendCompatPostText("先頭", "末尾"))
    }

    @Test
    fun postCounterUsesCrLfAndShiftJis() {
        assertEquals(1, toshiakiPostLineCount(""))
        assertEquals(0, toshiakiPostLineCount("", emptyIsOneLine = false))
        assertEquals(2, toshiakiPostLineCount("あ\nい"))
        assertEquals(6, toshiakiPostShiftJisByteCount("あ\nい"))
        assertTrue(toshiakiPostShiftJisByteCount("日本語") > "日本語".length)
    }

    @Test
    fun postCounterCountsEmojiAsTheNumericReferenceSentOverShiftJis() {
        val expectedWireBytes = TextEncoding.encodeToShiftJis("A&#128512;B").size
        assertEquals(expectedWireBytes, toshiakiPostShiftJisByteCount("A😀B"))
    }

    @Test
    fun deviceInfoUsesTheReferenceCompatibilityIdentityAndSeparators() {
        assertEquals(
            "ふたば＠アプリ としあき(仮) 8.5 google/Pixel 9/16",
            formatCompatPostDeviceInfo("8.5", "google", "Pixel 9", "16")
        )
        assertEquals(
            "ふたば＠アプリ としあき(仮) 8.5 Apple/iPhone/iOS 18.6",
            formatCompatPostDeviceInfo("8.5", "Apple", "iPhone", "iOS 18.6")
        )
        assertEquals("添付画像", toshiakiPostAttachmentToolbarLabel(hasAttachment = false))
        assertEquals("添付削除", toshiakiPostAttachmentToolbarLabel(hasAttachment = true))
    }

    @Test
    fun upsUploadStartsWithEmptyCommentAndTheRememberedDeleteKey() {
        assertEquals(
            ToshiakiUpsUploadInitialFields(comment = "", deleteKey = "248600"),
            toshiakiUpsUploadInitialFields("248600")
        )
    }

    @Test
    fun extensionlessAttachmentNameGetsExtensionFromContent() {
        val jpeg = byteArrayOf(-1, -40, -1, -32, 0, 0)
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0)
        assertEquals("1000012345.jpg", toshiakiPostAttachmentWithDetectedExtension(ImageData(jpeg, "1000012345")).fileName)
        assertEquals("attachment.png", toshiakiPostAttachmentWithDetectedExtension(ImageData(png, "attachment")).fileName)
        assertEquals("trailing.gif", toshiakiPostAttachmentWithDetectedExtension(ImageData("GIF89a....".encodeToByteArray(), "trailing.")).fileName)
        // Existing extensions (even wrong ones), unknown content, handwriting and blank names are untouched.
        assertEquals("photo.png", toshiakiPostAttachmentWithDetectedExtension(ImageData(jpeg, "photo.png")).fileName)
        assertEquals("1000012345", toshiakiPostAttachmentWithDetectedExtension(ImageData(byteArrayOf(1, 2, 3), "1000012345")).fileName)
        assertEquals("draw", toshiakiPostAttachmentWithDetectedExtension(ImageData(png, "draw", isHandwriting = true)).fileName)
        assertEquals("", toshiakiPostAttachmentWithDetectedExtension(ImageData(jpeg, "")).fileName)
        val fixed = toshiakiPostAttachmentWithDetectedExtension(ImageData(ByteArray(10).also { jpeg.copyInto(it) }, "1000012345"))
        assertEquals(ToshiakiPostAttachmentDecision.Accept, decideCompatPostAttachment(fixed, 3_000_000))
    }

    @Test
    fun attachmentDecisionSeparatesEveryTargetErrorAndCompressionBoundary() {
        assertEquals("添付ファイルが読み込めません", ATTACHMENT_LOAD_FAILURE_MESSAGE)
        val limit = 3_000_000
        assertEquals(
            ToshiakiPostAttachmentDecision.EmptyPayload,
            decideCompatPostAttachment(ImageData(byteArrayOf(), "empty.png"), limit)
        )
        assertEquals(
            ToshiakiPostAttachmentDecision.MissingFileName,
            decideCompatPostAttachment(ImageData(byteArrayOf(1), ""), limit)
        )
        assertEquals(
            ToshiakiPostAttachmentDecision.UnsupportedExtension,
            decideCompatPostAttachment(ImageData(byteArrayOf(1), "payload.zip"), limit)
        )
        assertEquals(
            ToshiakiPostAttachmentDecision.OversizedVideo,
            decideCompatPostAttachment(ImageData(ByteArray(limit + 1), "movie.webm"), limit)
        )
        assertEquals(
            ToshiakiPostAttachmentDecision.AskImageCompression,
            decideCompatPostAttachment(ImageData(ByteArray(limit + 1), "photo.png"), limit)
        )
        assertEquals(
            ToshiakiPostAttachmentDecision.Accept,
            decideCompatPostAttachment(ImageData(ByteArray(limit), "photo.jpeg"), limit)
        )
        assertEquals(8_192_000, toshiakiPostAttachmentLimitBytes("https://may.2chan.net/b/"))
        assertEquals(3_072_000, toshiakiPostAttachmentLimitBytes("https://img.2chan.net/b/"))
        assertEquals(3_072_000, toshiakiPostAttachmentLimitBytes("https://dat.2chan.net/b/"))
        assertEquals(
            ToshiakiPostAttachmentDecision.Accept,
            decideCompatPostAttachment(
                ImageData(byteArrayOf(1), "modern.webp"),
                8_192_000,
                setOf("jpg", "png", "webp", "webm", "mp4")
            )
        )
        assertEquals(
            ToshiakiPostAttachmentDecision.Accept,
            decideCompatPostAttachment(
                ImageData(byteArrayOf(1), "modern.webm"),
                8_192_000,
                setOf("jpg", "png", "webp", "webm", "mp4")
            )
        )
        assertEquals(
            ToshiakiPostAttachmentDecision.UnsupportedExtension,
            decideCompatPostAttachment(
                ImageData(byteArrayOf(1), "movie.webm"),
                3_000_000,
                setOf("gif", "jpg", "jpeg", "png")
            )
        )
        // img/b takes GIF, JPG and PNG only: a WebP was refused there; now it is drawn again as JPEG.
        val imgCapabilities = com.valoser.futacha.shared.network.defaultBoardPostingCapabilities("https://img.2chan.net/b/")
        assertEquals(
            ToshiakiPostAttachmentDecision.ConvertToJpeg,
            decideCompatPostAttachment(ImageData(byteArrayOf(1), "photo.webp"), 3_072_000, imgCapabilities.supportedExtensions)
        )
        assertEquals(
            ToshiakiPostAttachmentDecision.ConvertToJpeg,
            decideCompatPostAttachment(ImageData(ByteArray(4_000_000), "big.WEBP"), 3_072_000, setOf("gif", "jpg", "jpeg", "png"))
        )
        assertEquals(
            "この板はWEBPを添付できないため、JPEGに変換して添付します",
            toshiakiPostAttachmentDecisionMessage(ToshiakiPostAttachmentDecision.ConvertToJpeg, "photo.webp", 3_072_000)
        )
        // A board that takes no JPEG keeps refusing; a non-picture is never converted.
        assertEquals(
            ToshiakiPostAttachmentDecision.UnsupportedExtension,
            decideCompatPostAttachment(ImageData(byteArrayOf(1), "photo.webp"), 3_072_000, setOf("png"))
        )
        assertEquals(
            "ファイルサイズが0です",
            toshiakiPostAttachmentDecisionMessage(ToshiakiPostAttachmentDecision.EmptyPayload, "empty.png", limit)
        )
        assertEquals(
            "ファイル名が不明です",
            toshiakiPostAttachmentDecisionMessage(ToshiakiPostAttachmentDecision.MissingFileName, "", limit)
        )
        assertEquals(
            "対応しないフォーマットです\nzip",
            toshiakiPostAttachmentDecisionMessage(ToshiakiPostAttachmentDecision.UnsupportedExtension, "payload.zip", limit)
        )
        assertEquals(
            "ファイルサイズ超過です\n8MBまで",
            toshiakiPostAttachmentDecisionMessage(ToshiakiPostAttachmentDecision.AskImageCompression, "photo.png", 8_192_000)
        )
        assertEquals(
            "ファイルサイズ超過です\n3MBまで",
            toshiakiPostAttachmentDecisionMessage(ToshiakiPostAttachmentDecision.OversizedVideo, "movie.webm", 3_072_000)
        )
    }

    @Test
    fun attachmentLocatorCannotEscapePrivateDraftDirectory() {
        val locator = classicPostAttachmentLocator("https://may.2chan.net/b/res/1.htm", "../../危険 な画像.jpg")

        assertTrue(isCompatPostAttachmentLocator(locator))
        assertTrue(locator.startsWith("private/compat_post_attachments/"))
        assertFalse(".." in locator)
        assertTrue(locator.endsWith(".jpg"))
    }

    @Test
    fun attachmentPayloadSurvivesReloadAndContainerCleanup() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val payload = byteArrayOf(1, 2, 3, 4)
        val locator = persistCompatPostAttachment(
            fileSystem = fileSystem,
            tabKey = "tab-key",
            attachment = ImageData(bytes = payload, fileName = "sample.png")
        ).getOrThrow()

        val restored = loadCompatPostAttachment(fileSystem, locator).getOrThrow()
        assertEquals("sample.png", restored.fileName)
        assertTrue(restored.bytes.contentEquals(payload))

        deleteCompatPostAttachment(fileSystem, locator, deleteContainer = true).getOrThrow()
        assertFalse(fileSystem.exists(locator))
    }

    /** Two drawings of the same second: both are kept (the later one took the earlier one's file). */
    @Test
    fun twoDrawingsOfTheSameSecondAreBothKept() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val first = persistCompatDrawingCopy(fileSystem, SaveLocation.Path("/pictures"), ImageData(byteArrayOf(1), "a.png"), 1234L)!!.getOrThrow()
        val second = persistCompatDrawingCopy(fileSystem, SaveLocation.Path("/pictures"), ImageData(byteArrayOf(2), "b.png"), 1234L)!!.getOrThrow()
        assertTrue(first != second, "$first / $second")
        assertTrue(fileSystem.readBytes("/pictures/$first").getOrThrow().contentEquals(byteArrayOf(1)))
        assertTrue(fileSystem.readBytes("/pictures/$second").getOrThrow().contentEquals(byteArrayOf(2)))
        assertTrue(second.matches(Regex("drawing_\\d{8}_\\d{6}-2\\.png")), second)
    }

    @Test
    fun drawingCopyUsesConfiguredSaveLocationAndReferenceFileName() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val payload = byteArrayOf(9, 8, 7)
        val fileName = persistCompatDrawingCopy(
            fileSystem = fileSystem,
            location = SaveLocation.Path("/pictures"),
            drawing = ImageData(payload, "ignored.png"),
            timestampEpochMillis = 1234L
        )?.getOrThrow()

        assertTrue(fileName?.matches(Regex("drawing_\\d{8}_\\d{6}\\.png")) == true)
        assertTrue(fileSystem.readBytes("/pictures/$fileName").getOrThrow().contentEquals(payload))
        assertEquals(
            null,
            persistCompatDrawingCopy(
                fileSystem,
                null,
                ImageData(payload, "ignored.png"),
                1234L
            )
        )
    }

    @Test
    fun sameFileNameWithDifferentPayloadUsesDifferentLocator() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val first = persistCompatPostAttachment(
            fileSystem,
            "tab-key",
            ImageData(byteArrayOf(1, 2, 3), "same.png")
        ).getOrThrow()
        val second = persistCompatPostAttachment(
            fileSystem,
            "tab-key",
            ImageData(byteArrayOf(3, 2, 1), "same.png")
        ).getOrThrow()

        assertTrue(first != second)
        assertTrue(fileSystem.exists(first))
        assertTrue(fileSystem.exists(second))
    }

    @Test
    fun cleanupRemovesDiscardedPayloadButKeepsRetainedPayloadInSameContainer() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        val discarded = persistCompatPostAttachment(
            fileSystem,
            "tab-key",
            ImageData(byteArrayOf(1), "discarded.png")
        ).getOrThrow()
        val retained = persistCompatPostAttachment(
            fileSystem,
            "tab-key",
            ImageData(byteArrayOf(2), "retained.png")
        ).getOrThrow()

        val removed = cleanupCompatPostAttachmentLocators(
            fileSystem = fileSystem,
            candidateLocators = setOf(discarded, "../../invalid"),
            retainedLocators = setOf(retained)
        ).getOrThrow()

        assertEquals(1, removed)
        assertFalse(fileSystem.exists(discarded))
        assertTrue(fileSystem.exists(retained))
    }
}
