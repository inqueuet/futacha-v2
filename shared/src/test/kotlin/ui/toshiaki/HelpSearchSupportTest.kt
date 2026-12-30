package com.valoser.futacha.shared.ui.toshiaki

import kotlin.test.*

class HelpSearchSupportTest {
    @Test fun modeSpecificOperationsAreSearchableInTheirOwnExpandedSections() {
        val html = toshiakiReferenceHelpHtml(toshiakiPaletteFor(null))
        val sections = helpSearchSections(html)
        assertTrue(searchHelp(sections, "ペーストボード").any { "設定のバックアップ・復元には含まれません" in it.body })
        assertTrue(searchHelp(sections, "半角カナ").any { "本文全体" in it.body })
        assertTrue(searchHelp(sections, "カタログの左右スワイプ").any { "最後に見たスレッド" in it.body })
        assertTrue(searchHelp(sections, "画像一覧へ戻る位置").any { "選択保存用の一覧" in it.body })
        assertTrue(searchHelp(sections, "スレッドを先頭から開く").any { "初期状態OFF" in it.body && "タブの切り替え" in it.body })
        assertTrue(searchedHelpHtml(html, "ペーストボード").contains("<input checked type=\"checkbox\" id=\"futaber-help\""))
        assertTrue(searchedHelpHtml(html, "スレッドを先頭から開く").contains("<input checked type=\"checkbox\" id=\"ftutter-opening-help\""))
    }

    @Test fun currentFeaturesAreSearchableWithoutBreakingSectionExtraction() {
        val html = toshiakiReferenceHelpHtml(toshiakiPaletteFor(null))
        val sections = helpSearchSections(html)
        assertTrue(searchHelp(sections, "ふたったー風").any { "初期状態OFF" in it.body })
        assertTrue(searchHelp(sections, "下書き").any { "削除キーを保存しません" in it.body })
        assertTrue(searchHelp(sections, "ずんだもん").any { "Android 10" in it.body && "64bit" in it.body })
        assertTrue(searchHelp(sections, "iOS 16").isEmpty())
        assertTrue(searchHelp(sections, "音声データ").any { "明示操作" in it.body && "83MB" in it.body })
        assertTrue(searchedHelpHtml(html, "ずんだもん").contains("<input checked type=\"checkbox\" id=\"speech-help\""))
    }

    /** What 15.5 adds is found by the words a person looks for, not only told in the change log. */
    @Test fun whatVersion155AddsIsInTheHelp() {
        val sections = helpSearchSections(toshiakiReferenceHelpHtml(toshiakiPaletteFor(null)))
        listOf(
            "ふたボードの板を追加する" to "https://board.futakuro.com/", "板をまとめて見る" to "過去ログ", "支援バナー" to "はじめは無効",
            "隔離されたスレッドを見る" to "ふたばー風", "管理人の書き込み" to "印", "画像の大きさ" to "リストビュー",
            "DEL依頼を送信してNGスレッドに登録" to "隠します", "監視ワードを登録" to "語句", "使っていないNGの知らせ" to "正規表現",
            "ファイル名引用" to "本文", "過去ログのサイトの答えを待たず" to "先に表示", "ドロワーの幅" to "引っ張る",
            "確認して落ちたスレを削除する" to "サイトに確か", "ふたボードのレス検索" to "本文", "クイックの時の書きかけ" to "消して引用だけにする",
            "板をまとめて見る" to "この一覧にも効きます",
        ).forEach { (word, told) -> assertTrue(searchHelp(sections, word).any { told in it.body }, "$word: $told") }
    }

    /** What 15.6 changes is found by the words a person looks for, and the changes are told under its own heading. */
    @Test fun whatVersion156ChangesIsInTheHelpAndTheChangeLog() {
        val sections = helpSearchSections(toshiakiReferenceHelpHtml(toshiakiPaletteFor(null)))
        listOf(
            "ふたボードの画像" to "更新してください", "ふたボードのスレッドが消える日時" to "2028年", "常に元画像を取得" to "あいもげは、この設定でも",
            "4MB" to "あいもげはファイルサイズを知らせない", "そうだね順" to "レス数を表示します", "ぼやけます" to "250px",
        ).forEach { (word, told) -> assertTrue(searchHelp(sections, word).any { told in it.body }, "$word: $told") }
        val told = FUTACHA_CHANGE_LOG_HTML.substringAfter("<h2>15.6</h2>").substringBefore("<h2>15.5</h2>")
        for (word in listOf("ふたボードのカタログ", "引き伸ばされる", "あいもげのスレッドでも", "年から", "まとめカタログ", "長押しで拡大", "ふたばフォレスト")) assertTrue(word in told, word)
    }

    /** What 15.7 changes is found by the words a person looks for, and names the setting as its screen does. */
    @Test fun whatVersion157ChangesIsInTheHelpAndTheChangeLog() {
        val sections = helpSearchSections(toshiakiReferenceHelpHtml(toshiakiPaletteFor(null)))
        listOf(
            "画像を送ると落ちる時" to "「プロンプト・AIラベルを表示」", "履歴が多い時" to "メモリ", "生成情報" to "どのモードでも",
        ).forEach { (word, told) -> assertTrue(searchHelp(sections, word).any { told in it.body }, "$word: $told") }
        val told = FUTACHA_CHANGE_LOG_HTML.substringAfter("<h2>15.7</h2>").substringBefore("<h2>15.6</h2>")
        for (word in listOf("「プロンプト・AIラベルを表示」", "メモリ", "生成情報")) assertTrue(word in told, word)
    }

    @Test fun helpReview20261111CoversAimogeAndTheReviewFixes() {
        val html = toshiakiReferenceHelpHtml(toshiakiPaletteFor(null))
        val sections = helpSearchSections(html)
        assertTrue(searchHelp(sections, "あいもげ").any { "承認" in it.body })
        assertTrue(searchHelp(sections, "あいもげの削除キー").any { "ふたばの削除キーとは別" in it.body })
        assertTrue(searchHelp(sections, "自動で送り直しません").isNotEmpty())
        assertTrue(searchHelp(sections, "あぷ小").any { "3000KB" in it.body && "縮小" in it.body })
        assertTrue(searchHelp(sections, "タブを閉じたら履歴も消す").any { "最初はOFF" in it.body })
        assertTrue(searchHelp(sections, "検索欄の入力を消す").any { "×" in it.body })
        assertTrue(searchedHelpHtml(html, "あいもげの削除キー").contains("<input checked type=\"checkbox\" id=\"aimoge-help\""))
        assertFalse("上部の戻るボタンも使えます" in html)
    }

    @Test fun aiHelpExplainsSharedSettingsProviderPrivacyAndNgRestoration() {
        val html = toshiakiReferenceHelpHtml(toshiakiPaletteFor(null))
        val sections = helpSearchSections(html)
        assertTrue(searchHelp(sections, "初期状態OFF").any { "モード間で共通" in it.body })
        assertTrue(searchHelp(sections, "スレ要約").any { "端末内AIのみ" in it.body })
        assertTrue(searchHelp(sections, "OpenAI").any { "外部サービスへ送信" in it.body })
        assertTrue(searchHelp(sections, "APIキー").any { "登録だけでは判定は始まりません" in it.body })
        assertTrue(searchHelp(sections, "閾値").any { "初期値は70" in it.body && "確率ではありません" in it.body })
        assertTrue(searchHelp(sections, "NG表示切替").any { "手動NGとAI非表示の両方" in it.body })
        assertTrue(searchHelp(sections, "判定候補").any { "手動NGへ登録しない" in it.body })
        assertTrue(searchHelp(sections, "端末内AIの対応状況").any { "荒らし判定に失敗した場合" in it.body })
        assertTrue(searchHelp(sections, "Windows").isEmpty())
        val searched = searchedHelpHtml(html, "OpenAI")
        assertTrue(searched.contains("<input checked type=\"checkbox\" id=\"ai-help\""))
        assertTrue(searched.contains("<mark>OpenAI</mark>"))
    }

    @Test fun thumbnailHelpExplainsSharedSettingDefaultNetworkLimitsAndExclusions() {
        val html = toshiakiReferenceHelpHtml(toshiakiPaletteFor(null))
        val sections = helpSearchSections(html)
        assertTrue(searchHelp(sections, "サムネイルの高画質表示").any { "4モード共通" in it.body })
        assertTrue(searchHelp(sections, "初期設定").any { "「Wi-Fi回線では元画像を取得」です" in it.body })
        assertTrue(searchHelp(sections, "4MB").any { "カタログはファイルサイズが分からない" in it.body })
        assertTrue(searchHelp(sections, "テザリング").any { "対象外" in it.body })
        assertTrue(searchHelp(sections, "WebM").any { "サムネイルのまま" in it.body })
        assertTrue(searchHelp(sections, "250px").any { "引き伸ばされて粗く見えます" in it.body })
        // Placed with the other image/network topics, before the network help.
        assertTrue(html.indexOf("id=\"thumbnail-help\"") in 0 until html.indexOf("id=\"network\""))
        val searched = searchedHelpHtml(html, "高画質表示")
        assertTrue(searched.contains("<input checked type=\"checkbox\" id=\"thumbnail-help\""))
    }

    @Test fun searchesClosedSectionsJapaneseEntitiesAndLiteralWords() {
        val html = """<html><style>invisible-style</style><body><label>巡回</label><input type="checkbox"><div>
            <p class="title">Wi-Fi と通信</p><p>にじろぐは不要です。A&amp;B<br/>[検索]できます<img src="data:image/png;base64,private-image"/></p>
            <p class="title">保存</p><p>保存方法はこちら <a href="https://example.com/?a=1&amp;b=2">詳細</a></p></div></body></html>"""
        val sections = helpSearchSections(html)
        assertEquals(2, sections.size)
        assertEquals(sections.take(1), searchHelp(sections, " にじろぐ "))
        assertEquals(sections.take(1), searchHelp(sections, "wi-fi"))
        assertEquals(sections.take(1), searchHelp(sections, "A&B"))
        assertEquals(sections.take(1), searchHelp(sections, "[検索]"))
        assertEquals(sections, searchHelp(sections, " "))
        assertTrue(searchHelp(sections, "存在しない語").isEmpty())
        assertTrue(searchHelp(sections, "private-image").isEmpty())
        assertTrue(searchHelp(sections, "invisible-style").isEmpty())
        assertEquals(listOf("詳細" to "https://example.com/?a=1&b=2"), sections.last().links)
    }

    @Test fun currentHelpExplainsInternalExternalAndOsExecutionAndIndexesMedia() {
        val html = toshiakiReferenceHelpHtml(toshiakiPaletteFor(null))
        val sections = helpSearchSections(html)
        assertTrue(sections.size > 100)
        assertTrue(searchHelp(sections, "にじろぐ").any { "不要" in it.body })
        assertTrue(searchHelp(sections, "強制停止").any { "OS" in it.body })
        assertTrue(searchHelp(sections, "閲覧順").any { "通信" in it.body })
        assertTrue(searchHelp(sections, "ONNX").isNotEmpty())
        assertFalse(html.contains("にじろぐ(仮) バージョン1.0.5以上が必要です"))
        assertFalse(html.contains("別アプリ にじろぐ(仮)が行います"))
    }

    @Test fun helpStartsWithBasicOperationsAndAllSectionsCanCollapse() {
        val html = toshiakiReferenceHelpHtml(toshiakiPaletteFor(null))
        val headings = Regex("<label for=\"([^\"]+)\"").findAll(html).map { it.groupValues[1] }.toList()
        assertEquals("board", headings.first())
        assertEquals(headings.indexOf("drawer") + 1, headings.indexOf("watcher-help"))
        assertEquals(headings.indexOf("viewer") + 1, headings.indexOf("media-help"))
        for (id in headings) {
            assertTrue(html.contains("<input type=\"checkbox\" id=\"$id\" class=\"on-off\" />"), id)
        }
        assertFalse(html.contains(" checked"))
    }

    @Test fun searchOpensClosedMatchesHighlightsWordsAndResetsOnClear() {
        val html = toshiakiReferenceHelpHtml(toshiakiPaletteFor(null))
        val result = searchedHelpHtml(html, " 強制停止 ")
        assertTrue(result.contains("<input checked type=\"checkbox\" id=\"watcher-help\""))
        assertTrue(result.contains("<mark>強制停止</mark>"))
        assertFalse(result.contains("<label for=\"board\""))
        val changed = searchedHelpHtml(html, "onnx")
        assertTrue(changed.contains("<input checked type=\"checkbox\" id=\"media-help\""))
        assertTrue(changed.contains("<mark>ONNX</mark>"))
        assertFalse(changed.contains("id=\"watcher-help\""))
        assertEquals(html, searchedHelpHtml(html, " "))
        assertFalse(searchedHelpHtml(html, "no-such-help-word").contains("<label"))
    }

    /** L70: the drawing screens of ふたちゃ, ふたばー風 and ふたったー風 show the reference help's 手書き section alone, opened. */
    @Test fun drawingHelpIsOnlyTheReferenceHandwritingSectionOpened() {
        val palette = toshiakiPaletteFor("pink")
        val html = toshiakiReferenceHelpSectionHtml(palette, TOSHIAKI_DRAWING_HELP_SECTION)
        assertTrue(html.contains("<input checked type=\"checkbox\" id=\"drawing\" class=\"on-off\" />"))
        assertTrue(html.contains("<label for=\"drawing\" class=\"index\">手書き</label>"))
        assertTrue(html.contains("キャンバスを最初の状態に戻します"))
        assertTrue(html.contains("二種類のブラシを切り替えて使えます"))
        // The document's styles (in the mode's accent) and its images stay, inside the same body / menu container.
        assertTrue(html.contains("<style"))
        assertTrue(html.contains("#ad1457"))
        assertTrue(html.contains("<div class=\"menu\">"))
        assertTrue(html.contains("data:image/png;base64,"))
        assertTrue(html.trimEnd().endsWith("</html>"))
        assertEquals(1, Regex("<label\\b").findAll(html).count())
        for (other in listOf("board", "post", "ai-help", "gallery", "question")) {
            assertFalse(html.contains("id=\"$other\""), other)
        }
        assertTrue(helpSearchSections(html).isNotEmpty())
        assertTrue(helpSearchSections(html).all { it.title.startsWith("手書き") })
        // A section that is not there gives the whole help rather than an empty page.
        assertEquals(toshiakiReferenceHelpHtml(palette), toshiakiReferenceHelpSectionHtml(palette, "no-such-section"))
    }

    @Test fun highlightPreservesImagesLinksAndEscapesLiteralSearchText() {
        val html = """<label for="test">A&amp;B</label><input type="checkbox" id="test" class="on-off" />
            <div><p><a href="https://example.com/?a=1&amp;b=2">A&amp;B</a> a&amp;b &lt;tag&gt; [検索]
            <img src="data:image/png;base64,A&amp;B" /></p></div>"""
        val result = searchedHelpHtml(html, "a&b")
        assertEquals(3, Regex("<mark>").findAll(result).count())
        assertTrue(result.contains("href=\"https://example.com/?a=1&amp;b=2\""))
        assertTrue(result.contains("src=\"data:image/png;base64,A&amp;B\""))
        assertTrue(searchedHelpHtml(html, "<tag>").contains("<mark>&lt;tag&gt;</mark>"))
        assertTrue(searchedHelpHtml(html, "[検索]").contains("<mark>[検索]</mark>"))
    }
}
