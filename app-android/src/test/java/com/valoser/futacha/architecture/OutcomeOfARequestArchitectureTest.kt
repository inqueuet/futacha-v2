package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Every operation that erases, sends, posts, forgets or migrates and gives an answer is either marked @OutcomeOfARequest
 * (it answers what a person asked for: the Lint check DroppedOutcomeOfARequest then fails any throwing away of that
 * answer) or listed here with why it is not one (a clean-up of the app's own leftovers, a step inside a marked
 * operation). A new such operation fails until it is put on one side. One that gives nothing throws its failure: the
 * check then follows that failure from the catching wrapper that holds it.
 */
class OutcomeOfARequestArchitectureTest {
    private val functions get() = ProductionCode.files.flatMap { file ->
        file.functions(includeNested = true, includeLocal = false).map { file.nameWithExtension to it }
    }

    private companion object {
        /** An annotation's simple name from its text: `@a.b.Name(args)` is `Name`. */
        fun annotationName(text: String): String = text.removePrefix("@").substringBefore('(').trim().substringAfterLast('.')

        val VERB = Regex("^(delete|clear|erase|remove|purge|wipe|forget|send|post|migrate)([A-Z].*)?$")

        /** "<file>: <function>" → why its answer may be read as the caller likes (not an answer to the person). */
        val NOT_A_REQUEST = mapOf(
            "NewestWriteQueue.kt: remove" to "asks for its turn; what came of it is the task's own to tell",
            "WatchAlertNotifier.kt: postWhileWanted" to "its typed answer (posted, unwanted, not posted) is read by the refresh",
            "AiAnalysisCacheDatabase.kt: remove" to "a cache row of the AI analysis",
            "AiConnectionStore.kt: deleteLegacyCache" to "clean-up of an old format at start",
            "AiConnectionStore.kt: forgetKey" to "drops a broken encryption key so the next write makes a new one",
            "AimogeAuth.kt: deleteKey" to "reads the stored delete key, erases nothing",
            "AimogeAuth.kt: forgetCredential" to "drops a credential the site refused, in the background; a removal that failed is tried again at the next use",
            "AimogeBoardRepository.kt: clearOpImageCache" to "a cache",
            "AimogeBoardRepository.kt: deleteByUserResponse" to "its failure is thrown; the text it gives is the site's message",
            "AimogeBoardRepository.kt: postUuidOf" to "computes a value, changes nothing",
            "AimogeWrite.kt: remove" to "a step inside deleteOwn (forgets the post's key)",
            "AndroidCompatibilityStore.kt: forgetHistoryTombstones" to "bookkeeping inside a history open",
            "AndroidCompatibilityStore.kt: removePreferencesIfUnchanged" to "a step of a settings change, answered by that change",
            "AndroidCompatibilityStore.kt: removeUnreferencedMarkers" to "clean-up of the app's own marks of threads nothing references; a failure is tried again at the next change",
            "AndroidExperienceProfileStore.kt: clearAnyPendingThreadNavigation" to "acknowledges a mode switch's thread ask; the caller logs a failure",
            "AndroidExperienceProfileStore.kt: clearPendingThreadNavigation" to "acknowledges a mode switch's thread ask; the caller logs a failure",
            "PatrolResults.kt: delete" to "its answer is the holder's notice, which every screen of the list shows",
            "PatrolResults.kt: deleteShown" to "its answer is the holder's notice, which every screen of the list shows",
            "EditSessionFiles.kt: removeSessionsOlderThan" to "clean-up of the app's own kept sessions past their days; a failure is logged and tried again at the next start",
            "VideoEditSession.kt: removeKeptOlderThan" to "clean-up of the app's own kept video edits past their days; a failure is logged and tried again at the next start",
            "EditSessionFiles.kt: removeAllBut" to "clean-up of the app's own leftover editing sessions; a failure is logged and tried again at the next start",
            "AndroidFileSystem.kt: delete" to "the plain call clean-ups of the app's own leftovers use; erases a person asks for go through the marked stores",
            "AndroidFileSystem.kt: deleteRecursively" to "the plain call clean-ups of the app's own leftovers use; erases a person asks for go through the marked stores",
            "AppFunctionCommandIds.kt: forget" to "memory bookkeeping",
            "AppLockSetAnswerProvider.kt: delete" to "a content provider's answer to the system (it erases nothing)",
            "AppNotifications.kt: post" to "the notification part's own typed answer (shown, refused), read by its owner",
            "AppNotifications.kt: postAgainEachShown" to "the notification part's own typed answer (shown, refused), read by its owner",
            "AppNotifications.kt: postAgainWhileShown" to "the notification part's own typed answer (shown, refused), read by its owner",
            "AppNotifications.kt: postVia" to "the notification part's own typed answer (shown, refused), read by its owner",
            "AppStatePreferenceOperationsSupport.kt: migrateAppLockPasswordHash" to "an upgrade of the stored hash after an unlock: a failed one keeps the old hash, which still opens, and is tried at the next unlock",
            "AppStatePreferenceSnapshotSupport.kt: clearSelfPostIdentifierMap" to "a step inside AppStateStore.clearSelfPostIdentifiers",
            "AppStateSettingsSupport.kt: removeSelfPostIdentifiersFromMap" to "computes a value, changes nothing",
            "AppStateStore.kt: forgetHistoryTombstones" to "bookkeeping inside a history open",
            "AppStateStore.kt: migrateAppLockPasswordHash" to "an upgrade of the stored hash after an unlock: a failed one keeps the old hash, which still opens, and is tried at the next unlock",
            "AppStateStore.kt: removeSelfPostIdentifiersForThread" to "follows a thread's delete, which tells its own outcome",
            "AppStateStore.kt: removeSelfPostIdentifiersForThreads" to "follows a thread's delete, which tells its own outcome",
            "AppStateStoreSupport.kt: remove" to "a cache's remove",
            "ArchiveReportWorker.kt: send" to "a background report; the worker retries it by its own answer",
            "ArchiveReportWorker.kt: sendDue" to "a background report run; the worker schedules the next by its own answer",
            "BoardApi.kt: deleteByUserResponse" to "its failure is thrown; the text it gives is the site's message",
            "BoardManagementSupport.kt: clearBoardManagementEditModes" to "computes a value, changes nothing",
            "BoardRepository.kt: clearOpImageCache" to "a cache",
            "BoardRepository.kt: deleteByUserResponse" to "its failure is thrown; the text it gives is the site's message",
            "CatalogScreenSupport.kt: removeCatalogNgWord" to "computes a value, changes nothing",
            "CatalogScreenSupport.kt: removeWatchWord" to "computes a value, changes nothing",
            "ClassicDataSharing.kt: removeDuplicateBoardSummaries" to "computes a value, changes nothing",
            "ClassicPostAttachmentFiles.kt: deleteCompatPostAttachment" to "the temporary copy of a picture being posted",
            "ClassicSql.kt: delete" to "a step inside a store's marked operation (a Room query of its transaction)",
            "ClassicStore.kt: forgetHistoryTombstones" to "bookkeeping inside a history open",
            "ClassicStore.kt: removePreferencesIfUnchanged" to "a step of a settings change, answered by that change",
            "ClassicStore.kt: removeUnreferencedMarkers" to "clean-up of the app's own marks of threads nothing references; a failure is tried again at the next change",
            "CompatLocationOnlyStrip.kt: removeTiffGpsInPlace" to "rewrites bytes in memory",
            "CookieRepository.kt: removeBeforeReplacing" to "a step inside a cookie write",
            "DefaultBoardRepositorySupport.kt: remove" to "a cache's remove",
            "FakeBoardRepository.kt: clearOpImageCache" to "a cache",
            "FutaboardApi.kt: delete" to "its failure is thrown; what it gives is what the site took, or the check it wants, which the repository reads in a when",
            "FutaboardApi.kt: post" to "its failure is thrown; what it gives is what the site took, or the check it wants, which the repository reads in a when",
            "FutaboardRepository.kt: clearOpImageCache" to "a cache",
            "FutaboardRepository.kt: deleteByUserResponse" to "its failure is thrown; the text it gives is the site's message",
            "FileSystem.kt: delete" to "the plain call clean-ups of the app's own leftovers use; erases a person asks for go through the marked stores",
            "FileSystem.kt: deleteRecursively" to "the plain call clean-ups of the app's own leftovers use; erases a person asks for go through the marked stores",
            "FtutterSharedTabs.kt: migrateFtutterLegacyTabs" to "an old list of tabs read at a start; computes the new list",
            "FtutterThreadSupport.kt: postTexts" to "computes a value, changes nothing",
            "FutaberHistoryAndTabCheck.kt: clear" to "launches the erase and shows its failure on the screen itself",
            "FutaberHistoryAndTabCheck.kt: clearAll" to "launches the erase and shows its failure on the screen itself",
            "FutaberHistoryAndTabCheck.kt: remove" to "launches the erase and shows its failure on the screen itself",
            "FutaberSharedTabs.kt: migrateFutaberLegacyTabs" to "an old list of tabs read at a start; computes the new list",
            "FutachaAppNavigationStateSupport.kt: clearFutachaThreadSelection" to "computes a value, changes nothing",
            "HistoryDao.kt: deleteAllEntries" to "a step inside a store's marked operation (a Room query of its transaction)",
            "HistoryDao.kt: deleteAllRowsWithoutCompat" to "a step inside a store's marked operation (a Room query of its transaction)",
            "HistoryDao.kt: deleteMeta" to "a step inside a store's marked operation (a Room query of its transaction)",
            "HistoryDao.kt: deleteRowsWithoutCompat" to "a step inside a store's marked operation (a Room query of its transaction)",
            "HistoryDao.kt: deleteSkipped" to "a step inside a store's marked operation (a Room query of its transaction)",
            "HistoryDao.kt: deleteTombstones" to "a step inside a store's marked operation (a Room query of its transaction)",
            "HttpBoardApi.kt: deleteByUserResponse" to "its failure is thrown; the text it gives is the site's message",
            "HttpBoardApiRuntimeSupport.kt: clear" to "memory bookkeeping",
            "ImageZipResume.kt: forget" to "bookkeeping of a resumable download",
            "LegacyDataItemCleanup.kt: deleteLegacyDataItems" to "a clean-up of the old version's watch data at a start",
            "LockedAlertTitles.kt: forget" to "memory bookkeeping of the notifications part",
            "MigrationKillPointProvider.kt: delete" to "a content provider's answer to the system (it erases nothing)",
            "ModeSwitchRollback.kt: clearJournal" to "a step inside a mode switch, which tells its own outcome",
            "OpenAiUsage.kt: clearKeyBlock" to "bookkeeping of the usage limits",
            "OpenAiUsage.kt: migrateLegacyKey" to "bookkeeping of the usage limits",
            "OriginalMediaStore.kt: clear" to "a cache",
            "OwnPostChoice.kt: forgetForTest" to "tests only",
            "PersistentCookieStorage.kt: clearAll" to "a step inside CookieRepository.clearAll",
            "PhoneCommandClient.kt: removeFromWatchList" to "sends the watch's delete and gives its id; the answer comes in a later snapshot, waited for and said by PendingWatchListRemovals (the watch has no OutcomeOfARequest mark: it does not use the shared module)",
            "PostBodyText.kt: postBodyHtmlFor" to "computes a value, changes nothing",
            "PostExtraAttachments.kt: postExtraAttachmentPreviewUrl" to "computes a value, changes nothing",
            "PostFailure.kt: postFailureMessage" to "words a post that already ended; sends nothing",
            "PostFailure.kt: postFailureOf" to "sorts how a post that already ended failed; sends nothing",
            "PostInteractionSupport.kt: postPressFeedback" to "computes a value, changes nothing",
            "PostModerationSupport.kt: postModerationTargetIds" to "computes a value, changes nothing",
            "RenameIfAbsentSupport.kt: remove" to "the plain call clean-ups of the app's own leftovers use; erases a person asks for go through the marked stores",
            "RoutingBoardRepository.kt: clearOpImageCache" to "a cache",
            "RoutingBoardRepository.kt: deleteByUserResponse" to "its failure is thrown; the text it gives is the site's message",
            "RowSetDao.kt: deleteAllLedger" to "a step inside a store's marked operation (a Room query of its transaction)",
            "RowSetDao.kt: deleteAllOwnPosts" to "a step inside a store's marked operation (a Room query of its transaction)",
            "RowSetDao.kt: deleteImportFailures" to "a step inside a store's marked operation (a Room query of its transaction)",
            "RowSetDao.kt: deleteLedger" to "a step inside a store's marked operation (a Room query of its transaction)",
            "RowSetDao.kt: deleteOwnPost" to "a step inside a store's marked operation (a Room query of its transaction)",
            "SavedThreadDao.kt: deleteAllRows" to "a step inside a store's marked operation (a Room query of its transaction)",
            "SavedThreadDao.kt: deleteFolderIdentities" to "a step inside a store's marked operation (a Room query of its transaction)",
            "SavedThreadDao.kt: deleteMeta" to "a step inside a store's marked operation (a Room query of its transaction)",
            "SavedThreadDao.kt: deleteRows" to "a step inside a store's marked operation (a Room query of its transaction)",
            "SavedThreadDao.kt: deleteSkipped" to "a step inside a store's marked operation (a Room query of its transaction)",
            "SavedThreadRepositoryStorageSupport.kt: deletePath" to "a file step inside the saved threads' marked deletes",
            "ScreenScopedViewModels.kt: clear" to "memory bookkeeping",
            "SpeechRuntime.kt: deleteVoiceAssets" to "gives the running job; its outcome is shown through the deletion state it keeps",
            "StoredFile.kt: deleteStoredFile" to "the plain call clean-ups of the app's own leftovers use; erases a person asks for go through the marked stores",
            "ThreadDeletion.kt: postDeletionKind" to "computes a value, changes nothing",
            "ThreadDeletion.kt: postDeletionNoticeRanges" to "computes a value, changes nothing",
            "ThreadFilterSupport.kt: clearThreadFilterUiState" to "computes a value, changes nothing",
            "ThreadModerationViewport.kt: clear" to "memory bookkeeping",
            "ThreadNgSupport.kt: removeThreadNgHeader" to "computes a value, changes nothing",
            "ThreadNgSupport.kt: removeThreadNgWord" to "computes a value, changes nothing",
            "ThreadReplySupport.kt: clearThreadReplyDialog" to "computes a value, changes nothing",
            "ThreadReplySupport.kt: clearThreadReplyDraftAfterSubmit" to "computes a value, changes nothing",
            "ToshiakiCommonNg.kt: removeHeader" to "launches the change and shows its failure on the screen itself",
            "ToshiakiCommonNg.kt: removeWord" to "launches the change and shows its failure on the screen itself",
            "ToshiakiThreadAiSupport.kt: clearModerationRetries" to "memory bookkeeping",
            "TreeChildIndex.kt: clear" to "memory bookkeeping",
            "TreeChildIndex.kt: forget" to "memory bookkeeping",
            "WatchAlertLedgerChoice.kt: forgetForTest" to "tests only",
            "WatchDisplays.kt: removeNotice" to "a step of the display's delivery of the reading notice under the lock: the delivery reads its answer, keeps the notice owed and tries again (WatchDisplaysTest; the watch has no OutcomeOfARequest mark: it does not use the shared module)",
            "WatchListBuilder.kt: remove" to "a delete from the watch: the part keeps its answer, which the next snapshot sends to the watch (WatchListBuilderTest checks every ending answers; a cancel answers nothing and the watch says no answer came)",
            "WatchPhoneCommands.kt: removeFromWatchList" to "sends the watch's delete and gives its id; the answer comes in a later snapshot, waited for and said by PendingWatchListRemovals (the watch has no OutcomeOfARequest mark: it does not use the shared module)",
            "WatchPhoneStatusStore.kt: forgetForTest" to "tests only",
            "WatchReadAloudStatusStore.kt: clearIfMatches" to "bookkeeping of the read-aloud status",
            "WatchSyncManager.kt: sendInTurn" to "a background send to the watch, retried by its own answer",
            "WatchSyncManager.kt: sendTitledToEach" to "a background send to the watch, retried by its own answer",
            "WatchSyncManager.kt: sendWatchAlert" to "a background send to the watch, retried by its own answer",
            "WebUrl.kt: clear" to "builds a URL",
            "WebUrl.kt: remove" to "builds a URL",
            "WebViewCookieBridge.kt: remove" to "a step inside the cookie part",
            "WebViewCookieBridge.kt: removeAll" to "a step inside the cookie part",
            "WebViewCookieBridge.kt: removeAllCookies" to "a step inside the cookie part",
        )

        /**
         * Reasons that hold wherever the function is called: it changes nothing, or only its caller's memory. Every
         * other reason is about who calls it (the app's own clean-up, a step inside another operation, a background
         * job), and stops being true when a screen starts calling it for the person: [CALLED_FROM] then fails.
         */
        val TRUE_ANYWHERE = listOf(
            "computes a value", "tests only", "memory bookkeeping", "builds a URL", "rewrites bytes in memory",
            "reads the stored delete key", "words a post", "sorts how a post", "a content provider's answer",
            "its answer is the holder's notice",
        )

        /**
         * Names too common to follow by their text (the bare verbs, and Kotlin's own `removeAll`): a call of a list's
         * `remove` cannot be told from the store's. Their reasons are checked when the list is read, not by this test.
         */
        /**
         * Listed names that the standard library has too, told apart by the call's shape: java.io.File's
         * `deleteRecursively()` takes no argument, the file system's always takes the path. Only the listed function's
         * calls are followed (a whole file listed for a standard call would let a later call of the listed one through).
         */
        val STANDARD_LIBRARY_CALL: Map<String, Regex> = mapOf(
            "deleteRecursively" to Regex("""\bdeleteRecursively\(\s*\)"""),
        )

        val TOO_COMMON = setOf(
            "delete", "clear", "erase", "remove", "purge", "wipe", "forget", "send", "post", "migrate", "removeAll",
        )

        /**
         * Name of each listed function whose reason depends on its callers → the files that call it, read from the
         * text (a declaration line is not a call). A new caller fails until it is added here, after checking that the
         * reason still holds for it: a person's erase called from a settings screen is no "clean-up of the app's own
         * outbox", and is marked instead. A caller that is gone fails too.
         */
        val CALLED_FROM: Map<String, Set<String>> = mapOf(
            // ToshiakiSettingsModel: the kept attachments' clear, marked itself; its answer goes on to the person.
            "clearAll" to setOf("CookieManagementScreen.kt", "CookieRepository.kt", "FutaberApp.kt", "ToshiakiSettingsModel.kt"),
            "clearAnyPendingThreadNavigation" to setOf("MainActivity.kt"),
            "clearIfMatches" to setOf("ThreadReadAloudSupport.kt", "ThreadScreen.kt", "ThreadScreenEffects.kt"),
            "clearJournal" to setOf("ModeSwitchRollback.kt"),
            "clearKeyBlock" to setOf("AiConnectionStore.kt"),
            "clearOpImageCache" to setOf("RoutingBoardRepository.kt"),
            "clearPendingThreadNavigation" to setOf("MainActivity.kt"),
            "clearSelfPostIdentifierMap" to setOf("AppStateStore.kt"),
            "deleteAllEntries" to setOf("HistorySourceImporter.kt"),
            "deleteAllLedger" to setOf("WatchAlertLedgerImporter.kt"),
            "deleteAllOwnPosts" to setOf("OwnPostImporter.kt"),
            "deleteAllRows" to setOf("SavedThreadIndexImporter.kt"),
            "deleteAllRowsWithoutCompat" to setOf("RoomHistoryStore.kt"),
            "deleteByUserResponse" to setOf(
                "BoardRepository.kt", "FtutterThread.kt", "FutaboardRepository.kt", "HttpBoardApi.kt", "RoutingBoardRepository.kt",
            ),
            "deleteCompatPostAttachment" to setOf(
                "FutaberStoredState.kt", "FutachaDraftPersistence.kt", "ToshiakiDrawingSave.kt",
                "ToshiakiPostActions.kt", "ToshiakiPostScreen.kt", "ToshiakiQuickReply.kt",
            ),
            "deleteFolderIdentities" to setOf("SavedThreadFolderIdentities.kt"),
            "deleteImportFailures" to setOf(
                "OwnPostChoice.kt", "OwnPostImporter.kt", "WatchAlertLedgerChoice.kt", "WatchAlertLedgerImporter.kt",
            ),
            "deleteLedger" to setOf("WatchAlertLedgerStore.kt"),
            "deleteLegacyCache" to setOf("OpenAiAnalysisCache.kt"),
            "deleteLegacyDataItems" to setOf("LegacyDataItemCleanup.kt"),
            "deleteMeta" to setOf(
                "HistorySourceImporter.kt", "HistoryStoreChoice.kt", "SavedThreadIndexChoice.kt",
                "SavedThreadIndexImporter.kt",
            ),
            "deleteOwnPost" to setOf("RoomOwnPostStore.kt"),
            "deletePath" to setOf(
                "HistoryArchiveImportSupport.kt", "SavedThreadRepository.kt",
                "SavedThreadRepositoryDeletionSupport.kt",
            ),
            "deleteRecursively" to setOf(
                // AimogeKeptExtras: a form's folder with no picture named in it, and clearAll, which is marked itself.
                "AbandonedSessions.kt", "AimogeKeptExtras.kt", "AndroidFileSystem.kt", "AppStateHistoryFileStore.kt", "BenchmarkDetectionReceiver.kt",
                "ClassicPostAttachmentFiles.kt", "EditSessionFiles.kt", "VideoEditSession.kt",
                "FutaberFavoriteImages.kt", "FutaberLeftoverFiles.kt", "FutaberMhtLibrary.kt", "FutaberStoredState.kt",
                "HistoryArchiveExportSupport.kt", "ImageZipResume.kt", "PhotoSaveDestination.kt",
                "SavedThreadRepository.kt", "SavedThreadRepositoryStorageSupport.kt",
                "ThreadSaveStorageTargetSupport.kt", "ToshiakiSettingsModel.kt",
                "VideoEditSource.kt", "VoiceAssetInstallation.kt", "VoiceAssetStore.kt",
            ),
            "deleteRows" to setOf("RoomSavedThreadIndex.kt"),
            "deleteRowsWithoutCompat" to setOf("RoomHistoryStore.kt"),
            "deleteSkipped" to setOf("HistorySourceImporter.kt", "RoomHistoryStore.kt", "SavedThreadIndexImporter.kt"),
            "deleteStoredFile" to setOf("AiConnectionStore.kt", "SavedTextFiles.kt"),
            "deleteTombstones" to setOf("RoomHistoryStore.kt"),
            "deleteVoiceAssets" to setOf("VoiceAssetSettingsComponents.kt"),
            "removeAllBut" to setOf("ImageEditActions.kt", "KeptAttachment.kt"),
            "removeSessionsOlderThan" to setOf("FutachaApp.kt"),
            "removeKeptOlderThan" to setOf("VideoEditActions.kt"),
            "forgetCredential" to setOf("AimogeWrite.kt"),
            "forgetHistoryTombstones" to setOf("AppStateStore.kt", "ToshiakiAppHosts.kt"),
            "forgetKey" to setOf("AiConnectionStore.kt"),
            "migrateAppLockPasswordHash" to setOf("AppStateStore.kt", "DatabaseStopLock.kt", "FutachaApp.kt"),
            "migrateFtutterLegacyTabs" to setOf("SharedDataMigrationStages.kt"),
            "migrateFutaberLegacyTabs" to setOf("SharedDataMigrationStages.kt"),
            "migrateLegacyKey" to setOf("AiConnectionStore.kt"),
            "postAgainEachShown" to setOf("LockedAlertTitles.kt"),
            "postAgainWhileShown" to setOf("AppNotifications.kt", "WatchAlertNotifier.kt"),
            "postWhileWanted" to setOf("HistoryRefreshWorker.kt"),
            "postVia" to setOf("AndroidThreadSaveForegroundService.kt", "AppNotifications.kt"),
            "removeAllCookies" to setOf("WebViewCookieBridge.kt"),
            "removeBeforeReplacing" to setOf("DefaultBoardRepositorySupport.kt"),
            "removeFromWatchList" to setOf("WearViewModel.kt"),
            "removeHeader" to setOf("FutabaHopInterceptor.kt"),
            "removeNotice" to setOf("WatchDisplays.kt"),
            "removePreferencesIfUnchanged" to setOf("ClassicUnreadableAside.kt"),
            "removeSelfPostIdentifiersForThread" to setOf("AppStateStore.kt", "HistoryDeletion.kt"),
            "removeUnreferencedMarkers" to setOf("ToshiakiAppHosts.kt"),
            "removeSelfPostIdentifiersForThreads" to setOf("AppStateStore.kt", "HistoryDeletion.kt"),
            "removeWord" to setOf("ToshiakiCommonNg.kt"),
            "sendDue" to setOf("ArchiveReportWorker.kt"),
            "sendInTurn" to setOf("WatchSyncManager.kt"),
            "sendTitledToEach" to setOf("WatchSyncManager.kt"),
            "sendWatchAlert" to setOf("HistoryRefreshWorker.kt"),
        )
    }

    private fun answers(returnType: String?): Boolean = returnType != null && returnType != "Unit"

    /** A class that holds data (its erases and sends throw their failure when they give nothing). */
    private val dataOwner = Regex("(Repository|Store|Watcher|Library|Api|Client|Writer|Write)$")

    /**
     * Gives an answer (a written type that is not Unit, or one the compiler infers from an expression body: Konsist
     * cannot see that, so it is taken as an answer), or belongs to a data owner (whose operations that give nothing throw
     * their failure, which a catching wrapper may then swallow).
     */
    private fun isOperation(function: com.lemonappdev.konsist.api.declaration.KoFunctionDeclaration): Boolean {
        val written = function.returnType?.text
        if (answers(written)) return true
        if (written == null && function.hasExpressionBody) return true
        val owner = (function.containingDeclaration as? com.lemonappdev.konsist.api.provider.KoNameProvider)?.name ?: return false
        return dataOwner.containsMatchIn(owner)
    }

    /**
     * Whether [function] carries @OutcomeOfARequest, read from the annotations' own text. Konsist's
     * `hasAnnotationWithName` works out every annotation's full name and, for one it cannot find on the class path (a bare
     * `@OptIn` on a verb-named function), crashes in its own logging instead of answering.
     */
    private fun isMarked(function: com.lemonappdev.konsist.api.declaration.KoFunctionDeclaration): Boolean =
        function.annotations.any { annotationName(it.text) == "OutcomeOfARequest" }

    @Test fun theMarkIsReadWithoutResolvingAnyAnnotation() {
        assertEquals("OutcomeOfARequest", annotationName("@com.valoser.futacha.shared.util.OutcomeOfARequest"))
        assertEquals("OutcomeOfARequest", annotationName("@OutcomeOfARequest"))
        assertEquals("OptIn", annotationName("@OptIn(ExperimentalTime::class)"))
        assertEquals("OptIn", annotationName("@kotlin.OptIn(kotlin.time.ExperimentalTime::class)"))
    }

    @Test fun everyErasingOrSendingOperationIsOnOneSide() {
        val unsorted = functions.filter { (_, function) ->
            !function.hasPrivateModifier && VERB.matches(function.name) && isOperation(function) &&
                !isMarked(function)
        }.map { (file, function) -> "$file: ${function.name}" }.distinct().sorted()
        assertEquals("operations neither marked @OutcomeOfARequest nor listed", emptyList<String>(), unsorted - NOT_A_REQUEST.keys)
    }

    /** The listed functions whose reason depends on who calls them. */
    private val reasonsAboutCallers get() = NOT_A_REQUEST
        .filter { (key, why) -> key.substringAfter(": ") !in TOO_COMMON && TRUE_ANYWHERE.none { why.startsWith(it) } }
        .keys.map { it.substringAfter(": ") }.toSet()

    @Test fun everyCallerOfAListedFunctionIsOneItsReasonWasCheckedFor() {
        val called = reasonsAboutCallers.associateWith { name ->
            val call = Regex("(?<![\\w])$name\\s*[({]")
            val declaration = Regex("\\bfun\\s+(<[^>]*>\\s*)?([\\w.<>?, ]+\\.)?$name\\b")
            ProductionCode.files.filter { file ->
                file.text.lineSequence().any { line ->
                    val listedCall = STANDARD_LIBRARY_CALL[name]?.let { line.replace(it, "") } ?: line
                    call.containsMatchIn(listedCall) && !declaration.containsMatchIn(listedCall)
                }
            }.map { it.nameWithExtension }.toSet()
        }
        val wrong = called.filter { (name, files) -> CALLED_FROM[name] != files }
            .map { (name, files) -> "$name: called from $files, listed ${CALLED_FROM[name]}" }
        assertEquals("callers of listed functions (check the reason holds for a new one)", emptyList<String>(), wrong)
        assertEquals("callers listed for a function not listed with a reason about callers", emptyList<String>(),
            (CALLED_FROM.keys - reasonsAboutCallers).sorted())
    }

    @Test fun theListHasNothingThatIsGoneOrMarked() {
        val present = functions.filter { (_, function) ->
            VERB.matches(function.name) && !isMarked(function)
        }.map { (file, function) -> "$file: ${function.name}" }.toSet()
        assertEquals("listed but gone or marked", emptyList<String>(), NOT_A_REQUEST.keys.filterNot { it in present })
    }

}
