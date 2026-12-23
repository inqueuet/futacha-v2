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
    /** A wait that is never answered fails the test instead of hanging it (a change saved when it should be refused). */
    private companion object { const val WAIT_MILLIS = 10_000L }

    private val cut = """[{"key":"r:b:1","comment":"残る","attachmentLocator":"x/a"},{"key":"r:b:2","comm"""

    /** The drafts' own read, made into a change that keeps the stored value aside when it did not read whole. */
    private fun drafts(value: String): com.valoser.futacha.shared.classic.StoredEdit =
        { stored -> com.valoser.futacha.shared.classic.StoredRewrite.from(readFutaberDrafts(stored), value) }

    @Test
    fun readWholeOrNot() {
        val whole = com.valoser.futacha.shared.classic.StoredListRead.Whole::class
        assertTrue(whole.isInstance(readFutaberDrafts(null)))
        assertTrue(whole.isInstance(readFutaberDrafts("[]")))
        assertEquals(com.valoser.futacha.shared.classic.StoredListRead.Unreadable, readFutaberDrafts("""[{"key":"a"""))
        assertFalse(whole.isInstance(readFutaberDrafts(cut)))
        assertFalse(whole.isInstance(readFutaberDrafts("""[{"key":"a"},{"key":"b","updatedAt":"x"}]""")))
        assertTrue(whole.isInstance(readFutaberDrafts("""[{"key":"a"}]""")))

        val pasteboard = """[{"id":"1","text":"残る"},{}]"""
        assertEquals(listOf("1"), decodeFutaberPasteboard(pasteboard).map { it.id })
        assertFalse(whole.isInstance(readFutaberPasteboard(pasteboard)))
        assertTrue(whole.isInstance(readFutaberPasteboard("""[{"id":"1","text":"残る"}]""")))
    }

    @Test
    fun aChangeKeepsTheUnreadableValueAsideFirst() = runBlocking<Unit> {
        val root = Files.createTempDirectory("futacha-aside").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root)).also { it.initialize() }
        try {
            val services = FutaberMediaServices(store, null, null, null)
            val edit = futaberEditPreferenceThenAction(services, {}, emptyMap(), { _, _ -> }, com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(this))
            store.savePreference(FutaberPreferenceKeys.DRAFTS, cut)
            val saved = CompletableDeferred<Unit>()
            edit(FutaberPreferenceKeys.DRAFTS, drafts(encodeFutaberDrafts(listOf(FutaberDraft("r:b:9", comment = "新しい")))), { saved.complete(Unit) }) {}
            kotlinx.coroutines.withTimeout(WAIT_MILLIS) { saved.await() }
            assertEquals(cut, store.loadPreference(FutaberPreferenceKeys.DRAFTS + ".unreadable"))
            assertEquals(listOf("r:b:9"), decodeFutaberDrafts(store.loadPreference(FutaberPreferenceKeys.DRAFTS)).map { it.key })

            // A later change of drafts that read does not replace what was kept.
            val again = CompletableDeferred<Unit>()
            edit(FutaberPreferenceKeys.DRAFTS, drafts("[]"), { again.complete(Unit) }) {}
            kotlinx.coroutines.withTimeout(WAIT_MILLIS) { again.await() }
            assertEquals(cut, store.loadPreference(FutaberPreferenceKeys.DRAFTS + ".unreadable"))
        } finally {
            store.close()
            root.deleteRecursively()
        }
    }

    /**
     * The inputs the separate check took for whole (drafts past the count, a repeated key with other content; the
     * pasteboard past its count, a repeated id), changed through the real edits of the screen: the value as it was stored
     * is kept aside whole, so every row can be recovered, and the new value is written.
     */
    @Test
    fun rowsPastTheCountOrRepeatedAreKeptAsideByTheRealEdits() = runBlocking<Unit> {
        fun draft(i: Int, comment: String = "下書き$i") = """{"key":"r:b:$i","comment":"$comment"}"""
        fun row(i: Int, text: String = "行$i") = """{"id":"$i","text":"$text"}"""
        val cases = listOf(
            FutaberPreferenceKeys.DRAFTS to (1..FUTABER_DRAFT_MAX_COUNT + 1).joinToString(",", "[", "]") { draft(it) },
            FutaberPreferenceKeys.DRAFTS to listOf(draft(1), draft(1, "同じ鍵の別の本文")).joinToString(",", "[", "]"),
            FutaberPreferenceKeys.PASTEBOARD to (1..FUTABER_PASTEBOARD_MAX_ITEMS + 1).joinToString(",", "[", "]") { row(it) },
            FutaberPreferenceKeys.PASTEBOARD to listOf(row(1), row(1, "同じ番号の別の文")).joinToString(",", "[", "]"),
        )
        cases.forEach { (key, original) ->
            val root = Files.createTempDirectory("futacha-aside-real").toFile()
            val store = androidCompatibilityStore(JvmFileSystem(root)).also { it.initialize() }
            try {
                store.savePreference(key, original)
                val edit = futaberEditPreferenceThenAction(FutaberMediaServices(store, null, null, null), {}, emptyMap(), { _, _ -> }, com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(this))
                val saved = CompletableDeferred<Unit>()
                if (key == FutaberPreferenceKeys.DRAFTS) {
                    futaberEditDrafts(edit, onDropped = {}, onNotSaved = { saved.completeExceptionally(AssertionError("not saved")) }) { drafts ->
                        futaberUpsertDraft(drafts, FutaberDraft("r:b:new", comment = "新しい下書き"))
                    }
                    // futaberEditDrafts tells only a failure; the write is seen in the store.
                    kotlinx.coroutines.withTimeout(5_000) {
                        while (decodeFutaberDrafts(store.loadPreference(key)).none { it.key == "r:b:new" }) kotlinx.coroutines.delay(10)
                    }
                    saved.complete(Unit)
                } else {
                    val editPasteboard = futaberEditPasteboardAction({ k, change, after, notSaved -> edit(k, change, { after(); saved.complete(Unit) }, notSaved) }, null, FutaberPasteboardFiles())
                    // One goes as one comes: a full list takes no more, instead of dropping its oldest.
                    editPasteboard({ items -> listOf(FutaberPasteItem(id = "new", text = "新しい行")) + items.drop(1) }) {
                        saved.completeExceptionally(AssertionError("not saved"))
                    }
                }
                kotlinx.coroutines.withTimeout(WAIT_MILLIS) { saved.await() }
                val kept = com.valoser.futacha.shared.classic.classicUnreadableAsideKeys(key).mapNotNull { store.loadPreference(it) }
                assertEquals(listOf(original), kept, "$key: ${original.take(60)}")
            } finally {
                store.close()
                root.deleteRecursively()
            }
        }
    }

    @Test
    fun aRowThatIsNotSavedTellsItsCaller() = runBlocking<Unit> {
        val root = Files.createTempDirectory("futacha-aside-fail").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root)).also { it.initialize() }
        try {
            val edit = futaberEditPreferenceThenAction(FutaberMediaServices(store, null, null, null), {}, emptyMap(), { _, _ -> }, com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(this))
            val notSaved = CompletableDeferred<Unit>()
            // Longer than one setting may hold: the store refuses it.
            edit(FutaberPreferenceKeys.PASTEBOARD, { com.valoser.futacha.shared.classic.StoredRewrite.replacing("x".repeat(30_000)) }, {}) { notSaved.complete(Unit) }
            kotlinx.coroutines.withTimeout(WAIT_MILLIS) { notSaved.await() }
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
            val edit = futaberEditPreferenceThenAction(FutaberMediaServices(store, null, null, null), {}, emptyMap(), { _, _ -> }, com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(this))
            suspend fun change(value: String) {
                val saved = CompletableDeferred<Unit>()
                edit(FutaberPreferenceKeys.DRAFTS, drafts(value), { saved.complete(Unit) }) { saved.completeExceptionally(IllegalStateException("not saved")) }
                kotlinx.coroutines.withTimeout(WAIT_MILLIS) { saved.await() }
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
            val edit = futaberEditPreferenceThenAction(FutaberMediaServices(store, null, null, null), { told = it }, emptyMap(), { _, _ -> }, com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(this))
            val notSaved = CompletableDeferred<Unit>()
            edit(FutaberPreferenceKeys.DRAFTS, drafts("[]"), {}) { notSaved.complete(Unit) }
            kotlinx.coroutines.withTimeout(WAIT_MILLIS) { notSaved.await() }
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
            edit(FutaberPreferenceKeys.DRAFTS, drafts("[]"), { saved.complete(Unit) }) { saved.completeExceptionally(AssertionError("not saved")) }
            kotlinx.coroutines.withTimeout(WAIT_MILLIS) { saved.await() }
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
        val writer = FtutterPreferenceWriter(com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(this), { stored[it] }, { k, v -> stored[k] = v; if (k == FtutterKeys.DRAFTS) done.complete(Unit) }, onFailure = { _, _ -> })
        writer.edit(FtutterKeys.DRAFTS) { com.valoser.futacha.shared.classic.StoredRewrite.from(com.valoser.futacha.shared.ui.ftutter.readFtutterDrafts(it), """{"res:c":{"comment":"新しい"}}""") }
        kotlinx.coroutines.withTimeout(WAIT_MILLIS) { done.await() }
        assertTrue(stored.getValue(FtutterKeys.DRAFTS + ".unreadable").startsWith("""{"res:a""""))
        assertEquals(setOf("res:c"), parseFtutterDrafts(stored[FtutterKeys.DRAFTS]).keys)
    }
}
