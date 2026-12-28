package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.ClassicPostSnapshot
import com.valoser.futacha.shared.classic.ScrollAnchor
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertNull
import com.valoser.futacha.shared.media.FutabaMediaKind
import com.valoser.futacha.shared.util.FUTABA_COMPAT_IMAGE_EXTENSIONS
import com.valoser.futacha.shared.util.FUTABA_COMPAT_VIDEO_EXTENSIONS
import com.valoser.futacha.shared.media.classifyFutabaMedia
import com.valoser.futacha.shared.ui.image.futabaExtensionFallbackPolicy
import com.valoser.futacha.shared.ui.image.suppressFutabaExtensionFallbackForUrl
import com.valoser.futacha.shared.classic.normalizeCompatPostMedia
import com.valoser.futacha.shared.classic.classicApuSmallThumbnailUrl
import com.valoser.futacha.shared.classic.isCompatApuSmallMediaUrl
import com.valoser.futacha.shared.classic.normalizeCompatApuSmallMediaUrl

class CompatMediaSupportTest {
    @Test
    fun batchMediaKeepsAllAttachmentsAndAvoidsGeneratedNameCollisions() {
        val urls = listOf("https://a.example/image.jpg", "https://a.example/image(1).jpg", "https://b.example/image.jpg")
        val post = ClassicPostSnapshot(
            position = 0, postNo = "1", timestamp = "", messageHtml = "", imageUrl = urls[0],
            attachments = urls.map { com.valoser.futacha.shared.model.PostAttachment(it) }
        )
        assertEquals(urls, toshiakiBatchMediaUrls(listOf(post)))
        assertEquals(listOf("image.jpg", "image(1).jpg", "image(2).jpg"), toshiakiBatchOutputFileNames(urls).values.toList())
        val news = "https://publisher.example/image.php?id=1"
        val preview = post.copy(imageUrl = news, thumbnailUrl = news, attachments = emptyList())
        assertEquals(listOf(news), toshiakiBatchMediaUrls(listOf(preview), includeNewsImages = true))
        assertEquals(0, toshiakiBatchMediaUrls(listOf(preview)).size)
        val second = preview.copy(postNo = "2", imageUrl = news.replace("id=1", "id=2"))
        assertEquals(1, toshiakiViewerMediaIndex(listOf(preview, second), second.imageUrl.orEmpty(), "2"))
        // The same picture in two posts: the one of the post it was pressed in, and the other's only when that has none.
        val twice = listOf(preview, second, preview.copy(postNo = "3"))
        assertEquals(2, toshiakiViewerMediaIndex(twice, preview.imageUrl.orEmpty(), "3"))
        assertEquals(0, toshiakiViewerMediaIndex(twice, preview.imageUrl.orEmpty(), "1"))
        assertEquals(1, toshiakiViewerMediaIndex(twice, second.imageUrl.orEmpty(), "3"))
    }

    @Test
    fun apuSmallUrlsAreCanonicalAndNeverTriggerExtensionProbing() {
        val malformed = "https://dec.2chan.net/up2//src//fu1234567.PNG?x=1"
        val source = "https://dec.2chan.net/up2/src/fu1234567.PNG?x=1"
        val thumbnail = "https://dec.2chan.net/up2/thumb/fu1234567s.jpg"

        assertEquals(source, normalizeCompatApuSmallMediaUrl(malformed))
        assertTrue(isCompatApuSmallMediaUrl(malformed))
        assertEquals(thumbnail, classicApuSmallThumbnailUrl(malformed))
        assertTrue(suppressFutabaExtensionFallbackForUrl(source))
        assertTrue(suppressFutabaExtensionFallbackForUrl(thumbnail))
        assertFalse(suppressFutabaExtensionFallbackForUrl("https://may.2chan.net/b/src/1.jpg"))

        val normalized = normalizeCompatPostMedia(
            ClassicPostSnapshot(
                position = 0,
                postNo = "1",
                timestamp = "now",
                messageHtml = "fu1234567.PNG",
                imageUrl = malformed
            )
        )
        assertEquals(source, normalized.imageUrl)
        assertNull(normalized.thumbnailUrl)
        assertEquals(source, resolveCompatPostPreviewUrl(normalized, "読み込む"))
    }

    @Test
    fun gallerySaveModeSelectsMediaForZipOrFolderBatchSave() {
        assertEquals(ToshiakiGalleryTapAction.OPEN_VIEWER, toshiakiGalleryTapAction(saveMode = false))
        assertEquals(ToshiakiGalleryTapAction.SELECT_MEDIA, toshiakiGalleryTapAction(saveMode = true))
        assertEquals(
            "ZIPに3件を保存しました\n1件失敗しました",
            buildCompatGalleryBatchSaveMessage(ToshiakiGalleryBatchSaveFormat.ZIP, succeeded = 3, failed = 1)
        )
        assertEquals(
            "フォルダに2件を保存しました",
            buildCompatGalleryBatchSaveMessage(ToshiakiGalleryBatchSaveFormat.FOLDER, succeeded = 2, failed = 0)
        )
        assertEquals(
            listOf(
                "https://may.2chan.net/b/src/1.jpg",
                "https://may.2chan.net/b/src/2.mp4",
                "https://may.2chan.net/b/src/3.webm"
            ),
            toshiakiBatchMediaUrls(
                listOf(
                    ClassicPostSnapshot(position = 0, postNo = "1", timestamp = "now", messageHtml = "", imageUrl = "https://may.2chan.net/b/src/1.jpg"),
                    ClassicPostSnapshot(position = 1, postNo = "2", timestamp = "now", messageHtml = "", imageUrl = "https://may.2chan.net/b/src/2.mp4"),
                    ClassicPostSnapshot(position = 2, postNo = "3", timestamp = "now", messageHtml = "", imageUrl = "https://may.2chan.net/b/src/3.webm"),
                    ClassicPostSnapshot(position = 3, postNo = "4", timestamp = "now", messageHtml = "", imageUrl = "https://example.com/readme.txt"),
                    ClassicPostSnapshot(position = 4, postNo = "5", timestamp = "now", messageHtml = "", imageUrl = "https://may.2chan.net/b/src/1.jpg")
                )
            )
        )
        assertEquals(
            mapOf(
                "https://may.2chan.net/b/src/1.mp4" to "1.mp4",
                "https://dec.2chan.net/up/src/1.mp4" to "1(1).mp4",
                "https://may.2chan.net/b/src/2.jpg?cache=1" to "2.jpg"
            ),
            toshiakiBatchOutputFileNames(
                listOf(
                    "https://may.2chan.net/b/src/1.mp4",
                    "https://dec.2chan.net/up/src/1.mp4",
                    "https://may.2chan.net/b/src/2.jpg?cache=1"
                )
            )
        )
        assertEquals(listOf("表示オプション", "設定", "ヘルプ"), toshiakiGalleryOverflowLabels())
        assertEquals(
            listOf("表示オプション", "ツールバー編集", "設定", "ヘルプ"),
            toshiakiViewerTopOverflowLabels()
        )
        assertEquals(
            listOf(
                "NGスレッドに登録", "NGスレッドとNGワードに登録", "NG画像に登録",
                "delを送信する", "delとNGスレッドに登録",
                "delとNGスレッドとNGワードに登録", "タブに追加する"
            ),
            toshiakiCatalogContextLabels()
        )
        assertEquals(
            listOf(
                "元レスに移動する", "画像を保存する", "サムネイルを再読み込みする",
                "NG画像に登録", "リンクURLをコピー", "ブラウザーで開く",
                "URLを共有", "画像を共有"
            ),
            toshiakiGalleryContextBaseLabels()
        )
        assertEquals(toshiakiGalleryContextBaseLabels().drop(1), toshiakiThreadImageContextBaseLabels())
        assertEquals(listOf("保存", "共有", "検索"), toshiakiViewerQuickMenuLabels())
        assertEquals(
            listOf(
                "お気に入り", "削除する", "下のスレを全て削除する",
                "他のスレを全て削除する", "落ちたスレを削除する", "確認して落ちたスレを削除する", "全て削除する"
            ),
            toshiakiDrawerTabContextLabels()
        )
    }

    @Test
    fun reverseImageSearchBrowserAcceptsOnlyBoundedHttpUrls() {
        assertTrue(isCompatReverseSearchBrowserUrl("https://lens.google.com/result?id=1"))
        assertTrue(isCompatReverseSearchBrowserUrl("http://ascii2d.net/search"))
        assertFalse(isCompatReverseSearchBrowserUrl("javascript:alert(1)"))
        assertFalse(isCompatReverseSearchBrowserUrl("file:///tmp/result.html"))
        assertFalse(isCompatReverseSearchBrowserUrl("https:///missing-host"))
        assertFalse(isCompatReverseSearchBrowserUrl("https://example.com/" + "x".repeat(8_192)))
        assertEquals(
            "https://example.com/result?id=1",
            normalizeCompatReverseSearchLongPressedLink("  https://example.com/result?id=1  ")
        )
        assertNull(normalizeCompatReverseSearchLongPressedLink("javascript:alert(1)"))
        assertEquals(
            listOf("外部ブラウザで開く", "URLをコピー"),
            toshiakiReverseSearchLinkMenuItems("https://example.com/result").map { it.label }
        )
        assertTrue(toshiakiReverseSearchLinkMenuItems("file:///tmp/result").isEmpty())
    }

    @Test
    fun apngMarkerDetectionIsBoundedAndStopsBeforeImageData() {
        fun chunk(type: String, payload: ByteArray = byteArrayOf()): ByteArray {
            val size = payload.size
            return byteArrayOf(
                (size ushr 24).toByte(), (size ushr 16).toByte(),
                (size ushr 8).toByte(), size.toByte()
            ) + type.encodeToByteArray() + payload + byteArrayOf(0, 0, 0, 0)
        }
        val signature = byteArrayOf(
            0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a
        )
        assertTrue(isCompatApngHeader(signature + chunk("IHDR", ByteArray(13)) + chunk("acTL", ByteArray(8))))
        assertFalse(isCompatApngHeader(signature + chunk("IHDR", ByteArray(13)) + chunk("IDAT") + chunk("acTL")))
        assertFalse(isCompatApngHeader("not-png".encodeToByteArray()))
    }

    @Test
    fun futabaMediaRegistry_acceptsAllSupportedImageAndVideoExtensions() {
        FUTABA_COMPAT_IMAGE_EXTENSIONS.forEach { extension ->
            assertEquals(
                FutabaMediaKind.IMAGE,
                classifyFutabaMedia("https://img.2chan.net/b/src/1.$extension?cache=1#x")
            )
        }
        FUTABA_COMPAT_VIDEO_EXTENSIONS.forEach { extension ->
            assertEquals(
                FutabaMediaKind.VIDEO,
                classifyFutabaMedia("https://may.2chan.net/b/src/1.$extension?cache=1#x")
            )
        }
        assertEquals(FutabaMediaKind.IMAGE, classifyFutabaMedia("https://img.2chan.net/b/src/1.PNG"))
        assertEquals(FutabaMediaKind.IMAGE, classifyFutabaMedia("https://img.2chan.net/b/src/1", "image/png"))
        assertEquals(FutabaMediaKind.VIDEO, classifyFutabaMedia("https://may.2chan.net/b/src/1", "video/mp4"))
    }

    @Test
    fun fixtureCatalogPreview_hasPackagedFallbackAfterRemoteCandidates() {
        val item = CatalogItem(
            id = "1364612020",
            threadUrl = "https://dat.example.com/t/res/1364612020.htm",
            title = "チュートリアル",
            thumbnailUrl = "https://dat.example.com/t/thumb/1762436883775s.jpg",
            fullImageUrl = "https://dat.example.com/t/src/1762436883775.jpg",
            replyCount = 0
        )

        assertEquals(
            listOf(
                item.thumbnailUrl,
                item.fullImageUrl,
                "android.resource://com.valoser.futacha/drawable/compat_fixture_catalog_thumb"
            ),
            toshiakiCatalogPreviewCandidates(item)
        )
        assertEquals(
            listOf(
                "https://dat.example.com/t/cat/1762436883775s.jpg",
                item.thumbnailUrl,
                item.fullImageUrl,
                "android.resource://com.valoser.futacha/drawable/compat_fixture_catalog_thumb"
            ),
            toshiakiCatalogPreviewCandidates(item, lowQuality = true)
        )
    }

    @Test
    fun catalogLowQualityUsesSeparateCatUrlAndReturnsToThumb() {
        val item = CatalogItem(
            id = "901",
            threadUrl = "https://may.2chan.net/b/res/901.htm",
            title = "quality",
            thumbnailUrl = "https://may.2chan.net/b/thumb/901s.jpg",
            fullImageUrl = "https://may.2chan.net/b/src/901.png",
            replyCount = 2
        )

        assertEquals(item.thumbnailUrl, resolveCompatCatalogPreviewUrl(item, lowQuality = false))
        assertEquals(
            "https://may.2chan.net/b/cat/901s.jpg",
            resolveCompatCatalogPreviewUrl(item, lowQuality = true)
        )
        assertEquals(
            listOf("https://may.2chan.net/b/cat/901s.jpg", item.thumbnailUrl, item.fullImageUrl),
            toshiakiCatalogPreviewCandidates(item, lowQuality = true)
        )
    }

    @Test
    fun catalogMobileEcoUsesTheReferenceMeteredPolicy() {
        assertFalse(
            shouldUseCompatCatalogLowQuality(
                alwaysLowQuality = false,
                meteredOnlyLowQuality = false,
                isUnmeteredConnection = false
            )
        )
        assertTrue(
            shouldUseCompatCatalogLowQuality(
                alwaysLowQuality = false,
                meteredOnlyLowQuality = true,
                isUnmeteredConnection = false
            )
        )
        assertFalse(
            shouldUseCompatCatalogLowQuality(
                alwaysLowQuality = false,
                meteredOnlyLowQuality = true,
                isUnmeteredConnection = true
            )
        )
        assertTrue(
            shouldUseCompatCatalogLowQuality(
                alwaysLowQuality = true,
                meteredOnlyLowQuality = false,
                isUnmeteredConnection = true
            )
        )
    }

    @Test
    fun viewerPreloadUsesReferenceRawValuesAndReadsLegacyLabels() {
        assertTrue(shouldPreloadCompatViewer("usually", isUnmeteredConnection = false))
        assertTrue(shouldPreloadCompatViewer(null, isUnmeteredConnection = false))
        assertTrue(shouldPreloadCompatViewer("wifi", isUnmeteredConnection = true))
        assertFalse(shouldPreloadCompatViewer("wifi", isUnmeteredConnection = false))
        assertFalse(shouldPreloadCompatViewer("none", isUnmeteredConnection = true))

        assertTrue(shouldPreloadCompatViewer("常に利用する", isUnmeteredConnection = false))
        assertTrue(shouldPreloadCompatViewer("Wi-Fi回線のみ", isUnmeteredConnection = true))
        assertFalse(shouldPreloadCompatViewer("Wi-Fi回線のみ", isUnmeteredConnection = false))
        assertFalse(shouldPreloadCompatViewer("利用しない", isUnmeteredConnection = true))
    }

    @Test
    fun threadThumbnailBounds_matchLegacyMaxEdgeSizing() {
        assertEquals(250 to 125, toshiakiThreadThumbnailBounds(250, 1600, 800))
        assertEquals(125 to 250, toshiakiThreadThumbnailBounds(250, 800, 1600))
        assertEquals(250 to 250, toshiakiThreadThumbnailBounds(250, null, null))
    }

    @Test
    fun thumbnailDecodeBoundMatchesRenderedPhysicalPixelsWithoutRoundingDown() {
        assertEquals(250, toshiakiThumbnailRequestSizePx(displaySizeDp = 100f, density = 2.5f))
        assertEquals(227, toshiakiThumbnailRequestSizePx(displaySizeDp = 86.4f, density = 2.625f))
        assertEquals(1, toshiakiThumbnailRequestSizePx(displaySizeDp = 0f, density = 3f))
    }

    @Test
    fun apuSmallThumbnailBoundsUseDecodedLandscapeAspectRatio() {
        assertEquals(250 to 140, toshiakiThreadThumbnailBounds(250, 1920, 1080))
        assertEquals(140 to 250, toshiakiThreadThumbnailBounds(250, 1080, 1920))
    }

    @Test
    fun persistedArchiveApuLabelsAreNormalizedBeforePresentation() {
        val sourceUrl = "https://dec.2chan.net/up2/src/fu7190971.png"
        val body = normalizeCompatPostMedia(
            ClassicPostSnapshot(
                position = 191,
                postNo = "1463510009",
                timestamp = "26/08/30(日)12:09:25",
                messageHtml =
                    "<a href=\"$sourceUrl\">fu7190971.png</a>" +
                        "<span onclick=\"previewImg('body','$sourceUrl')\">[見る]</span><br>りんみ"
            )
        )
        val quote = normalizeCompatPostMedia(
            ClassicPostSnapshot(
                position = 192,
                postNo = "1463510029",
                timestamp = "26/08/30(日)12:09:30",
                messageHtml =
                    "&gt;<a href=\"$sourceUrl\">fu7190971.png</a>" +
                        "<span onclick=\"previewImg('quote','$sourceUrl')\">[見る]</span><br>失恋はほむらもだろ…"
            )
        )

        assertEquals(
            "<a href=\"$sourceUrl\">fu7190971.png</a><br>りんみ",
            body.messageHtml
        )
        assertEquals(
            "&gt;<a href=\"$sourceUrl\">fu7190971.png</a><br>失恋はほむらもだろ…",
            quote.messageHtml
        )
        assertEquals(
            listOf("1463510009"),
            toshiakiViewerMediaPosts(
                posts = listOf(body, quote),
                upsThumbnailMethod = "表示する"
            ).map { it.postNo }
        )
    }

    @Test
    fun remoteInfo_usesHeadWithoutDownloadingMediaBody() = runBlocking {
        val client = FakeHttp(HttpStack.OkHttp) { request ->
            assertEquals("HEAD", request.method)
            respond(
                body = "",
                status = 200,
                headers = mapOf(
                    "Content-Type" to "image/webp; charset=binary",
                    "Content-Length" to "8388608"
                )
            )
        }

        val result = fetchCompatRemoteMediaInfo(client.http, "https://may.2chan.net/b/src/test.webp").getOrThrow()

        assertEquals("image/webp", result.contentType)
        assertEquals(8_388_608L, result.contentLengthBytes)
        assertEquals("8.0 MB (8388608 bytes)", formatCompatMediaByteSize(result.contentLengthBytes))
        client.close()
    }

    @Test
    fun remoteInfo_rejectsFailedStatusAndFormattingHandlesUnknown() = runBlocking {
        val client = FakeHttp(HttpStack.OkHttp) { respond("", 405) }

        assertTrue(fetchCompatRemoteMediaInfo(client.http, "https://example.invalid/a.jpg").isFailure)
        assertEquals("不明", formatCompatMediaByteSize(null))
        assertEquals("100 B", formatCompatMediaByteSize(100L))
        assertEquals("2 KB (2048 bytes)", formatCompatMediaByteSize(2048L))
        client.close()
    }

    @Test
    fun exifSummary_readsJpegTiffHeaderWithoutDecodingTheImage() {
        fun b(vararg values: Int): List<Byte> = values.map(Int::toByte)
        val tiff = mutableListOf<Byte>().apply {
            addAll(b('I'.code, 'I'.code, 42, 0, 8, 0, 0, 0))
            addAll(b(2, 0))
            // Orientation = 1 (short, inline).
            addAll(b(0x12, 0x01, 3, 0, 1, 0, 0, 0, 1, 0, 0, 0))
            // Make = "ACME" (ASCII, offset 38 in this TIFF).
            addAll(b(0x0F, 0x01, 2, 0, 5, 0, 0, 0, 38, 0, 0, 0))
            addAll(b(0, 0, 0, 0))
            addAll(b('A'.code, 'C'.code, 'M'.code, 'E'.code, 0))
        }
        val exif = byteArrayOf(0x45, 0x78, 0x69, 0x66, 0, 0) + tiff.toByteArray()
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(),
            ((exif.size + 2) shr 8).toByte(), (exif.size + 2).toByte()) + exif +
            byteArrayOf(0xFF.toByte(), 0xD9.toByte())

        val summary = parseCompatExifSummary(jpeg)

        assertTrue(summary.contains("メーカー: ACME"), summary)
        assertTrue(summary.contains("向き: 1"), summary)
    }

    @Test
    fun exifSummary_rejectsOverflowingValueRangeWithoutCrashing() {
        fun b(vararg values: Int): List<Byte> = values.map(Int::toByte)
        val tiff = mutableListOf<Byte>().apply {
            addAll(b('I'.code, 'I'.code, 42, 0, 8, 0, 0, 0))
            addAll(b(1, 0))
            // ASCII count is Int.MAX_VALUE. Adding it to the absolute value
            // offset used to wrap negative before copyOfRange().
            addAll(b(0x0F, 0x01, 2, 0, 0xFF, 0xFF, 0xFF, 0x7F, 8, 0, 0, 0))
            addAll(b(0, 0, 0, 0))
        }
        val exif = byteArrayOf(0x45, 0x78, 0x69, 0x66, 0, 0) + tiff.toByteArray()
        val jpeg = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(),
            ((exif.size + 2) shr 8).toByte(), (exif.size + 2).toByte()
        ) + exif + byteArrayOf(0xFF.toByte(), 0xD9.toByte())

        assertEquals("なし", parseCompatExifSummary(jpeg))
    }

    @Test
    fun mediaByteSizeFormatting_doesNotOverflowForLargeHeaders() {
        assertEquals(
            "8796093022207.9 MB (9223372036854775807 bytes)",
            formatCompatMediaByteSize(Long.MAX_VALUE)
        )
    }

    @Test
    fun exifSummary_readsCameraFieldsFromExifSubIfd() {
        fun b(vararg values: Int): List<Byte> = values.map(Int::toByte)
        val tiff = mutableListOf<Byte>().apply {
            // Little-endian TIFF, primary IFD at offset 8.
            addAll(b('I'.code, 'I'.code, 42, 0, 8, 0, 0, 0))
            addAll(b(2, 0))
            // ExifIFDPointer = 38 (type LONG, inline value).
            addAll(b(0x69, 0x87, 4, 0, 1, 0, 0, 0, 38, 0, 0, 0))
            // Make = "ACME" at offset 116.
            addAll(b(0x0F, 0x01, 2, 0, 5, 0, 0, 0, 116, 0, 0, 0))
            addAll(b(0, 0, 0, 0)) // next IFD
            // Exif sub-IFD at offset 38: FNumber=2.8, Exposure=1/125,
            // ISO=400, FocalLength=50mm.
            addAll(b(4, 0))
            addAll(b(0x9D, 0x82, 5, 0, 1, 0, 0, 0, 92, 0, 0, 0))
            addAll(b(0x9A, 0x82, 5, 0, 1, 0, 0, 0, 100, 0, 0, 0))
            addAll(b(0x27, 0x88, 3, 0, 1, 0, 0, 0, 400, 1, 0, 0))
            addAll(b(0x0A, 0x92, 5, 0, 1, 0, 0, 0, 108, 0, 0, 0))
            addAll(b(0, 0, 0, 0))
            addAll(b(28, 0, 0, 0, 10, 0, 0, 0)) // 2.8
            addAll(b(1, 0, 0, 0, 125, 0, 0, 0)) // 1/125
            addAll(b(50, 0, 0, 0, 1, 0, 0, 0)) // 50/1
            addAll(b('A'.code, 'C'.code, 'M'.code, 'E'.code, 0))
        }
        val exif = byteArrayOf(0x45, 0x78, 0x69, 0x66, 0, 0) + tiff.toByteArray()
        val jpeg = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte(),
            ((exif.size + 2) shr 8).toByte(), (exif.size + 2).toByte()
        ) + exif + byteArrayOf(0xFF.toByte(), 0xD9.toByte())

        val summary = parseCompatExifSummary(jpeg)

        assertTrue(summary.contains("絞り値: f/2.8"), summary)
        assertTrue(summary.contains("露出時間: 1/125 秒"), summary)
        assertTrue(summary.contains("ISO 感度: 400"), summary)
        assertTrue(summary.contains("焦点距離: 50 mm"), summary)
        assertTrue(summary.contains("メーカー: ACME"), summary)
    }

    @Test
    fun externalUploaderSourceWithoutThumbnail_isReachableFromPostAndViewer() {
        val post = ClassicPostSnapshot(
            position = 0,
            postNo = "801",
            timestamp = "26/08/05(水)20:00:00",
            messageHtml = "fu7072538.jpg",
            imageUrl = "https://dec.2chan.net/up2/src/fu7072538.jpg",
            thumbnailUrl = null
        )

        assertEquals(post.imageUrl, resolveCompatPostPreviewUrl(post, upsThumbnailMethod = "表示する"))
        assertEquals(post.imageUrl, resolveCompatViewerMediaUrl(post))
    }

    @Test
    fun externalUploaderImageWithoutThumbnailKeepsOneStableSourceRequest() {
        val normalized = normalizeCompatPostMedia(
            ClassicPostSnapshot(
                position = 0,
                postNo = "801b",
                timestamp = "26/08/05(水)20:00:00",
                messageHtml = "fu7099123.jpg",
                imageUrl = "https://dec.2chan.net/up2/src/fu7099123.jpg"
            )
        )

        assertNull(normalized.thumbnailUrl)
        assertEquals(normalized.imageUrl, resolveCompatPostPreviewUrl(normalized, "読み込む"))
    }

    @Test
    fun cachedAbsolutePngLink_isRecoveredIntoViewerMedia() {
        val normalized = normalizeCompatPostMedia(
            ClassicPostSnapshot(
                position = 0,
                postNo = "801png",
                timestamp = "26/08/05(水)20:00:00",
                messageHtml = "画像 <a href=\"https://img.2chan.net/b/src/801.png?cache=1\">801.png</a>"
            )
        )

        assertEquals("https://img.2chan.net/b/src/801.png?cache=1", normalized.imageUrl)
        assertEquals(
            listOf("801png"),
            toshiakiViewerMediaPosts(listOf(normalized)).map { it.postNo }
        )
        assertEquals(FutabaMediaKind.IMAGE, classifyFutabaMedia(normalized.imageUrl))
    }

    @Test
    fun commonFutabaUploaderImageLink_isRecoveredIntoViewerMedia() {
        val source = "http://www.nijibox6.com/futabafiles/001/src/sa1234567.jpg"
        val normalized = normalizeCompatPostMedia(
            ClassicPostSnapshot(
                position = 0,
                postNo = "801sio",
                timestamp = "",
                messageHtml = "<a href=\"$source\">sa1234567.jpg</a>"
            )
        )

        assertEquals(source, normalized.imageUrl)
        assertTrue(toshiakiViewerPostMatchesMediaUrl(normalized, source))
        assertEquals(
            listOf("801sio"),
            toshiakiViewerMediaPosts(listOf(normalized)).map { it.postNo }
        )
    }

    @Test
    fun inlineUploaderLinksRemainAvailableWhenPostHasBoardAttachment() {
        assertEquals(
            listOf("https://dec.2chan.net/up2/src/fu7099123.jpg"),
            toshiakiInlineApuSmallMediaUrls("本文<br>fu7099123.jpg")
        )
    }

    @Test
    fun inlineUploaderPreviewHonorsDisabledSettingWithoutChangingBodyLinks() {
        val body = "fu7099123.jpg<br>https://dec.2chan.net/up2/src/fu7099124.png"

        assertEquals(
            emptyList(),
            toshiakiVisibleInlineApuSmallMediaUrls(
                messageHtml = body,
                upsThumbnailMethod = "表示しない",
                wifiConnected = true
            )
        )
        assertEquals(
            listOf(
                "https://dec.2chan.net/up2/src/fu7099123.jpg",
                "https://dec.2chan.net/up2/src/fu7099124.png"
            ),
            toshiakiVisibleInlineApuSmallMediaUrls(
                messageHtml = body,
                upsThumbnailMethod = "表示する",
                wifiConnected = false
            )
        )
    }

    @Test
    fun bareUploaderFilenamesAreAllAvailableForPreviewGalleryAndViewer() {
        val body = "fu7099123.jpg<br>fu7099124.png<br>通常の本文"

        assertEquals(
            listOf(
                "https://dec.2chan.net/up2/src/fu7099123.jpg",
                "https://dec.2chan.net/up2/src/fu7099124.png"
            ),
            toshiakiInlineApuSmallMediaUrls(body)
        )

        val normalized = normalizeCompatPostMedia(
            ClassicPostSnapshot(
                position = 0,
                postNo = "811",
                timestamp = "",
                messageHtml = body
            )
        )
        assertEquals(
            listOf("811", "811"),
            toshiakiViewerMediaPosts(
                listOf(normalized),
                upsThumbnailMethod = "読み込む"
            ).map { it.postNo }
        )
        assertEquals(
            listOf(
                "https://dec.2chan.net/up2/src/fu7099123.jpg",
                "https://dec.2chan.net/up2/src/fu7099124.png"
            ),
            toshiakiVisibleInlineApuSmallMediaUrls(body, "表示する", wifiConnected = true)
        )
    }

    @Test
    fun inlineUploaderImageIsAddedToGalleryAndViewerWithStableMediaIdentity() {
        val post = ClassicPostSnapshot(
            position = 0,
            postNo = "808",
            timestamp = "26/08/05(水)20:03:00",
            messageHtml = "本文<br>fu7099123.jpg",
            imageUrl = "https://img.2chan.net/b/src/normal.jpg",
            thumbnailUrl = "https://img.2chan.net/b/thumb/normals.jpg"
        )

        val media = toshiakiViewerMediaPosts(
            listOf(post),
            upsThumbnailMethod = "表示する"
        )

        assertEquals(2, media.size)
        assertEquals("https://img.2chan.net/b/src/normal.jpg", media[0].imageUrl)
        assertEquals("https://dec.2chan.net/up2/src/fu7099123.jpg", media[1].imageUrl)
        assertEquals("808::apu::0", toshiakiMediaIdentity(media[1]))
        assertEquals(1, toshiakiViewerInitialPage(media, "808::apu::0", 0))
    }

    @Test
    fun previewsPreferThumbnailAndViewerPrefersOriginal() {
        val post = ClassicPostSnapshot(
            position = 0,
            postNo = "802",
            timestamp = "26/08/05(水)20:01:00",
            messageHtml = "video",
            imageUrl = "https://may.2chan.net/b/src/1785929695781.webm",
            thumbnailUrl = "https://may.2chan.net/b/thumb/1785929695781s.jpg"
        )
        val catalog = CatalogItem(
            id = "802",
            threadUrl = "https://may.2chan.net/b/res/802.htm",
            title = "webp",
            thumbnailUrl = "https://may.2chan.net/b/thumb/1785925785783s.jpg",
            fullImageUrl = "https://may.2chan.net/b/src/1785925785783.webp",
            replyCount = 1
        )

        assertEquals(post.thumbnailUrl, resolveCompatPostPreviewUrl(post))
        assertEquals(post.imageUrl, resolveCompatViewerMediaUrl(post))
        assertEquals(catalog.thumbnailUrl, resolveCompatCatalogPreviewUrl(catalog))
        assertEquals(
            "https://may.2chan.net/b/cat/1785925785783s.jpg",
            resolveCompatCatalogPreviewUrl(catalog, lowQuality = true)
        )
        assertTrue(isCompatVideoMediaUrl(post.imageUrl!!))
        assertFalse(isCompatVideoMediaUrl(catalog.fullImageUrl!!))
    }

    @Test
    fun viewerLaunchPrefersPostIdentityOverStaleIndex() {
        val posts = listOf(
            ClassicPostSnapshot(0, "901", timestamp = "", messageHtml = "", imageUrl = "a"),
            ClassicPostSnapshot(1, "902", timestamp = "", messageHtml = "", imageUrl = "b"),
            ClassicPostSnapshot(2, "903", timestamp = "", messageHtml = "", imageUrl = "c")
        )

        assertEquals(2, toshiakiViewerInitialPage(posts, requestedPostNo = "903", fallbackIndex = 0))
        assertEquals(1, toshiakiViewerInitialPage(posts, requestedPostNo = "missing", fallbackIndex = 1))
        assertEquals(0, toshiakiViewerInitialPage(emptyList(), requestedPostNo = "901", fallbackIndex = 2))
    }

    @Test
    fun viewerToolbarKeepsSourcePostAndGalleryDestinationsSeparate() {
        val posts = listOf(
            ClassicPostSnapshot(17, "901", timestamp = "", messageHtml = "", imageUrl = "a"),
            ClassicPostSnapshot(42, "902", timestamp = "", messageHtml = "", imageUrl = "b")
        )

        assertEquals(
            ToshiakiViewerNavigationTarget.SourcePost(
                ScrollAnchor(postNo = "902", fallbackIndex = 42, snapshotRevision = 8L)
            ),
            toshiakiViewerNavigationTarget("back", posts, currentPage = 1, snapshotRevision = 8L)
        )
        assertEquals(
            ToshiakiViewerNavigationTarget.Gallery(index = 1, mediaIdentity = "902"),
            toshiakiViewerNavigationTarget("gallery", posts, currentPage = 1, snapshotRevision = 8L)
        )
    }

    @Test
    fun legacyApuSmallSourceFollowsDisplaySetting() {
        val url = "https://dec.2chan.net/up2/src/fu1234567.jpg"
        val post = ClassicPostSnapshot(
            position = 0,
            postNo = "803",
            timestamp = "26/08/05(水)20:02:00",
            messageHtml = "fu1234567.jpg",
            imageUrl = url
        )
        assertTrue(isCompatApuSmallMediaUrl(url))
        assertEquals("https://dec.2chan.net/up2/thumb/fu1234567s.jpg", classicApuSmallThumbnailUrl(url))
        assertFalse(toshiakiPostHasVisibleMedia(post, "利用しない", wifiConnected = true))
        assertNull(resolveCompatPostPreviewUrl(post, "利用しない", wifiConnected = true))
        assertTrue(toshiakiPostHasVisibleMedia(post, "読み込む", wifiConnected = false))
        assertFalse(toshiakiPostHasVisibleMedia(post, "Wi-Fi回線のみ", wifiConnected = false))
        assertEquals(url, resolveCompatPostPreviewUrl(post, "先読みする", wifiConnected = false))
    }

    @Test
    fun legacyNormalUpSourceUsesTheSameThumbnailConvention() {
        val url = "https://dec.2chan.net/up/src/f1234567.png"
        assertTrue(isCompatApuSmallMediaUrl(url))
        assertEquals("https://dec.2chan.net/up/thumb/f1234567s.jpg", classicApuSmallThumbnailUrl(url))
    }

    @Test
    fun bareApuSmallFilenameGetsSourceForCachedPosts() {
        val normalized = normalizeCompatPostMedia(
            ClassicPostSnapshot(
                position = 0,
                postNo = "804",
                timestamp = "",
                messageHtml = "fu7085829.jpg<br>あぷ小テスト"
            )
        )

        assertEquals("https://dec.2chan.net/up2/src/fu7085829.jpg", normalized.imageUrl)
        assertNull(normalized.thumbnailUrl)
        assertEquals(normalized.imageUrl, resolveCompatPostPreviewUrl(normalized, "読み込む"))
        assertEquals(
            listOf("804"),
            toshiakiViewerMediaPosts(listOf(normalized), upsThumbnailMethod = "読み込む")
                .map { it.postNo }
        )
    }

    @Test
    fun cachedQuotedApuSmallFilenameDoesNotCreateDuplicateMedia() {
        val normalized = normalizeCompatPostMedia(
            ClassicPostSnapshot(
                position = 0,
                postNo = "807",
                timestamp = "",
                messageHtml = "&gt;fu7085829.jpg<br>&gt;あぷ小テスト"
            )
        )

        assertEquals(null, normalized.imageUrl)
        assertEquals(null, normalized.thumbnailUrl)
        assertTrue(toshiakiViewerMediaPosts(listOf(normalized), upsThumbnailMethod = "読み込む").isEmpty())
    }

    @Test
    fun quotedApuPrimarySlotIsRemovedFromViewerMedia() {
        val normalized = normalizeCompatPostMedia(
            ClassicPostSnapshot(
                position = 0,
                postNo = "809",
                timestamp = "",
                messageHtml = ">fu7100611.jpg",
                imageUrl = "https://dec.2chan.net/up2/src/fu7100611.jpg",
                thumbnailUrl = "https://dec.2chan.net/up2/thumb/fu7100611s.jpg"
            )
        )

        assertEquals(null, normalized.imageUrl)
        assertEquals(null, normalized.thumbnailUrl)
        assertTrue(toshiakiViewerMediaPosts(listOf(normalized)).isEmpty())
    }

    @Test
    fun viewerMediaPosts_keepPagerIndexAlignedWithVisibleThumbnails() {
        val posts = listOf(
            ClassicPostSnapshot(position = 0, postNo = "1", timestamp = "", messageHtml = "text"),
            ClassicPostSnapshot(
                position = 1,
                postNo = "2",
                timestamp = "",
                messageHtml = "image",
                imageUrl = "https://may.2chan.net/b/src/2.jpg",
                thumbnailUrl = "https://may.2chan.net/b/thumb/2s.jpg"
            ),
            ClassicPostSnapshot(
                position = 2,
                postNo = "3",
                timestamp = "",
                messageHtml = "hidden",
                imageUrl = "https://may.2chan.net/b/src/3.jpg"
            ),
            ClassicPostSnapshot(
                position = 3,
                postNo = "4",
                timestamp = "",
                messageHtml = "apu",
                imageUrl = "https://dec.2chan.net/up2/src/fu1234567.jpg"
            )
        )

        val visible = toshiakiViewerMediaPosts(
            posts = posts,
            hiddenImages = setOf("https://may.2chan.net/b/src/3.jpg"),
            upsThumbnailMethod = "利用しない",
            wifiConnected = true
        )

        assertEquals(listOf("2"), visible.map { it.postNo })
        assertEquals(0, visible.indexOfFirst { it.postNo == "2" })
    }

    @Test
    fun bareApuSmallSourceIsExcludedFromGalleryWhenThumbnailLoadingIsDisabled() {
        val source = "https://dec.2chan.net/up2/src/fu7100605.jpg"
        val post = normalizeCompatPostMedia(
            ClassicPostSnapshot(
                position = 0,
                postNo = "810",
                timestamp = "",
                messageHtml = "fu7100605.jpg",
                imageUrl = source
            )
        )

        assertFalse(toshiakiPostHasVisibleMedia(post, "利用しない", wifiConnected = true))
        assertTrue(
            toshiakiViewerMediaPosts(
                listOf(post),
                upsThumbnailMethod = "利用しない",
                wifiConnected = true
            ).isEmpty()
        )
        assertTrue(toshiakiViewerPostMatchesMediaUrl(post, "$source?from=body#tap"))
    }

    @Test
    fun uploaderGalleryPolicyMatchesReferenceSettings() {
        val post = normalizeCompatPostMedia(
            ClassicPostSnapshot(
                position = 0,
                postNo = "810b",
                timestamp = "",
                messageHtml = "fu7100605.jpg"
            )
        )

        listOf("none", "利用しない", "表示しない").forEach { method ->
            assertFalse(toshiakiApuSmallThumbEnabled(method, wifiConnected = true))
            assertTrue(toshiakiViewerMediaPosts(listOf(post), upsThumbnailMethod = method).isEmpty())
        }
        listOf(null, "", "load", "preload", "wifi", "表示する", "表示する(先読み)").forEach { method ->
            assertTrue(toshiakiApuSmallThumbEnabled(method, wifiConnected = true))
            assertEquals(
                listOf("810b"),
                toshiakiViewerMediaPosts(
                    listOf(post),
                    upsThumbnailMethod = method,
                    wifiConnected = false
                ).map { it.postNo }
            )
        }
    }

    @Test
    fun bareApuSmallVideoIsIncludedAndUsesVideoViewerSource() {
        val normalized = normalizeCompatPostMedia(
            ClassicPostSnapshot(
                position = 0,
                postNo = "805",
                timestamp = "",
                messageHtml = "fu7089477.mp4"
            )
        )

        assertEquals("https://dec.2chan.net/up2/src/fu7089477.mp4", normalized.imageUrl)
        assertEquals("https://dec.2chan.net/up2/thumb/fu7089477s.jpg", normalized.thumbnailUrl)
        assertEquals(
            listOf("805"),
            toshiakiViewerMediaPosts(listOf(normalized), upsThumbnailMethod = "読み込む")
                .map { it.postNo }
        )
        assertEquals(normalized.imageUrl, resolveCompatViewerMediaUrl(normalized))
        assertEquals(normalized.thumbnailUrl, resolveCompatPostPreviewUrl(normalized, "読み込む"))
        assertTrue(isCompatVideoMediaUrl(normalized.imageUrl!!))
    }

    @Test
    fun legacyApuSmallImageThumbnailIsReplacedByStableSourceRequest() {
        val normalized = normalizeCompatPostMedia(
            ClassicPostSnapshot(
                position = 0,
                postNo = "806",
                timestamp = "",
                messageHtml = "fu1234567.jpg",
                imageUrl = "https://dec.2chan.net/up2/src/fu1234567.jpg",
                thumbnailUrl = "https://dec.2chan.net/up2/thumb/fu1234567s.jpg"
            )
        )

        assertNull(normalized.thumbnailUrl)
        assertEquals(normalized.imageUrl, resolveCompatPostPreviewUrl(normalized, "読み込む"))
    }

    @Test
    fun archiveRewrittenApuMediaIsCanonicalizedAndDeduplicatedByFileName() {
        val archiveUrl = "https://archive.example.test/cache/fu7190971.png"
        val normalized = normalizeCompatPostMedia(
            ClassicPostSnapshot(
                position = 0,
                postNo = "812",
                timestamp = "",
                messageHtml = "<a href=\"$archiveUrl\">fu7190971.png</a><span>[見る]</span>",
                imageUrl = archiveUrl,
                thumbnailUrl = archiveUrl
            )
        )

        assertEquals("https://dec.2chan.net/up2/src/fu7190971.png", normalized.imageUrl)
        assertNull(normalized.thumbnailUrl)
        assertFalse(toshiakiPostHasVisibleMedia(normalized, "表示しない", wifiConnected = true))
        assertEquals(
            listOf("https://dec.2chan.net/up2/src/fu7190971.png"),
            toshiakiMediaPostsWithInlineApu(listOf(normalized)).mapNotNull { it.imageUrl }
        )
    }

    @Test
    fun archiveRewrittenApuMediaInQuoteNeverBecomesReplyMedia() {
        val archiveUrl = "https://archive.example.test/cache/fu7190971.png"
        val normalized = normalizeCompatPostMedia(
            ClassicPostSnapshot(
                position = 0,
                postNo = "813",
                timestamp = "",
                messageHtml = "&gt;<a href=\"$archiveUrl\">fu7190971.png</a><span>[見る]</span>",
                imageUrl = archiveUrl,
                thumbnailUrl = archiveUrl
            )
        )

        assertNull(normalized.imageUrl)
        assertNull(normalized.thumbnailUrl)
        assertTrue(toshiakiViewerMediaPosts(listOf(normalized)).isEmpty())
    }

    @Test
    fun removedWebmMp4SwitchNeverProbesAnInventedUrl() {
        val webm = "https://may.2chan.net/b/src/123.webm?x=1"
        assertEquals(listOf(webm), toshiakiVideoPlaybackCandidates(webm, switchWebmToMp4 = true))
        assertEquals(listOf(webm), toshiakiVideoPlaybackCandidates(webm, false))
    }

    @Test
    fun viewerPagerKeysStayUniqueForDuplicateOrBlankPostNumbers() {
        fun media(no: String, position: Int, key: String? = null) = ClassicPostSnapshot(
            position = position,
            postNo = no,
            timestamp = "",
            messageHtml = "",
            imageUrl = "https://may.2chan.net/b/src/$position.jpg",
            mediaKey = key
        )
        val posts = listOf(
            media("10", 1),
            media("10", 2),
            media("", 3),
            media("", 4),
            media("10", 5),
            media("11", 6, key = "10#dup1")
        )
        val keys = toshiakiUniqueMediaKeys(posts)
        assertEquals(posts.size, keys.toSet().size)
        // The first occurrence keeps its identity so pages are retained.
        assertEquals("10", keys[0])
        assertEquals("", keys[2])
        assertEquals(listOf("a", "b"), toshiakiUniqueMediaKeys(listOf(media("a", 1), media("b", 2))))
    }

    @Test
    fun cancelledImageHashRequestsReleaseTheirPerUrlLocks() = runBlocking {
        val client = FakeHttp(HttpStack.OkHttp) {
            kotlinx.coroutines.delay(10_000)
            respond("", 200)
        }
        val url = "https://may.2chan.net/b/src/phash-cancel-test.jpg"
        val before = toshiakiPhashRequestLockCountForTest()
        // Several concurrent callers contend for the same per-URL lock and are
        // all cancelled by their own (shorter) timeouts.
        List(3) {
            async { kotlinx.coroutines.withTimeoutOrNull(100) { fetchCompatImagePhash(client.http, url) } }
        }.forEach { it.await() }
        assertEquals(before, toshiakiPhashRequestLockCountForTest())
        client.close()
    }

    /** The download shared by the callers of one address stops once the last of them gave up: nothing runs for nobody. */
    @Test
    fun aSharedImageHashDownloadStopsOnceEveryCallerGaveUp() = runBlocking {
        val client = FakeHttp(HttpStack.OkHttp) {
            kotlinx.coroutines.delay(10_000)
            respond("", 200)
        }
        val url = "https://may.2chan.net/b/src/phash-shared-stop-test.jpg"
        val before = toshiakiPhashFetchesRunningForTest()
        List(3) {
            async { kotlinx.coroutines.withTimeoutOrNull(100) { fetchCompatImagePhash(client.http, url) } }
        }.forEach { it.await() }
        // Well before the download's own 8 s limit.
        val deadline = System.nanoTime() + 3_000_000_000L
        while (toshiakiPhashFetchesRunningForTest() > before && System.nanoTime() < deadline) kotlinx.coroutines.delay(20)
        assertEquals(before, toshiakiPhashFetchesRunningForTest(), "the download was stopped")
        client.close()
    }

    @Test
    fun viewerImageHashHidingPublishesKnownHashesBeforeSlowFetches() = runBlocking {
        val client = FakeHttp(HttpStack.OkHttp) {
            kotlinx.coroutines.delay(10_000)
            respond("", 200)
        }
        val posts = listOf(
            ClassicPostSnapshot(
                position = 1,
                postNo = "1",
                timestamp = "",
                messageHtml = "",
                imageUrl = "https://may.2chan.net/b/src/phash-progressive-1.jpg"
            )
        )
        val rule = com.valoser.futacha.shared.classic.ClassicNgRule(
            id = "r",
            kind = com.valoser.futacha.shared.classic.ClassicNgKind.THREAD_IMAGE_PHASH,
            scopeKey = "",
            normalizedValue = "0123456789abcdef",
            createdAtEpochMillis = 0L
        )
        val updates = mutableListOf<com.valoser.futacha.shared.classic.PictureVerdicts>()
        judgeCompatPictures(
            httpClient = client.http,
            store = null,
            posts = posts,
            rules = listOf(rule),
            threshold = 10,
            fetch = ImagePhashFetch(200, 100)
        ) { updates += it }
        // The list is released immediately with no hidden posts; the slow
        // original never blocks it.
        assertEquals(setOf(emptySet<String>()), updates.map { it.hidden }.toSet())
        // Not looked at, and in the end not readable: never "may be shown".
        assertEquals(setOf(com.valoser.futacha.shared.classic.PictureVerdict.NOT_DECIDED), updates.map { it["1"] }.toSet())
        assertEquals(false, updates.first().ended)
        assertEquals(true, updates.last().ended)

        val noRules = mutableListOf<com.valoser.futacha.shared.classic.PictureVerdicts>()
        judgeCompatPictures(client.http, null, posts, emptyList(), 10) { noRules += it }
        assertEquals(listOf(true), noRules.map { it.ended && it.withheld.isEmpty() })
        client.close()
    }
}

/** The policy としあき's image requests really carry (read back from a built request), and what the loader tries by it. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class ToshiakiImageFallbackPolicyTest {
    @Test fun aBrokenPictureIsNeverLookedForAsAVideo() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val policy = coil3.request.ImageRequest.Builder(context).data("https://img.2chan.net/b/src/1.jpg")
            .toshiakiImageFallbackPolicy().build().futabaExtensionFallbackPolicy()
        for (extension in FUTABA_COMPAT_IMAGE_EXTENSIONS.map { it as String? } + null) {
            val tried = com.valoser.futacha.shared.ui.image.resolveFutabaExtensionFallbackCandidates(extension, policy)
            assertTrue(tried.isNotEmpty(), "another picture is tried for $extension")
            assertEquals(emptyList(), tried.filter { it in FUTABA_COMPAT_VIDEO_EXTENSIONS }, "videos tried for $extension")
        }
        // Without the policy a video is tried, so the check above can fail.
        assertTrue(com.valoser.futacha.shared.ui.image.resolveFutabaExtensionFallbackCandidates("jpg").any { it in FUTABA_COMPAT_VIDEO_EXTENSIONS })
    }
}
