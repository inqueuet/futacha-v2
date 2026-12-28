package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A stored row's thread address (a tab, a rule's thread, a backup's address, a watch result) is read by
 * `storeCanonicalThreadOf`, which knows both sites whether あいもげ is on or off. The Futaba-only
 * `canonicalizeThreadUrl` took an あいもげ rule's thread for a broken address: the watch-and-NG backup failed whole, and
 * a restore dropped the rule. A call of the Futaba-only reader is written only where [FUTABA_ONLY] says why the address
 * can only be a Futaba one.
 */
class ThreadReaderArchitectureTest {
    @Test fun theFutabaOnlyReaderIsCalledOnlyWhereTheAddressIsFutabas() {
        val found = ProductionCode.files.flatMap { file ->
            futabaOnlyCalls(file.text).map { "${file.nameWithExtension}#$it" }
        }.toSet()
        assertEquals("the Futaba-only thread reader called where a stored row may be an あいもげ one", emptySet<String>(), found - FUTABA_ONLY.keys)
        assertEquals("places listed that no longer call it", emptySet<String>(), FUTABA_ONLY.keys - found)
    }

    /**
     * The same for a board's address. As としあき(仮)'s own posts and ふたったー風's board links read it, an あいもげ board was
     * no board: the posts written there were marked in one mode only, and a link to it "could not be read".
     */
    @Test fun theFutabaOnlyBoardReaderIsCalledOnlyWhereTheAddressIsFutabas() {
        val found = ProductionCode.files.flatMap { file ->
            futabaOnlyCalls(file.text, BOARD_CALL).map { "${file.nameWithExtension}#$it" }
        }.toSet()
        assertEquals("the Futaba-only board reader called where the board may be an あいもげ one", emptySet<String>(), found - FUTABA_BOARDS_ONLY.keys)
        assertEquals("places listed that no longer call it", emptySet<String>(), FUTABA_BOARDS_ONLY.keys - found)
    }

    @Test fun theBoardRuleFindsTheEarlierCode() {
        val earlier = """
            internal fun toshiakiSharedSelfPostBoard(boards: List<BoardSummary>, boardUrl: String): BoardSummary? {
                val canonical = canonicalizeBoardUrl(boardUrl) ?: return null
                return boards.firstOrNull { canonicalizeBoardUrl(it.url) == canonical }
            }
            internal fun ftutterResolveBoardLink(raw: String) = com.valoser.futacha.shared.site.canonicalizeBoardUrl(raw)
            fun fine(url: String) = storeCanonicalBoardUrlOf(url)
        """.trimIndent()
        assertEquals(listOf("toshiakiSharedSelfPostBoard", "ftutterResolveBoardLink"), futabaOnlyCalls(earlier, BOARD_CALL))
    }

    @Test fun theRuleFindsTheEarlierCode() {
        val earlier = """
            fun validateCompatSettingsBackup(backup: ClassicSettingsBackup) {
                require(backup.ngRuleThreads.all { canonicalizeThreadUrl(it)?.canonicalUrl == it }) { "NGのスレのURLが不正です" }
            }
            fun classicPostNgScopeBoardKey(scopeKey: String): String? = canonicalizeThreadUrl(scopeKey)
                ?.let { compatBoardKey(it.canonicalBoardUrl) }
            fun fine(url: String) = storeCanonicalThreadOf(url)
        """.trimIndent()
        assertEquals(listOf("validateCompatSettingsBackup", "classicPostNgScopeBoardKey"), futabaOnlyCalls(earlier))
    }

    private companion object {
        /** Calls of the Futaba-only reader kept, and why the address there is a Futaba one. */
        val FUTABA_ONLY = mapOf(
            "CompatibilityUrl.kt#canonicalizeDoubledThreadUrl" to "the reader's own part: a doubled Futaba address read again",
            "SiteUrl.kt#storeCanonicalThreadOf" to "the both-sites reader: the Futaba half",
            "SiteUrl.kt#canonicalizeSiteThreadUrl" to "the both-sites reader while あいもげ is on: the Futaba half",
            "ClassicWatchRefresh.kt#watchMatchBoardUrlOf" to "after the あいもげ shape was tried: the Futaba board keeps its old form",
            "FutaberAppHosts.kt#FutaberAimogeCalendarHost" to "futaber's link from another app: any other address goes on to " +
                "futaberBoardAddRequest, which reads both sites",
            "FutaberAppLayout.kt#FutaberMainLayout" to "futaber's open-by-address: any other address goes on to " +
                "futaberBoardAddRequest, which reads both sites",
            "FutachaSharedBoardRepository.kt#getThreadContentByUrl" to "the Futaba-only cache path; anything else goes to the delegate",
            "AndroidCompatibilityStore.kt#loadThreadSnapshotByCanonicalUrl" to "the body cache is kept for Futaba threads only: " +
                "an あいもげ thread has none (nothing stored is dropped)",
            "AndroidCompatibilityStore.kt#saveSharedThreadSnapshotLocked" to "the body cache is kept for Futaba threads only: an " +
                "あいもげ one is answered Unusable and not kept",
            "FutaboardRepository.kt#boardOf" to "only after isFutaboardUrl: ふたボード, whose addresses have Futaba's shape",
            "FutaboardSite.kt#futaboardBoardNameOf" to "only after isFutaboardUrl: ふたボード, whose addresses have Futaba's shape",
            "AimogeBoardUrlEntry.kt#futaboardBoardUrlOfInput" to "only after isFutaboardUrl: ふたボード, whose addresses have Futaba's shape",
            "FtutterThread.kt#ftutterIsThreadUrl" to "only after isFutaboardUrl: ふたボード, whose addresses have Futaba's shape; あいもげ's shape is asked beside it",
            "FutaboardApi.kt#threadNumberOf" to "only after isFutaboardUrl: ふたボード, whose addresses have Futaba's shape",
        )

        /** Calls of the Futaba-only board reader kept, and why an あいもげ board loses nothing there. */
        val FUTABA_BOARDS_ONLY = mapOf(
            "SiteUrl.kt#storeCanonicalBoardUrlOf" to "the both-sites reader: the Futaba half",
            "SiteUrl.kt#canonicalizeSiteBoardUrl" to "the both-sites reader while あいもげ is on: the Futaba half",
            "ClassicLegacyBackup.kt#parseLegacySettingBackup" to "a backup of reference app, which knew Futaba's boards only",
            "ClassicLegacyBackup.kt#legacyBoardScope" to "a backup of reference app, which knew Futaba's boards only",
            "ToshiakiBackupSupport.kt#legacyCatalogScopes" to "compared with a board of a reference app backup",
            "ClassicSharedTabDeletion.kt#updatedCompatBoardAliases" to "written for an older build of the app, which knew Futaba's boards only; not read here",
            "FutabaServerSearch.kt#futabaServerSearchBase" to "Futaba's own search server",
            "AndroidCompatibilityStore.kt#repairCanonicalBoards" to "older builds keyed Futaba's boards two ways; an あいもげ one has one key",
            "SharedBoards.kt#sharedBoardKey" to "after the both-sites reader: the tutorial board, read as a Futaba one",
            "SharedBoards.kt#sharedCompatBoardOf" to "after the both-sites reader: the tutorial board, read as a Futaba one",
            "FutachaAiCommandRouter.kt#aiHistoryThreadUrl" to "null for an あいもげ row: its thread is fetched from the board and the id",
            "FutachaSharedBoardRepository.kt#getCatalogPage" to "Futaba's catalog settings; anything else goes to the delegate",
            "FutachaSharedBoardRepository.kt#getCatalog" to "Futaba's catalog settings; anything else goes to the delegate",
            "FutachaSharedBoardRepository.kt#getThreadContent" to "Futaba's cache path; anything else goes to the delegate",
            "FutachaSharedBoardRepository.kt#fetchMixCatalogPageWith" to "Futaba's catalog settings; anything else is fetched as it is",
            "FutachaCatalogFeatures.kt#FutachaCatalogFeatureHost" to "asks whether the board is a Futaba one, for what only Futaba has",
            "ThreadFormComponents.kt#ThreadFormDialog" to "what Futaba's page says a board takes; an あいもげ board's limits are known",
            "ThreadFeedbackSupport.kt#viewedThreadFirstKey" to "any other address is the key as it is",
            "FutaberAppHosts.kt#FutaberAimogeCalendarHost" to "any other address goes on to futaberBoardAddRequest, which reads both sites",
            "FutaberAppLayout.kt#FutaberMainLayout" to "any other address goes on to futaberBoardAddRequest, which reads both sites",
            "FutaberMhtLibrary.kt#isOfficialMediaUrl" to "asks whether a host is Futaba's",
            "ToshiakiBoardEditDialog.kt#validateCompatBoardInput" to "after toshiakiAimogeBoardInput took an あいもげ address",
            "ToshiakiBoardUpdate.kt#parseCompatBoardMenu" to "Futaba's own list of its boards",
            "FutaboardSearch.kt#futaboardSearchBoard" to "only after isFutaboardUrl: ふたボード, whose addresses have Futaba's shape",
            "FutaboardRepository.kt#boardOf" to "only after isFutaboardUrl: ふたボード, whose addresses have Futaba's shape",
            "FutaboardSite.kt#futaboardBoardNameOf" to "only after isFutaboardUrl: ふたボード, whose addresses have Futaba's shape",
            "AimogeBoardUrlEntry.kt#futaboardBoardUrlOfInput" to "only after isFutaboardUrl: ふたボード, whose addresses have Futaba's shape",
        )

        private val FUNCTION = Regex("""\bfun\s+(?:<[^>]*>\s*)?(?:[\w.]+\.)?(\w+)\s*\(""")
        private val CALL = Regex("""(?<![\w.])(?:com\.valoser\.futacha\.shared\.site\.)?canonicalizeThreadUrl\(""")

        private val BOARD_CALL = Regex("""(?<![\w.])(?:com\.valoser\.futacha\.shared\.site\.)?canonicalizeBoardUrl\(""")

        /** The functions of [source] that call the Futaba-only thread reader ([reader]: or the board's). */
        fun futabaOnlyCalls(source: String, reader: Regex = CALL): List<String> {
            val code = blankCommentsAndStrings(source)
            val starts = FUNCTION.findAll(code).toList()
            return reader.findAll(code).mapNotNull { call ->
                // Its own declaration is not a call.
                if (code.substring(maxOf(0, call.range.first - 4), call.range.first).endsWith("fun ")) return@mapNotNull null
                starts.lastOrNull { it.range.first < call.range.first }?.groupValues?.get(1)
            }.distinct().toList()
        }
    }
}
