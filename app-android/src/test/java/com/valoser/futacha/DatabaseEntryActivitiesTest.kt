package com.valoser.futacha

import com.valoser.futacha.shared.state.room.compat.CompatDatabases
import com.valoser.futacha.shared.state.room.compat.CompatMigrationProgress
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 12-S1 (design part 2, 1-4 and 1-5): the app's other entry points while the data cannot be opened, the "準備中"
 * decision, the stop screen's restore and the daily backup's start. Activities are checked from their source and the
 * manifest (a plain unit test cannot start them); the decisions are called directly.
 */
class DatabaseEntryActivitiesTest {
    private fun source(name: String) = File("src/main/java/com/valoser/futacha/$name").readText()
    private val manifest = File("src/main/AndroidManifest.xml").readText()

    @Test fun aShareOrLinkIsDroppedOnlyWhileTheDataIsStopped() {
        assertTrue(externalIntentDropped(CompatDatabases.Status.Stopped("corrupt", "/x")))
        assertFalse(externalIntentDropped(CompatDatabases.Status.Opening))
        assertFalse(externalIntentDropped(CompatDatabases.Status.Open(onRoom = true, legacyReason = null)))
        assertFalse(externalIntentDropped(CompatDatabases.Status.Failed("io")))
        val onCreate = source("ExternalIntentActivity.kt").substringAfter("override fun onCreate(").substringBefore("\n    }")
        val check = onCreate.indexOf("externalIntentDropped(CompatDatabases.status(applicationContext).value)")
        assertTrue("ExternalIntentActivity checks the data before forwarding", check >= 0)
        assertTrue(onCreate.indexOf("bringStopScreenForward()") > check && onCreate.indexOf("forwardToMainTask(intent)") > check)
        assertTrue(onCreate.trimEnd().endsWith("finish()"))
    }

    @Test fun theApprovalReturnReachesOnlyTheSecretStoreThenMainActivity() {
        // No store in any Activity but MainActivity: architecture/EntryActivitiesArchitectureTest (every Activity, on the
        // syntax tree; it replaced the list of three file names here).
        // The approval return reaches only the secret store, then brings MainActivity (and its stop screen) forward.
        val callback = source("AimogeAuthCallbackActivity.kt")
        assertTrue(callback.contains("AimogeAuthRegistry.auth?.handleReturn(address)"))
        assertTrue(callback.contains("Intent(this, MainActivity::class.java)"))
    }

    @Test fun everyLauncherAliasAndTheOnlyOtherWindowedEntryLeadToTheStopScreenOrToNoStore() {
        val aliases = Regex("""<activity-alias[\s\S]*?</activity-alias>""").findAll(manifest).map { it.value }.toList()
        assertEquals(4, aliases.size)
        aliases.forEach { assertTrue(it, it.contains("android:targetActivity=\".MainActivity\"")) }
        val activities = Regex("""<activity\s[\s\S]*?android:name="([^"]+)"""").findAll(manifest).map { it.groupValues[1] }.toSet()
        assertEquals(setOf(".MainActivity", ".AimogeAuthCallbackActivity", ".ExternalIntentActivity", ".SavedHtmlViewerActivity"), activities)
        // MainActivity: the stop screen comes before any mode is composed.
        val content = source("MainActivity.kt").substringAfter("setContent {")
        val stop = content.indexOf("DatabaseStopScreen(")
        val preparing = content.indexOf("DatabasePreparingScreen(")
        val modes = content.indexOf("val profileStore = remember(app)")
        assertTrue(stop in 0 until preparing && preparing < modes)
    }

    @Test fun preparingIsShownOnlyForAMoveThatRanLongerThanOneSecond() {
        val progress = CompatMigrationProgress(CompatMigrationProgress.Step.COPY, startedAtUptimeMillis = 5_000L)
        val opening = CompatDatabases.Status.Opening
        assertFalse(showsDatabasePreparing(opening, null, 9_000L))
        assertFalse(showsDatabasePreparing(opening, progress, 5_999L))
        assertTrue(showsDatabasePreparing(opening, progress, 6_000L))
        assertFalse(showsDatabasePreparing(CompatDatabases.Status.Open(onRoom = true, legacyReason = null), progress, 9_000L))
        assertFalse(showsDatabasePreparing(CompatDatabases.Status.Stopped("x", null), progress, 9_000L))
    }

    @Test fun theStopScreenRestoresOnlyAfterTheWarningAndThenOpensAgain() {
        val screen = source("DatabaseStopScreen.kt")
        assertFalse("the placeholder is gone", screen.contains("（準備中）"))
        assertTrue(screen.contains("onClick = { confirming = restoreSource }"))
        assertTrue(screen.contains("CompatDatabaseRestore.warning(source)"))
        assertTrue(screen.contains("onClick = { confirming = null; onRestore(source) }"))
        val main = source("MainActivity.kt")
        val restore = main.indexOf("CompatDatabases.restore(applicationContext, source)")
        assertTrue(restore >= 0 && main.indexOf("if (restored) retryOpening()") > restore)
    }

    /** P12-15: with the app lock on, the restore waits for the lock; a password that cannot be read restores nothing. */
    @Test fun theStopScreenRestoreAsksForTheAppLockFirst() {
        val main = source("MainActivity.kt")
        val onRestore = main.indexOf("onRestore = { source ->")
        assertTrue(onRestore >= 0)
        val press = main.substring(onRestore, main.indexOf("return@setContent", onRestore))
        // Gemini 12-07 M-02: no store restores nothing either, a cancelled read is not a failure, one press at a time.
        assertTrue(press.contains("checkNotNull(lockStore) { \"no app state store\" }.appLockPasswordHash.first()"))
        assertTrue(press.contains("catch (cancelled: kotlinx.coroutines.CancellationException) {\n                                throw cancelled"))
        assertTrue(press.contains("if (!restoreChecking && !databaseRetrying) {\n                        restoreChecking = true"))
        // Cleared however the check ends, also when it is cancelled before it starts (launchAlwaysCleaning).
        assertTrue(press.contains("lifecycleScope.launchAlwaysCleaning(cleanUp = { restoreChecking = false }) {"))
        assertTrue(press.contains("restoreAwaitingUnlock = source to hash else runRestore(source)"))
        assertTrue("a failed read returns before restoring", press.indexOf("return@launchAlwaysCleaning") in 0 until press.indexOf("runRestore(source)"))
        assertFalse("the press itself never restores directly", press.contains("CompatDatabases.restore("))
        // Gemini 12-07 r2 R2-M11: 再試行 waits too while 控えから戻す reads the lock.
        val retry = main.substring(main.indexOf("onRetry = {", main.indexOf("var restoreChecking")), main.indexOf("restoreSource = restoreSource,"))
        assertTrue(retry.indexOf("if (!restoreChecking && !databaseRetrying) {") in 0 until retry.indexOf("retryOpening()"))
        val lock = main.indexOf("DatabaseStopLockScreen(")
        assertTrue("in the stop screen's theme", main.lastIndexOf("DatabaseStopLockFrame {", lock) in main.lastIndexOf("if (awaiting != null", lock) until lock)
        val lockScreen = java.io.File("../shared/src/main/kotlin/ui/DatabaseStopLock.kt").readText()
        assertTrue(lockScreen.contains("onMigrateLegacyHash = { password, hash -> val _ = stateStore.migrateAppLockPasswordHash(password, hash) }"))
        assertTrue(lock in 0 until main.indexOf("DatabaseStopScreen(\n", lock))
        assertTrue(main.substring(lock, main.indexOf("return@setContent", lock)).contains("onUnlocked = {\n                            restoreAwaitingUnlock = null\n                            runRestore(awaiting.first)"))
    }

    @Test fun theDailyBackupStartsOnlyAfterTheGateOpened() {
        val app = source("FutachaApplication.kt")
        val start = app.indexOf("databases.status(applicationContext).first {")
        val backup = app.indexOf("compatibilityStore.backUpUserDataIfDue(databases.backupDirectory(applicationContext))")
        assertTrue(start >= 0 && backup > start)
        // A-2 / P12-20: it waits for Open itself, so a stop answered in the same process still gets its backup.
        assertTrue(app.substring(start, backup).contains("it is com.valoser.futacha.shared.state.room.compat.CompatDatabases.Status.Open"))
        assertFalse(app.substring(start, backup).contains("return@launch"))
        assertTrue(app.substring(start, backup).contains("delay(STARTUP_DATABASE_BACKUP_DELAY_MILLIS)"))
    }

    @Test fun backgroundWorkWaitsAMinuteForAFirstStartsMove() {
        assertEquals(60_000L, CompatDatabases.BACKGROUND_WAIT_MILLIS)
    }

    // Gemini 12-07 r2 Low: a failed retry saved across a killed process restarted the next process once more.
    @Test fun aSavedFailedRetryCountsOnlyInTheProcessItHappenedIn() {
        val main = source("MainActivity.kt")
        assertTrue(main.contains("val databaseRetryFailed = databaseRetryFailedIn == DATABASE_RETRY_PROCESS_TOKEN"))
        assertTrue(main.contains("databaseRetryFailedIn = DATABASE_RETRY_PROCESS_TOKEN"))
        assertFalse(main.contains("databaseRetryFailed = true"))
        assertTrue(DATABASE_RETRY_PROCESS_TOKEN.isNotEmpty())
    }
}
