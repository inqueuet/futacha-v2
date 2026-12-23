package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A name made from the clock is only a hint, never an owner: two saves in one millisecond, or a clock set back or fixed,
 * give the same name. The wallpaper of ふたばー風 was written under `<slot>-<time>.<ext>` with a replacing write, so a new
 * picture could take the place of the stored one, and the clean-up of a failed save then removed it. A rescued copy and a
 * kept delete backup had the same shape.
 *
 * Every string that holds a clock reading (`currentTimeMillis()`, `toEpochMilliseconds()`, `nowMillis()`), or a time
 * handed in as `nowMillis` or `nowEpochMillis` (the restore's files set aside were named that way, unseen), is in the
 * table below with what makes it safe. A file made under it is made only where none is: the file named as making it
 * calls one of [NEW_FILE_CALL]. The rest say why the name never names a file that could be replaced.
 */
class TimeNamedFileArchitectureTest {
    private val files get() = ProductionCode.files

    /** What makes a name safe; [madeIn] is the file whose code makes the file as a new one (checked), null when no file is made. */
    private class Safe(val why: String, val madeIn: String? = null)

    private companion object {
        /** "<file>: <the string literal>" → what makes it safe. */
        val TABLE = mapOf(
            "FutaberWallpaper.kt: \${slot.id}-\${nowMillis()}" to Safe("the picture is written by writeNewFile", "FutaberWallpaper.kt"),
            "ChosenDocumentAndroid.kt: \$name-\${System.currentTimeMillis()}" to
                Safe("the rescued copy is made by LocalNewFile.write", "ChosenDocumentAndroid.kt"),
            "EditedVideo.kt: edited-\$nowMillis" to
                Safe("the encoder's file is made empty by LocalNewFile.reserve first", "EditedVideo.kt"),
            "SavedThreadRepository.kt: \$indexRelativePath.\${Clock.System.now().toEpochMilliseconds()}\$OPERATION_BACKUP_THREAD_DELETE_SUFFIX" to
                Safe("a kept delete backup is written by writeNewDeleteBackup", "SavedThreadRepositoryDeletionSupport.kt"),
            "SavedThreadRepository.kt: \$indexRelativePath.\${Clock.System.now().toEpochMilliseconds()}\$OPERATION_BACKUP_ALL_DELETE_SUFFIX" to
                Safe("a kept delete backup is written by writeNewDeleteBackup", "SavedThreadRepositoryDeletionSupport.kt"),
            "SetAsideOnCorruptionOpenHelperFactory.kt: \${nowMillis()}-" to
                Safe("set aside under a free prefix (LocalNewFile.freePrefix) and moved with LocalNewFile.moveIfAbsent", "SetAsideOnCorruptionOpenHelperFactory.kt"),
            "CompatDatabaseOpener.kt: \${file.name}-before-restore-\${nowMillis()}" to
                Safe("set aside under a free prefix (LocalNewFile.freePrefix)", "CompatDatabaseOpener.kt"),
            "ChosenDocumentReplace.kt: kept-\${System.currentTimeMillis()}-\${kotlin.random.Random.nextLong().toULong().toString(36)}" to
                Safe("an id whose first copy is made only where none is (KeptNameTakenException), a taken id is never dropped", "ChosenDocumentAndroid.kt"),
            "ToshiakiPostPlatformActions.kt: tegaki-\${System.currentTimeMillis()}.png" to
                Safe("the name an attachment is sent under; the bytes stay in memory"),
            "ImageEditSession.kt: edited-\${Clock.System.now().toEpochMilliseconds()}-\${Random.nextInt(0, Int.MAX_VALUE).toString(36)}.jpg" to
                Safe("the name an edited picture is shown and sent under; it is saved by writeNewFile (ImageEditOutput.kt)"),
            "VideoEditSource.kt: \${Clock.System.now().toEpochMilliseconds()}-\${Random.nextLong().toULong().toString(36)}" to
                Safe("a folder of its own per opened video in the app's cache, with 64 random bits beside the time"),
            "PhoneCommandClient.kt: wear-\${System.currentTimeMillis()}-\$sequence" to Safe("a command's id sent to the phone, no file"),
            "ToshiakiPostRow.kt: Failed post=\${post.postNo} attempt=\$completedPreviewRetries elapsedMs=\${Clock.System.now().toEpochMilliseconds() - requestStartedAtEpochMillis} url=\$previewUrl" to
                Safe("a log line, no file"),
            "PreferencesCorruptionRecovery.jvm.kt: \${file.name}\$CORRUPT_BACKUP_INFIX\$nowMillis" to
                Safe("the copy of a damaged settings file, under a free name", "PreferencesCorruptionRecovery.jvm.kt"),
            "CompatDatabaseRestore.kt: \${database.name}-before-restore-\$nowMillis" to
                Safe("set aside under a free prefix", "CompatDatabaseRestore.kt"),
            "CompatDatabaseRestore.kt: \${asideSafe(relative)}-before-restore-\$nowMillis" to
                Safe("set aside under a free name", "CompatDatabaseRestore.kt"),
            "ClassicDatabaseDowngrade.kt: \${databaseFile.name}.newer-v\$version-\$nowMillis" to
                Safe("each file is moved only where none is; a taken name moves nothing and fails"),
            "FileReplaceSupport.kt: .\$fileName.partial-t\$nowEpochMillis-\$random" to
                Safe("a hidden name with random letters beside the time, which only tells its age"),
            "EditSessionFiles.kt: \$nowMillis-\${kotlin.uuid.Uuid.random()}" to
                Safe("a random id beside the time, which only tells its age"),
            "ClassicClosedTabRecord.kt: close-\$nowEpochMillis-\${tabs.joinToString(" to
                Safe("the id of a record of closed tabs, no file"),
            "ToshiakiImageSearch.kt: \$GOOGLE_LENS_UPLOAD_ENDPOINT?ep=cntpubb&hl=ja&re=df&s=4&st=\$nowEpochMillis" to
                Safe("an address, no file"),
            "ToshiakiUpsUpload.kt: \${attachment.fileName}:\$nowEpochMillis:\$tokenNonce" to
                Safe("hashed with a random number into an upload token, no file"),
        )

        /** The calls that make a file only where none is. */
        val NEW_FILE_CALL = Regex("""\b(writeNewFile|LocalNewFile\.(write|reserve|freePrefix|moveIfAbsent)|writeNewDeleteBackup|StandardOpenOption\.CREATE_NEW)\b""")
    }

    /** Each string literal that holds a clock reading, as "<file>: <the literal>". */
    private val sites by lazy {
        val clock = Regex("""\$\{[^}]*(?:currentTimeMillis\(\)|toEpochMilliseconds\(\)|nowMillis\(\))|\$\{?(?:nowMillis|nowEpochMillis)\b""")
        files.flatMap { file ->
            file.text.lines().filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") }.flatMap { line ->
                Regex(""""([^"\n]*)"""").findAll(line).map { it.groupValues[1] }.filter { clock.containsMatchIn(it) }
                    .map { "${file.nameWithExtension}: $it" }.toList()
            }
        }.toSet()
    }

    @Test fun theSitesAreFound() {
        assertTrue("the sites: $sites", sites.size >= 5)
    }

    @Test fun everyNameMadeFromTheClockIsInTheTable() {
        assertEquals(
            "strings holding a clock reading that are not in the table (make the file as a new file, or say why the name is safe)",
            emptyList<String>(), (sites - TABLE.keys).sorted(),
        )
        assertEquals("table rows that no longer match code", emptyList<String>(), (TABLE.keys - sites).sorted())
    }

    @Test fun aSiteSaidToMakeANewFileDoesSo() {
        val offenders = TABLE.values.mapNotNull { it.madeIn }.distinct().filterNot { name ->
            NEW_FILE_CALL.containsMatchIn(files.single { it.nameWithExtension == name }.text.lines().filterNot { it.trimStart().startsWith("//") }.joinToString("\n"))
        }
        assertEquals("files said to make a new file that do not", emptyList<String>(), offenders)
    }
}
