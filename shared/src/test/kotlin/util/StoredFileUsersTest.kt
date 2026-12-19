package com.valoser.futacha.shared.util

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.shared.ai.AndroidAiConnectionStorage
import com.valoser.futacha.shared.network.aimoge.AndroidAimogeSecretStorage
import com.valoser.futacha.shared.state.room.MigrationNumberFile
import org.junit.After
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import javax.crypto.KeyGenerator
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The stores that kept their files with AtomicFile, as 276 left them: a `.bak` alone (killed between AtomicFile's rename
 * and the new file's first byte), a cut file with its `.bak`, nothing, too large; and a write that fails keeps the value
 * that was there. They looked at `baseFile` before `openRead()`, so a `.bak` alone read as "no key".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 36])
class StoredFileUsersTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val noBackup get() = context.noBackupFilesDir

    @After fun tearDown() {
        storedFileFaultForTest = null
        noBackup.listFiles().orEmpty().forEach { it.deleteRecursively() }
    }

    private fun bakOf(name: String) = File(noBackup, "$name.bak")

    @Test fun theUsageRecordInABakAloneIsRead() {
        val storage = AndroidAiConnectionStorage(context, keyOf = { key }, deleteKeyEntry = {})
        bakOf("openai-usage-v1.json").writeText("""{"usage":1}""")
        assertEquals("""{"usage":1}""", storage.readUsage())
    }

    @Test fun theAiKeyInABakAloneIsReadAndACutFileWithItsBakReadsTheBak() {
        val storage = AndroidAiConnectionStorage(context, keyOf = { key }, deleteKeyEntry = {})
        storage.write("secret-1")
        val file = File(noBackup, "openai-connection.enc")
        check(file.renameTo(bakOf(file.name)))
        assertEquals("secret-1", storage.read(), "a .bak alone")
        storage.write("secret-2")
        file.copyTo(bakOf(file.name), overwrite = true)
        file.writeBytes(file.readBytes().copyOf(7))
        assertEquals("secret-2", storage.read(), "a cut file with its .bak")
        assertTrue(file.delete())
        assertNull(storage.read(), "nothing at all")
    }

    @Test fun aFailedWriteOfTheAiKeyKeepsTheKeyThatWasThere() {
        val storage = AndroidAiConnectionStorage(context, keyOf = { key }, deleteKeyEntry = {})
        storage.write("kept")
        StoredWriteStage.entries.filter { it != StoredWriteStage.FolderSync }.forEach { failing ->
            storedFileFaultForTest = { stage, _ -> if (stage == failing) throw IOException("fault at $stage") }
            assertFailsWith<IOException>("$failing is told") { storage.write("lost") }
            storedFileFaultForTest = null
            assertEquals("kept", storage.read(), "after a fault at $failing")
        }
    }

    @Test fun anUnreadableAiKeyFileIsAFailureNotNoKey() {
        val storage = AndroidAiConnectionStorage(context, keyOf = { key }, deleteKeyEntry = {})
        File(noBackup, "openai-connection.enc").mkdirs()
        assertFailsWith<IOException> { storage.read() }
    }

    @Test fun forgettingTheKeyDeletesTheFileAndTheKeystoreEntry() {
        var deleted = 0
        val storage = AndroidAiConnectionStorage(context, keyOf = { key }, deleteKeyEntry = { deleted++ })
        storage.write("old")
        bakOf("openai-connection.enc").writeText("stale")
        storage.forgetKey()
        assertEquals(1, deleted)
        assertNull(storage.read())
        assertFalse(bakOf("openai-connection.enc").exists())
    }

    @Test fun theAimogeSecretsInABakAloneAreRead() {
        val storage = AndroidAimogeSecretStorage(context, "aimoge-test.enc", deleteKeyEntry = {}, keyOf = { key })
        storage.write("approval")
        val file = File(noBackup, "aimoge-test.enc")
        check(file.renameTo(bakOf(file.name)))
        assertEquals("approval", storage.read())
    }

    @Test fun theMigrationNumberInABakAloneIsReadAndAnUnreadableFileIsNotNoNumber() {
        val file = File(noBackup, "migration-number")
        val numbers = MigrationNumberFile(file)
        bakOf(file.name).writeText("n-1")
        assertEquals("n-1", numbers.read())
        assertTrue(file.delete())
        assertNull(numbers.read())
        file.mkdirs()
        assertFailsWith<IOException> { numbers.read() }
    }
}
