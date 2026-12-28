package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Work that fetches a page and reads it is limited by silence (`withSilenceLimitOrNull`), never by its whole time: a limit
 * on the whole counted the phone's own parsing, so a long thread that had arrived from the archive was given up as "404"
 * on a slow phone, the more often the longer it was. The table holds every limit on a whole time that is left, by file,
 * with why it is one: a new one fails here until it says what it limits. The parsers have no clock at all
 * (`ThreadHtmlReplyParsingBudgetTest.theParsersHaveNoClock`).
 */
class SilenceLimitArchitectureTest {
    private val wholeTime = mapOf(
        "asks a service of the phone or a library (billing, speech, AI, Data Layer, WebView, Firebase), which sends no bytes to count" to mapOf(
            "AiQueueSupport" to 1, "AndroidPostingBrowser" to 1, "AndroidSpeechPlaybackService" to 1,
            "FutabaBrowserIdentity" to 2, "FutachaAppFunctionService" to 1, "FutachaApplication" to 1,
            "HistoryRefreshWorkerSupport" to 1, "HybridModerationService" to 2, "OnDeviceAiService" to 1,
            "PhoneWatchDataLayerListenerService" to 2, "PostingBrowser" to 1, "ServiceCalls" to 1,
            "SupportPurchase" to 5, "TextSpeaker" to 1, "ThreadScreenContentHost" to 1,
            "ToshiakiThreadAiSupport" to 1, "WatchSyncManagerSupport" to 1,
        ),
        "waits for the app's own state or screen (a flow, a layout, another job, a lock), fetches and reads nothing" to mapOf(
            "AimogeExtraPictures" to 1, "BackgroundWork" to 1, "BoardStoreChoice" to 2, "BodyLinks" to 1,
            "FtutterAppPanes" to 1, "FtutterThread" to 1, "FutaberAiHost" to 1, "FutaberAskedSettings" to 1,
            "FutaberReadAloud" to 1, "FutachaSharedFeatures" to 1, "HistoryRefreshRunGate" to 1,
            "HistoryRefreshSupport" to 1, "HistoryRefresher" to 5, "NewestWriteQueue" to 1,
            "OriginalMediaSession" to 1, "OriginalMediaStore" to 1, "OutsideDocuments" to 1, "PauseAwareTimeout" to 1,
            "PictureVerdicts" to 1, "SnapshotDelivery" to 1, "ThreadSearchScrollSupport" to 2,
            "ToshiakiThreadActions" to 1, "WaitedLocks" to 2, "WatchAlertShownReplies" to 1,
            "WatchUiCommandQueue" to 1,
        ),
        "guards a read or a clean-up of the phone's or the watch's own storage against one that never answers" to mapOf(
            "CatalogWatchAlertRefresher" to 1, "CompatDatabases" to 1, "FutachaTileService" to 1,
            "GlobalSettingsBindingsSupport" to 1, "GlobalSettingsRuntimeSupport" to 1,
            "HistoryArchiveExportSupport" to 2, "HistoryArchiveImportSupport" to 1, "PromptMediaSource" to 1,
            "SavedThreadRepository" to 3, "SavedThreadsScreenSupport" to 1, "ThreadLoadRunnerSupport" to 3,
            "UnreadComplicationService" to 1, "WatchAlertNotifier" to 1, "WatchDataLayerListenerService" to 3,
            "WatchRunDiagnostics" to 1, "WatchSnapshotStore" to 1,
        ),
        "the whole budget of work in the background, which carries on at its next run" to mapOf(
            "AimogeBoardRepository" to 1, "ArchiveReportWorker" to 2, "CatalogDroppedProbe" to 1,
            "ClassicBackgroundRefresher" to 1, "HistoryRefreshAutoSaveSupport" to 1, "HistoryRefreshWorker" to 3,
            "ThreadSaveService" to 1, "WatchResultLiveness" to 1, "WatchSyncManager" to 4,
        ),
        "one read or one write of a stream, begun again at each: it runs out in a silence only" to mapOf(
            "ImageZipSaveService" to 1, "SingleMediaSaveService" to 2, "ThreadSaveStorageTargetSupport" to 1,
            "ThreadSaveStreamBufferSupport" to 1,
        ),
        "the bytes of one answer, before anything of it is parsed; the next form or address is tried, or it is asked again" to mapOf(
            "ArchiveImageFallback" to 2, "HttpBoardApiFetchExecutionSupport" to 1, "HttpBoardApiResponseSupport" to 3,
            "ImageLoaderProvider" to 1, "PlatformVideoPlayer" to 1, "PostingPreparationRetry" to 1,
            "ToshiakiCacheServer" to 1, "VersionChecker" to 1,
        ),
        "small optional answers beside a page (a picture's hash, a preview, an outside picture search), never the page itself" to mapOf(
            "ArchiveSearch" to 1, "LeftThreads" to 1, "ToshiakiImageSearch" to 4, "ToshiakiMediaSupport" to 8,
        ),
        "one save of a whole page: a silence limit for each stream, and hours for the whole" to mapOf(
            "ThreadSaveNetworkSupport" to 3, "ThreadScreenSaveExecutionBindingsSupport" to 1,
        ),
        "the limits themselves" to mapOf(
            "EpochTimeSupport" to 1, "SilenceLimit" to 1, "TimeFromTheCall" to 2,
        ),
    )

    private val limit = Regex("""\b(?:withTimeout(?:OrNull)?|withinTimeFromTheCall|hasEpochDurationExceeded)\s*(?:<[^>]*>)?\s*[({]""")

    /** A page's fetch or its parsing by name, inside the braces of a limit on the whole time. */
    private val pageWork = Regex("""\b(?:getThread|getThreadContent|getThreadByUrl\w*|getCatalog\w*|loadArchive\w*|askArchivesInTurn|parseThread|parseCatalog|resolveCatalogDisplayTitle|search\w*ArchiveThreads)\s*\(""")

    private fun count(code: String) = limit.findAll(blankCommentsAndStrings(code)).count()

    @Test fun everyLimitOnAWholeTimeSaysWhatItLimits() {
        val found = ProductionCode.files.map { it.nameWithExtension.removeSuffix(".kt") to count(it.text) }.sumByName().filterValues { it > 0 }
        val stated = wholeTime.values.flatMap { it.entries }.associate { it.key to it.value }
        assertEquals("a file is in the table once", wholeTime.values.sumOf { it.size }, stated.size)
        assertEquals(stated.toSortedMap(), found.toSortedMap())
    }

    @Test fun noPageIsFetchedOrParsedUnderALimitOnTheWholeTime() {
        val found = ProductionCode.files.flatMap { file -> pageWorkUnderALimit(file.text).map { "${file.nameWithExtension}: $it" } }
        assertEquals(emptyList<String>(), found)
    }

    private fun pageWorkUnderALimit(text: String): List<String> {
        val code = blankCommentsAndStrings(text)
        return Regex("""\bwithTimeout(?:OrNull)?\s*\(""").findAll(code).mapNotNull { call ->
            val open = code.indexOf('{', closing(code, call.range.last, '(', ')')).takeIf { it >= 0 } ?: return@mapNotNull null
            pageWork.find(code.substring(open, closing(code, open, '{', '}')))?.value
        }.toList()
    }

    private fun closing(code: String, open: Int, up: Char, down: Char): Int {
        var depth = 0
        for (at in open until code.length) {
            if (code[at] == up) depth++
            if (code[at] == down && --depth == 0) return at
        }
        return code.length
    }

    @Test fun theChecksFindWhatTheyLookFor() {
        assertEquals(1, count("val page = withTimeoutOrNull(archiveTimeout) { load(url) }"))
        assertEquals(1, count("withTimeout(5) { read() } // withTimeout(6) { }"))
        assertEquals(0, count("val page = withSilenceLimitOrNull(8_000) { load(url) }"))
        assertEquals(listOf("getThreadByUrlContent("), pageWorkUnderALimit("withTimeoutOrNull(max(a, b)) {\n repository.getThreadByUrlContent(url)\n}"))
        assertEquals(listOf("resolveCatalogDisplayTitle("), pageWorkUnderALimit("withTimeoutOrNull(1_800L) { runCatching { r.resolveCatalogDisplayTitle(b) } }"))
        assertEquals(emptyList<String>(), pageWorkUnderALimit("withTimeoutOrNull(5) { ready.await() }\nrepository.getThread(board, id)"))
    }
}
