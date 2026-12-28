package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.ClassicBackupNotMadeException
import com.valoser.futacha.shared.classic.ClassicCatalogLayout
import com.valoser.futacha.shared.classic.ClassicRestoreLeftOut
import com.valoser.futacha.shared.classic.ClassicSettingsBackupImportReport
import com.valoser.futacha.shared.classic.decodeCompatSettingsBackup
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.ui.image.CompatibilityCacheLocation
import kotlinx.datetime.TimeZone
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFails
import com.valoser.futacha.shared.classic.classicPreferenceValue
import com.valoser.futacha.shared.classic.classicPreferenceStorageKey

class CompatPreferenceSchemaTest {
    @Test
    fun futachaDesignSettingsKeepSharedControlsWithoutOfferingToshiakiColorOverrides() {
        val legacy = toshiakiSettingsGroups("design").flatMap { it.second }.map { it.preferenceKey }.toSet()
        val modern = toshiakiSettingsGroups("design", modernPresentation = true)
            .flatMap { it.second }.map { it.preferenceKey }.toSet()
        val colorKeys = setOf("designTheme", "designTextColor", "designNavigationBar")
        assertTrue(legacy.containsAll(colorKeys))
        assertEquals(legacy - colorKeys, modern)
        assertTrue(modern.containsAll(setOf("dummyCustomFont", "designTabSelectorOpened", "designTabSelectorLocation")))
        assertEquals(toshiakiSettingsGroups("control"), toshiakiSettingsGroups("control", modernPresentation = true))
    }

    @Test
    fun rootSettingsKeepTheReferenceCoreExactAndIsolateCurrentExtensions() {
        val groups = toshiakiRootSettingsGroups("8.5")
        assertEquals(
            listOf("基本設定", "表示オプション", "バックアップ", "その他", "ふたちゃ拡張"),
            groups.map { it.first }
        )
        assertEquals(
            listOf("デザイン", "コントロール", "ストレージ", "バックグラウンド", "巡回管理", "ネットワーク", "画像検索"),
            groups[0].second.map { it.title }
        )
        assertEquals(
            listOf("カタログ画面", "スレッド画面", "画像ビューア"),
            groups[1].second.map { it.title }
        )
        assertEquals(
            listOf(
                "基本的な設定の復元", "基本的な設定の保存", "監視･ＮＧワードの復元",
                "監視･ＮＧワードの保存", "ptmtクッキーの編集"
            ),
            groups[2].second.map { it.title }
        )
        assertTrue(groups[2].second.all { it.summary.isEmpty() })
        assertEquals(
            listOf("更新情報", "ライセンス", "Twitter", "バージョン"),
            groups[3].second.map { it.title }
        )
        assertEquals("@AndosanDev", groups[3].second[2].summary)
        assertEquals("8.5 Database v26", groups[3].second[3].summary)
        assertTrue(groups[4].second.any { it.title == "アップデート確認" })
        assertTrue(groups[4].second.any { it.title == "読み上げ" && it.route == "speech" })
        assertTrue(groups[4].second.any { it.title == "保存済みスレッド" })
        assertTrue(groups[3].second.none { it.title in setOf("アップデート確認", "保存済みスレッド") })
    }

    @Test
    fun referenceBackupDatesAndVersionMessagesMatchTheApkContracts() {
        assertEquals(
            "2026/04/21 03:04:05",
            formatCompatBackupTimestamp(1_776_740_645_000L, TimeZone.UTC)
        )
        assertEquals("compat.root.backupSettingImportDate", toshiakiBackupDatePreferenceKey("settings"))
        assertEquals("compat.root.backupSettingExportDate", toshiakiBackupDatePreferenceKey("save_settings"))
        assertEquals("compat.root.backupKeywordImportDate", toshiakiBackupDatePreferenceKey("ng"))
        assertEquals("compat.root.backupKeywordExportDate", toshiakiBackupDatePreferenceKey("save_ng"))
        assertNull(toshiakiBackupDatePreferenceKey("legacy"))
        assertEquals(15, TOSHIAKI_REFERENCE_VERSION_MESSAGES.size)
        assertEquals(14, TOSHIAKI_REFERENCE_VERSION_RANDOM_BOUND)
        assertEquals("エンジョイ＆エキサイティング", toshiakiReferenceVersionMessage(0))
        assertEquals("教授！！これはいったい？", toshiakiReferenceVersionMessage(14))
    }

    @Test
    fun backupCompletionAndFailureCopyMatchesReference() {
        val report = ClassicSettingsBackupImportReport(
            boardsImported = 0,
            tabsImported = 0,
            historyImported = 0,
            preferencesImported = 1,
            ngRulesImported = 3,
            toolbarsImported = 0,
            leftOut = ClassicRestoreLeftOut(0, 0, 0, 0, 0)
        )
        assertEquals("基本的な設定を復元しました", toshiakiBackupSuccessMessage("settings", report))
        assertEquals("基本的な設定を保存しました", toshiakiBackupSuccessMessage("save_settings"))
        val leftOut = toshiakiBackupSuccessMessage("settings", report.copy(leftOut = ClassicRestoreLeftOut(1, 2, 3, 4, 5)))
        listOf("タブ1件", "履歴2件", "板ごとの設定3件", "NG4件", "ツールバー5件").forEach { assertTrue(it in leftOut, leftOut) }
        for (kind in listOf("save_settings", "save_ng")) {
            assertEquals("多すぎます", toshiakiBackupFailureMessage(kind, ClassicBackupNotMadeException("多すぎます")))
        }
        assertEquals(
            "監視･ＮＧワードを復元しました\n設定項目 1件、ＮＧ項目 3件",
            toshiakiBackupSuccessMessage("ng", report)
        )
        assertEquals("監視･ＮＧワードを保存しました", toshiakiBackupSuccessMessage("save_ng"))
        assertEquals(
            "ファイルの形式が不明です",
            toshiakiBackupFailureMessage("settings", IllegalArgumentException("invalid json"))
        )
        val malformedJsonFailure = assertFails { decodeCompatSettingsBackup("not-json") }
        assertEquals(
            "ファイルの形式が不明です",
            toshiakiBackupFailureMessage("settings", malformedJsonFailure)
        )
        assertEquals(
            "書き込みエラーです",
            toshiakiBackupFailureMessage("save_ng", IllegalStateException("disk full"))
        )
        assertEquals(
            "ファイルの読み込みができません",
            toshiakiBackupFailureMessage("ng", IllegalStateException("ファイルシステムを利用できません"))
        )
        assertEquals(
            "復元に失敗しました",
            toshiakiBackupFailureMessage("settings", IllegalStateException("database"))
        )
    }

    @Test
    fun helpCoversEveryReferenceSectionAndItsFineGrainedOperations() {
        val html = TOSHIAKI_REFERENCE_HELP_HTML
        assertTrue(html.length > 100_000)
        assertTrue(html.contains("<title>ヘルプ</title>"))
        assertEquals(11, Regex("<label").findAll(html).count())
        assertEquals(50, Regex("<img ").findAll(html).count())
        assertEquals(51, Regex("data:image/png;base64,").findAll(html).count())
        listOf(
            "板一覧", "カタログ", "スレッド", "送信画面", "手書き", "画像一覧",
            "画像ビューア", "ドロワー", "バックグラウンド", "ネットワーク", "よくある質問"
        ).forEach { assertTrue(html.contains(it), "missing reference help section: $it") }
        assertTrue(html.contains("タブに追加する"))
        assertTrue(html.contains("通信の軽量化"))
        assertTrue(html.contains("delを送信する"))
        assertTrue(html.contains("あぷ小アップロード"))

        // 設定画面 is made from the settings screens' own data and joined to the rest (SettingsHelpTest).
        assertTrue(toshiakiReferenceHelpHtml(toshiakiPaletteFor("futaba")).contains(">設定画面</label>"))
        assertTrue(toshiakiReferenceHelpHtml(toshiakiPaletteFor("futaba")).contains("#542d24"))
        assertTrue(toshiakiReferenceHelpHtml(toshiakiPaletteFor("black")).contains("#222222"))
        assertTrue(toshiakiReferenceHelpHtml(toshiakiPaletteFor("blue")).contains("#006b96"))
        assertTrue(toshiakiReferenceHelpHtml(toshiakiPaletteFor("pink")).contains("#ad1457"))
    }

    @Test
    fun imageSearchExplainsTheReferenceFileAndUrlModes() {
        assertTrue(TOSHIAKI_IMAGE_SEARCH_DESCRIPTION.contains("File方式は画像そのものを送り"))
        assertTrue(TOSHIAKI_IMAGE_SEARCH_DESCRIPTION.contains("URL方式は画像のURLを外部ブラウザへ渡します"))
        val rootEntry = toshiakiImageSearchRootEntry()
        assertEquals("画像検索", rootEntry.title)
        assertEquals("長押しメニューの整理", rootEntry.summary)
        assertEquals("image_search", rootEntry.route)
        assertEquals("画像検索", "image_search".toshiakiSettingsTitle())
        assertEquals("カタログ設定", "catalog".toshiakiSettingsTitle())
        assertEquals("スレッド設定", "thread".toshiakiSettingsTitle())
        assertEquals("画像ビューア設定", "viewer".toshiakiSettingsTitle())
        assertEquals(
            "長押しメニューに出す検索先",
            toshiakiSettingsGroups("image_search").single().first
        )
        val entries = "image_search".toshiakiSettingsEntries()
        assertEquals(TOSHIAKI_IMAGE_SEARCH_DESCRIPTION, entries.first().summary)
        assertEquals(ToshiakiImageSearchTarget.entries.size + 1, entries.size)
    }

    @Test
    fun removableCacheChoiceShowsUnavailableWithoutPretendingItCanBeSelected() {
        assertEquals(
            listOf("端末ストレージ", "外部SDカード(利用不可)"),
            toshiakiCacheLocationOptions(removableAvailable = false)
        )
        assertEquals(
            listOf("端末ストレージ", "外部SDカード"),
            toshiakiCacheLocationOptions(removableAvailable = true)
        )
        assertEquals(
            listOf("内部ストレージ", "端末ストレージ", "外部SDカード"),
            toshiakiCacheLocationOptions(removableAvailable = true, includeInternal = true)
        )
        assertEquals("最速・小容量", toshiakiCacheLocationNote("内部ストレージ"))
        assertEquals("高速", toshiakiCacheLocationNote("端末ストレージ"))
        assertEquals("低速・大容量", toshiakiCacheLocationNote("外部SDカード(利用不可)"))
        assertEquals(
            "高速・空き 1.5GB",
            toshiakiCacheLocationNote("端末ストレージ", 1536L * 1024L * 1024L)
        )
        assertEquals("512MB", formatCompatAvailableSpace(512L * 1024L * 1024L))
        assertEquals(
            CompatibilityCacheLocation.EXTERNAL_SD,
            toshiakiCacheLocation("外部SDカード(利用不可)")
        )
    }

    @Test
    fun childScreensMatchReferencePreferenceRowsAndUniqueKeys() {
        // Includes the approved reopen, post-tap, and tree-display settings.
        val expectedCounts = mapOf(
            "background" to 2,
            "catalog" to 27, // + the size of the list's pictures (this app's own, a person's request). Includes the board-list-entry-only refresh extension, + the picture NG label's switch, + the ふたちゃ-only +N and read colour switches.
            "control" to 14, // + the edge swipe back and the viewer double tap zoom
            "design" to 8, // + タブの大きさ (this app's own, a person's request)
            // Includes the high-quality thumbnail extension and its note.
            "network" to 9,
            "storage" to 11, // + where a single picture is saved (this app's own, a person's request)
            "thread" to 24, // + the privacy blur, the title size, the header size and the gap between posts (this app's own), + 18-20's reply menu size, + the press highlight switch, + the own-post line
            "viewer" to 7 // + 18-20's tap toolbar, video panel auto hide and video autoplay, and what to do at a video's end
        )
        val entries = expectedCounts.flatMap { (path, count) ->
            path.toshiakiSettingsEntries().also { assertEquals(count, it.size, path) }
                .map { path to it }
        }

        assertEquals(102, entries.size) // Includes the board-list-entry-only refresh extension and the viewer's video-end row.
        assertEquals(
            101,
            entries.map { (path, entry) -> classicPreferenceStorageKey(path, entry.preferenceKey) }.toSet().size,
            "Catalog and Thread must share commonPrivacyAlpha"
        )
    }

    /** The label over the catalog while pictures are judged can be hidden, where the label is: not on ふたちゃ's page. */
    @Test
    fun thePictureNgLabelHasItsSwitchWhereItIsShown() {
        fun keys(modern: Boolean) = toshiakiSettingsGroups("catalog", modern).flatMap { it.second }.map { it.preferenceKey }
        assertTrue(TOSHIAKI_CATALOG_IMAGE_NG_PROGRESS_KEY in keys(modern = false))
        assertFalse(TOSHIAKI_CATALOG_IMAGE_NG_PROGRESS_KEY in keys(modern = true))
        val entry = "catalog".toshiakiSettingsEntries().single { it.preferenceKey == TOSHIAKI_CATALOG_IMAGE_NG_PROGRESS_KEY }
        assertEquals("ON", entry.summary, "shown as before")
    }

    @Test
    fun backgroundScreenMatchesReferenceRowsAndRawValues() {
        val entries = "background".toshiakiSettingsEntries()
        assertEquals(
            listOf("スレッドの生存確認", "スレッドの更新確認"),
            entries.map { it.title }
        )
        assertEquals(
            listOf("backgroundThreadExistCheck", "backgroundThreadUpdateCheck"),
            entries.map { it.preferenceKey }
        )
        listOf(
            "常に確認する" to "usually",
            "Wi-Fi回線のみ" to "wifi",
            "利用しない" to "none"
        ).forEach { (display, raw) ->
            entries.forEach { entry ->
                assertEquals(raw, toshiakiPreferenceStoredValue(entry.preferenceKey, display))
                assertEquals(display, toshiakiPreferenceDisplayValue(entry.preferenceKey, raw))
            }
        }
        // Values written by earlier compatibility builds must still render
        // correctly while all new writes use the reference raw values above.
        assertEquals(
            "常に確認する",
            toshiakiPreferenceDisplayValue("backgroundThreadExistCheck", "常に確認する")
        )
        entries.forEach { entry -> assertEquals("選択", toshiakiPreferenceDialogTitle(entry)) }
        assertEquals(
            "選択",
            toshiakiPreferenceDialogTitle(
                "viewer".toshiakiSettingsEntries().single { it.preferenceKey == "viewerPreloadMode" }
            )
        )
        assertEquals(
            "スレッド文の長さ",
            toshiakiPreferenceDialogTitle(
                "catalog".toshiakiSettingsEntries().single { it.preferenceKey == "catalogTitleLength" }
            )
        )
    }

    @Test
    fun exactDiscreteDomainsMatchReference() {
        fun options(path: String, key: String): List<String> {
            val entry = path.toshiakiSettingsEntries().single { it.preferenceKey == key }
            return toshiakiPreferenceOptions(path, entry)
        }

        assertEquals(
            listOf("0（ソートしない）") + (1..30).map(Int::toString),
            options("catalog", "delayFewReplies")
        )
        assertEquals((90 downTo 10 step 10).map { "$it%" }, options("catalog", "commonPrivacyAlpha"))
        assertEquals((0..30).map(Int::toString), options("catalog", "catalogGridViewTitleLength"))
        assertEquals(
            listOf("50スレ", "100スレ", "200スレ", "300スレ", "500スレ", "800スレ", "1000スレ", "2000スレ", "3000スレ"),
            options("catalog", "catalogThreadSize")
        )
        assertEquals((1..30).map(Int::toString), options("thread", "autoScrollPixel"))
        assertEquals(
            ((10..100 step 5) + listOf(150, 200)).map(Int::toString),
            options("thread", "autoScrollSpeed")
        )
        assertEquals(
            listOf("1本(1枚ずつ)", "2本", "3本", "4本", "5本", "6本(既定)", "8本"),
            options("network", "networkImageParallel")
        )
        assertEquals(listOf("何もしない", "スクロール"), options("control", "controlCatalogVolumeKey"))
        assertEquals(
            listOf("表示しない", "表示する", "表示する(先読み)", "Wi-Fi回線のみ先読み"),
            options("thread", "threadUpsThumbMethod")
        )
        assertEquals(
            listOf("常に利用する", "Wi-Fi回線のみ", "利用しない"),
            options("viewer", "viewerPreloadMode")
        )
        listOf(
            Triple("常に利用する", "usually", "常に利用する"),
            Triple("Wi-Fi回線のみ", "wifi", "Wi-Fi回線のみ"),
            Triple("利用しない", "none", "利用しない")
        ).forEach { (display, raw, restoredDisplay) ->
            assertEquals(raw, toshiakiPreferenceStoredValue("viewerPreloadMode", display))
            assertEquals(restoredDisplay, toshiakiPreferenceDisplayValue("viewerPreloadMode", raw))
        }
        assertEquals(
            listOf("150", "200", "250", "300", "360", "410", "480", "640", "720", "800", "1000", "1200"),
            options("thread", "threadThumbSize")
        )
    }

    @Test
    fun threadSettingsMatchTheReferenceGroupsDefaultsAndStoredValues() {
        val groups = toshiakiSettingsGroups("thread")
        assertEquals(listOf("全般", "画面表示", "抽出する閾値"), groups.map { it.first })
        assertEquals(
            listOf(
                "threadPullToRefresh", "threadFastScroll", "autoScrollPixel", "autoScrollSpeed", "threadNg"
            ),
            groups[0].second.map(ToshiakiSettingEntry::preferenceKey)
        )
        assertEquals(
            listOf(
                "threadDisplayMode", "threadHideDefaultNameAndSubject", "threadHeaderQuoteSimple", "threadHeaderSoudaneDisplay",
                "threadAdminDeleteShow", "commonPrivacyAlpha", "commonPrivacyBlur", "threadFontSize", "threadHeaderFontSize", "threadTitleFontSize", "threadPostSpacing", "threadPressHighlight", "threadOwnPostLine", "threadThumbSize",
                "threadUpsThumbSize", "threadUpsThumbMethod", "threadContextMenuScale"
            ),
            groups[1].second.map(ToshiakiSettingEntry::preferenceKey)
        )
        assertEquals(
            listOf("threadExtractSoudaneNum", "threadExtractQuoteNum"),
            groups[2].second.map(ToshiakiSettingEntry::preferenceKey)
        )
        assertTrue(groups.flattenEntries().none { it.preferenceKey == "threadImageNgPhashThreshold" })
        assertEquals(
            "表示する",
            groups.flattenEntries().single { it.preferenceKey == "threadUpsThumbMethod" }.summary
        )

        assertEquals("simple|right", toshiakiPreferenceStoredValue("threadHeaderSoudaneDisplay", "シンプル(右寄せ)"))
        assertEquals("シンプル(右寄せ)", toshiakiPreferenceDisplayValue("threadHeaderSoudaneDisplay", "simple|right"))
        assertEquals("wifi", toshiakiPreferenceStoredValue("threadUpsThumbMethod", "Wi-Fi回線のみ先読み"))
        assertEquals("Wi-Fi回線のみ先読み", toshiakiPreferenceDisplayValue("threadUpsThumbMethod", "wifi"))
    }

    @Test
    fun controlSettingsKeepTheReferenceRowsAndRawValuesAheadOfIsolatedExtensions() {
        val groups = toshiakiSettingsGroups("control")
        assertEquals(
            listOf("カタログ画面", "スレッド画面", "ツールバー", "書き込み画面", "画面ビューア"),
            groups.take(5).map { it.first }
        )
        assertEquals(
            listOf(
                "controlCatalogVolumeKey", "controlCatalogLongTap", "controlPostTapBehavior",
                "controlThreadVolumeKey", "controlTouchScroll", "controlTouchOpenDrawer",
                "controlThreadCloseBack", "controlTabSelectorLongTap", "controlPostConfirm",
                "controlViewerSwipeClose"
            ),
            groups.take(5).flattenEntries().map(ToshiakiSettingEntry::preferenceKey)
        )
        assertEquals("ふたちゃ拡張", groups.single { it.first == "ふたちゃ拡張" }.first)
        assertEquals(
            listOf("controlCloseToastDuration", "controlPostDestinationConfirm", "controlThreadEdgeSwipeBack", "controlViewerDoubleTapZoom"),
            groups.single { it.first == "ふたちゃ拡張" }.second.map(ToshiakiSettingEntry::preferenceKey)
        )

        fun options(key: String): List<String> = toshiakiPreferenceOptions(
            "control",
            "control".toshiakiSettingsEntries().single { it.preferenceKey == key }
        )
        assertEquals(listOf("何もしない", "スクロール"), options("controlCatalogVolumeKey"))
        assertEquals(
            listOf("何もしない", "選択メニュー", "NGスレッドに登録", "delを送信する", "タブに追加する"),
            options("controlCatalogLongTap")
        )
        assertEquals(
            listOf("何もしない", "1レス分スクロール", "1画面分スクロール", "スレッドの切り替え"),
            options("controlThreadVolumeKey")
        )
        assertEquals(
            listOf("何もしない", "選択メニュー", "更新の確認", "再読み込み", "レスを書き込む", "スレを閉じる"),
            options("controlTabSelectorLongTap")
        )

        val mappings = listOf(
            Triple("controlCatalogVolumeKey", "スクロール", "screen"),
            Triple("controlCatalogLongTap", "NGスレッドに登録", "ng"),
            Triple("controlThreadVolumeKey", "1レス分スクロール", "response"),
            Triple("controlTabSelectorLongTap", "レスを書き込む", "post")
        )
        mappings.forEach { (key, display, raw) ->
            assertEquals(raw, toshiakiPreferenceStoredValue(key, display), key)
            assertEquals(display, toshiakiPreferenceDisplayValue(key, raw), key)
        }
    }

    @Test
    fun storageSettingsMatchTheReferenceRowsRawValuesAndDirectorySummaries() {
        val groups = toshiakiSettingsGroups("storage")
        assertEquals(listOf("保存先", "キャッシュ"), groups.map { it.first })
        assertEquals(
            listOf("dummyDownloadDir", "dummyDrawingDir", "commonPhotoSavePlace"),
            groups[0].second.map(ToshiakiSettingEntry::preferenceKey)
        )
        assertEquals(
            listOf(
                "commonImageCache", "dummyImageCacheLocation", "dummyImageCacheClear",
                "commonCatalogImageCache", "dummyCatalogImageCacheLocation",
                "commonThreadCache", "dummyThreadCacheClear", "dummyAttachFileClear"
            ),
            groups[1].second.map(ToshiakiSettingEntry::preferenceKey)
        )

        val capacityOptions = listOf("32MB", "64MB", "128MB", "256MB", "512MB", "1GB", "2GB", "無制限")
        listOf("commonImageCache", "commonCatalogImageCache", "commonThreadCache").forEach { key ->
            val entry = groups.flattenEntries().single { it.preferenceKey == key }
            assertEquals(capacityOptions, toshiakiPreferenceOptions("storage", entry), key)
        }
        val rawMappings = listOf(
            "32MB" to "32", "64MB" to "64", "128MB" to "128", "256MB" to "256",
            "512MB" to "512", "1GB" to "1024", "2GB" to "2048", "無制限" to "131072"
        )
        rawMappings.forEach { (display, raw) ->
            assertEquals(raw, toshiakiPreferenceStoredValue("commonImageCache", display))
            assertEquals(display, toshiakiPreferenceDisplayValue("commonImageCache", raw))
        }
        assertEquals("1024MB", toshiakiPreferenceSummaryValue("commonImageCache", "1024"))
        assertEquals("131072MB", toshiakiPreferenceSummaryValue("commonThreadCache", "131072"))

        assertEquals("device", toshiakiPreferenceStoredValue("dummyImageCacheLocation", "端末ストレージ"))
        assertEquals("sdcard", toshiakiPreferenceStoredValue("dummyImageCacheLocation", "外部SDカード"))
        assertEquals("internal", toshiakiPreferenceStoredValue("dummyCatalogImageCacheLocation", "内部ストレージ"))
        assertEquals("外部SDカード", toshiakiPreferenceDisplayValue("dummyImageCacheLocation", "sdcard"))

        assertEquals(
            "未設定時：保存時にフォルダを選択",
            toshiakiStorageDirectorySummary("dummyDownloadDir", null)
        )
        assertEquals(
            "未設定時: 一時保存。残す場合は保存先を設定",
            toshiakiStorageDirectorySummary("dummyDrawingDir", "")
        )
        assertEquals(
            "任意フォルダ：保存先",
            toshiakiStorageDirectorySummary(
                "dummyDownloadDir",
                "tree:content://com.android.externalstorage.documents/tree/primary%3A%E4%BF%9D%E5%AD%98%E5%85%88"
            )
        )
        assertEquals(
            "任意フォルダ：Drawings",
            toshiakiStorageDirectorySummary("dummyDrawingDir", "/var/mobile/Documents/Drawings")
        )
        assertEquals(
            "任意フォルダ：選択済み",
            toshiakiStorageDirectorySummary("dummyDrawingDir", "bookmark:opaque-security-scoped-data")
        )
    }

    /** L53: attachments kept in a folder per post are counted too. */
    @Test
    fun attachmentCacheUsageCountsTheFilesInsideEachPostsFolder() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        fileSystem.createDirectory("private/compat_post_attachments").getOrThrow()
        fileSystem.writeBytes("private/compat_post_attachments/compat_tab_1/drawing_a.png", ByteArray(3)).getOrThrow()
        fileSystem.writeBytes("private/compat_post_attachments/build_b/compressed_b.jpg", ByteArray(5)).getOrThrow()
        fileSystem.writeBytes("private/compat_post_attachments/loose.png", ByteArray(7)).getOrThrow()
        assertEquals(15L, toshiakiAttachmentCacheUsageBytes(fileSystem))
    }

    @Test
    fun attachmentCacheUsageMeasuresTheActualTemporaryFiles() = runBlocking {
        val fileSystem = InMemoryFileSystem()
        fileSystem.createDirectory("private/compat_post_attachments").getOrThrow()
        fileSystem.writeBytes("private/compat_post_attachments/drawing_a.png", ByteArray(3)).getOrThrow()
        fileSystem.writeBytes("private/compat_post_attachments/compressed_b.jpg", ByteArray(5)).getOrThrow()

        assertEquals(8L, toshiakiAttachmentCacheUsageBytes(fileSystem))
        fileSystem.deleteRecursively("private/compat_post_attachments").getOrThrow()
        assertEquals(0L, toshiakiAttachmentCacheUsageBytes(fileSystem))
    }

    /** 「1本(1枚ずつ)」 was stored as "11", which nothing reads: the default was used and another choice was shown. */
    @Test
    fun everyOptionOfEverySettingIsTheOneShownAgainAndHasAValueOfItsOwn() {
        val pages = listOf("design", "control", "storage", "background", "network", "catalog", "thread", "viewer")
        var tried = 0
        val wrong = pages.flatMap { path ->
            path.toshiakiSettingsEntries().flatMap { entry ->
                val key = entry.preferenceKey
                val options = toshiakiPreferenceOptions(path, entry)
                tried += options.size
                val stored = options.map { toshiakiPreferenceStoredValue(key, it) }
                options.filterIndexed { i, option -> toshiakiPreferenceDisplayValue(key, stored[i]) != option }
                    .map { "$path.$key: $it" } +
                    stored.groupBy { it }.filterValues { it.size > 1 }.keys.map { "$path.$key: two options stored as $it" }
            }
        }
        assertTrue(tried > 100, "the options were found: $tried")
        assertEquals(emptyList(), wrong)
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 8), "network".toshiakiSettingsEntries().single { it.preferenceKey == "networkImageParallel" }
            .let { toshiakiPreferenceOptions("network", it) }
            .map { com.valoser.futacha.shared.classic.parseCompatImageParallelism(toshiakiPreferenceStoredValue("networkImageParallel", it)) })
        // Read as 1 as well, "11" is still not what the choice means: an earlier version of the app reads the setting too.
        assertEquals("1", toshiakiPreferenceStoredValue("networkImageParallel", "1本(1枚ずつ)"))
        assertEquals(1, com.valoser.futacha.shared.classic.parseCompatImageParallelism("11"), "stored by an earlier version")
        assertEquals("1本(1枚ずつ)", toshiakiPreferenceDisplayValue("networkImageParallel", "11"))
    }

    @Test
    fun imageParallelUsesExactLabelButPersistsTheApkNumericValue() {
        assertEquals("6", toshiakiPreferenceStoredValue("networkImageParallel", "6本(既定)"))
        assertEquals("6本(既定)", toshiakiPreferenceDisplayValue("networkImageParallel", "6"))
        assertEquals("8本", toshiakiPreferenceDisplayValue("networkImageParallel", "8"))
        assertEquals("6本", toshiakiPreferenceSummaryValue("networkImageParallel", "6"))
    }

    @Test
    fun catalogChoicesWithUnitsPersistTheReferenceEntryValues() {
        assertEquals("0", toshiakiPreferenceStoredValue("delayFewReplies", "0（ソートしない）"))
        assertEquals("20", toshiakiPreferenceStoredValue("commonPrivacyAlpha", "20%"))
        assertEquals("300", toshiakiPreferenceStoredValue("catalogThreadSize", "300スレ"))
        assertEquals("10", toshiakiPreferenceStoredValue("catalogTitleLength", "10文字"))

        assertEquals("0（ソートしない）", toshiakiPreferenceDisplayValue("delayFewReplies", "0"))
        assertEquals("20%", toshiakiPreferenceDisplayValue("commonPrivacyAlpha", "20"))
        assertEquals("300スレ", toshiakiPreferenceDisplayValue("catalogThreadSize", "300"))
        assertEquals("10文字", toshiakiPreferenceDisplayValue("catalogTitleLength", "10"))
    }

    @Test
    fun networkSettingsMatchTheReferenceRowsAndReadOnlyStatusDefault() {
        val groups = toshiakiSettingsGroups("network")
        assertEquals(
            listOf("キャッシュサーバー機能", "画像の取得", "ふたちゃ拡張"),
            groups.map { it.first }
        )
        assertEquals(
            listOf("通信の軽量化", "ステータス"),
            groups[0].second.map { it.title }
        )
        assertEquals(" - ", groups[0].second.single { it.title == "ステータス" }.summary)
        assertEquals(
            listOf("画像の同時取得数", "画像取得数の説明", "サムネイルの高画質表示", "高画質表示の説明", "サムネイルのGIFを動かす", "GIFを動かす設定の説明"),
            groups[1].second.map { it.title }
        )
        val highQuality = groups[1].second.single { it.preferenceKey == "networkThumbHighQuality" }
        assertEquals("Wi-Fi回線では元画像を取得", highQuality.summary)
        assertEquals(
            listOf("しない", "取得済みの元画像のみ", "Wi-Fi回線では元画像を取得", "常に元画像を取得"),
            toshiakiPreferenceOptions("network", highQuality)
        )
        assertEquals("wifi", toshiakiPreferenceStoredValue("networkThumbHighQuality", "Wi-Fi回線では元画像を取得"))
        assertEquals("常に元画像を取得", toshiakiPreferenceDisplayValue("networkThumbHighQuality", "always"))
        assertEquals("画像の同時取得数", toshiakiPreferenceDialogTitle(groups[1].second.first()))
    }

    @Test
    fun preferenceSummariesUseTheUnitsAndLabelsShownByTheReference() {
        assertEquals("モノクローム", toshiakiPreferenceSummaryValue("designTheme", "モノクロ"))
        assertEquals("アオいいよね", toshiakiPreferenceSummaryValue("designTheme", "ブルー"))
        assertEquals(
            "ツールバーの上",
            toshiakiPreferenceSummaryValue("designTabSelectorLocation", "ツールバーと二段で表示")
        )
        assertEquals("0レス以上", toshiakiPreferenceSummaryValue("delayFewReplies", "0"))
        assertEquals("20%", toshiakiPreferenceSummaryValue("commonPrivacyAlpha", "20%"))
        assertEquals("4文字", toshiakiPreferenceSummaryValue("catalogGridViewTitleLength", "4"))
        assertEquals("14sp", toshiakiPreferenceSummaryValue("catalogGridViewTitleFontSize", "14"))
        assertEquals("5列", toshiakiPreferenceSummaryValue("catalogGridViewPortraitClmNum", "5"))
        assertEquals("7行", toshiakiPreferenceSummaryValue("catalogListViewLineNum", "7"))
        assertEquals("300スレ", toshiakiPreferenceSummaryValue("catalogThreadSize", "300スレ"))
        assertEquals("50ミリ秒", toshiakiPreferenceSummaryValue("autoScrollSpeed", "50 ms"))
        assertEquals("250dp", toshiakiPreferenceSummaryValue("threadThumbSize", "250"))
        assertEquals("3件", toshiakiPreferenceSummaryValue("threadExtractQuoteNum", "3"))
        assertEquals("5列", toshiakiPreferenceSummaryValue("galleryGridViewPortraitClmNum", "5"))
        assertEquals(
            "通信に成功した更新の後だけ先頭へ戻り、キャッシュ表示時は位置を保ちます",
            toshiakiBooleanPreferenceSummary("catalogReloadScrollTop")
        )
        assertEquals(
            "今回のリロードで消えたスレをカタログの末尾に継ぎ足します",
            toshiakiBooleanPreferenceSummary("catalogAppendDropped")
        )
    }

    @Test
    fun settingsSnapshotLoadsDependenciesSynchronouslyAndKeepsLegacyAliases() {
        val groups = toshiakiSettingsGroups("catalog")
        val values = toshiakiSettingsSavedValues(
            path = "catalog",
            groups = groups,
            preferences = mapOf(
                "compat.catalog.catalogFindThreadDeleted" to "ON",
                "compat.catalog.catalogAppendDropped" to "ON",
                // A stable reference app key wins over the former title-based key.
                "compat.catalog.catalogThreadSize" to "500スレ",
                "compat.catalog.スレッド数" to "300スレ",
                // Older builds stored this shared setting under either page.
                "compat.thread.プライバシー透明度" to "40%"
            )
        )

        assertEquals("ON", values["catalogFindThreadDeleted"])
        assertEquals("ON", values["catalogAppendDropped"])
        assertEquals("500スレ", values["catalogThreadSize"])
        assertEquals("40%", values["commonPrivacyAlpha"])
    }

    @Test
    fun designChoicesPersistTheExactReferenceRawValuesAndReadLegacyJapaneseValues() {
        val choices = mapOf(
            "designTheme" to listOf(
                "デフォルト" to "default",
                "モノクロ" to "mono",
                "ふたば" to "futaba",
                "ブルー" to "blue",
                "ピンク" to "pink",
                "ブラック" to "black"
            ),
            "designLoading" to listOf(
                "デフォルト" to "default",
                "アイコン" to "icon"
            ),
            "designTabSelectorLocation" to listOf(
                "ツールバーと二段で表示" to "above",
                "ツールバーの上に重ねる" to "over"
            )
        )
        choices.forEach { (key, values) ->
            values.forEach { (display, raw) ->
                assertEquals(raw, toshiakiPreferenceStoredValue(key, display), "$key:$display")
                assertEquals(display, toshiakiPreferenceDisplayValue(key, raw), "$key:$raw")
                assertEquals(display, toshiakiPreferenceDisplayValue(key, display), "$key:legacy:$display")
            }
        }
        assertEquals("モノクローム", toshiakiPreferenceSummaryValue("designTheme", "mono"))
        assertEquals("ツールバーの上", toshiakiPreferenceSummaryValue("designTabSelectorLocation", "above"))
        assertEquals("ツールバーに重ねる", toshiakiPreferenceSummaryValue("designTabSelectorLocation", "over"))
    }

    @Test
    fun stableKeyReadsLegacyTitleAndSharesPrivacyAlpha() {
        val legacy = mapOf("compat.thread.フォントサイズ" to "18")
        assertEquals("18", legacy.classicPreferenceValue("thread", "threadFontSize", "フォントサイズ"))
        assertEquals(
            "表示しない",
            mapOf("compat.thread.あぷ小のサムネイルの読み込み" to "表示しない")
                .classicPreferenceValue(
                    "thread",
                    "threadUpsThumbMethod",
                    "あぷ小のサムネイルの読み込み",
                    "あぷ小の読み込み"
                )
        )

        val shared = mapOf(classicPreferenceStorageKey("catalog", "commonPrivacyAlpha") to "40%")
        assertEquals("40%", shared.classicPreferenceValue("thread", "commonPrivacyAlpha"))
        assertEquals(0.4f, parseCompatPercent("40%"))
        assertEquals(0.4f, toshiakiPrivacyContentAlpha(parseCompatPercent("40%")))
        assertEquals(0.2f, toshiakiPrivacyContentAlpha(parseCompatPercent("20%")))
        assertEquals(1f, toshiakiPrivacyContentAlpha(parseCompatPercent("100%")))
        assertEquals(0.2f, toshiakiPrivacyRenderAlpha(enabled = true, transparency = 0.2f))
        assertEquals(1f, toshiakiPrivacyRenderAlpha(enabled = false, transparency = 0.2f))
        assertEquals(0.8f, toshiakiPrivacyOverlayAlpha(enabled = true, transparency = 0.2f))
        assertEquals(0f, toshiakiPrivacyOverlayAlpha(enabled = false, transparency = 0.2f))
        assertTrue(mapOf(TOSHIAKI_COMMON_PRIVACY_STORAGE_KEY to "ON").toshiakiPrivacyEnabled())
        assertTrue(mapOf("compat.catalog.プライバシー" to "ON").toshiakiPrivacyEnabled())
        assertTrue(mapOf("compat.thread.プライバシー" to "ON").toshiakiPrivacyEnabled())
        assertFalse(mapOf("compat.catalog.プライバシー" to "OFF").toshiakiPrivacyEnabled())
        assertFalse(emptyMap<String, String>().toshiakiPrivacyEnabled())
        assertFalse(
            mapOf(
                TOSHIAKI_COMMON_PRIVACY_STORAGE_KEY to "OFF",
                "compat.catalog.プライバシー" to "ON"
            ).toshiakiPrivacyEnabled()
        )
        assertEquals(
            ClassicCatalogLayout.LIST,
            mapOf(TOSHIAKI_CATALOG_VIEW_MODE_STORAGE_KEY to "1")
                .toshiakiCatalogLayout(ClassicCatalogLayout.GRID)
        )
        assertEquals(
            ClassicCatalogLayout.GRID,
            mapOf(TOSHIAKI_CATALOG_VIEW_MODE_STORAGE_KEY to "0")
                .toshiakiCatalogLayout(ClassicCatalogLayout.LIST)
        )
        assertEquals(
            ClassicCatalogLayout.LIST,
            emptyMap<String, String>().toshiakiCatalogLayout(ClassicCatalogLayout.LIST)
        )
        assertEquals("0", toshiakiCatalogLayoutStorageValue(ClassicCatalogLayout.GRID))
        assertEquals("1", toshiakiCatalogLayoutStorageValue(ClassicCatalogLayout.LIST))
        assertNull(emptyMap<String, String>().classicPreferenceValue("thread", "unknown"))
    }

    @Test
    fun cacheLocationChangeClearsOnlyOrdinaryImagesBeforeSaving() = runBlocking {
        val ordinaryEvents = mutableListOf<String>()
        applyCompatCacheLocationChange(
            preferenceKey = "dummyImageCacheLocation",
            storedValue = "external_sd",
            clearOrdinaryImageCache = { ordinaryEvents += "clear" },
            savePreference = { ordinaryEvents += "save:$it" }
        )
        assertEquals(listOf("clear", "save:external_sd"), ordinaryEvents)

        val catalogEvents = mutableListOf<String>()
        applyCompatCacheLocationChange(
            preferenceKey = "dummyCatalogImageCacheLocation",
            storedValue = "internal",
            clearOrdinaryImageCache = { catalogEvents += "clear" },
            savePreference = { catalogEvents += "save:$it" }
        )
        assertEquals(listOf("save:internal"), catalogEvents)
    }

    @Test
    fun threadCacheQuotaUsesEnforcedKeyAndReadsFirstBuildKey() {
        assertEquals(
            "compat.storage.スレッドキャッシュ上限",
            classicPreferenceStorageKey("storage", "commonThreadCache")
        )
        assertEquals(
            "64MB",
            mapOf("compat.storage.commonThreadCache" to "64MB")
                .classicPreferenceValue("storage", "commonThreadCache")
        )
    }
}

private fun List<Pair<String, List<ToshiakiSettingEntry>>>.flattenEntries(): List<ToshiakiSettingEntry> =
    flatMap { it.second }
