package com.valoser.futacha.shared.network.aimoge

import androidx.core.net.toUri
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The あいもげ secrets in an AES-GCM file under noBackupFilesDir, keyed by the Android Keystore (never backed up).
 * [sharedKeyFiles] are the other files encrypted with the same key: [reset] deletes the key, so they can never be
 * read again and are thrown away with it (audit 42: the request record otherwise failed every send for good).
 */
internal class AndroidAimogeSecretStorage(
    context: Context,
    fileName: String = "aimoge-secrets.enc",
    private val sharedKeyFiles: List<String> = emptyList(),
    private val deleteKeyEntry: (String) -> Unit = { alias ->
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
    }
) : AimogeSecretStorage {
    private val directory = context.noBackupFilesDir
    private val file = AtomicFile(File(directory, fileName))

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
            )
        }.generateKey()
    }

    @Synchronized
    override fun read(): String? {
        if (!file.baseFile.exists()) return null
        // Audit 47: the size is checked before the file is read, and no more than the limit is ever read.
        val limit = MAX_BYTES + 28
        check(file.baseFile.length() <= limit) { "The secret file is larger than it can be" }
        val bytes = file.openRead().use { input ->
            val buffer = ByteArray(limit + 1)
            var total = 0
            while (total < buffer.size) {
                val count = input.read(buffer, total, buffer.size - total)
                if (count < 0) break
                total += count
            }
            check(total <= limit) { "The secret file is larger than it can be" }
            buffer.copyOf(total)
        }
        check(bytes.size in 29..limit)
        return run {
            Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
                doFinal(bytes.copyOfRange(12, bytes.size)).decodeToString()
            }
        }
    }

    @Synchronized
    override fun write(value: String) {
        val plain = value.encodeToByteArray()
        check(plain.size <= MAX_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val out = cipher.iv + cipher.doFinal(plain)
        val stream = file.startWrite()
        try { stream.write(out); file.finishWrite(stream) } catch (e: Exception) { file.failWrite(stream); throw e }
    }

    @Synchronized
    override fun reset() {
        file.delete()
        sharedKeyFiles.forEach { AtomicFile(File(directory, it)).delete() }
        deleteKeyEntry(ALIAS)
    }

    private companion object {
        const val ALIAS = "futacha.aimoge.secrets.v1"
        const val MAX_BYTES = 262_144
    }
}

private const val AIMOGE_REQUESTS_FILE = "aimoge-requests.enc"

/** Installs the app's [AimogeAuth] (Android keeps the waiting approval so a return after a stopped process works). */
fun installAndroidAimogeAuth(context: Context, appVersion: String) {
    if (AimogeAuthRegistry.auth != null) return
    if (AimogeAppVersion.value.isBlank()) AimogeAppVersion.value = appVersion
    val app = context.applicationContext
    AimogeWriteRegistry.ledgerStorage = AndroidAimogeSecretStorage(app, AIMOGE_REQUESTS_FILE)
    AimogeAuthRegistry.auth = AimogeAuth(
        storage = AndroidAimogeSecretStorage(app, sharedKeyFiles = listOf(AIMOGE_REQUESTS_FILE)),
        api = AimogeAuthApi(AimogeSharedClient.http()),
        persistPending = true
    )
}

/**
 * Opens the approval page in a browser app, never in futacha itself (our https filter only takes thread
 * addresses, but the page must not depend on that). Returns false when no browser is installed.
 */
fun openAimogeApprovalPage(context: Context, url: String): Boolean {
    val uri = url.toUri()
    val pm = context.packageManager
    val probe = Intent(Intent.ACTION_VIEW, "https://example.com/".toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
    @Suppress("DEPRECATION")
    val browsers = pm.queryIntentActivities(probe, PackageManager.MATCH_ALL)
        .mapNotNull { it.activityInfo?.packageName }
        .filter { it != context.packageName }
        .distinct()
    @Suppress("DEPRECATION")
    val preferred = pm.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    val target = aimogeBrowserPackage(browsers, preferred, context.packageName) ?: return false
    val intent = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(target)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return runCatching { context.startActivity(intent) }.isSuccess
}
