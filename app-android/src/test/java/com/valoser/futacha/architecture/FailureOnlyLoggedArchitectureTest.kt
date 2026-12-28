package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A failure of what a person asked for is told on the screen. A handler in `ui` whose whole answer to a failure is a log
 * line looks the same as nothing having been pressed: an NG registration, a setting, a board's deletion and a mark failed
 * without a word that way. Each file's count of such handlers is written here; the ones counted are clean-ups, warm-ups
 * and writes nobody pressed for, or answer `false`/`null` to a caller that tells it. One more fails: tell it, or, when
 * nobody asked for the work, raise the count.
 */
class FailureOnlyLoggedArchitectureTest {
    private companion object {
        val COUNTS = mapOf(
            "AndroidVideoPlaybackCache.kt" to 1,
            // The delete key kept last could not be read as the form opens: the one shown is taken, nobody pressed for it.
            "CatalogScreen.kt" to 1,
            "FileManagerPicker.kt" to 1, // one label of an app: another of its candidates is read next
            "FtutterApp.kt" to 3,
            "FtutterAppActions.kt" to 2, // the refresh of all tabs answers false: it tells how many were not saved
            "FtutterAppPanes.kt" to 1,
            "FtutterQuotes.kt" to 1,
            "FtutterRuntimeHost.kt" to 1,
            "FtutterThreadHost.kt" to 2,
            "FutaberApp.kt" to 5,
            "FutaberAppActions.kt" to 5,
            "FutaberAppHosts.kt" to 1,
            "FutaberCatalogFineTune.kt" to 1,
            "FutaberCatalogModes.kt" to 1,
            "FutaberHistoryAndTabCheck.kt" to 1,
            "FutaberLeftoverFiles.kt" to 1,
            "FutaberMhtLibrary.kt" to 1,
            "FutaberNgDetail.kt" to 1,
            "FutaberRuntimeHost.kt" to 2,
            "FutaberStoredState.kt" to 4,
            "FutaberViewerPlatform.kt" to 1,
            "FutaberWallpaper.kt" to 1,
            "FutachaApp.kt" to 3, // the third: the clean-up at the start of あいもげ pictures no form came back for
            "FutachaAppMutationSupport.kt" to 3, // the third: the picked folder was not kept, and the person is told beside it
            "FutachaAppObservedRuntimeStateSupport.kt" to 1,
            "FutachaArchiveReport.kt" to 1,
            "FutachaDraftPersistence.kt" to 1,
            // The record of a send: a failed write is told by its caller (NotSent, or the record kept), and a record
            // not kept after a failed or cancelled send stays "sending", told at the next opening.
            "PostSendMarks.kt" to 2,
            "FutachaModeRoots.kt" to 2,
            "FutachaSharedFeatures.kt" to 4,
            "ImageEditActions.kt" to 3,
            "ImageLoaderProvider.kt" to 1,
            "ImagePhashLookups.kt" to 2,
            "ImagePicker.kt" to 1,
            "ImagePickerButton.kt" to 3,
            "KeptAttachment.kt" to 3,
            "LeftThreads.kt" to 1, // the catalog is shown all the same; its next read compares again
            "OldPictureRules.kt" to 1, // the rule works as it did, and is tried again at the next start
            "PhotoSaveDestination.kt" to 1,
            "PlainTextClipboard.kt" to 1,
            "ThreadFeedbackEffects.kt" to 2,
            "ThreadSaveRuntimeSupport.kt" to 1,
            // Whether the posting notice was shown could not be read: the reply goes on, and the notice comes the next time.
            "ThreadScreenReplyExecutionSupport.kt" to 1,
            "ToshiakiApp.kt" to 2,
            "ToshiakiAppHosts.kt" to 2,
            "ToshiakiCatalogScreen.kt" to 1,
            "ToshiakiCustomFont.kt" to 2,
            "ToshiakiDrawingRecovery.kt" to 3,
            "ToshiakiDrawingSave.kt" to 1,
            "ToshiakiInfoScreens.kt" to 1,
            "ToshiakiPostActions.kt" to 3,
            "ToshiakiPostScreen.kt" to 2,
            "ToshiakiPreferenceKeys.kt" to 2,
            // The picture file of a writing the person dropped: the reply screen is open, and the file is found as a leftover later.
            "ToshiakiQuickReply.kt" to 1,
            "ToshiakiSettingsScreen.kt" to 1,
            "ToshiakiStoreWork.kt" to 2,
            "ToshiakiThreadActions.kt" to 1,
            "ToshiakiThreadDialogHosts.kt" to 1,
            "ToshiakiThreadDialogs.kt" to 1,
            "ToshiakiThreadEffects.kt" to 1,
            "ToshiakiThreadLoading.kt" to 1,
            "ToshiakiThreadScreen.kt" to 2, // the second: a history not read leaves only the opening's summary out
            "ToshiakiViewerScreen.kt" to 1,
            "VideoEditActions.kt" to 4,
        )
        val HANDLER = Regex("""(?:\.onFailure|catch\s*\(\s*(?:@\w+(?:\([^)]*\))?\s*)*[^)]*(?:Exception|Throwable)\)|if\s*\(!\w+\))\s*\{""")
        val LOG = Regex("""(?:com\.valoser\.futacha\.shared\.util\.)?Logger\.\w+\((?:[^()]|\((?:[^()]|\([^()]*\))*\))*\)""")
        val NOTHING = Regex("""\b(false|null|Unit|emptyList\(\)|emptyMap\(\)|return(@\w+)?)\b""")
        val BARE = Regex("""if \(!\w+\)\s*(?:com\.valoser\.futacha\.shared\.util\.)?Logger""")

        /**
         * Reads in `ui` that log their failure and answer null, false or nothing, by file: how many, and what the
         * person then sees. The gallery of a thread answered null this way and showed its loading mark for ever.
         */
        val ANSWERS_NOTHING = mapOf(
            "CookieManagementScreen.kt" to (1 to "the screen shows that the list could not be read"),
            "FutaberMhtLibrary.kt" to (1 to "the earlier file is kept beside the new one"),
            "FutachaSharedFeatures.kt" to (1 to "nobody pressed for it: the place to save is not shared this time"),
            "FutachaThreadFeatures.kt" to (1 to "the gallery says it could not be read"),
            "ImagePicker.kt" to (1 to "every caller tells a null as a picture that could not be read"),
            "ToshiakiPostScreen.kt" to (1 to "the caller takes false as a draft not saved"),
            "ToshiakiThreadScaffold.kt" to (1 to "a band that adds to the thread is left out"),
        )
        val VALUE_HANDLER = Regex("""\.getOrElse\s*\{""")

        /** The handlers of [code] that log and answer nothing usable. */
        fun loggedAnswersNothing(code: String): Int = VALUE_HANDLER.findAll(code).count { found ->
            var depth = 0
            var end = found.range.last
            while (end < code.length) {
                if (code[end] == '{') depth++ else if (code[end] == '}' && --depth == 0) break
                end++
            }
            val body = code.substring(found.range.last + 1, minOf(end, code.length))
                .replace(Regex("//.*"), "").replace(Regex("""^\s*\w+\s*->"""), "")
            "Logger" in body && NOTHING.replace(LOG.replace(body, ""), "").isBlank()
        }

        fun loggedOnly(code: String): Int = BARE.findAll(code).count() + HANDLER.findAll(code).count { found ->
            if ("Cancellation" in found.value) return@count false
            var depth = 0
            var end = found.range.last
            while (end < code.length) {
                if (code[end] == '{') depth++ else if (code[end] == '}' && --depth == 0) break
                end++
            }
            val body = code.substring(found.range.last + 1, minOf(end, code.length))
                .replace(Regex("//.*"), "").replace(Regex("""^\s*\w+\s*->"""), "")
            "Logger" in body && NOTHING.replace(LOG.replace(body, ""), "").isBlank()
        }
    }

    @Test fun aFailureThatIsOnlyLoggedIsOneNobodyAskedFor() {
        val found = ProductionCode.files.filter { "/shared/src/main/kotlin/ui/" in it.path }
            .byName { loggedOnly(it) }.filterValues { it > 0 }
        assertEquals("handlers in ui that only log a failure, per file", COUNTS.toSortedMap(), found.toSortedMap())
    }

    @Test fun aReadThatAnswersNothingSaysWhatThePersonSees() {
        val found = ProductionCode.files.filter { "/shared/src/main/kotlin/ui/" in it.path }
            .byName { loggedAnswersNothing(it) }.filterValues { it > 0 }
        assertEquals("reads in ui that log a failure and answer nothing, per file",
            ANSWERS_NOTHING.mapValues { it.value.first }.toSortedMap(), found.toSortedMap())
    }

    @Test fun theCountSeesEachForm() {
        assertEquals(1, loggedAnswersNothing("read().getOrElse { failure ->\n Logger.e(TAG, \"x (y)\", failure)\n null }"))
        assertEquals(0, loggedAnswersNothing("read().getOrElse { Logger.e(TAG, \"x\", it); unread = true; null }"))
        assertEquals(1, loggedOnly("work().onFailure { Logger.e(TAG, \"x (y)\", it) }"))
        assertEquals(1, loggedOnly("try { a() } catch (error: Throwable) { Logger.e(TAG, \"x\", error)\n false }"))
        assertEquals(1, loggedOnly("try { a() } catch (@Suppress(\"TooGenericExceptionCaught\") error: Throwable) { Logger.e(TAG, \"x\", error)\n false }"))
        assertEquals(1, loggedOnly("if (!saved) Logger.e(TAG, \"x\")"))
        assertEquals(1, loggedOnly("if (!saved) { Logger.e(TAG, \"x\") }"))
        assertEquals(0, loggedOnly("work().onFailure { Logger.e(TAG, \"x\", it); notify(WORDS) }"))
    }

    /** The launch that says it tells a failure has words for it always (it took none, and then said nothing). */
    @Test fun aToldLaunchAlwaysHasWords() {
        val part = ProductionCode.files.single { it.nameWithExtension == "ToshiakiStoreWork.kt" }.text
        assertTrue("defaultMessage: String," in part)
    }
}
