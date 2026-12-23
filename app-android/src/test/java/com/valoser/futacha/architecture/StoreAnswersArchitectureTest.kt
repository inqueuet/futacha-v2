package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How the shared store answers what a person asked for. The settings' storage gives its failures as `StorageException`,
 * so a `catch (IOException)` around one of its reads takes nothing (the reset of a damaged list ended the app from its own
 * button). And only the changes nobody asked for may pass over a history that cannot be read now: a restore that did not
 * reach the other modes said it had.
 */
class StoreAnswersArchitectureTest {
    private val store by lazy { ProductionCode.files.filter { "/shared/src/main/kotlin/state/App" in it.path } }

    private fun catchesOnlyIo(code: String) = Regex("""catch\s*\(\s*(?:@\w+(?:\([^)]*\))?\s*)?\w+\s*:\s*(?:java\.io\.|okio\.)?IOException""").findAll(code).count()

    @Test fun theStoreCatchesWhatItsStorageThrows() {
        assertTrue("the store's files", store.size >= 8)
        val found = store.filter { catchesOnlyIo(blankCommentsAndStrings(it.text)) > 0 }.map { it.nameWithExtension }
        assertEquals("the storage's failure is a StorageException", emptyList<String>(), found)
        assertEquals(1, catchesOnlyIo("try { read() } catch (failure: java.io.IOException) { return false }"))
        assertEquals(0, catchesOnlyIo("try { read() } catch (failure: Exception) { return false }"))
    }

    @Test fun onlyAChangeNobodyAskedForPassesOverAnUnreadableHistory() {
        val code = blankCommentsAndStrings(store.single { it.nameWithExtension == "AppStateStore.kt" }.text)
        val users = Regex("""\)\.throwIfRefused\(\)""").findAll(code)
            .map { code.substring(0, it.range.first).substringAfterLast("fun ").substringBefore('(') }.toSet()
        assertEquals(setOf("updateHistory", "mergeHistoryEntries", "updateHistoryScrollPositionImmediately", "performHistoryScrollPositionImmediateUpdate"), users)
    }
}
