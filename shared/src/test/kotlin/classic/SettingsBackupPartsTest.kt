package com.valoser.futacha.shared.classic

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Each of the two files the person saves on their own is taken out of the store's data before its size is checked:
 * a large part of the other file never stops it or drops its tab marks. Both used to be split from the whole store
 * encoded once under the 2 MiB limit.
 */
class SettingsBackupPartsTest {
    private val board = ClassicBoard("may-b", "虹裏", "https://may.2chan.net/b/", "https://may.2chan.net/b/", 0)
    private val tab = ClassicTab(com.valoser.futacha.shared.site.compatTabKey("https://may.2chan.net/b/res/1.htm"), "https://may.2chan.net/b/res/1.htm", "https://may.2chan.net/b/res/1.htm", board.key, board.name,
        "1", "スレ", insertedAtEpochMillis = 1L, contentUpdatedAtEpochMillis = 1L)
    private val marks = listOf(ClassicSharedTabView(tab.key, "futaber", 0, 1L))

    /** NG rules big enough that the whole store no longer fits (one side large). */
    private fun manyNg(totalBytes: Int): List<ClassicNgRule> {
        val each = 9_000
        return (0 until totalBytes / (each * 3) + 1).map { i ->
            val value = "ん".repeat(each - 8) + i.toString().padStart(8, '0')
            ClassicNgRule("ng-$i", ClassicNgKind.CATALOG_WORD, board.key, value, 1L)
        }
    }

    /** Settings big enough that the whole store no longer fits (the other side large). */
    private fun manySettings(totalBytes: Int): Map<String, String> {
        val each = 15_000
        return (0 until totalBytes / (each * 3) + 1).associate { i -> "compat.catalog.試験$i" to "ん".repeat(each) }
    }

    private fun backup(preferences: Map<String, String> = emptyMap(), ngRules: List<ClassicNgRule> = emptyList()) =
        ClassicSettingsBackup(
            exportedAtEpochMillis = 1L,
            boards = listOf(board),
            tabs = listOf(tab),
            tabViews = marks,
            preferences = mapOf(CLASSIC_WATCH_RULES_KEY to encodeValidCompatWatchRules(listOf(ClassicWatchRule("猫")))) + preferences,
            ngRules = ngRules,
        )

    @Test fun aLargeWatchAndNgFileNeverStopsTheSettingsFileOrDropsItsMarks() {
        val all = backup(ngRules = manyNg(MAX_COMPAT_SETTINGS_BACKUP_BYTES + 1))
        assertFailsWith<IllegalArgumentException>("the whole store is over the limit") { encodeCompatSettingsBackup(all.withoutMarksForTest()) }
        val settings = decodeCompatSettingsBackup(encodeSettingsBackupPart(all, SettingsBackupPart.SETTINGS).payload)
        assertEquals(marks, settings.tabViews, "the marks stay")
        assertEquals(listOf(tab.key), settings.tabs.map { it.key })
        assertTrue(settings.ngRules.isEmpty())
    }

    @Test fun largeSettingsNeverStopTheWatchAndNgFile() {
        val all = backup(preferences = manySettings(MAX_COMPAT_SETTINGS_BACKUP_BYTES + 1), ngRules = manyNg(60_000).take(2))
        assertFailsWith<IllegalArgumentException> { encodeSettingsBackupPart(all, SettingsBackupPart.SETTINGS) }
        val watch = decodeCompatWatchNgBackup(encodeSettingsBackupPart(all, SettingsBackupPart.WATCH_AND_NG).payload)
        assertEquals(listOf("猫"), watchRulesToShow(watch.preferences).map { it.word })
        assertEquals(2, watch.ngRules.size)
    }

    /**
     * One byte below the limit and exactly at it, each part is made and its own restore reads all of it back; one byte
     * above, it is refused while it is made (a file its own restore refuses would be found out only when it is needed).
     */
    @Test fun eachPartIsMadeUpToTheLimitItsOwnRestoreReads() {
        for (part in SettingsBackupPart.entries) {
            for (extra in listOf(-1, 0)) {
                val all = filledTo(part, MAX_COMPAT_SETTINGS_BACKUP_BYTES + extra)
                val payload = encodeSettingsBackupPart(all, part).payload
                assertEquals(MAX_COMPAT_SETTINGS_BACKUP_BYTES + extra, payload.encodeToByteArray().size, "$part $extra: the size this tries")
                when (part) {
                    SettingsBackupPart.SETTINGS -> assertEquals(fillers(all.preferences), fillers(decodeCompatSettingsBackup(payload).preferences))
                    SettingsBackupPart.WATCH_AND_NG -> assertEquals(all.ngRules, decodeCompatWatchNgBackup(payload).ngRules)
                }
            }
            assertFailsWith<ClassicBackupNotMadeException>("$part one byte above") {
                encodeSettingsBackupPart(filledTo(part, MAX_COMPAT_SETTINGS_BACKUP_BYTES + 1), part)
            }
        }
    }

    private fun fillers(preferences: Map<String, String>) = preferences.filterKeys { it.startsWith(FILLER) }

    /** A store whose file of [part] is [bytes] long: whole blocks, and a last one of the length still missing. */
    private fun filledTo(part: SettingsBackupPart, bytes: Int): ClassicSettingsBackup {
        fun filled(blocks: Int, last: Int): ClassicSettingsBackup {
            val values = List(blocks) { "a".repeat(FILLER_BLOCK) } + "a".repeat(last)
            // Without marks: the settings file leaves those out first when it is too large.
            return when (part) {
                SettingsBackupPart.SETTINGS ->
                    backup(preferences = values.withIndex().associate { (i, value) -> "$FILLER${1_000 + i}" to value })
                SettingsBackupPart.WATCH_AND_NG ->
                    backup(ngRules = values.mapIndexed { i, value -> ClassicNgRule("ng-${1_000 + i}", ClassicNgKind.CATALOG_WORD, board.key, value, 1L) })
            }.withoutMarksForTest()
        }
        fun size(blocks: Int) = encodeSettingsBackupPart(filled(blocks, last = 1), part).payload.encodeToByteArray().size
        val empty = size(0)
        val block = size(1) - empty
        return filled(blocks = (bytes - empty) / block, last = 1 + (bytes - empty) % block)
    }

    private fun ClassicSettingsBackup.withoutMarksForTest() = copy(tabViews = emptyList())
}

private const val FILLER = "compat.catalog.filler"

/** Below the longest value either file takes, with room for the last block's remainder. */
private const val FILLER_BLOCK = 9_000
