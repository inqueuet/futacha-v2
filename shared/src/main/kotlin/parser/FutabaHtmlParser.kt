package com.valoser.futacha.shared.parser

import com.valoser.futacha.shared.model.CatalogItem
import com.valoser.futacha.shared.model.CatalogPageContent
import com.valoser.futacha.shared.model.EmbeddedHtmlContent
import com.valoser.futacha.shared.model.ThreadPage
import com.valoser.futacha.shared.parser.CatalogHtmlParserCore
import com.valoser.futacha.shared.parser.ThreadHtmlParserCore

/**
 * The app's [HtmlParser]: Futaba's catalog and thread pages, read by the hand-written parsers
 * [CatalogHtmlParserCore] and [ThreadHtmlParserCore] (indexOf and regular expressions; no HTML library).
 * Phase 14 tried jsoup for the catalog and kept these (docs/v2-phase14-result.md, stage 8, the jsoup trial).
 * This class was called JsoupHtmlParser until 2026-12-12.
 */
class FutabaHtmlParser : HtmlParser {
    override suspend fun parseCatalog(html: String, baseUrl: String?): List<CatalogItem> =
        CatalogHtmlParserCore.parseCatalog(html, baseUrl)

    override suspend fun parseCatalogPage(html: String, baseUrl: String?): CatalogPageContent =
        CatalogHtmlParserCore.parseCatalogPage(html, baseUrl)

    override suspend fun parseThread(html: String, baseUrl: String?): ThreadPage =
        ThreadHtmlParserCore.parseThread(html, baseUrl)

    override fun extractOpImageUrl(html: String, baseUrl: String?): String? =
        ThreadHtmlParserCore.extractOpImageUrl(html, baseUrl)

    override fun extractCatalogEmbeddedHtml(html: String, baseUrl: String?): List<EmbeddedHtmlContent> =
        emptyList()

    override fun extractThreadEmbeddedHtml(html: String, baseUrl: String?): List<EmbeddedHtmlContent> =
        emptyList()
}
