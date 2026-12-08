package com.valoser.futacha.shared.network.aimoge

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/**
 * 2026-12-01 audit 42: the approval store and the request record share one Keystore key. 「消して初期化する」 deleted
 * the key and the approval file only, so the record file could never be decrypted again and every send failed with
 * the "cannot read the record" message. A reset now also throws away the files that used the same key.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class AndroidAimogeSecretStorageResetTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun resetAlsoDropsTheRecordThatSharesTheKey() = runTest {
        val auth = File(context.noBackupFilesDir, "aimoge-secrets.enc").apply { writeBytes(ByteArray(40)) }
        val requests = File(context.noBackupFilesDir, "aimoge-requests.enc").apply { writeBytes(ByteArray(40)) }
        val deletedAliases = mutableListOf<String>()
        val storage = AndroidAimogeSecretStorage(
            context,
            sharedKeyFiles = listOf("aimoge-requests.enc"),
            deleteKeyEntry = { deletedAliases += it }
        )
        storage.reset()
        assertFalse(auth.exists())
        assertFalse(requests.exists())
        assertEquals(1, deletedAliases.size)
        // The record starts over (a new secret) instead of failing on every send.
        val ledgerStorage = AndroidAimogeSecretStorage(context, "aimoge-requests.enc", deleteKeyEntry = {})
        assertNull(ledgerStorage.read())
    }

    // Audit 47: the whole file was read before its size was checked, so an oversized file was held in memory first.
    @Test fun anOversizedFileIsRefusedWithoutBeingRead() {
        val name = "aimoge-oversized.enc"
        val file = File(context.noBackupFilesDir, name)
        try {
            // Sparse: three gigabytes on paper, nothing on disk; reading it whole cannot succeed.
            java.io.RandomAccessFile(file, "rw").use { it.setLength(3L shl 30) }
            val storage = AndroidAimogeSecretStorage(context, name, deleteKeyEntry = {})
            kotlin.test.assertFailsWith<IllegalStateException> { storage.read() }
        } finally {
            file.delete()
        }
    }
}
