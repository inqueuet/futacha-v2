package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.compat.CompatSettingsBackup
import com.valoser.futacha.shared.compat.androidCompatibilityStore
import com.valoser.futacha.shared.compat.close
import com.valoser.futacha.shared.compat.decodeCompatSettingsBackup
import com.valoser.futacha.shared.compat.encodeCompatSettingsBackup
import com.valoser.futacha.shared.util.JvmFileSystem
import java.nio.file.Files
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * ふたったー風の「従来の動き」のスイッチは持ち主の決定（2026-12-06）で外した。
 * そのキーを持つ古い設定やバックアップも、誤り無く戻り、ほかの設定はそのまま戻る（キーは使われない行として残るだけ）。
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class FtutterRemovedLegacyKeysRestoreTest {
    private val removed = listOf(
        "legacyPostDialog", "legacyBoards", "legacyCatalogPress", "legacyDelConfirm", "legacyFallen",
        "legacyGallerySquare", "legacyKeepOnFailure", "legacyMenus", "legacyPopups", "legacyPostBoxes",
        "legacyRemoteNotice", "legacySettingDialogs", "legacyThreadLook", "legacyTwoPaneEmpty", "legacyViewer"
    ).map { FtutterKeys.PREFIX + it }

    @Test fun aBackupWithTheRemovedSwitchesStillRestoresTheOtherSettings() = runBlocking {
        val kept = mapOf(FtutterKeys.PADDING_TOP to "20", "compat.catalog.catalogThreadSize" to "300")
        val backup = CompatSettingsBackup(
            exportedAtEpochMillis = 1_000L,
            preferences = kept + removed.associateWith { "true" }
        )
        val payload = encodeCompatSettingsBackup(backup)
        assertEquals(backup.preferences, decodeCompatSettingsBackup(payload).preferences)

        val directory = Files.createTempDirectory("ftutter-legacy-restore").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(directory))
        try {
            store.initialize()
            store.importSettingsBackup(payload, restoreUserSettings = true, restoreNgRules = false)
            val restored = store.preferences.first()
            kept.forEach { (key, value) -> assertEquals(value, restored[key], key) }
        } finally {
            store.close()
            directory.deleteRecursively()
        }
    }
}
