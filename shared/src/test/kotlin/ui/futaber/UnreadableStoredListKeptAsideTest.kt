package com.valoser.futacha.shared.ui.futaber

import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.classic.futaber.FutaberPreferenceKeys
import com.valoser.futacha.shared.classic.ftutter.FtutterKeys
import com.valoser.futacha.shared.repository.InMemoryFileSystem
import com.valoser.futacha.shared.ui.ftutter.FtutterPreferenceWriter
import com.valoser.futacha.shared.ui.ftutter.parseFtutterDrafts
import com.valoser.futacha.shared.util.JvmFileSystem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Stored drafts and pasteboard rows that do not read whole: what reads is kept, the stored value is kept aside before
 * the next change writes over it, and no draft file is swept while the drafts do not read. A stored list that is empty
 * or reads is changed and swept as before. A pasteboard picture whose row could not be saved is deleted again.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class UnreadableStoredListKeptAsideTest {
    private val cut = """[{"key":"r:b:1","comment":"残る","attachmentLocator":"x/a"},{"key":"r:b:2","comm"""

    @Test
    fun readWholeOrNot() {
        assertTrue(futaberDraftsReadWhole(null))
        assertTrue(futaberDraftsReadWhole("[]"))
        assertFalse(futaberDraftsReadWhole(cut))
        assertFalse(futaberDraftsReadWhole("""[{"key":"a"},{"key":"b","updatedAt":"x"}]"""))
        assertFalse(futaberStoredListUnreadable(FutaberPreferenceKeys.DRAFTS, """[{"key":"a"}]"""))
        assertTrue(futaberStoredListUnreadable(FutaberPreferenceKeys.DRAFTS, cut))

        val pasteboard = """[{"id":"1","text":"残る"},{}]"""
        assertEquals(listOf("1"), decodeFutaberPasteboard(pasteboard).map { it.id })
        assertFalse(futaberPasteboardReadsWhole(pasteboard))
        assertTrue(futaberPasteboardReadsWhole("""[{"id":"1","text":"残る"}]"""))
    }

    @Test
    fun aChangeKeepsTheUnreadableValueAsideFirst() = runBlocking<Unit> {
        val root = Files.createTempDirectory("futacha-aside").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root)).also { it.initialize() }
        try {
            val services = FutaberMediaServices(store, null, null, null)
            val edit = futaberEditPreferenceThenAction(services, {}, Mutex(), emptyMap(), { _, _ -> }, this)
            store.savePreference(FutaberPreferenceKeys.DRAFTS, cut)
            val saved = CompletableDeferred<Unit>()
            edit(FutaberPreferenceKeys.DRAFTS, { encodeFutaberDrafts(listOf(FutaberDraft("r:b:9", comment = "新しい"))) }, { saved.complete(Unit) }) {}
            saved.await()
            assertEquals(cut, store.loadPreference(FutaberPreferenceKeys.DRAFTS + ".unreadable"))
            assertEquals(listOf("r:b:9"), decodeFutaberDrafts(store.loadPreference(FutaberPreferenceKeys.DRAFTS)).map { it.key })

            // A later change of drafts that read does not replace what was kept.
            val again = CompletableDeferred<Unit>()
            edit(FutaberPreferenceKeys.DRAFTS, { "[]" }, { again.complete(Unit) }) {}
            again.await()
            assertEquals(cut, store.loadPreference(FutaberPreferenceKeys.DRAFTS + ".unreadable"))
        } finally {
            store.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun aRowThatIsNotSavedTellsItsCaller() = runBlocking<Unit> {
        val root = Files.createTempDirectory("futacha-aside-fail").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root)).also { it.initialize() }
        try {
            val edit = futaberEditPreferenceThenAction(FutaberMediaServices(store, null, null, null), {}, Mutex(), emptyMap(), { _, _ -> }, this)
            val notSaved = CompletableDeferred<Unit>()
            // Longer than one setting may hold: the store refuses it.
            edit(FutaberPreferenceKeys.PASTEBOARD, { "x".repeat(30_000) }, {}) { notSaved.complete(Unit) }
            notSaved.await()
        } finally {
            store.close()
            root.deleteRecursively()
        }
    }

    /** Broken, changed, another draft broken, changed: both broken values are kept, and nothing is swept meanwhile. */
    @Test
    fun aSecondBreakIsKeptTooAndTheSweepWaits() = runBlocking<Unit> {
        val root = Files.createTempDirectory("futacha-aside-twice").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root)).also { it.initialize() }
        try {
            val edit = futaberEditPreferenceThenAction(FutaberMediaServices(store, null, null, null), {}, Mutex(), emptyMap(), { _, _ -> }, this)
            suspend fun change(value: String) {
                val saved = CompletableDeferred<Unit>()
                edit(FutaberPreferenceKeys.DRAFTS, { value }, { saved.complete(Unit) }) { saved.completeExceptionally(IllegalStateException("not saved")) }
                saved.await()
            }
            val first = cut
            val second = """[{"key":"r:b:7","comment":"別","attachmentLocator":"x/b"},{"""
            store.savePreference(FutaberPreferenceKeys.DRAFTS, first)
            change("[]")
            store.savePreference(FutaberPreferenceKeys.DRAFTS, second)
            change("[]")
            val kept = com.valoser.futacha.shared.classic.classicUnreadableAsideKeys(FutaberPreferenceKeys.DRAFTS).mapNotNull { store.loadPreference(it) }
            assertEquals(listOf(first, second), kept)

            // The drafts read now, but values are kept aside: the files they may name are not swept.
            assertFalse(futaberDraftSweepAllowed("[]", store::loadPreference))
            // Once none is kept (and the drafts read), the sweep goes on again.
            val nothingKept = emptyMap<String, String>()
            assertTrue(futaberDraftSweepAllowed("[]") { nothingKept[it] })
            assertFalse(futaberDraftSweepAllowed(cut) { nothingKept[it] })
        } finally {
            store.close()
            root.deleteRecursively()
        }
    }

    /** With every slot holding another broken value, the change is refused (and told), so no broken value is lost. */
    @Test
    fun withEverySlotTakenTheChangeIsRefused() = runBlocking<Unit> {
        val root = Files.createTempDirectory("futacha-aside-full").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root)).also { it.initialize() }
        try {
            com.valoser.futacha.shared.classic.classicUnreadableAsideKeys(FutaberPreferenceKeys.DRAFTS).forEachIndexed { n, slot ->
                store.savePreference(slot, "[{\"key\":\"$n\"},{")
            }
            store.savePreference(FutaberPreferenceKeys.DRAFTS, cut)
            var told: String? = null
            val edit = futaberEditPreferenceThenAction(FutaberMediaServices(store, null, null, null), { told = it }, Mutex(), emptyMap(), { _, _ -> }, this)
            val notSaved = CompletableDeferred<Unit>()
            edit(FutaberPreferenceKeys.DRAFTS, { "[]" }, {}) { notSaved.complete(Unit) }
            notSaved.await()
            // Told why (not "check the free space": the device is not full) and where to look.
            assertEquals(FUTABER_UNREADABLE_ASIDE_FULL_NOTICE, told)
            assertEquals(cut, store.loadPreference(FutaberPreferenceKeys.DRAFTS))

            // The settings list them; once the user lets them go the list is saved again (the value it had is kept aside first).
            val kept = com.valoser.futacha.shared.classic.classicUnreadableAsideValues(store::loadPreference)
            assertEquals(com.valoser.futacha.shared.classic.CLASSIC_UNREADABLE_ASIDE_SLOTS, kept.size)
            assertTrue(com.valoser.futacha.shared.classic.classicUnreadableAsideText(kept).contains("[{\"key\":\"0\"},{"))
            // A value taken again after the list was shown is not removed with the others.
            val replaced = kept.first()
            store.savePreference(replaced.key, "新しく控えた値")
            assertFalse(com.valoser.futacha.shared.classic.classicForgetUnreadableAside(store, kept))
            assertEquals("新しく控えた値", store.loadPreference(replaced.key))
            assertEquals(1, com.valoser.futacha.shared.classic.classicUnreadableAsideValues(store::loadPreference).size)
            // Shown again and confirmed, it goes too; a key that is not a kept value is never removed.
            store.savePreference(FutaberPreferenceKeys.THEME, "dark")
            val again = com.valoser.futacha.shared.classic.classicUnreadableAsideValues(store::loadPreference)
            assertTrue(com.valoser.futacha.shared.classic.classicForgetUnreadableAside(
                store, again + com.valoser.futacha.shared.classic.ClassicUnreadableAsideValue(FutaberPreferenceKeys.THEME, "dark")
            ))
            assertEquals("dark", store.loadPreference(FutaberPreferenceKeys.THEME))
            assertTrue(com.valoser.futacha.shared.classic.classicUnreadableAsideValues(store::loadPreference).isEmpty())
            val saved = CompletableDeferred<Unit>()
            edit(FutaberPreferenceKeys.DRAFTS, { "[]" }, { saved.complete(Unit) }) { saved.completeExceptionally(AssertionError("not saved")) }
            saved.await()
            assertEquals("[]", store.loadPreference(FutaberPreferenceKeys.DRAFTS))
            assertEquals(cut, store.loadPreference(FutaberPreferenceKeys.DRAFTS + ".unreadable"))
        } finally {
            store.close()
            root.deleteRecursively()
        }
    }

    /** What is kept aside is this device's unsent text: never written into a settings backup, never taken from one. */
    @Test
    fun keptValuesStayOutOfBackups() {
        val lists = com.valoser.futacha.shared.classic.CLASSIC_UNREADABLE_ASIDE_SOURCE_KEYS
        val kept = lists.flatMap { com.valoser.futacha.shared.classic.classicUnreadableAsideKeys(it) }.associateWith { "未送信の本文" }
        val ordinary = mapOf(FutaberPreferenceKeys.THEME to "dark", "compat.ftutter.fontSize" to "14")
        val all = ordinary + lists.associateWith { "[]" } + kept
        assertEquals(ordinary, com.valoser.futacha.shared.classic.classicBackupExportPreferences(all))
        assertEquals(ordinary, com.valoser.futacha.shared.classic.classicBackupRestorePreferences(all))
    }

    @Test
    fun ftutterKeepsUnreadableDraftsAsideToo() = runBlocking<Unit> {
        val stored = mutableMapOf(FtutterKeys.DRAFTS to """{"res:a":{"comment":"残る"},"res:b":{"comm""")
        val done = CompletableDeferred<Unit>()
        val writer = FtutterPreferenceWriter(this, { stored[it] }, { k, v -> stored[k] = v; if (k == FtutterKeys.DRAFTS) done.complete(Unit) }, { _, _ -> })
        writer.edit(FtutterKeys.DRAFTS) { """{"res:c":{"comment":"新しい"}}""" }
        done.await()
        assertTrue(stored.getValue(FtutterKeys.DRAFTS + ".unreadable").startsWith("""{"res:a""""))
        assertEquals(setOf("res:c"), parseFtutterDrafts(stored[FtutterKeys.DRAFTS]).keys)
    }
}
