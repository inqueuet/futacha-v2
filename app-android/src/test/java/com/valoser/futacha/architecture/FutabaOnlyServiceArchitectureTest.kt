package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The services that know only Futaba (its archives, the cache server, its post search) are named in the files below and
 * nowhere else. Asked about a thread of ふたボード, whose addresses have Futaba's shape, they would be told what is read
 * there and would answer with another board's thread of the same number. Each file says what keeps such an address out,
 * and `FutabaOnlyServicesTest` tries it; a new place fails here until it is thought of and written down.
 */
class FutabaOnlyServiceArchitectureTest {
    private val service = Regex(
        """"https?://[^"/\s]*(?:inqueuet\.com|ftbucket\.info|futabaforest\.net|kako\.futakuro\.com|tsumanne\.net)|futaba\.php\?mode=search"""
    )

    private val places = mapOf(
        "ArchiveSearch.kt" to "extractArchiveSearchScope and the two inqueuet addresses answer null for another site",
        "ThirdPartyArchiveSearch.kt" to "asked with an ArchiveSearchScope only, which another site has none of",
        "FutabaServerSearch.kt" to "futabaServerSearchBase is null for another site",
        "ArchiveReportProtocol.kt" to "the reported address is one of seven named 2chan.net boards",
        "ArchiveReportWorker.kt" to "sends what ArchiveReportProtocol normalized",
        "ArchiveImageFallback.kt" to "the copies of a picture whose host is a named 2chan.net server or one of the archives",
        "ToshiakiArchiveMediaSupport.kt" to "reads an archive's answer; asks nothing",
        "ToshiakiCacheServer.kt" to "canUseCompatCacheServer names the 2chan.net boards",
        "ToshiakiExternalArchiveLinks.kt" to "forest, ふたポ and つまんね。 refuse another host; FTBucket is a page the person opens in the browser",
        "ToshiakiSettingsScreen.kt" to "the words of a setting",
    )

    private fun String.withoutComments() = lineSequence()
        .filterNot { line -> line.trimStart().let { it.startsWith("//") || it.startsWith("*") || it.startsWith("/*") } }.joinToString("\n")

    @Test fun theServicesOfFutabaAreAskedWhereAnotherSiteIsKeptOut() {
        val found = ProductionCode.files.filter { service.containsMatchIn(it.text.withoutComments()) }.map { it.nameWithExtension }.toSet()
        assertEquals(places.keys, found)
    }

    @Test fun theRuleFindsAnAddressOfSuchAService() {
        for (line in listOf("get(\"https://\$server.inqueuet.com/\$board\")", "val u = \"http://kako.futakuro.com/x\"", "\"\$base/futaba.php?mode=search&keyword=\"")) assertTrue(line, service.containsMatchIn(line))
        for (line in listOf("\"https://board.futakuro.com/may/\"", "\"https://may.2chan.net/b/futaba.php?mode=cat\"")) assertTrue(line, !service.containsMatchIn(line))
    }
}
