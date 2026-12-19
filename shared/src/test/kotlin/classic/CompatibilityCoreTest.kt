package com.valoser.futacha.shared.classic

import com.valoser.futacha.shared.R
import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_REFERENCE_CATALOG_DROPPED_PATHS
import com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_REFERENCE_CATALOG_UNDO_PATH
import com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_REFERENCE_THREAD_SCROLL_PATH
import com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_REFERENCE_VIEWER_SCREEN_PATH
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiReferenceCatalogDroppedIcon
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiReferenceCatalogUndoIcon
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiReferenceThreadScrollIcon
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiReferenceViewerScreenIcon
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiToolbarArtwork
import com.valoser.futacha.shared.ui.toshiaki.buildCompatForestUrl
import com.valoser.futacha.shared.ui.toshiaki.buildCompatFtbucketUrl
import com.valoser.futacha.shared.ui.toshiaki.buildCompatFutapoUrl
import com.valoser.futacha.shared.ui.toshiaki.buildCompatLegacyCatalogExtractRules
import com.valoser.futacha.shared.ui.toshiaki.applyCompatLegacyPortableSettings
import com.valoser.futacha.shared.ui.toshiaki.toshiakiToolbarIcon
import com.valoser.futacha.shared.ui.toshiaki.toshiakiToolbarArtwork
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.valoser.futacha.shared.site.canonicalizeBoardUrl
import com.valoser.futacha.shared.site.canonicalizeThreadUrl
import com.valoser.futacha.shared.site.compatBoardKey
import com.valoser.futacha.shared.text.normalizeCompatSearchText

class CompatibilityCoreTest {
    @Test
    fun helpUsesTheUnprefixedReferenceTitle() {
        assertEquals("ヘルプ", CLASSIC_REFERENCE_HELP_TITLE)
    }

    @Test
    fun ngExtractionUsesTheReferenceTapAndLongPressActions() {
        assertEquals(ClassicNgExtractionAction.REQUEST_DEL, classicNgExtractionAction(isLongClick = false))
        assertEquals(
            ClassicNgExtractionAction.REQUEST_USER_DELETE,
            classicNgExtractionAction(isLongClick = true)
        )
    }

    @Test
    fun compatPlainTextPreservesLiteralAndNumericEmoji() {
        assertEquals(
            "😀👍🏽\n💡 😊 & 😀",
            "😀👍🏽<br>&#x1F4A1; &#128522; &amp; &#x1F600;".toCompatPlainText()
        )
        assertEquals("&#xD800;", "&#xD800;".toCompatPlainText())
    }

    @Test
    fun compatPlainTextRemovesFtbucketPreviewControlButKeepsOrdinaryText() {
        val html =
            "<a href=\"other/fu7199371.png\">fu7199371.png</a>" +
                "<span onclick=\"previewImg('id','other/fu7199371.png')\">[見る]</span><br>" +
                "本文[見る]"

        assertEquals("fu7199371.png\n本文[見る]", html.toCompatPlainText())
        assertEquals("fu7199371.png\n返信", "fu7199371.png[見る]<br>返信".toCompatPlainText())
    }

    @Test
    fun searchNormalizationFoldsReferenceCaseWidthAndHalfWidthKana() {
        assertEquals("abc ガッツポーズ", normalizeCompatSearchText("ＡｂＣ　ｶﾞｯﾂﾎﾟｰｽﾞ"))
        assertEquals("パピプペポ", normalizeCompatSearchText("ﾊﾟﾋﾟﾌﾟﾍﾟﾎﾟ"))
    }

    @Test
    fun toolbarMastersAndReconciliationPreserveLegacyCountsDefaultsAndUserOrder() {
        val expected = mapOf(
            // The catalog's dropped-thread action is a normal default command;
            // "その他" remains the fixed overflow action outside this list.
            ClassicToolbarSurface.CATALOG to (13 to 10),
            ClassicToolbarSurface.THREAD to (20 to 14),
            ClassicToolbarSurface.VIEWER to (10 to 8),
            ClassicToolbarSurface.POST to (9 to 4)
        )
        expected.forEach { (surface, counts) ->
            val defaults = reconcileCompatToolbar(surface, emptyList())
            assertEquals(counts.first, defaults.size)
            assertEquals(counts.second, defaults.count(ClassicToolbarItem::active))
            assertTrue(validateCompatToolbar(surface, defaults))
        }
        assertEquals(
            listOf("post", "reload", "search", "sort", "board", "tab", "privacy", "bypass", "check", "undo", "dropped", "quickng", "drawer"),
            classicToolbarMaster(ClassicToolbarSurface.CATALOG).map { it.key }
        )
        assertEquals(
            "リロード前に戻す",
            classicToolbarMaster(ClassicToolbarSurface.CATALOG).single { it.key == "undo" }.label
        )
        assertEquals(
            "リロード前に戻す",
            classicToolbarMaster(ClassicToolbarSurface.THREAD).single { it.key == "undo" }.label
        )
        assertEquals(
            ClassicToolbarRefreshTarget.CURRENT_CONTENT,
            classicToolbarRefreshTarget(ClassicToolbarSurface.CATALOG, "reload")
        )
        assertEquals(
            ClassicToolbarRefreshTarget.OPEN_THREADS,
            classicToolbarRefreshTarget(ClassicToolbarSurface.CATALOG, "check")
        )
        assertEquals(
            ClassicToolbarRefreshTarget.OPEN_THREADS,
            classicToolbarRefreshTarget(ClassicToolbarSurface.THREAD, "check")
        )
        assertEquals(
            setOf("privacy", "bypass", "check"),
            classicToolbarMaster(ClassicToolbarSurface.CATALOG).filterNot { it.defaultActive }.mapTo(mutableSetOf()) { it.key }
        )
        assertEquals(
            setOf("privacy", "bypass", "scroll", "check", "close", "restoreclosed"),
            classicToolbarMaster(ClassicToolbarSurface.THREAD).filterNot { it.defaultActive }.mapTo(mutableSetOf()) { it.key }
        )
        assertEquals(
            listOf("download", "search", "back", "gallery", "left", "right", "share", "info", "screen", "privacy"),
            classicToolbarMaster(ClassicToolbarSurface.VIEWER).map { it.key }
        )
        val postDefaults = reconcileCompatToolbar(ClassicToolbarSurface.POST, emptyList())
        assertFalse(postDefaults.first { it.key == "sio" }.active)
        assertTrue(postDefaults.first { it.key == "send" }.active)
        assertTrue(postDefaults.first { it.key == "discard" }.active)
        val viewerDefaults = reconcileCompatToolbar(ClassicToolbarSurface.VIEWER, emptyList())
        assertTrue(viewerDefaults.first { it.key == "left" }.active)
        assertTrue(viewerDefaults.first { it.key == "right" }.active)
        assertFalse(viewerDefaults.first { it.key == "share" }.active)
        assertFalse(viewerDefaults.first { it.key == "screen" }.active)
        val migratedViewer = reconcileCompatToolbar(
            ClassicToolbarSurface.VIEWER,
            listOf(ClassicToolbarItem("previous", 0, false), ClassicToolbarItem("next", 1, true))
        )
        assertFalse(migratedViewer.first { it.key == "left" }.active)
        assertTrue(migratedViewer.first { it.key == "right" }.active)

        val upgraded = reconcileCompatToolbar(
            ClassicToolbarSurface.CATALOG,
            listOf(
                ClassicToolbarItem("drawer", 0, false),
                ClassicToolbarItem("removed-command", 1, true),
                ClassicToolbarItem("reload", 2, false),
                ClassicToolbarItem("drawer", 3, true)
            )
        )
        assertFalse(upgraded.any { it.key == "removed-command" })
        assertTrue(upgraded.indexOfFirst { it.key == "drawer" } < upgraded.indexOfFirst { it.key == "reload" })
        assertFalse(upgraded.first { it.key == "drawer" }.active)
        assertFalse(upgraded.first { it.key == "reload" }.active)
        assertTrue(validateCompatToolbar(ClassicToolbarSurface.CATALOG, upgraded))
    }

    @Test
    fun referenceToolbarKeepsDifferentCommandsOnDifferentGlyphs() {
        assertEquals(ClassicToolbarGlyph.BOTTOM, classicToolbarGlyph("bottom"))
        assertEquals(ClassicToolbarGlyph.AUTO_SCROLL, classicToolbarGlyph("autoscroll"))
        assertEquals(ClassicToolbarGlyph.FILTER, classicToolbarGlyph("extract"))
        assertEquals(ClassicToolbarGlyph.NG_TOGGLE, classicToolbarGlyph("quickng"))
        assertEquals(ClassicToolbarGlyph.UNDO, classicToolbarGlyph("undo"))
        assertEquals(ClassicToolbarGlyph.HISTORY, classicToolbarGlyph("dropped"))
        assertTrue(classicToolbarGlyph("bottom") != classicToolbarGlyph("autoscroll"))
        assertTrue(classicToolbarGlyph("extract") != classicToolbarGlyph("quickng"))
        assertTrue(classicToolbarGlyph("undo") != classicToolbarGlyph("dropped"))
        ClassicToolbarSurface.entries.forEach { surface ->
            val glyphs = classicToolbarMaster(surface).map { classicToolbarGlyph(it.key) }
            assertFalse(
                ClassicToolbarGlyph.MORE in glyphs,
                "$surface contains an unmapped toolbar glyph"
            )
            assertEquals(
                glyphs.size,
                glyphs.toSet().size,
                "$surface reuses one glyph for different commands"
            )
        }
    }

    @Test
    fun catalogUndoAndDroppedIconsKeepTheExactReferenceArtwork() {
        assertTrue(TOSHIAKI_REFERENCE_CATALOG_UNDO_PATH.startsWith("M151.17,196.03"))
        assertTrue(TOSHIAKI_REFERENCE_CATALOG_UNDO_PATH.contains("L26.36,75.6"))
        assertEquals(3, TOSHIAKI_REFERENCE_CATALOG_DROPPED_PATHS.size)
        assertTrue(TOSHIAKI_REFERENCE_CATALOG_DROPPED_PATHS.first().contains("0.985 -0.17"))
        assertTrue(TOSHIAKI_REFERENCE_CATALOG_DROPPED_PATHS.last().contains("v 5.21"))
        assertEquals("ReferenceCatalogUndo", ToshiakiReferenceCatalogUndoIcon.name)
        assertEquals(256f, ToshiakiReferenceCatalogUndoIcon.viewportWidth)
        assertEquals("ReferenceCatalogDropped", ToshiakiReferenceCatalogDroppedIcon.name)
        assertEquals(16f, ToshiakiReferenceCatalogDroppedIcon.viewportWidth)
        assertTrue(toshiakiToolbarIcon("undo") === ToshiakiReferenceCatalogUndoIcon)
        assertTrue(toshiakiToolbarIcon("dropped") === ToshiakiReferenceCatalogDroppedIcon)
        assertTrue(toshiakiToolbarIcon("undo") !== toshiakiToolbarIcon("dropped"))
    }

    @Test
    fun threadScrollAndViewerScreenKeepTheirDifferentReferenceSilhouettes() {
        assertTrue(TOSHIAKI_REFERENCE_THREAD_SCROLL_PATH.contains("M18,84H85V108H18Z"))
        assertTrue(TOSHIAKI_REFERENCE_THREAD_SCROLL_PATH.contains("A35.5,35.5"))
        assertTrue(TOSHIAKI_REFERENCE_VIEWER_SCREEN_PATH.contains("Q167,38 167,51"))
        assertTrue(TOSHIAKI_REFERENCE_VIEWER_SCREEN_PATH.contains("M43,96L57,84V108Z"))
        assertEquals(192f, ToshiakiReferenceThreadScrollIcon.viewportWidth)
        assertEquals(192f, ToshiakiReferenceViewerScreenIcon.viewportWidth)
        assertTrue(toshiakiToolbarIcon("scroll") === ToshiakiReferenceThreadScrollIcon)
        assertTrue(toshiakiToolbarIcon("screen") === ToshiakiReferenceViewerScreenIcon)
        assertTrue(toshiakiToolbarIcon("scroll") !== toshiakiToolbarIcon("screen"))
    }

    @Test
    fun everyReferenceToolbarCommandUsesSurfaceSpecificReferenceArtwork() {
        ClassicToolbarSurface.entries.forEach { surface ->
            classicToolbarMaster(surface).forEach { item ->
                assertIs<ToshiakiToolbarArtwork.Resource>(
                    toshiakiToolbarArtwork(surface, item.key),
                    "$surface/${item.key} fell back to a generic Material icon"
                )
            }
            assertIs<ToshiakiToolbarArtwork.Resource>(toshiakiToolbarArtwork(surface, "other"))
        }

        fun resource(
            surface: ClassicToolbarSurface,
            key: String,
            selected: Boolean = false
        ) = assertIs<ToshiakiToolbarArtwork.Resource>(
            toshiakiToolbarArtwork(surface, key, selected)
        ).drawable

        // Identical keys intentionally resolve to different reference files
        // on different screens.
        assertEquals(R.drawable.menu_ico_thread_toolbar_gallery, resource(ClassicToolbarSurface.THREAD, "gallery"))
        assertEquals(R.drawable.menu_ico_viewer_toolbar_gallery, resource(ClassicToolbarSurface.VIEWER, "gallery"))
        assertEquals(R.drawable.menu_ico_post_attach, resource(ClassicToolbarSurface.POST, "attach"))
        assertEquals(R.drawable.menu_ico_post_pallete, resource(ClassicToolbarSurface.POST, "pallete"))
        assertEquals(R.drawable.menu_ico_post_reset, resource(ClassicToolbarSurface.POST, "reset"))
        assertEquals(R.drawable.menu_ico_post_discard, resource(ClassicToolbarSurface.POST, "discard"))
        assertEquals(R.drawable.menu_ico_post_network_info, resource(ClassicToolbarSurface.POST, "network_info"))
        assertEquals(R.drawable.menu_ico_viewer_toolbar_screen, resource(ClassicToolbarSurface.VIEWER, "screen"))
        assertEquals(R.drawable.catalog_undo, resource(ClassicToolbarSurface.CATALOG, "undo"))
        assertEquals(R.drawable.menu_ico_catalog_toolbar_dropped, resource(ClassicToolbarSurface.CATALOG, "dropped"))
    }

    @Test
    fun referenceToolbarStateChangesSwapTheActualReferenceResources() {
        fun resource(surface: ClassicToolbarSurface, key: String, selected: Boolean) =
            assertIs<ToshiakiToolbarArtwork.Resource>(
                toshiakiToolbarArtwork(surface, key, selected)
            ).drawable

        assertEquals(
            R.drawable.menu_ico_catalog_toolbar_server_bypass_off,
            resource(ClassicToolbarSurface.CATALOG, "bypass", false)
        )
        assertEquals(
            R.drawable.menu_ico_catalog_toolbar_server_bypass_on,
            resource(ClassicToolbarSurface.CATALOG, "bypass", true)
        )
        assertEquals(
            R.drawable.menu_ico_thread_toolbar_tab,
            resource(ClassicToolbarSurface.THREAD, "tab", false)
        )
        assertEquals(
            R.drawable.menu_ico_thread_toolbar_tab_update,
            resource(ClassicToolbarSurface.THREAD, "tab", true)
        )
        assertEquals(R.drawable.ngoff, resource(ClassicToolbarSurface.CATALOG, "quickng", false))
        assertEquals(R.drawable.ngon, resource(ClassicToolbarSurface.CATALOG, "quickng", true))
        assertEquals(R.drawable.autoscroll, resource(ClassicToolbarSurface.THREAD, "autoscroll", false))
        assertEquals(R.drawable.pause, resource(ClassicToolbarSurface.THREAD, "autoscroll", true))
    }

    @Test
    fun postToolbarOnlyShowsOverflowWhileACommandIsHidden() {
        ClassicToolbarSurface.entries.filterNot { it == ClassicToolbarSurface.POST }.forEach { surface ->
            assertTrue(
                classicToolbarShowsOverflow(
                    surface,
                    reconcileCompatToolbar(surface, emptyList()).map { it.copy(active = true) }
                )
            )
        }
        val post = reconcileCompatToolbar(ClassicToolbarSurface.POST, emptyList())
        assertTrue(classicToolbarShowsOverflow(ClassicToolbarSurface.POST, post))
        assertFalse(
            classicToolbarShowsOverflow(
                ClassicToolbarSurface.POST,
                post.map { it.copy(active = true) }
            )
        )
    }

    @Test
    fun ngScopeMatchesCatalogBoardsAndThreadTabs() {
        val boards = setOf("board")
        val tabs = setOf("tab")
        assertTrue(isCompatNgScopeValid(ClassicNgKind.CATALOG_IMAGE, "board", boards, tabs))
        assertFalse(isCompatNgScopeValid(ClassicNgKind.CATALOG_IMAGE, "tab", boards, tabs))
        assertTrue(isCompatNgScopeValid(ClassicNgKind.CATALOG_EXTRACT, "*", boards, tabs))
        assertTrue(isCompatNgScopeValid(ClassicNgKind.CATALOG_REFUSE, "*", boards, tabs))
        assertTrue(isCompatNgScopeValid(ClassicNgKind.THREAD_IMAGE, "tab", boards, tabs))
        assertTrue(isCompatNgScopeValid(ClassicNgKind.THREAD_IMAGE, "board", boards, tabs))
        assertTrue(isCompatNgScopeValid(ClassicNgKind.THREAD_IGNORE, "*", boards, tabs))
        assertFalse(isCompatNgScopeValid(ClassicNgKind.THREAD_IMAGE, "missing", boards, tabs))
    }

    @Test
    fun catalogLegacyExtractIgnoreAndRefuseRules_matchTheirSeparateSemantics() {
        val item = CatalogItem(
            id = "12345",
            threadUrl = "https://may.2chan.net/b/res/12345.htm",
            title = "猫の話題",
            thumbnailUrl = "https://may.2chan.net/b/thumb/123.jpg",
            fullImageUrl = "https://may.2chan.net/b/src/123.jpg",
            replyCount = 4
        )
        val extract = ClassicNgRule("extract", ClassicNgKind.CATALOG_EXTRACT, "*", "猫", 1)
        val ignore = ClassicNgRule("ignore", ClassicNgKind.CATALOG_IGNORE, "board", "猫", 1)
        val refuse = ClassicNgRule("refuse", ClassicNgKind.CATALOG_REFUSE, "board", item.threadUrl, 1)

        assertTrue(classicCatalogItemIsExtracted(item, listOf(extract)))
        assertTrue(classicCatalogItemMatchesRule(item, ignore))
        assertTrue(classicCatalogItemMatchesRule(item, refuse))
        assertEquals(listOf(extract), classicCatalogRulesForBoard(listOf(extract), "board"))

        val index = buildCompatCatalogRuleIndex(listOf(ignore, refuse, extract))
        assertTrue(index.hides(item))
        assertTrue(index.extracts(item))
    }

    @Test
    fun tenThousandNgRulesCanBeIndexedWithoutLegacyUpdateCrash() {
        val rules = (0 until MAX_COMPAT_NG_RULES).map { index ->
            ClassicNgRule(
                id = "rule-$index",
                kind = ClassicNgKind.CATALOG_REFUSE,
                scopeKey = "board",
                normalizedValue = "https://may.2chan.net/b/res/$index.htm",
                createdAtEpochMillis = index.toLong()
            )
        }

        val index = buildCompatCatalogRuleIndex(rules)

        assertEquals(MAX_COMPAT_NG_RULES, index.hiddenThreadValues.size)
        assertTrue(
            index.hides(
                CatalogItem(
                    id = "9999",
                    threadUrl = "https://may.2chan.net/b/res/9999.htm",
                    title = "last",
                    thumbnailUrl = null,
                    fullImageUrl = null,
                    replyCount = 0
                )
            )
        )

        val threadRules = rules.mapIndexed { ruleIndex, rule ->
            rule.copy(
                id = "thread-$ruleIndex",
                kind = ClassicNgKind.THREAD_IGNORE,
                scopeKey = "tab",
                normalizedValue = if (ruleIndex == MAX_COMPAT_NG_RULES - 1) "ｶﾞｯﾂ" else "word-$ruleIndex"
            )
        }
        val threadIndex = buildCompatThreadNgRuleIndex(threadRules, "tab")
        assertEquals(MAX_COMPAT_NG_RULES, threadIndex.bodyWords.size)
        assertTrue(post(0, "1", "ガッツポーズ").matchesCompatThreadNg(threadIndex))
    }

    @Test
    fun threadLegacyIgnoreMatchesBodyAndRefuseMatchesHeaderOnly() {
        val body = post(0, "100", "本文の語").copy(subject = "別の題名")
        val headerOnly = post(1, "101", "本文は別").copy(subject = "別の題名")
        val bodyRule = ClassicNgRule("body", ClassicNgKind.THREAD_IGNORE, "*", "本文の語", 1)
        val headerRule = ClassicNgRule("header", ClassicNgKind.THREAD_REFUSE, "*", "別の題名", 1)
        assertTrue(body.matchesCompatThreadNg(listOf(bodyRule), "tab"))
        assertTrue(body.matchesCompatThreadNg(listOf(headerRule), "tab"))
        assertFalse(headerOnly.matchesCompatThreadNg(listOf(bodyRule), "tab"))
        assertTrue(headerOnly.matchesCompatThreadNg(listOf(headerRule), "tab"))
        val widthRule = ClassicNgRule("width", ClassicNgKind.THREAD_IGNORE, "*", "ｶﾞｯﾂ", 1)
        assertTrue(post(2, "102", "ガッツポーズ").matchesCompatThreadNg(listOf(widthRule), "tab"))
    }

    @Test
    fun threadImageNgUsesBoardScopeInContentAndNgExtraction() {
        val imagePost = post(0, "100", "画像").copy(imageUrl = "https://may.2chan.net/b/src/100.jpg")
        val boardRule = ClassicNgRule(
            id = "image",
            kind = ClassicNgKind.THREAD_IMAGE,
            scopeKey = "may-b",
            normalizedValue = checkNotNull(imagePost.imageUrl),
            createdAtEpochMillis = 1L
        )

        assertTrue(imagePost.matchesCompatThreadNg(listOf(boardRule), "tab-100", boardKey = "may-b"))
        assertFalse(imagePost.matchesCompatThreadNg(listOf(boardRule), "tab-100", boardKey = "img-b"))
        assertEquals(
            listOf(imagePost),
            extractCompatPosts(
                listOf(imagePost),
                ClassicExtractionKind.NG,
                scopeKey = "tab-100",
                boardKey = "may-b",
                ngRules = listOf(boardRule)
            )
        )
    }

    @Test
    fun threadStatusNotice_doesNotTreatDeletedReplyCountAsThreadDeletion() {
        for (notice in listOf(null, "", "削除された記事が4件あります.見る", "削除された記事が 4 件あります。 見る")) {
            assertEquals(ClassicThreadStatusFlags(), parseCompatThreadStatusFlags(notice), notice)
        }
        assertEquals(
            ClassicThreadStatusFlags(isIsolated = true),
            parseCompatThreadStatusFlags("削除依頼によって隔離されました 削除された記事が4件あります.見る")
        )
        assertEquals(
            ClassicThreadStatusFlags(isAdminDeleted = true),
            parseCompatThreadStatusFlags("管理者によって削除されました 削除された記事が4件あります.見る")
        )
    }

    @Test
    fun threadStatusNotice_parsedReplyCountDoesNotMarkLiveThreadDeleted() = runBlocking {
        val page = com.valoser.futacha.shared.parser.ThreadHtmlParserCore.parseThread(
            """
                <div class="thre" data-res="1447418590">
                <span class="cno">No.1447418590</span><blockquote>ふたちゃスレ</blockquote>
                <span id=ddel>削除された記事が<span id=ddnum>4</span>件あります.<span id=ddbut onclick="onddbut()">見る</span><br></span>
                </div>
            """.trimIndent()
        )
        assertEquals("削除された記事が4件あります.見る", page.deletedNotice)
        assertEquals(ClassicThreadStatusFlags(), parseCompatThreadStatusFlags(page.deletedNotice))
    }

    @Test
    fun threadStatusNotice_keepsDeletedIsolatedAndAdminDeletedSeparate() {
        assertEquals(
            ClassicThreadStatusFlags(isDeleted = true),
            parseCompatThreadStatusFlags("スレッドを立てた人によって削除されました")
        )
        assertEquals(
            ClassicThreadStatusFlags(isIsolated = true),
            parseCompatThreadStatusFlags("削除依頼によって隔離されました")
        )
        assertEquals(
            ClassicThreadStatusFlags(isAdminDeleted = true),
            parseCompatThreadStatusFlags("管理者によって削除されました")
        )
    }

    @Test
    fun viewerBackReturnsToItsActualCaller() {
        val threadViewer = ClassicWorkspaceState(
            host = ClassicHost.Viewer("tab", 2, ClassicViewerCaller.THREAD)
        )
        assertIs<ClassicHost.ThreadWorkspace>(
            reduceCompatibilityWorkspace(threadViewer, ClassicEvent.Back).state.host
        )

        val galleryViewer = threadViewer.copy(
            host = ClassicHost.Viewer("tab", 2, ClassicViewerCaller.GALLERY)
        )
        assertEquals(
            ClassicHost.Gallery("tab", index = 2),
            reduceCompatibilityWorkspace(galleryViewer, ClassicEvent.Back).state.host
        )
    }

    @Test
    fun settingsChildBackReturnsToSettingsRoot_beforeReturningToCaller() {
        val child = ClassicWorkspaceState(
            host = ClassicHost.Settings(
                path = "design",
                origin = ClassicHost.Main,
                returnToRoot = true
            )
        )

        val root = reduceCompatibilityWorkspace(child, ClassicEvent.Back).state
        assertEquals(
            ClassicHost.Settings(path = "root", origin = ClassicHost.Main, returnToRoot = true),
            root.host
        )

        val caller = reduceCompatibilityWorkspace(root, ClassicEvent.Back).state
        assertEquals(ClassicHost.Main, caller.host)
    }

    @Test
    fun directlyOpenedSettingsChildFinishesBackToItsActualCaller() {
        val caller = ClassicHost.ThreadWorkspace(ClassicThreadOrigin.CATALOG)
        val child = ClassicWorkspaceState(
            host = ClassicHost.Settings(path = "thread", origin = caller)
        )

        assertEquals(
            caller,
            reduceCompatibilityWorkspace(child, ClassicEvent.Back).state.host
        )
    }

    @Test
    fun openingHostAlwaysClearsDrawerState() {
        val state = ClassicWorkspaceState(
            host = ClassicHost.Main,
            drawerPage = ClassicDrawerPage.HISTORY
        )

        val result = reduceCompatibilityWorkspace(
            state,
            ClassicEvent.OpenHost(ClassicHost.Settings(origin = ClassicHost.Main))
        ).state

        assertEquals(ClassicHost.Settings(origin = ClassicHost.Main), result.host)
        assertNull(result.drawerPage)
    }

    @Test
    fun aLateDrawerOpenNeverReachesTheDrawingScreen() {
        // 手描き on img: an edge swipe still settling (or an AI command) opened the drawer over the drawing
        // screen, which cannot close it, and only Back worked.
        val drawing = ClassicWorkspaceState(host = ClassicHost.PostDrawing(origin = ClassicHost.Main))
        val result = reduceCompatibilityWorkspace(
            drawing,
            ClassicEvent.OpenDrawer(ClassicDrawerPage.HISTORY)
        ).state

        assertEquals(drawing.host, result.host)
        assertNull(result.drawerPage)
    }

    @Test
    fun drawerSelectionIsRememberedWhenItIsOpenedAgain() {
        val openedHistory = reduceCompatibilityWorkspace(
            ClassicWorkspaceState(),
            ClassicEvent.OpenDrawer(ClassicDrawerPage.HISTORY)
        ).state
        val closed = reduceCompatibilityWorkspace(
            openedHistory,
            ClassicEvent.CloseDrawer
        ).state
        val reopened = reduceCompatibilityWorkspace(
            closed,
            ClassicEvent.OpenDrawer(closed.lastDrawerPage ?: ClassicDrawerPage.TABS)
        ).state

        assertEquals(ClassicDrawerPage.HISTORY, closed.lastDrawerPage)
        assertEquals(ClassicDrawerPage.HISTORY, reopened.drawerPage)
    }

    @Test
    fun openingThreadFromDrawerClearsDrawerBeforePersistenceCompletes() {
        val state = ClassicWorkspaceState(
            host = ClassicHost.Main,
            drawerPage = ClassicDrawerPage.HISTORY
        )

        // The reducer must also be safe when the navigation event arrives
        // before the drawer animation callback. This is the path used by
        // history/tab selection and protects the UI from a stale modal layer.
        val directOpen = reduceCompatibilityWorkspace(
            state,
            ClassicEvent.OpenThread("tab-1", ClassicThreadOrigin.MAIN)
        ).state
        assertNull(directOpen.drawerPage)
        assertEquals(ClassicHost.ThreadWorkspace(ClassicThreadOrigin.MAIN), directOpen.host)

        val result = reduceCompatibilityWorkspace(
            state,
            ClassicEvent.CloseDrawer
        ).state

        assertNull(result.drawerPage)
        assertEquals(ClassicHost.Main, result.host)

        val opened = reduceCompatibilityWorkspace(
            result,
            ClassicEvent.OpenThread("tab-1", ClassicThreadOrigin.MAIN)
        ).state
        assertNull(opened.drawerPage)
        assertEquals(ClassicHost.ThreadWorkspace(ClassicThreadOrigin.MAIN), opened.host)
    }

    @Test
    fun replacingTabsDoesNotDropThreadDuringTransientWorkspaceFlowOrdering() {
        val old = tab("old", 2)
        val current = tab("current", 1)
        val state = ClassicWorkspaceState(
            host = ClassicHost.ThreadWorkspace(ClassicThreadOrigin.CATALOG),
            activeTabKey = old.key,
            tabs = listOf(old, current)
        )

        val replacement = reduceCompatibilityWorkspace(
            state,
            ClassicEvent.ReplaceTabs(listOf(current, current), activeTabKey = old.key)
        ).state

        assertEquals(listOf(current.key), replacement.tabs.map { it.key })
        assertEquals(current.key, replacement.activeTabKey)
        assertEquals(ClassicHost.ThreadWorkspace(ClassicThreadOrigin.CATALOG), replacement.host)
    }

    @Test
    fun catalogBackReturnsToLaunchingBoardAfterSelectingAnotherBoardsTab() {
        val boardAThread = tab("a-thread", 1).copy(boardKey = "board-a")
        val boardBThread = tab("b-thread", 2).copy(boardKey = "board-b")
        val catalog = ClassicWorkspaceState(
            host = ClassicHost.Catalog("board-a"),
            tabs = listOf(boardAThread, boardBThread),
            activeTabKey = boardAThread.key
        )
        val opened = reduceCompatibilityWorkspace(
            catalog,
            ClassicEvent.OpenThread(boardAThread.key, ClassicThreadOrigin.CATALOG)
        )
        assertEquals("board-a", opened.state.catalogHostBoardKey)
        assertTrue(opened.effects.contains(ClassicEffect.PersistCatalogHost("board-a")))

        val selectedOtherBoard = reduceCompatibilityWorkspace(
            opened.state,
            ClassicEvent.SelectTab(boardBThread.key)
        ).state
        val returned = reduceCompatibilityWorkspace(selectedOtherBoard, ClassicEvent.Back).state

        assertEquals(ClassicHost.Catalog("board-a"), returned.host)
    }

    @Test
    fun closingLastCatalogThreadReturnsToLaunchingCatalog() {
        val onlyTab = tab("only", 1).copy(boardKey = "thread-board")
        val initial = ClassicWorkspaceState(
            host = ClassicHost.ThreadWorkspace(ClassicThreadOrigin.CATALOG),
            catalogHostBoardKey = "launching-board",
            activeTabKey = onlyTab.key,
            tabs = listOf(onlyTab)
        )

        val closed = reduceCompatibilityWorkspace(
            initial,
            ClassicEvent.CloseTab(onlyTab.key, 100L)
        )

        assertEquals(ClassicHost.Catalog("launching-board"), closed.state.host)
        assertTrue(closed.state.tabs.isEmpty())
        assertNull(closed.state.activeTabKey)
    }

    @Test
    fun closingLastCatalogThreadFallsBackToItsBoardWhenWorkspaceWasNotPersisted() {
        val onlyTab = tab("only", 1).copy(boardKey = "thread-board")
        val initial = ClassicWorkspaceState(
            host = ClassicHost.ThreadWorkspace(ClassicThreadOrigin.CATALOG),
            activeTabKey = onlyTab.key,
            tabs = listOf(onlyTab)
        )

        val closed = reduceCompatibilityWorkspace(
            initial,
            ClassicEvent.CloseTab(onlyTab.key, 100L)
        )

        assertEquals(ClassicHost.Catalog("thread-board"), closed.state.host)
    }

    @Test
    fun reopeningCatalogTabKeepsReadBaselineAndMarksVisibleCountRead() {
        val existing = tab("thread", 1).copy(
            replyCount = 5,
            checkedReplyCount = 5,
            favorite = true,
            snapshotRevision = 77L,
            scrollAnchor = ScrollAnchor(postNo = "5", offsetPx = 12)
        )
        val candidate = existing.copy(
            title = "最新タイトル",
            replyCount = 7,
            checkedReplyCount = 0,
            favorite = false,
            snapshotRevision = 0L,
            scrollAnchor = ScrollAnchor(),
            insertedAtEpochMillis = 999L
        )

        val reopened = mergeCompatCatalogTab(existing, candidate, markCatalogCountRead = true)

        assertEquals(7, reopened.replyCount)
        assertEquals(7, reopened.checkedReplyCount)
        assertEquals(0, reopened.unreadCount)
        assertTrue(reopened.favorite)
        assertEquals(77L, reopened.snapshotRevision)
        assertEquals(existing.scrollAnchor, reopened.scrollAnchor)
        assertEquals(existing.insertedAtEpochMillis, reopened.insertedAtEpochMillis)
    }

    @Test
    fun addingCatalogTabInBackgroundKeepsUnreadBaseline() {
        val existing = tab("thread", 1).copy(replyCount = 5, checkedReplyCount = 3)
        val candidate = existing.copy(replyCount = 7, checkedReplyCount = 0)

        val merged = mergeCompatCatalogTab(existing, candidate, markCatalogCountRead = false)
        val newBackgroundTab = mergeCompatCatalogTab(null, candidate, markCatalogCountRead = false)

        assertEquals(3, merged.checkedReplyCount)
        assertEquals(4, merged.unreadCount)
        assertEquals(0, newBackgroundTab.checkedReplyCount)
        assertEquals(7, newBackgroundTab.unreadCount)
    }

    @Test
    fun catalogMatchedWordsKeepActualWatchAndScopedExtractLabels() {
        val item = CatalogItem(
            id = "100",
            title = "ねこ と いぬ のスレ",
            replyCount = 1,
            thumbnailUrl = null,
            fullImageUrl = null,
            threadUrl = "https://may.2chan.net/b/res/100.htm"
        )
        val rules = listOf(
            ClassicNgRule("dog", ClassicNgKind.CATALOG_EXTRACT, "board", "いぬ", 1L),
            ClassicNgRule("other", ClassicNgKind.CATALOG_EXTRACT, "other-board", "ねこ", 1L)
        )

        assertEquals(
            listOf("ねこ", "いぬ"),
            classicCatalogMatchedWords(item, listOf("ねこ"), classicCatalogRulesForBoard(rules, "board"))
        )
    }

    @Test
    fun undoCloseDoesNotReinsertATabThatWasReopenedWhileUndoWasPending() {
        val initial = ClassicWorkspaceState(
            activeTabKey = "b",
            tabs = listOf(tab("a", 2), tab("b", 1))
        )
        val closed = reduceCompatibilityWorkspace(initial, ClassicEvent.CloseTab("a", 100L))

        // A history/catalog tap can reopen the same thread during the short
        // window before the durable close finishes. Undo must not add the
        // serialized copy a second time.
        val reopened = closed.state.copy(
            tabs = listOf(tab("a", 3)) + closed.state.tabs
        )
        val restored = reduceCompatibilityWorkspace(reopened, ClassicEvent.UndoClose)

        assertEquals(listOf("a", "b"), restored.state.tabs.map { it.key })
    }

    @Test
    fun closeTabUndoExpirySaturatesAtLongMaximum() {
        val initial = ClassicWorkspaceState(
            activeTabKey = "a",
            tabs = listOf(tab("a", 1))
        )

        val reduced = reduceCompatibilityWorkspace(
            initial,
            ClassicEvent.CloseTab("a", Long.MAX_VALUE - 1L)
        )

        assertEquals(Long.MAX_VALUE, reduced.state.pendingClose?.expiresAtEpochMillis)
    }

    @Test
    fun closingAnotherTabWhileUndoToastIsVisibleKeepsTabsAndLatestUndoBatchValid() {
        val initial = ClassicWorkspaceState(
            activeTabKey = "a",
            tabs = listOf(tab("a", 1), tab("b", 2))
        )

        val afterFirstClose = reduceCompatibilityWorkspace(
            initial,
            ClassicEvent.CloseTab("a", 100L)
        ).state
        val afterSecondClose = reduceCompatibilityWorkspace(
            afterFirstClose,
            ClassicEvent.CloseTab("b", 101L)
        ).state

        assertTrue(afterSecondClose.tabs.isEmpty())
        assertEquals("b", afterSecondClose.pendingClose?.tabs?.single()?.tab?.key)
        assertEquals(
            listOf("b"),
            reduceCompatibilityWorkspace(afterSecondClose, ClassicEvent.UndoClose)
                .state.tabs
                .map(ClassicTab::key)
        )
    }

    @Test
    fun duplicateHistoryEntriesAreCollapsedBeforeDrawerRendering() {
        val entry = ClassicHistoryEntry(
            canonicalUrl = "https://may.2chan.net/b/res/123.htm",
            originalUrl = "https://may.2chan.net/b/res/123.htm",
            boardKey = "board",
            boardName = "二次元裏",
            threadNo = "123",
            title = "title",
            contentUpdatedAtEpochMillis = 1L
        )

        assertEquals(listOf(entry), distinctCompatHistory(listOf(entry, entry)))
        // An already distinct list keeps its instance so Compose can skip.
        val distinct = listOf(entry, entry.copy(canonicalUrl = "https://may.2chan.net/b/res/124.htm"))
        assertTrue(distinctCompatHistory(distinct) === distinct)
    }

    @Test
    fun duplicateBoardKeysAreCollapsedBeforeMainListRendering() {
        val board = ClassicBoard(
            key = compatBoardKey("https://img.2chan.net/t/"),
            name = "二次元裏",
            canonicalUrl = "https://img.2chan.net/t/",
            originalUrl = "https://img.2chan.net/t/",
            sortOrder = 0
        )
        val repeatedKey = board.copy(name = "重複", sortOrder = 1)

        assertEquals(listOf(board), distinctCompatBoards(listOf(board, repeatedKey)))
    }

    @Test
    fun headerActionsResolveTapIdentityAndExtractionWithoutDuplicatePrefix() {
        assertEquals(
            ClassicHeaderTapTarget.Url("https://example.test/a"),
            classicHeaderTapTarget("name https://example.test/a。")
        )
        assertEquals(
            ClassicHeaderTapTarget.Email("a.b@example.test"),
            classicHeaderTapTarget("mail a.b@example.test")
        )
        assertEquals("ID:abc", parseCompatPosterIdentity("ID:abc")?.display)
        assertEquals(ClassicHeaderExtractionKind.IP, parseCompatPosterIdentity("IP:192.0.2.1")?.kind)

        val source = post(0, "100", "body").copy(posterId = "ID:abc")
        val reply = post(1, "101", ">No.100\nreply").copy(posterId = "ID:abc")
        val other = post(2, "102", "body").copy(posterId = "ID:def")
        assertEquals(listOf("101"), extractCompatHeaderPosts(listOf(source, reply, other), source, ClassicHeaderExtractionKind.QUOTE).map { it.postNo })
        assertEquals(listOf("100", "101"), extractCompatHeaderPosts(listOf(source, reply, other), source, ClassicHeaderExtractionKind.ID).map { it.postNo })
        assertEquals(listOf(ClassicHeaderExtractionKind.QUOTE, ClassicHeaderExtractionKind.ID), classicHeaderExtractionKinds(source, listOf(source, reply, other)))

        val textSource = post(0, "110", "ドラえもんはまだまだ続くと思うけど")
        val textReply = post(1, "111", ">ドラえもんはまだまだ続くと思うけど\nそうだね")
        assertEquals(
            listOf("111"),
            extractCompatHeaderPosts(listOf(textSource, textReply), textSource, ClassicHeaderExtractionKind.QUOTE)
                .map { it.postNo }
        )

        val ipSource = post(0, "200", "body").copy(timestamp = "26/08/05(水)13:00:00 IP:192.0.2.1")
        val sameIp = post(1, "201", "body").copy(timestamp = "26/08/05(水)13:01:00 IP:192.0.2.1")
        assertEquals("IP:192.0.2.1", classicPosterIdentity(ipSource)?.display)
        assertEquals(listOf(ClassicHeaderExtractionKind.IP), classicHeaderExtractionKinds(ipSource, listOf(ipSource, sameIp)))
        assertEquals(
            listOf("200", "201"),
            extractCompatHeaderPosts(listOf(ipSource, sameIp), ipSource, ClassicHeaderExtractionKind.IP).map { it.postNo }
        )
        assertEquals(1, classicHeaderText(ipSource).split("IP:192.0.2.1").size - 1)
    }

    @Test
    fun quoteResolver_resolvesNoIdIpAndFileReferences_asDistinctSources() {
        val source = post(
            0,
            "100",
            "画像本文 fu100.png",
            imageUrl = "https://dec.2chan.net/up2/src/fu100.png"
        ).copy(timestamp = "26/08/12(水)12:00:00 ID:SOURCE01")
        val idSource = post(1, "101", "ID本文").copy(timestamp = "26/08/12(水)12:01:00 ID:SOURCE02")
        val ipSource = post(2, "102", "IP本文").copy(timestamp = "26/08/12(水)12:02:00 IP:192.0.2.10")
        val reply = post(
            3,
            "103",
            ">>No.100\n>ID:SOURCE02\n>IP:192.0.2.10\n>fu100.png"
        )
        val posts = listOf(source, idSource, ipSource, reply)

        assertEquals("no:100", classicQuoteQueryForLine(">>No.100"))
        assertEquals("id:SOURCE02", classicQuoteQueryForLine(">ID:SOURCE02"))
        assertEquals("ip:192.0.2.10", classicQuoteQueryForLine(">IP:192.0.2.10"))
        assertEquals("file:fu100.png", classicQuoteQueryForLine(">fu100.png"))
        assertEquals("file:1786103362453.jpg", classicQuoteQueryForLine(">1786103362453.jpg"))
        assertEquals("file:1457582498.webm", classicQuoteQueryForLine(">1457582498.webm"))
        assertEquals("no:1786103362453", classicQuoteQueryForLine(">1786103362453"))
        assertEquals(listOf("100"), resolveCompatQuotePosts(posts, 3, "no:100").map { it.postNo })
        assertEquals(listOf("101"), resolveCompatQuotePosts(posts, 3, "id:SOURCE02").map { it.postNo })
        assertEquals(listOf("102"), resolveCompatQuotePosts(posts, 3, "ip:192.0.2.10").map { it.postNo })
        assertEquals(listOf("100"), resolveCompatQuotePosts(posts, 3, "file:fu100.png").map { it.postNo })
    }

    @Test
    fun postActionCandidates_includeTimestampIdentityAndEveryVisibleFileName() {
        val post = post(
            1,
            "101",
            "本文 fu101.png と fu101.webm<br>本文2",
            imageUrl = "https://dec.2chan.net/up2/src/fu101.png"
        ).copy(
            timestamp = "26/08/12(水)12:00:00 ID:abc12345 IP:192.0.2.11",
            thumbnailUrl = "https://dec.2chan.net/up2/thumb/fu101s.jpg",
            mail = "sage"
        )

        val candidates = classicPostActionCandidates(post)
        assertEquals(listOf("No", "ID", "IP", "file", "file", "mail", "本文", "本文"), candidates.map { it.label })
        assertEquals(listOf("fu101.png", "fu101.webm"), candidates.filter { it.label == "file" }.map { it.value })
        // Existing thumbnail-name quotations must still open their source post.
        assertEquals(listOf(post), resolveCompatQuotePosts(listOf(post), 2, "file:fu101s.jpg"))
        val fileIndices = candidates.indices.filter { candidates[it].label == "file" }.toSet()
        assertEquals(">fu101.png\n>fu101.webm\n", classicQuoteSelection(candidates, fileIndices))
    }

    @Test
    fun posterReplyCounts_includeIdsAndIps_fromRawSnapshot() {
        val posts = listOf(
            post(0, "1", "one").copy(posterId = "ID:abc"),
            post(1, "2", "two").copy(posterId = "ID:abc"),
            post(2, "3", "three").copy(timestamp = "26/08/09 IP:192.0.2.1"),
            post(3, "4", "four").copy(timestamp = "26/08/09 IP:192.0.2.1"),
            post(4, "5", "five").copy(posterId = "ID:other")
        )
        val counts = classicPosterReplyCounts(posts)
        assertEquals(2, classicPosterReplyCount(posts[0], counts))
        assertEquals(2, classicPosterReplyCount(posts[2], counts))
        assertNull(classicPosterReplyCount(posts[4], counts))
    }

    @Test
    fun posterIdentityProgress_matchesSampleCurrentOverTotalAndKeepsIp() {
        val posts = listOf(
            post(0, "1", "one").copy(posterId = "ID:abc", timestamp = "26/08/11 ID:abc"),
            post(1, "2", "two").copy(posterId = "ID:other", timestamp = "26/08/11 ID:other"),
            post(2, "3", "three").copy(posterId = "ID:abc", timestamp = "26/08/11 ID:abc"),
            post(3, "4", "four").copy(timestamp = "26/08/11 IP:192.0.2.1"),
            post(4, "5", "five").copy(timestamp = "26/08/11 IP:192.0.2.1")
        )

        val idProgress = classicPosterIdentityProgress(posts[2], posts)
            .single { it.identity == ClassicPosterIdentity(ClassicHeaderExtractionKind.ID, "abc") }
        assertEquals("2/2", idProgress.label)
        assertEquals(
            "1/2",
            classicPosterIdentityProgress(posts[0], posts)
                .single { it.identity == ClassicPosterIdentity(ClassicHeaderExtractionKind.ID, "abc") }
                .label
        )

        val ipProgress = classicPosterIdentityProgress(posts[4], posts)
            .single { it.identity == ClassicPosterIdentity(ClassicHeaderExtractionKind.IP, "192.0.2.1") }
        assertEquals("2/2", ipProgress.label)
        assertEquals(listOf("ID:abc"), classicPosterIdentities(posts[0]).map { it.display })

        val indexed = classicPosterIdentityProgressByPost(posts)
        assertEquals(
            "2/2",
            indexed.getValue("3")
                .single { it.identity == ClassicPosterIdentity(ClassicHeaderExtractionKind.ID, "abc") }
                .label
        )
        assertEquals(
            "1/2",
            indexed.getValue("1")
                .single { it.identity == ClassicPosterIdentity(ClassicHeaderExtractionKind.ID, "abc") }
                .label
        )
        assertEquals(
            "2/2",
            indexed.getValue("5")
                .single { it.identity == ClassicPosterIdentity(ClassicHeaderExtractionKind.IP, "192.0.2.1") }
                .label
        )
    }

    @Test
    fun legacyKeywordBackup_decodesBase64_andPreservesBoardScopes() {
        val json = """
            {"strFileType":"keyword",
             "arrCatalogExtractList":[["https%3A%2F%2Fmay.2chan.net%2Fb%2F","watch%20word"]],
             "arrCatalogIgnoreList":[["allboard","bad%20word"]],
             "arrThreadRefuseList":["header%20word"],
             "arrThreadRefuseOnlyList":[["board%20header","https%3A%2F%2Fmay.2chan.net%2Fb%2F"]],
             "arrThreadIgnoreList":["body%20word"],
             "arrThreadIgnoreOnlyList":[]}
        """.trimIndent()
        @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
        val encoded = kotlin.io.encoding.Base64.encode(json.encodeToByteArray())
        val result = decodeCompatLegacyBackup(encoded)

        assertEquals("keyword", result.fileType)
        assertEquals(ClassicLegacyBoardScope.Board("https://may.2chan.net/b/"), result.catalogWatchWords.single().scope)
        assertEquals("watch word", result.catalogWatchWords.single().word)
        assertEquals(ClassicLegacyBoardScope.AllBoards, result.catalogNgWords.single().scope)
        assertEquals(setOf("header word", "body word", "board header"),
            (result.threadNgHeaders + result.threadNgWords).map { it.word }.toSet())

        val board = ClassicBoard(
            key = compatBoardKey("https://may.2chan.net/b/"),
            name = "may/b",
            canonicalUrl = "https://may.2chan.net/b/",
            originalUrl = "https://may.2chan.net/b/",
            sortOrder = 0
        )
        val extractRules = buildCompatLegacyCatalogExtractRules(listOf(result), listOf(board), 10L)
        assertEquals(listOf(board.key), extractRules.map(ClassicNgRule::scopeKey))
        assertEquals("watch word", extractRules.single().normalizedValue)
        assertFalse(extractRules.any { it.scopeKey == "*" })
    }

    @Test
    fun legacySettingBackup_readsTheReferencesVolumeKeyAndLongTapValues() {
        // toshiaki 18-25 gap D-NEW04: the values the reference's setting.cfg holds (its arrays.xml).
        @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
        fun restored(json: String) =
            decodeCompatLegacyBackup(kotlin.io.encoding.Base64.encode(json.encodeToByteArray())).preferences
        fun shown(prefs: Map<String, String>, path: String, key: String) =
            com.valoser.futacha.shared.ui.toshiaki.toshiakiPreferenceDisplayValue(key, prefs.getValue("compat.$path.$key"))

        val reference = restored(
            """{"strFileType":"setting","controlCatalogVolumeKey":"screen","controlThreadVolumeKey":"response","controlCatalogLongTap":"add"}"""
        )
        assertEquals("1画面分スクロール", shown(reference, "control", "controlCatalogVolumeKey"))
        assertEquals("1レス分スクロール", shown(reference, "control", "controlThreadVolumeKey"))
        assertEquals("タブに追加する", shown(reference, "control", "controlCatalogLongTap"))
        val screen = restored("""{"strFileType":"setting","controlThreadVolumeKey":"screen"}""")
        assertEquals("1画面分スクロール", shown(screen, "control", "controlThreadVolumeKey"))
        val none = restored("""{"strFileType":"setting","controlCatalogVolumeKey":"none","controlCatalogLongTap":"menu"}""")
        assertEquals("何もしない", shown(none, "control", "controlCatalogVolumeKey"))
        assertEquals("選択メニュー", shown(none, "control", "controlCatalogLongTap"))
        // The earlier names still read as before.
        val earlier = restored(
            """{"strFileType":"setting","controlCatalogVolumeKey":"scroll","controlThreadVolumeKey":"reply","controlCatalogLongTap":"tab"}"""
        )
        assertEquals("1画面分スクロール", shown(earlier, "control", "controlCatalogVolumeKey"))
        assertEquals("1レス分スクロール", shown(earlier, "control", "controlThreadVolumeKey"))
        assertEquals("タブに追加する", shown(earlier, "control", "controlCatalogLongTap"))
    }

    @Test
    fun legacySettingBackup_mapsSafeSettingsToCompatStorageKeys() {
        val json = """
            {"strFileType":"setting","designTheme":"black","designTabSelectorLocation":"above","designTabSelectorOpened":false,
             "arrBoardList":[["may%2Fb","http%3A%2F%2Fmay.2chan.net%2Fb%2F","999999","1","201"]],
             "catalogFastScroll":true,
             "threadFontSize":"18","commonPrivacy":true,"commonPrivacyAlpha":"40","commonPostDeleteKey":"1234",
             "controlTouchScroll":true,"controlThreadCloseBack":true,
             "threadHideDefaultNameAndSubject":true,"threadHeaderQuoteSimple":true,
             "viewerPreloadMode":"wifi","imageNgPhashThreshold":"11",
             "backgroundThreadExistCheck":"usually","backgroundThreadUpdateCheck":"always",
             "threadHeaderSoudaneDisplay":"simple|right","threadUpsThumbMethod":"preload",
             "catalogGridViewTitleLength":"6","catalogGridViewTitleFontSize":"13",
             "catalogListViewTitleLength":"8","catalogListViewTitleFontSize":"12",
             "galleryGridViewPortraitClmNum":"4","galleryGridViewLandscapeClmNum":"6",
             "networkImageParallel":"8","catalogAppendDropped":true,"catalogReloadScrollTop":true,"catalogViewMode":1,"catalogSort":3,
             "imageSearchTargets":["google.url","iqdb.file","bing.url"],
             "arrCatalogToolbarList":[["reload","1","2"],["post","0","0"],["unknown","1","1"]],
             "arrViewerToolbarList":[["previous","1","1"],["next","0","0"]],
             "networkCacheServerBypass":true,
             "networkCacheServerCheckDate":"2026/08/11",
             "networkCacheServerMessage":"使用可能"}
        """.trimIndent()
        @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
        val encoded = kotlin.io.encoding.Base64.encode(json.encodeToByteArray())
        val result = decodeCompatLegacyBackup(encoded)

        assertEquals("black", result.preferences["compat.design.designTheme"])
        assertEquals("may/b", result.boards.single().name)
        assertEquals("https://may.2chan.net/b/", result.boards.single().canonicalUrl)
        assertEquals(0, result.boards.single().sortOrder)
        assertEquals("above", result.preferences["compat.design.designTabSelectorLocation"])
        assertEquals("OFF", result.preferences["compat.design.designTabSelectorOpened"])
        assertEquals("ON", result.preferences["compat.catalog.catalogFastScroll"])
        assertEquals("18", result.preferences["compat.thread.threadFontSize"])
        assertEquals("40%", result.preferences["compat.common.commonPrivacyAlpha"])
        assertEquals("ON", result.preferences["compat.common.commonPrivacy"])
        assertEquals("1", result.preferences["compat.catalog.catalogViewMode"])
        assertEquals(ClassicCatalogSort.MANY, result.catalogSort)
        assertEquals("1234", result.preferences["compat.common.commonPostDeleteKey"])
        assertEquals("ON", result.preferences["compat.control.controlTouchScroll"])
        assertEquals("ON", result.preferences["compat.control.controlThreadCloseBack"])
        assertEquals("ON", result.preferences["compat.thread.threadHideDefaultNameAndSubject"])
        assertEquals("ON", result.preferences["compat.thread.threadHeaderQuoteSimple"])
        assertEquals("wifi", result.preferences["compat.viewer.viewerPreloadMode"])
        assertEquals("usually", result.preferences["compat.background.backgroundThreadExistCheck"])
        assertEquals("usually", result.preferences["compat.background.backgroundThreadUpdateCheck"])
        assertEquals("シンプル(右寄せ)", result.preferences["compat.thread.threadHeaderSoudaneDisplay"])
        assertEquals("表示する(先読み)", result.preferences["compat.thread.threadUpsThumbMethod"])
        assertEquals("11", result.preferences["compat.thread.threadImageNgPhashThreshold"])
        assertEquals("6文字", result.preferences["compat.catalog.catalogGridViewTitleLength"])
        assertEquals("13", result.preferences["compat.catalog.catalogGridViewTitleFontSize"])
        assertEquals("8文字", result.preferences["compat.catalog.catalogListViewTitleLength"])
        assertEquals("12", result.preferences["compat.catalog.catalogListViewTitleFontSize"])
        assertEquals("4", result.preferences["compat.viewer.galleryGridViewPortraitClmNum"])
        assertEquals("6", result.preferences["compat.viewer.galleryGridViewLandscapeClmNum"])
        assertEquals("8", result.preferences["compat.network.networkImageParallel"])
        assertEquals("ON", result.preferences["compat.catalog.catalogAppendDropped"])
        assertEquals("ON", result.preferences["compat.catalog.catalogReloadScrollTop"])
        assertEquals(
            "google.url|iqdb.file|bing.url",
            result.preferences["compat.image_search.engines"]
        )
        val catalogToolbar = result.toolbars.getValue(ClassicToolbarSurface.CATALOG)
        assertEquals(false, catalogToolbar.first { it.key == "post" }.active)
        assertEquals(true, catalogToolbar.first { it.key == "reload" }.active)
        assertFalse(catalogToolbar.any { it.key == "unknown" })
        val viewerToolbar = result.toolbars.getValue(ClassicToolbarSurface.VIEWER)
        assertEquals(true, viewerToolbar.first { it.key == "left" }.active)
        assertEquals(false, viewerToolbar.first { it.key == "right" }.active)
        assertEquals("ON", result.preferences["compat.network.cache.enabled"])
        assertEquals(
            "2026/08/11 - 使用可能",
            result.preferences["compat.network.cache.status"]
        )

        val savedPreferences = mutableMapOf<String, String>()
        val savedCatalogPreferences = mutableMapOf<String, ClassicCatalogPreference>()
        val savedToolbars = mutableMapOf<ClassicToolbarSurface, List<ClassicToolbarItem>>()
        val restoredBoard = ClassicBoard(
            key = compatBoardKey(result.boards.single().canonicalUrl),
            name = result.boards.single().name,
            canonicalUrl = result.boards.single().canonicalUrl,
            originalUrl = result.boards.single().originalUrl,
            sortOrder = result.boards.single().sortOrder
        )
        runBlocking {
            applyCompatLegacyPortableSettings(
                backups = listOf(result),
                availableBoards = listOf(restoredBoard),
                savePreference = { key, value -> savedPreferences[key] = value },
                loadCatalogPreference = { key -> ClassicCatalogPreference(key) },
                saveCatalogPreference = { preference ->
                    savedCatalogPreferences[preference.boardKey] = preference
                },
                saveToolbar = { surface, items -> savedToolbars[surface] = items }
            )
        }
        assertEquals("ON", savedPreferences["compat.common.commonPrivacy"])
        assertEquals("1", savedPreferences["compat.catalog.catalogViewMode"])
        assertEquals(ClassicCatalogSort.MANY, savedCatalogPreferences.getValue(restoredBoard.key).sort)
        assertEquals(false, savedToolbars.getValue(ClassicToolbarSurface.CATALOG).first { it.key == "post" }.active)
        assertEquals(true, savedToolbars.getValue(ClassicToolbarSurface.VIEWER).first { it.key == "left" }.active)

        val overlayJson = """{"strFileType":"setting","designTabSelectorLocation":"over","threadHeaderSoudaneDisplay":"show|right","threadUpsThumbMethod":"wifi"}"""
        @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
        val overlay = decodeCompatLegacyBackup(
            kotlin.io.encoding.Base64.encode(overlayJson.encodeToByteArray())
        )
        assertEquals("over", overlay.preferences["compat.design.designTabSelectorLocation"])
        assertEquals("通常(右寄せ)", overlay.preferences["compat.thread.threadHeaderSoudaneDisplay"])
        assertEquals("Wi-Fi回線のみ先読み", overlay.preferences["compat.thread.threadUpsThumbMethod"])

        val legacySearchJson = """{"strFileType":"setting","commonAscii2dSearch":true,"customSearchUriMulti":["TinEye Search","SauceNAO Search"]}"""
        @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
        val legacySearch = decodeCompatLegacyBackup(
            kotlin.io.encoding.Base64.encode(legacySearchJson.encodeToByteArray())
        )
        assertEquals(
            "lens.file|ascii2d.url|tineye.url|saucenao.url",
            legacySearch.preferences["compat.image_search.engines"]
        )

        val emptySearchJson = """{"strFileType":"setting","imageSearchTargets":[]}"""
        @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
        val emptySearch = decodeCompatLegacyBackup(
            kotlin.io.encoding.Base64.encode(emptySearchJson.encodeToByteArray())
        )
        assertEquals("", emptySearch.preferences["compat.image_search.engines"])
    }

    @Test
    fun canonicalThreadUrl_normalizesSchemeHostQueryAndSlash() {
        val result = canonicalizeThreadUrl("HTTP://MAY.2CHAN.NET//B/res/12345.htm?foo=1#x")
        assertEquals("https://may.2chan.net/B/res/12345.htm", result?.canonicalUrl)
        assertEquals("https://may.2chan.net/B/", result?.canonicalBoardUrl)
        assertEquals("12345", result?.threadNo)
    }

    @Test
    fun externalArchiveLinks_matchReferenceRoutes() {
        val mayThread = "https://may.2chan.net/b/res/12345.htm"
        assertEquals(
            "https://futabaforest.net/b/res/12345.htm",
            buildCompatForestUrl(mayThread)
        )
        assertEquals(
            "https://kako.futakuro.com/futa/may_b/12345/",
            buildCompatFutapoUrl(mayThread)
        )
        assertTrue(buildCompatFtbucketUrl(mayThread).contains("rooturl=https%3A%2F%2Fmay.2chan.net%2Fb%2Fres%2F12345.htm"))
        assertEquals(null, buildCompatForestUrl("https://img.2chan.net/b/res/12345.htm"))
    }

    @Test
    fun canonicalUrls_rejectNonFutabaAndBoardThreadMixup() {
        assertNull(canonicalizeThreadUrl("https://example.com/b/res/1.htm"))
        assertNull(canonicalizeBoardUrl("https://may.2chan.net/b/res/1.htm"))
        assertEquals("https://may.2chan.net/b/", canonicalizeBoardUrl("http://MAY.2CHAN.NET/b?mode=cat"))
    }

    @Test
    fun canonicalBoardUrl_stripsLegacyBoardEntryPoint() {
        assertEquals(
            "https://may.2chan.net/b/",
            canonicalizeBoardUrl("https://may.2chan.net/b/futaba.php")
        )
        assertEquals(
            "https://may.2chan.net/b/",
            canonicalizeBoardUrl("https://may.2chan.net//b/futaba.htm/?mode=cat")
        )
        assertEquals(
            canonicalizeThreadUrl("https://may.2chan.net/b/res/123.htm")?.canonicalBoardUrl,
            canonicalizeBoardUrl("https://may.2chan.net/b/futaba.php")
        )
    }

    @Test
    fun closingNonCurrentTab_keepsSelectedTabKeyAndUndoRestoresOrder() {
        val tabs = listOf(tab("a", 3), tab("b", 2), tab("c", 1))
        val initial = ClassicWorkspaceState(activeTabKey = "b", tabs = tabs)
        val closed = reduceCompatibilityWorkspace(initial, ClassicEvent.CloseTab("a", 100L))
        assertEquals("b", closed.state.activeTabKey)
        assertEquals(listOf("b", "c"), closed.state.tabs.map { it.key })
        val restored = reduceCompatibilityWorkspace(closed.state, ClassicEvent.UndoClose)
        assertEquals(listOf("a", "b", "c"), restored.state.tabs.map { it.key })
        assertEquals("b", restored.state.activeTabKey)
        assertNull(restored.state.pendingClose)
    }

    @Test
    fun closingEarlierNonCurrentTab_doesNotShiftSelectedTabByNumericIndex() {
        val tabs = listOf(tab("a", 4), tab("b", 3), tab("c", 2), tab("d", 1))
        val initial = ClassicWorkspaceState(activeTabKey = "c", tabs = tabs)
        val closed = reduceCompatibilityWorkspace(initial, ClassicEvent.CloseTab("a", 100L))

        // The reference app's position-based selection shifts to d here. Compat mode
        // deliberately keeps the selected tab by stable key instead.
        assertEquals(listOf("b", "c", "d"), closed.state.tabs.map { it.key })
        assertEquals("c", closed.state.activeTabKey)
    }

    @Test
    fun sameTabSelection_scrollsBottom_butOtherTabCollapsesSearch() {
        val state = ClassicWorkspaceState(
            activeTabKey = "a",
            tabs = listOf(tab("a", 2), tab("b", 1)),
            search = ClassicSearchState(query = "ID", focused = true)
        )
        val same = reduceCompatibilityWorkspace(state, ClassicEvent.SelectTab("a"))
        assertIs<ClassicEffect.ScrollTabToBottom>(same.effects.single())
        val other = reduceCompatibilityWorkspace(state, ClassicEvent.SelectTab("b"))
        assertEquals("b", other.state.activeTabKey)
        assertNull(other.state.search)
    }

    @Test
    fun closingMultipleTabs_usesCallerSelection_andUndoRestoresExactOrder() {
        val tabs = listOf(tab("a", 4), tab("b", 3), tab("c", 2), tab("d", 1))
        val initial = ClassicWorkspaceState(activeTabKey = "c", tabs = tabs)
        val closed = reduceCompatibilityWorkspace(
            initial,
            ClassicEvent.CloseTabs(setOf("a", "c"), nowEpochMillis = 100L)
        )
        assertEquals(listOf("b", "d"), closed.state.tabs.map { it.key })
        assertEquals("d", closed.state.activeTabKey)
        val effect = assertIs<ClassicEffect.PersistClosedTabs>(closed.effects.first())
        assertEquals(setOf("a", "c"), effect.tabKeys)
        assertEquals(
            mapOf("a" to tabs[0].scrollAnchor, "c" to tabs[2].scrollAnchor),
            effect.finalScrollAnchors
        )

        val restored = reduceCompatibilityWorkspace(closed.state, ClassicEvent.UndoClose)
        assertEquals(listOf("a", "b", "c", "d"), restored.state.tabs.map { it.key })
        assertEquals("c", restored.state.activeTabKey)
    }

    @Test
    fun backConsumesDrawerThenOverSelectorBeforeSearchAndHost() {
        var state = ClassicWorkspaceState(
            host = ClassicHost.ThreadWorkspace(ClassicThreadOrigin.CATALOG),
            selectorOpen = true,
            selectorPresentation = SelectorPresentation.OVER,
            search = ClassicSearchState(query = "x", imeVisible = true, focused = true),
            drawerPage = ClassicDrawerPage.TABS
        )
        state = reduceCompatibilityWorkspace(state, ClassicEvent.Back).state
        assertNull(state.drawerPage)
        assertTrue(state.selectorOpen)
        assertTrue(state.search!!.imeVisible)
        state = reduceCompatibilityWorkspace(state, ClassicEvent.Back).state
        assertFalse(state.selectorOpen)
        assertTrue(state.search!!.imeVisible)
        state = reduceCompatibilityWorkspace(state, ClassicEvent.Back).state
        assertFalse(state.search!!.imeVisible)
        assertTrue(state.search!!.focused)
        state = reduceCompatibilityWorkspace(state, ClassicEvent.Back).state
        assertFalse(state.search!!.focused)
        state = reduceCompatibilityWorkspace(state, ClassicEvent.Back).state
        assertNull(state.search)
        state = reduceCompatibilityWorkspace(state, ClassicEvent.Back).state
        assertIs<ClassicHost.Main>(state.host)
    }

    @Test
    fun aboveSelectorDoesNotConsumeHostBack() {
        val state = ClassicWorkspaceState(
            host = ClassicHost.Catalog("board"),
            selectorOpen = true,
            selectorPresentation = SelectorPresentation.ABOVE
        )
        val result = reduceCompatibilityWorkspace(state, ClassicEvent.Back)
        assertIs<ClassicHost.Main>(result.state.host)
        assertTrue(result.state.selectorOpen)
    }

    // Reported: "1レス" is shown but tapping it lists nothing, and the quote does not show its source either.
    @Test
    fun replyCountIsReachableBothWays_forNumberLedAndExtendedTextQuotes() {
        val posts = listOf(
            post(0, "1000100", "1000なら懐かしのキャラ祭り<br>スレ画は最新じゃない"),
            post(1, "1000101", ">>1000なら懐かしのキャラ祭り<br>よし"),
            post(2, "1000102", "10月いっぱい持てばいいほうじゃない？"),
            post(3, "1000103", ">10月いっぱい持てばいいほうじゃない？<br>誤爆？"),
            post(4, "1000104", "新モデル早く出してね"),
            post(5, "1000105", ">いつもどうりエロい事出来る新モデル早く出してね")
        )
        fun replies(sourceIndex: Int) = extractCompatHeaderPosts(posts, posts[sourceIndex], ClassicHeaderExtractionKind.QUOTE).map { it.postNo }
        fun shown(replyIndex: Int): List<String> = posts[replyIndex].messageHtml.toCompatPlainText().lines()
            .mapNotNull(::classicQuoteQueryForLine)
            .flatMap { resolveCompatQuotePosts(posts, posts[replyIndex].position, it) }.map { it.postNo }
        assertEquals(listOf("1000101"), replies(0))
        assertEquals(listOf("1000100"), shown(1))
        assertEquals(listOf("1000103"), replies(2))
        assertEquals(listOf("1000102"), shown(3))
        assertEquals(listOf("1000105"), replies(4))
        assertEquals(listOf("1000104"), shown(5))
        assertTrue(classicHeaderExtractionKinds(posts[4], posts).contains(ClassicHeaderExtractionKind.QUOTE))
        // The index used by the tree and related-post views must agree with the tap resolver.
        val index = ClassicQuoteIndex(posts)
        for (reply in listOf(1, 3, 5)) {
            for (query in posts[reply].messageHtml.toCompatPlainText().lines().mapNotNull(::classicQuoteQueryForLine)) {
                assertEquals(
                    resolveCompatQuotePosts(posts, posts[reply].position, query).map { it.postNo },
                    index.resolve(posts[reply].position, query).map { it.postNo }
                )
            }
        }
    }

    @Test
    fun spacedNumberAfterDoubleMarkerStaysAPlainReference() {
        assertEquals("no:100", classicQuoteQueryForLine(">>100 です"))
        assertEquals("no:1000\ntext:1000なら祭り", classicQuoteQueryForLine(">>1000なら祭り"))
    }

    @Test
    fun idEndingInPeriodIsFoundByItsQuote() {
        val posts = listOf(
            post(0, "2000100", "本文").copy(posterId = "ID:TrUQupJ."),
            post(1, "2000101", ">ID:TrUQupJ.<br>どうも")
        )
        assertEquals("id:TrUQupJ", classicQuoteQueryForLine(">ID:TrUQupJ."))
        assertEquals(listOf("2000100"), resolveCompatQuotePosts(posts, 1, "id:TrUQupJ").map { it.postNo })
        assertEquals(listOf("2000100"), ClassicQuoteIndex(posts).resolve(1, "id:TrUQupJ").map { it.postNo })
        assertEquals(listOf("2000101"), extractCompatHeaderPosts(posts, posts[0], ClassicHeaderExtractionKind.QUOTE).map { it.postNo })
    }

    @Test
    fun quoteResolver_supportsNumberAndNoPrefix_withoutResolvingFuturePosts() {
        val posts = listOf(
            post(0, "100", "最初"),
            post(1, "101", ">>100<br>返信"),
            post(2, "102", ">>No. 101<br>次の返信")
        )
        assertEquals("no:100", classicQuoteQueryForLine(">>100 です"))
        assertEquals("no:101", classicQuoteQueryForLine(">>No. 101"))
        assertEquals("no:101", classicQuoteQueryForLine(">No.101"))
        assertEquals(listOf("100"), resolveCompatQuotePosts(posts, 1, "no:100").map { it.postNo })
        assertTrue(resolveCompatQuotePosts(posts, 1, "no:102").isEmpty())
        assertNull(classicMissingQuoteNotice())
    }

    @Test
    fun quoteResolver_textSearchesPreviousPostsNewestFirst_andCanMatchHeader() {
        val posts = listOf(
            post(0, "100", "同じ文章", author = "古い人"),
            post(1, "101", "同じ文章です", author = "新しい人"),
            post(2, "102", ">同じ文章")
        )
        assertEquals("text:同じ文章", classicQuoteQueryForLine("  >同じ文章"))
        assertEquals(
            listOf("101", "100"),
            resolveCompatQuotePosts(posts, 2, "text:同じ文章").map { it.postNo }
        )
        assertEquals(listOf("101"), resolveCompatQuotePosts(posts, 2, "text:新しい人").map { it.postNo })
    }

    @Test
    fun quoteResolver_matchesUploadedFileNameLikeReference() {
        val posts = listOf(
            post(
                0,
                "100",
                "画像レス",
                imageUrl = "https://dec.2chan.net/up2/src/fu12345.jpg"
            ),
            post(1, "101", ">fu12345.jpg")
        )

        assertEquals("file:fu12345.jpg", classicQuoteQueryForLine(">fu12345.jpg"))
        assertEquals(
            listOf("100"),
            resolveCompatQuotePosts(posts, 1, "file:fu12345.jpg").map { it.postNo }
        )
    }

    @Test
    fun quoteResolver_doesNotTreatAQuotedReuploadAsTheFileOwner() {
        val original = post(
            0,
            "100",
            "元画像 fu12345.jpg",
            imageUrl = "https://dec.2chan.net/up2/src/fu12345.jpg"
        )
        val reuser = post(1, "101", ">fu12345.jpg")
        val laterReply = post(2, "102", ">fu12345.jpg")

        assertEquals(
            listOf("100"),
            resolveCompatQuotePosts(listOf(original, reuser, laterReply), 2, "file:fu12345.jpg")
                .map { it.postNo }
        )
    }

    @Test
    fun quoteResolver_resolvesNumericFutabaImageAndVideoFileNames() {
        val image = post(
            0,
            "200",
            "画像ファイル名：1786103362453.jpg",
            imageUrl = "https://img.2chan.net/b/src/1786103362453.jpg",
            thumbnailUrl = "https://img.2chan.net/b/thumb/1786103362453s.jpg"
        )
        val video = post(
            1,
            "201",
            "動画ファイル名：1457582498.webm",
            imageUrl = "https://img.2chan.net/b/src/1457582498.webm",
            thumbnailUrl = "https://img.2chan.net/b/thumb/1457582498s.jpg"
        )
        val reply = post(
            2,
            "202",
            ">1786103362453.jpg\n>1457582498.webm"
        )

        assertEquals(
            listOf("200"),
            resolveCompatQuotePosts(listOf(image, video, reply), 2, "file:1786103362453.jpg")
                .map { it.postNo }
        )
        assertEquals(
            listOf("201"),
            resolveCompatQuotePosts(listOf(image, video, reply), 2, "file:1457582498.webm")
                .map { it.postNo }
        )
    }

    @Test
    fun scrollRestore_prefersStablePostNumber_thenClampsFallback() {
        val snapshot = ClassicThreadSnapshot(
            tabKey = "t",
            revision = 2,
            fetchedAtEpochMillis = 2,
            posts = listOf(post(0, "100", "a"), post(1, "101", "b"), post(2, "102", "c"))
        )
        assertEquals(1, resolveCompatScrollIndex(snapshot, ScrollAnchor(postNo = "101", fallbackIndex = 0)))
        assertEquals(2, resolveCompatScrollIndex(snapshot, ScrollAnchor(postNo = "deleted", fallbackIndex = 99)))
    }

    @Test
    fun scrollRestore_preservesPixelOffsetForActiveAndPagerPages() {
        val snapshot = ClassicThreadSnapshot(
            tabKey = "t",
            revision = 2,
            fetchedAtEpochMillis = 2,
            posts = listOf(post(0, "100", "a"), post(1, "101", "b"))
        )
        assertEquals(
            ClassicScrollPosition(index = 1, offsetPx = 37),
            resolveCompatScrollPosition(
                snapshot,
                ScrollAnchor(postNo = "101", offsetPx = 37, fallbackIndex = 0)
            )
        )
        assertEquals(
            ClassicScrollPosition(index = 0, offsetPx = 0),
            resolveCompatScrollPosition(
                snapshot,
                ScrollAnchor(postNo = "missing", offsetPx = -10, fallbackIndex = -1)
            )
        )
    }

    @Test
    fun ownWordsSelectionPicksOnlyThePartnersOwnBodyLines() {
        val post = ClassicPostSnapshot(position = 1, postNo = "101", timestamp = "now",
            messageHtml = "&gt;No.99<br>&gt;長い引用<br>＞全角の引用<br>相手の言葉<br>二行目")
        val candidates = classicPostActionCandidates(post)
        val own = classicOwnWordsSelection(candidates)
        assertEquals(listOf("相手の言葉", "二行目"), own.sorted().map { candidates[it].value })
        assertEquals(">相手の言葉\n>二行目\n", classicQuoteSelection(candidates, own))
    }

    @Test
    fun postActionCandidates_andQuickQuote_keepLegacyFieldOrder() {
        val post = ClassicPostSnapshot(
            position = 1,
            postNo = "101",
            mail = "sage",
            posterId = "AbCd",
            timestamp = "now",
            messageHtml = "一行目<br>二行目",
            imageUrl = "https://may.2chan.net/b/src/test.jpg"
        )
        val candidates = classicPostActionCandidates(post)
        assertEquals(listOf("No", "ID", "file", "mail", "本文", "本文"), candidates.map { it.label })
        assertEquals(">一行目\n>二行目\n", classicQuickQuoteText(post))
        assertEquals(">一行目\n>二行目\n", classicQuoteSelection(candidates, setOf(4, 5)))
        assertEquals("", classicQuoteSelection(candidates, emptySet()))
        assertEquals(">No.${post.postNo}\n", classicQuickQuoteText(post.copy(messageHtml = "")))
        assertEquals(
            listOf(
                listOf("web", "抽出", "NG登録"),
                listOf("del", "削除", "そうだね"),
                listOf("クイック", "返信", "コピー")
            ),
            classicReferencePostContextLabels()
        )
    }

    @Test
    fun extractionKinds_applyThresholdsAndKeepNgPostsAvailableForNgExtraction() {
        val posts = listOf(
            post(0, "100", "https://example.com", author = "a").copy(saidaneLabel = "そうだねx4"),
            post(1, "101", "needle", author = "b").copy(referencedCount = 3, imageUrl = "https://x/image.jpg"),
            post(2, "102", "hidden", author = "c").copy(isDeleted = true)
        )
        val ng = ClassicNgRule("ng", ClassicNgKind.THREAD_POST_NO, "tab", "102", 1)
        assertEquals(listOf("100"), extractCompatPosts(posts, ClassicExtractionKind.MANY_SAIDANE, "tab").map { it.postNo })
        assertEquals(listOf("101"), extractCompatPosts(posts, ClassicExtractionKind.MANY_REPLIES, "tab").map { it.postNo })
        assertEquals(listOf("100"), extractCompatPosts(posts, ClassicExtractionKind.CONTAINS_URL, "tab").map { it.postNo })
        assertEquals(listOf("101"), extractCompatPosts(posts, ClassicExtractionKind.HAS_IMAGE, "tab").map { it.postNo })
        assertEquals(listOf("102"), extractCompatPosts(posts, ClassicExtractionKind.NG, "tab", listOf(ng)).map { it.postNo })
    }

    private fun tab(key: String, order: Long): ClassicTab = ClassicTab(
        key = key,
        canonicalUrl = "https://may.2chan.net/b/res/$order.htm",
        originalUrl = "https://may.2chan.net/b/res/$order.htm",
        boardKey = "board",
        boardName = "二次元裏",
        threadNo = order.toString(),
        title = key,
        insertedAtEpochMillis = order,
        contentUpdatedAtEpochMillis = order
    )

    private fun post(
        position: Int,
        no: String,
        message: String,
        author: String? = null,
        imageUrl: String? = null,
        thumbnailUrl: String? = null
    ) = ClassicPostSnapshot(
        position = position,
        postNo = no,
        author = author,
        timestamp = "2026/08/05",
        messageHtml = message,
        imageUrl = imageUrl,
        thumbnailUrl = thumbnailUrl
    )
}
