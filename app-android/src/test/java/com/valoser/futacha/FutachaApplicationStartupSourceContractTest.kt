package com.valoser.futacha

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** What Application.onCreate does in which process, read from its source (an Application cannot start in a unit test). */
class FutachaApplicationStartupSourceContractTest {
    private val onCreate = File("src/main/java/com/valoser/futacha/FutachaApplication.kt").readText()
        .substringAfter("override fun onCreate() {")

    // Audit 69: the version was read twice, and the posting approval was set up in the light AI process as well.
    @Test
    fun theLightAiProcessReadsTheVersionOnceAndSetsUpNoPostingApproval() {
        // Since a later re-audit the version is the build's constant: PackageManager is not asked at all (it was on
        // the main thread at every start), and the constant is read once.
        assertEquals(0, Regex("""getPackageInfo\(""").findAll(onCreate).count())
        assertEquals(1, Regex("""BuildConfig\.VERSION_NAME""").findAll(onCreate).count())
        val lightReturn = onCreate.indexOf("if (isLightweightWorkerProcess())")
        val approval = onCreate.indexOf("installAndroidAimogeAuth(")
        assertTrue("the light-process return was not found", lightReturn >= 0)
        assertTrue("the approval is set up before the light process returns", approval > lightReturn)
    }

    // 12-6: the shared module's install(applicationContext) group moved to a Hilt class. Every process still runs it,
    // once, right after Hilt injected the Application and before anything reads a store, in the order onCreate had.
    @Test
    fun theContextHoldersAreInstalledInEveryProcessBeforeTheStoresInTheirOldOrder() {
        val install = onCreate.indexOf("platformContextInstallsProvider.get().installAll()")
        assertTrue("the Hilt install group is not called from onCreate", install >= 0)
        assertEquals(1, Regex("""installAll\(\)""").findAll(onCreate).count())
        assertTrue("installed before Hilt injected", install > onCreate.indexOf("super.onCreate()"))
        assertTrue("installed after the light-process return", install < onCreate.indexOf("if (isLightweightWorkerProcess())"))
        assertTrue("installed after a store was read", install < onCreate.indexOf("experienceProfileStoreProvider.get()"))
        val group = File("src/main/java/com/valoser/futacha/di/PlatformContextInstalls.kt").readText()
            .substringAfter("fun installAll() {")
        val positions = listOf(
            "initializeAndroidPersistentLogging(",
            "initializeAndroidThreadSavePlatformProtection(",
            "initializeCompatPostPlatformContext(",
            "AutoSaveNetworkPolicy.install(",
            "AutoSaveStoragePolicy.install(",
            "AndroidPhotoLibrary.install(",
            "AndroidImageClipboard.install("
        ).map { call -> group.indexOf(call).also { assertTrue("$call is missing", it >= 0) } }
        assertEquals(positions.sorted(), positions)
        listOf("AutoSaveNetworkPolicy.install(", "AndroidImageClipboard.install(", "initializeAndroidPersistentLogging(")
            .forEach { call -> assertTrue("$call is still in onCreate", !onCreate.contains(call)) }
    }
}
