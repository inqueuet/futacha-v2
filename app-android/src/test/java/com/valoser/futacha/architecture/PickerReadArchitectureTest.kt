package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A picker's result is read and handed on through `LatestPickedRead` (util), never from a coroutine of its own: an
 * earlier pick still being read (a large photo, a HEIC compression, a folder's write check) finished after a newer pick
 * and replaced it, or brought back what was cleared (the futaber wallpaper, the shared image and folder pickers, the
 * custom font). The result callback of every `rememberExperienceProfileActivityResultLauncher`, and the local function
 * it calls, may not start a coroutine with `scope.launch`. The few that may say why below.
 */
class PickerReadArchitectureTest {
    private val files by lazy { ProductionCode.files }

    /** Callbacks that may start their own coroutine, and why. */
    private val allowed = mapOf(
        // Each export is written into the document the person chose for it: two exports never write the same thing.
        "FutaberViewerPlatform.kt" to 1,
        // The notification permission's answer (no file read): the switch is saved only for the session that asked
        // (commitWatchAlertSettingIfCurrent), and only one request is asked at a time.
        "MainActivity.kt" to 1,
    )

    @Test fun theScopeIsTheProductionCode() {
        assertTrue("Konsist reads both modules (${files.size} files)", files.size > 1000)
    }

    /**
     * Another app's document is queried, opened and read only through OutsideDocuments (util), where cancelling the
     * caller stops the other app instead of waiting on it: the image picker's 30-second limit did not cover its queries
     * and open, which ran as blocking calls on the waiting coroutine. getType too (`outsideType`): it has no form that
     * can be stopped, and the saved page and the paste waited on an app that did not tell a type, with no limit.
     * Writes are outside this rule.
     */
    @Test fun anotherAppsDocumentIsReadOnlyThroughOutsideDocuments() {
        val call = Regex("""(?i)resolver\s*\.\s*(query|getType|getStreamTypes|openInputStream|openFileDescriptor|openAssetFileDescriptor|openTypedAssetFileDescriptor)\s*\(""")
        val found = files.filter { it.nameWithExtension != "OutsideDocuments.kt" }.associate { file ->
            file.nameWithExtension to call.findAll(blankCommentsAndStrings(file.text)).count()
        }.filterValues { it > 0 }
        assertEquals("direct queries and opens of another app's documents", allowedDirectProviderCalls, found)
    }

    /**
     * Another app's provider is changed (delete, update, insert, call) only inside `outsideCall`, like its reads: the
     * にじろぐ(仮) deletes ran as blocking calls on the waiting coroutine, so an app that did not answer held it, and a
     * cancel waited for the other app. The system's MediaStore (the photo library, the Downloads copy) is not another app.
     */
    @Test fun anotherAppsProviderIsChangedOnlyThroughOutsideCall() {
        val change = Regex("""(?i)resolver\s*\.\s*(delete|update|insert|bulkInsert|call|applyBatch)\s*\(""")
        val found = files.associate { file ->
            val code = blankCommentsAndStrings(file.text)
            val inside = Regex("""\boutsideCall\s*(\([^()]*\))?\s*\{""").findAll(code).map { open ->
                val start = open.range.last
                var depth = 0
                var end = start
                while (end < code.length) {
                    when (code[end]) { '{' -> depth++; '}' -> if (--depth == 0) break }
                    end++
                }
                start..end
            }.toList()
            file.nameWithExtension to change.findAll(code).count { m -> inside.none { m.range.first in it } }
        }.filterValues { it > 0 }
        assertEquals("changes to another app's provider outside outsideCall", allowedSystemProviderChanges, found)
    }

    @Test fun theProviderChangeRuleFindsTheEarlierWatcher() {
        val earlier = blankCommentsAndStrings(
            """
            override suspend fun delete(key: String): Result<Unit> = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.delete(providerUri, " strKey = ?", arrayOf(key)) }
            }
            """.trimIndent()
        )
        assertEquals(1, Regex("""(?i)resolver\s*\.\s*(delete|update|insert)\s*\(""").findAll(earlier).count { "outsideCall" !in earlier })
    }

    /** The system's MediaStore, which is not another app's provider. */
    private val allowedSystemProviderChanges = mapOf(
        "PhotoLibrary.kt" to 3,
        "ChosenDocumentAndroid.kt" to 3,
    )

    /** Files that may still query or open a document directly, and why. */
    private val allowedDirectProviderCalls = mapOf(
        // The save folder the person chose, reached through the FileSystem: its calls run inside saves and reads that
        // have their own controls (write timeouts, the write record), not a picker waiting on another app. Its queries go
        // through one function (queryTreeRows) that throws on a failure; the other two are the opens of a read.
        "AndroidFileSystem.kt" to 3,
        // Only this app's own provider (checked first), asked from the WebView's request thread, which must answer
        // there and then: no other app is waited on.
        "SavedHtmlViewerActivity.kt" to 1,
        // A received share's file, typed and opened only when it is this app's own provider (checked first), to see
        // which file the provider really opens: no other app is waited on.
        "FutachaShareUris.kt" to 2,
    )

    /**
     * A document another app keeps is written only where what was there cannot be lost: through [writeChosenDocument]
     * (the earlier content kept aside first and put back on a failure, a cancel or a kill), or into something this app
     * has just made itself. The futaber export emptied a file the person picked to replace before it opened its source,
     * and a failed export left it at 0 bytes.
     */
    @Test fun anotherAppsDocumentIsWrittenOnlyWhereWhatWasThereIsKept() {
        val output = Regex("""(?i)resolver\s*\.\s*openOutputStream\s*\(""")
        val descriptor = Regex("""(?i)resolver\s*\.\s*open(Asset)?FileDescriptor\s*\(""")
        val writeMode = Regex(""""r?w[ta]?"|"rwt"|"wa"""")
        val found = files.associate { file ->
            val code = blankCommentsAndStrings(file.text)
            val raw = file.text.lines()
            // A descriptor opened for writing: the mode is a string, so it is read from the line itself.
            val writtenDescriptors = code.lines().withIndex().count { (n, line) -> descriptor.containsMatchIn(line) && writeMode.containsMatchIn(raw[n]) }
            file.nameWithExtension to output.findAll(code).count() + writtenDescriptors
        }.filterValues { it > 0 }
        assertEquals("direct writes to another app's documents", allowedDirectWrites, found)
    }

    /** Files that may still write to a document directly, and why. */
    private val allowedDirectWrites = mapOf(
        // The shared part: keeps what was there first (2), and rescues it into a Downloads row it has just made (1).
        "ChosenDocumentAndroid.kt" to 3,
        // The save folder the person chose: written under hidden names with the write record, never over a file in place.
        "AndroidFileSystem.kt" to 3,
        // A gallery row this save has just made (pending, removed on failure): nobody else's content is in it.
        "PhotoLibrary.kt" to 1,
        // A probe file just made to check the folder is writable, removed on every path.
        "ImagePickerButton.kt" to 1,
    )

    @Test fun aPickersResultIsHandedOnOnlyWhileItIsTheNewest() {
        val found = files.flatMap { file ->
            val code = blankCommentsAndStrings(file.text)
            launchesInPickerCallbacks(code).map { file.nameWithExtension }
        }.groupingBy { it }.eachCount()
        assertEquals("picker callbacks that start their own coroutine (use LatestPickedRead)", allowed, found)
    }

    /**
     * What a picker hands its result to (`onImageSelected = { ... }` and the like) does its follow-up inside the pick's
     * own read, not in a coroutine of its own: the あぷ小 pickers stripped and shrank the picture in a launch of their own,
     * so an older, slower picture opened its dialog after a newer one.
     */
    @Test fun whatAPickerHandsOnIsNotLaunchedApart() {
        val found = files.flatMap { file ->
            launchesInReceivers(blankCommentsAndStrings(file.text)).map { "${file.nameWithExtension}:$it" }
        }.groupingBy { it.substringBefore(':') }.eachCount()
        assertEquals("picker receivers that start their own coroutine", allowedReceivers, found)
    }

    /** Receivers that may start their own coroutine, and why. */
    private val allowedReceivers = mapOf(
        // One at a time: the receiver starts nothing while its own work (the MHT import, the several-picture upload,
        // the backup) is under way, and a pick is refused meanwhile. ToshiakiSettingsScreen also has the font below.
        "FutachaMhtList.kt" to 1,
        "ToshiakiSettingsScreen.kt" to 3,
        // The newest wins by its own control: the font change carries the number taken when the picker opened and is
        // made only while it is the newest (changeCompatCustomFont); the old-settings import cancels the earlier one.
        "FutaberCustomFont.kt" to 1,
        "FtutterApp.kt" to 1,
        // Not a picker: the sort dialog's onSelected (a chosen order, no file read), whose store write runs on the
        // catalog's lasting work.
        "ToshiakiCatalogScreen.kt" to 1,
    )

    /**
     * A change is asked for when the person acts (the picker opens, the button is pressed), never in what a picker hands
     * its file to: the wallpaper asked for its change only once the picked file was read, so a 「選択なし」 pressed while
     * the file was still read was older than the picture and the picture came back.
     */
    @Test fun aChangeIsAskedForWhenThePersonActsNotWhenTheFileIsRead() {
        val found = files.flatMap { file ->
            asksInReceivers(blankCommentsAndStrings(file.text)).map { "${file.nameWithExtension}:$it" }
        }
        assertEquals("requests taken in a picker's receiver", emptyList<String>(), found)
    }

    /**
     * Each [com.valoser.futacha.shared.util.LatestChanges] is a top-level value: one made per screen forgot the requests
     * of a screen that was closed (or of the mode before), so a change still under way there could finish last.
     */
    @Test fun latestChangesLiveAsLongAsTheirData() {
        val made = Regex("""\bLatestChanges<[^>]*>\s*\(""")
        val found = files.flatMap { file ->
            blankCommentsAndStrings(file.text).lines().withIndex()
                .filter { (_, line) -> made.containsMatchIn(line) && !Regex("""^(internal |private )?val\s""").containsMatchIn(line) }
                .map { (index, _) -> "${file.nameWithExtension}:${index + 1}" }
        }
        assertEquals("LatestChanges made below the top level", emptyList<String>(), found)
    }

    /**
     * A form's own step as it opens (its draft's picture read back) is asked for with `askForTheForm`, never as the
     * person's `ask`: counted as theirs, it stood in the way of the picture they chose before the app ended, and that one
     * was dropped (ふたばー風 and ふたちゃ asked as their drafts came back).
     */
    @Test fun whatAFormDoesAsItOpensIsNotAskedForAsThePersons() {
        val found = files.flatMap { file ->
            personsAsksInEffects(blankCommentsAndStrings(file.text)).map { "${file.nameWithExtension}:$it" }
        }
        assertEquals("the person's change asked for by an effect", emptyList<String>(), found)
        val steps = files.sumOf { Regex("""\.askForTheForm\(""").findAll(blankCommentsAndStrings(it.text)).count() }
        assertTrue("found only $steps steps of the forms' own", steps >= 3)
        val earlier = """
            LaunchedEffect(target) {
                val request = attachment.work.ask()
                attachment.offer(read(), request)
            }
            LaunchedEffect(work) { snapshotFlow { pending }.collect { start(work.ask(), it) } }
            Button(onClick = { work.ask() })
        """.trimIndent()
        assertEquals(2, personsAsksInEffects(earlier).size)
    }

    /**
     * A several-picture pick made before the app ended sends nothing to あぷ小 on its own: the form may be opened hours
     * later. Every receiver of such a pick hands no upload over for one.
     */
    @Test fun aPickFromBeforeTheAppEndedUploadsNothing() {
        val uploads = files.flatMap { file ->
            val code = blankCommentsAndStrings(file.text)
            Regex("""\brememberMultipleImagePickerLauncher\s*\(""").findAll(code)
                .filterNot { code.substring(maxOf(0, it.range.first - 4), it.range.first).endsWith("fun ") }
                .map { call -> file.nameWithExtension to code.substring(call.range.last, closing(code, call.range.last, '(', ')')) }
        }
        assertEquals("the several-picture pickers", 4, uploads.size)
        val upload = Regex("""\bupload\s*=\s*\w+\?\.takeUnless\s*\{\s*\w+\.fromEndedProcess\s*\}\?\.let\b""")
        assertEquals("uploads of a pick from before the app ended", emptyList<String>(),
            uploads.filterNot { (_, call) -> upload.containsMatchIn(call) }.map { it.first })
    }

    /** The rule finds the wallpaper as it was: the change asked for in the receiver, after the read. */
    @Test fun theRuleFindsARequestTakenAfterTheRead() {
        val earlier = """
            val pick = rememberFutaberPhotoPicker(onPicked = { image -> changes.start(scope, changes.ask(slot)) { save(image) } })
            val font = rememberToshiakiFontPicker(onSelected = { selected -> val asked = newSharedFontChange(); save(selected, asked) })
        """.trimIndent()
        assertEquals(2, asksInReceivers(earlier).size)
        val now = """
            val pick = rememberFutaberPhotoPicker(onPicked = { image -> changes.start(scope, picking) { save(image) } })
            Row(onClick = { picking = changes.ask(slot); pick() })
        """.trimIndent()
        assertEquals(0, asksInReceivers(now).size)
    }

    /** The rule finds what it is for: the shared attachment picker as it was. */
    @Test fun theRuleFindsALaunchInTheCallbackAndInWhatItCalls() {
        val earlier = """
            fun picker() {
                fun handleImageUri(uri: Uri) {
                    coroutineScope.launch { read(uri) }
                }
                val a = rememberExperienceProfileActivityResultLauncher(GetContent()) { uri, session -> uri?.let { handleImageUri(it) } }
                val b = rememberExperienceProfileActivityResultLauncher(OpenDocument()) { uri, _ -> scope.launch { read(uri) } }
            }
        """.trimIndent()
        assertEquals(2, launchesInPickerCallbacks(earlier).size)
        val now = """
            fun picker() {
                val b = rememberExperienceProfileActivityResultLauncher(OpenDocument()) { uri, _ -> reads.start { isLatest -> read(uri) } }
            }
        """.trimIndent()
        assertEquals(0, launchesInPickerCallbacks(now).size)
    }

    /** A receiver's launch on lasting work is seen as one of its own, as a scope's is. */
    @Test fun theReceiverRuleSeesALaunchOnLastingWork() {
        val code = """
            val pick = rememberCompatFontPickerLauncher(onSelected = { selected, asked -> lastingWork.launch { save(selected, asked) } })
            val folder = rememberDirectoryPickerLauncher(onDirectorySelected = { location -> lastingWork.async { record(location) }.await() })
            val read = rememberFutaberPhotoPicker(onPicked = { image -> show(image) })
        """.trimIndent()
        assertEquals(listOf(1, 2), launchesInReceivers(code))
        val callback = """
            fun picker() {
                val b = rememberExperienceProfileActivityResultLauncher(OpenDocument()) { uri, _ -> lastingWork.launch { read(uri) } }
            }
        """.trimIndent()
        assertEquals(1, launchesInPickerCallbacks(callback).size)
    }

    companion object {
        // Both launcher forms: the one with a purpose was missed at first and the rule saw no picker of it (2026-12-15).
        private val registration = Regex("""\b(?:rememberExperienceProfileActivityResultLauncher|rememberPurposeResultLauncher)\s*\(""")
        private val launch = Regex("""\b\w*([sS]cope|[wW]ork)\.(launch|async)\b""")
        private val localFunction = Regex("""\bfun\s+(\w+)\s*\(""")

        /** One entry per `scope.launch` in a picker's result callback or in a local function it calls. */
        fun launchesInPickerCallbacks(code: String): List<String> = registration.findAll(code).flatMap { match ->
            val argumentsEnd = closing(code, match.range.last, '(', ')')
            val braceStart = code.indexOf('{', argumentsEnd)
            if (braceStart < 0 || code.substring(argumentsEnd + 1, braceStart).isNotBlank()) return@flatMap emptySequence()
            val callback = code.substring(braceStart, closing(code, braceStart, '{', '}') + 1)
            val called = localFunction.findAll(code).map { it.groupValues[1] to it }
                .filter { (name, _) -> Regex("""\b$name\s*\(""").containsMatchIn(callback) }
                .map { (_, function) ->
                    val body = code.indexOf('{', function.range.last)
                    code.substring(body, closing(code, body, '{', '}') + 1)
                }
            (sequenceOf(callback) + called).flatMap { launch.findAll(it).map { found -> found.value } }
        }.toList()

        private val receiver = Regex("""\b(onImageSelected|onImagesSelected|onDirectorySelected|onPicked|onSelected)\s*=\s*\{""")
        // A launch on lasting work is a coroutine of its own too (until 2026-12-22 only a scope's was seen, so a receiver
        // moved onto lasting work dropped out of the table below unseen).
        private val anyLaunch = Regex(
            """\b\w*([sS]cope|[wW]ork)\.(launch\w*|async)\b|\blaunch(Settings\w*|Screen\w*|Compat\w*|Store\w*|Lasting\w*)\b"""
        )

        /** The line of each launch in a lambda handed to a picker as its receiver. */
        fun launchesInReceivers(code: String): List<Int> = receiver.findAll(code).flatMap { match ->
            val open = match.range.last
            val body = code.substring(open, closing(code, open, '{', '}') + 1)
            anyLaunch.findAll(body).map { code.substring(0, open + it.range.first).count { c -> c == '\n' } + 1 }
        }.toList()

        private val asking = Regex("""\.ask\s*\(|\bnewSharedFontChange\s*\(""")

        /** The line of each request taken in a lambda handed to a picker as its receiver. */
        fun asksInReceivers(code: String): List<Int> = receiver.findAll(code).flatMap { match ->
            val open = match.range.last
            val body = code.substring(open, closing(code, open, '{', '}') + 1)
            asking.findAll(body).map { code.substring(0, open + it.range.first).count { c -> c == '\n' } + 1 }
        }.toList()

        /** The person's changes of a post form asked for inside a `LaunchedEffect`, by line. */
        fun personsAsksInEffects(code: String): List<Int> = Regex("""\bLaunchedEffect\s*\(""").findAll(code).flatMap { effect ->
            val block = code.indexOf('{', closing(code, effect.range.last, '(', ')'))
            if (block < 0) emptySequence() else Regex("""\b[wW]ork\s*\.\s*ask\s*\(|\bnewPick\s*\(""")
                .findAll(code.substring(block, closing(code, block, '{', '}')))
                .map { ask -> code.substring(0, block + ask.range.first).count { it == '\n' } + 1 }
        }.toList()

        private fun closing(code: String, open: Int, opening: Char, closingChar: Char): Int {
            var depth = 0
            for (i in open until code.length) {
                when (code[i]) {
                    opening -> depth++
                    closingChar -> if (--depth == 0) return i
                }
            }
            return code.length - 1
        }
    }
}
