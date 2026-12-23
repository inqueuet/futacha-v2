package com.valoser.futacha.shared.network.aimoge

import com.valoser.futacha.shared.util.inTurn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.datetime.toLocalDateTime
import androidx.core.net.toUri
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.valoser.futacha.shared.util.StoredRead
import com.valoser.futacha.shared.util.StoredWrite
import com.valoser.futacha.shared.util.deleteStoredFile
import com.valoser.futacha.shared.util.readStoredFile
import com.valoser.futacha.shared.util.replaceStoredFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The device's secret store for あいもげ (Android Keystore file, iOS Keychain). One JSON value. */
interface AimogeSecretStorage {
    fun read(): String?
    fun write(value: String)
    /** Throws away the stored value and its key, so a store that can no longer be read can be used again. */
    fun reset() { write("") }
}

@Serializable
internal data class AimogeStoredCredential(
    val credential: String,
    val credentialId: String,
    val expiresAtMillis: Long,
    val boardSlug: String
)

@Serializable
internal data class AimogePendingAuthorization(
    val state: String,
    val codeVerifier: String,
    val boardSlug: String,
    val installationId: String,
    val createdAtMillis: Long
)

/** A message held while the person approves (J1 / AM-B8). Attachments stay as paths of device-local copies. */
@Serializable
data class AimogeHeldDraft(
    val boardUrl: String,
    val threadId: String? = null,
    val name: String = "",
    val email: String = "",
    val subject: String = "",
    val body: String = "",
    val attachmentPaths: List<String> = emptyList(),
    val savedAtMillis: Long = 0L
) {
    override fun toString(): String = "AimogeHeldDraft(board=$boardUrl, thread=$threadId)"
}

@Serializable
internal data class AimogeSecrets(
    val installationId: String? = null,
    val credential: AimogeStoredCredential? = null,
    val pending: AimogePendingAuthorization? = null,
    val deleteKey: String? = null,
    val deleteKeyConsentAtMillis: Long? = null,
    val heldDraft: AimogeHeldDraft? = null
)

/** What the settings page shows. */
data class AimogeAuthStatus(
    val supported: Boolean,
    val approved: Boolean = false,
    val expiresAtMillis: Long? = null,
    val expiresSoon: Boolean = false,
    val hasDeleteKey: Boolean = false,
    val deleteKeyConsented: Boolean = false,
    /** The secret store could not be read (a locked Keychain, a broken file): nothing is overwritten. */
    val unreadable: Boolean = false
)

sealed interface AimogeBeginResult {
    /** Open this page in the browser (outside the app). */
    data class Open(val authorizationUrl: String) : AimogeBeginResult {
        override fun toString(): String = "Open(…)"
    }
    data class Failed(val message: String) : AimogeBeginResult
}

sealed interface AimogeReturnResult {
    data object Approved : AimogeReturnResult
    /** Not ours, already handled, or no waiting approval: nothing is shown. */
    data object Ignored : AimogeReturnResult
    data class Failed(val message: String) : AimogeReturnResult
}

sealed interface AimogeRevokeResult {
    data object Revoked : AimogeRevokeResult
    data class ServerUnconfirmed(val message: String) : AimogeRevokeResult
}

const val AIMOGE_PENDING_LIFETIME_MILLIS = 10 * 60 * 1000L

const val AIMOGE_HELD_DRAFT_LIFETIME_MILLIS = 24 * 60 * 60 * 1000L

/** How far in the future a waiting approval may have been made (a clock corrected by the network) and still count. */
internal const val AIMOGE_CLOCK_BACK_SLACK_MILLIS = 5 * 60 * 1000L

/**
 * Whether a waiting approval made at [createdAtMillis] has expired (audit 90). One made "in the future" (the clock was
 * moved back) by more than [AIMOGE_CLOCK_BACK_SLACK_MILLIS] has: its age is unknown, and a moved clock must not let an
 * old wait pass the local check for longer than its lifetime.
 */
internal fun aimogePendingExpired(createdAtMillis: Long, nowMillis: Long): Boolean =
    nowMillis - createdAtMillis > AIMOGE_PENDING_LIFETIME_MILLIS || createdAtMillis - nowMillis > AIMOGE_CLOCK_BACK_SLACK_MILLIS

const val AIMOGE_EXPIRES_SOON_MILLIS = 24 * 60 * 60 * 1000L

const val AIMOGE_START_RATE_LIMITED_MESSAGE = "しばらく待ってから承認してください"

const val AIMOGE_START_REFUSED_MESSAGE = "承認を始められませんでした。しばらくしてからやり直してください"

const val AIMOGE_START_OFFLINE_MESSAGE = "あいもげに接続できませんでした。しばらくしてからやり直してください"

const val AIMOGE_RETRY_APPROVAL_MESSAGE = "承認をやり直してください"

const val AIMOGE_AUTH_DISABLED_MESSAGE = "あいもげの承認は今止まっています。しばらくしてからやり直してください"

const val AIMOGE_APPROVAL_DENIED_MESSAGE = "承認されませんでした"

const val AIMOGE_APPROVAL_CANCELLED_MESSAGE = "承認をやめました"

const val AIMOGE_PENDING_EXPIRED_MESSAGE = "承認の期限が切れました。承認をやり直してください"

const val AIMOGE_REVOKE_UNCONFIRMED_MESSAGE = "サーバーでの取り消しを確かめられませんでした（資格は最長21日で切れます）"

const val AIMOGE_UNSUPPORTED_MESSAGE = "この端末では、あいもげの承認を保存できません"

const val AIMOGE_SAVE_FAILED_MESSAGE = "承認情報を保存できませんでした"

const val AIMOGE_UNREADABLE_MESSAGE = "承認情報を今は読めません（端末のロックを解いてから開き直してください）"

/** The iOS Keychain read keeps at most this many bytes; a larger value could not be read back. */
const val AIMOGE_SECRETS_MAX_BYTES = 65_536

/** The secret store could not be read or written. Its value is never in the message. */
class AimogeSecretStoreException(message: String) : Exception(message)

private val secretsJson = Json { ignoreUnknownKeys = true; encodeDefaults = false }

/**
 * What a look for the stored delete key found. "Could not be read" is never "there is none": a new key made for it was
 * stored over the person's own once the store could be read again, and their posts could not be deleted any more.
 */
sealed interface AimogeStoredDeleteKey {
    class Held(val key: String) : AimogeStoredDeleteKey
    data object None : AimogeStoredDeleteKey
    data object NotRead : AimogeStoredDeleteKey
}

/**
 * The app-lifetime holder of the あいもげ approval. Nothing here sends a post: after an approval the person
 * presses send again (AM-B9/AM-B10).
 *
 * @param persistPending Android keeps the waiting approval in the secret store so that a return after the process
 * was stopped can still be exchanged. iOS keeps it in memory only (the return is delivered to the live session).
 */
class AimogeAuth(
    private val storage: AimogeSecretStorage?,
    private val api: AimogeAuthApi,
    private val persistPending: Boolean,
    private val nowMillis: () -> Long = { kotlin.time.Clock.System.now().toEpochMilliseconds() }
) {
    private val turns = AimogeStoreTurns("aimoge-auth")
    private var memoryPending: AimogePendingAuthorization? = null
    private val mutableStatus = MutableStateFlow(AimogeAuthStatus(supported = storage != null))
    val status: StateFlow<AimogeAuthStatus> = mutableStatus.asStateFlow()

    init {
        // The store is Android Keystore / iOS Keychain: read it off the main thread (this ran in Application.onCreate).
        // A read that fails leaves the account signed out until the next refresh asks again.
        aimogeStoreScope.launch { val _ = com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation { refresh() } }
    }

    /** Set while the last read failed; a write then would erase what could not be read, so it is refused. */
    private var unreadable = false

    /**
     * Credentials the server refused (audit 88). They are never used again in this process, even when removing them
     * from the store failed; each later use tries the removal again.
     */
    private val rejected = HashSet<String>()

    /** The stored credential when it is still usable: not expired and not refused by the server. */
    private fun usableCredential(secrets: AimogeSecrets): AimogeStoredCredential? =
        secrets.credential?.takeIf { it.expiresAtMillis > nowMillis() && it.credential !in rejected }

    /** Loads the secrets, first retrying the removal of a refused credential whose earlier removal failed. */
    private fun loadDroppingRejected(): AimogeSecrets {
        val secrets = load()
        val stored = secrets.credential ?: return secrets
        if (stored.credential !in rejected) return secrets
        val dropped = secrets.copy(credential = null)
        return if (trySave(dropped)) dropped else secrets
    }

    private fun load(): AimogeSecrets {
        val raw = try {
            storage?.read()
        } catch (e: Exception) {
            unreadable = true
            mutableStatus.value = mutableStatus.value.copy(unreadable = true, approved = false)
            return AimogeSecrets()
        }
        unreadable = false
        val text = raw?.takeIf { it.isNotBlank() } ?: return AimogeSecrets()
        return try {
            secretsJson.decodeFromString(AimogeSecrets.serializer(), text)
        } catch (e: Exception) {
            // Audit 43: text that decrypts but does not parse (another app version's format) is unreadable, not
            // empty, so a save cannot overwrite it; the settings page offers the reset.
            unreadable = true
            mutableStatus.value = mutableStatus.value.copy(unreadable = true, approved = false)
            AimogeSecrets()
        }
    }

    /** Throws [AimogeSecretStoreException] when the store is unreadable, the value too large, or the write fails. */
    private fun save(secrets: AimogeSecrets) {
        val store = storage ?: return
        if (unreadable) throw AimogeSecretStoreException(AIMOGE_SAVE_FAILED_MESSAGE)
        val text = secretsJson.encodeToString(AimogeSecrets.serializer(), secrets)
        if (text.encodeToByteArray().size > AIMOGE_SECRETS_MAX_BYTES) throw AimogeSecretStoreException(AIMOGE_SAVE_FAILED_MESSAGE)
        try {
            store.write(text)
        } catch (e: Exception) {
            throw AimogeSecretStoreException(AIMOGE_SAVE_FAILED_MESSAGE)
        }
        refreshStatus(secrets)
    }

    private fun trySave(secrets: AimogeSecrets): Boolean = try { save(secrets); true } catch (_: AimogeSecretStoreException) { false }

    private fun refreshStatus(secrets: AimogeSecrets) {
        if (unreadable) return
        val now = nowMillis()
        val credential = usableCredential(secrets)
        mutableStatus.value = AimogeAuthStatus(
            supported = storage != null,
            approved = credential != null,
            expiresAtMillis = credential?.expiresAtMillis,
            expiresSoon = credential != null && credential.expiresAtMillis - now <= AIMOGE_EXPIRES_SOON_MILLIS,
            hasDeleteKey = !secrets.deleteKey.isNullOrEmpty(),
            deleteKeyConsented = secrets.deleteKeyConsentAtMillis != null
        )
    }

    /**
     * Starts over when the store cannot be read: the approval, the delete key and any waiting approval are lost.
     * Returns false when it still cannot be used afterwards.
     */
    @com.valoser.futacha.shared.util.OutlivesTheScreen suspend fun resetUnreadable(): Boolean = turns.inTurn {
        val store = storage ?: return@inTurn false
        // The screen's "unreadable" can be stale (a Keystore read that failed while the device was locked works
        // after unlocking): read again first, and never wipe a store that can be read.
        val current = load()
        if (!unreadable) {
            refreshStatus(current)
            return@inTurn true
        }
        memoryPending = null
        resets++
        try { store.reset() } catch (e: Exception) { return@inTurn false }
        val secrets = load()
        if (unreadable) return@inTurn false
        refreshStatus(secrets)
        true
    }

    /** Recomputes the expiry state (the settings page calls this when it opens). */
    suspend fun refresh() = turns.inTurn { refreshStatus(load()) }

    /** How many times [resetUnreadable] started the store over; an approval begun before one is not kept. */
    private var resets = 0

    /**
     * Starts an approval for [boardSlug]. On success the pending state is written before the browser opens.
     * The store is read and written under the lock; the request to the server is made outside it, as in [handleReturn]
     * and [revoke] (a slow or silent server held every other use of the store, the credential of a post included).
     */
    suspend fun begin(boardSlug: String): AimogeBeginResult {
        if (storage == null) return AimogeBeginResult.Failed(AIMOGE_UNSUPPORTED_MESSAGE)
        val prepared = turns.inTurn {
            var secrets = load()
            val installationId = secrets.installationId ?: newAimogeInstallationId().also {
                secrets = secrets.copy(installationId = it)
                if (!trySave(secrets)) return@inTurn null
            }
            installationId to resets
        } ?: return AimogeBeginResult.Failed(AIMOGE_SAVE_FAILED_MESSAGE)
        val (installationId, resetsAtStart) = prepared
        val state = newAimogeState()
        val verifier = newAimogeCodeVerifier()
        val started = try {
            api.start(boardSlug, installationId, state, aimogeCodeChallenge(verifier))
        } catch (e: AimogeAuthException) {
            return AimogeBeginResult.Failed(
                when {
                    e.status == 503 && e.code == "APP_AUTH_DISABLED" -> AIMOGE_AUTH_DISABLED_MESSAGE
                    else -> when (e.status) {
                    429 -> AIMOGE_START_RATE_LIMITED_MESSAGE
                    null -> AIMOGE_START_OFFLINE_MESSAGE
                    else -> AIMOGE_START_REFUSED_MESSAGE
                    }
                }
            )
        }
        return turns.inTurn {
            // The store was started over while the request was out: the approval belonged to what was there.
            if (resets != resetsAtStart) return@inTurn AimogeBeginResult.Failed(AIMOGE_SAVE_FAILED_MESSAGE)
            val pending = AimogePendingAuthorization(state, verifier, boardSlug, installationId, nowMillis())
            if (persistPending) {
                val secrets = load()
                if (unreadable || !trySave(secrets.copy(pending = pending))) return@inTurn AimogeBeginResult.Failed(AIMOGE_SAVE_FAILED_MESSAGE)
            } else memoryPending = pending
            AimogeBeginResult.Open(started.authorizationUrl)
        }
    }

    /**
     * Forgets a waiting approval (the iOS session ended without a return, or the person cancelled). False when the
     * stored wait could not be removed (audit 45): it then still stands, and a return for it is still handled.
     */
    @com.valoser.futacha.shared.util.OutlivesTheScreen suspend fun cancelPending(): Boolean = turns.inTurn {
        memoryPending = null
        if (!persistPending) return@inTurn true
        val secrets = load()
        if (unreadable) return@inTurn false
        secrets.pending == null || trySave(secrets.copy(pending = null))
    }

    /**
     * Handles a return to [AIMOGE_REDIRECT_URI]. The waiting state is removed before the code is exchanged, so a
     * second delivery of the same address (a recreated Activity, a repeated tap) is ignored and the code is sent
     * once. Every exchange failure asks for a new approval; the code is never sent again.
     */
    @com.valoser.futacha.shared.util.OutlivesTheScreen suspend fun handleReturn(url: String): AimogeReturnResult {
        val taken = turns.inTurn { takeReturn(url) }
        val exchange = when (taken) {
            is TakenReturn.Done -> return taken.result
            is TakenReturn.Exchange -> taken
        }
        val pending = exchange.pending
        // The exchange is made outside the lock; the waiting state is gone already, so the code is sent once.
        val credential = try {
            api.exchange(pending.boardSlug, exchange.code, pending.codeVerifier)
        } catch (e: AimogeAuthException) {
            return AimogeReturnResult.Failed(
                if (e.status == 503 && e.code == "APP_AUTH_DISABLED") AIMOGE_AUTH_DISABLED_MESSAGE else AIMOGE_RETRY_APPROVAL_MESSAGE
            )
        }
        return turns.inTurn {
            val stored = AimogeStoredCredential(credential.credential, credential.credentialId, credential.expiresAtMillis, pending.boardSlug)
            if (!trySave(load().copy(credential = stored))) AimogeReturnResult.Failed(AIMOGE_SAVE_FAILED_MESSAGE)
            else AimogeReturnResult.Approved
        }
    }

    /** What the lock's part of a return decided: told now, or a code to exchange. */
    private sealed interface TakenReturn {
        class Done(val result: AimogeReturnResult) : TakenReturn
        class Exchange(val pending: AimogePendingAuthorization, val code: String) : TakenReturn
    }

    /** Under the lock: the return is checked against the waiting approval, which is removed before any exchange. */
    private fun takeReturn(url: String): TakenReturn = run done@{
        fun done(result: AimogeReturnResult) = TakenReturn.Done(result)
        val refusal = parseAimogeAuthErrorReturn(url)
        if (refusal != null) {
            // access_denied / cancelled: the waiting approval is dropped and the person is told once.
            val secrets = load()
            // Nothing was read of the wait: that is not "no wait", and the person who came back from the browser is told.
            if (persistPending && unreadable) return@done done(AimogeReturnResult.Failed(AIMOGE_SAVE_FAILED_MESSAGE))
            val pending = (if (persistPending) secrets.pending else memoryPending) ?: return@done done(AimogeReturnResult.Ignored)
            // A refusal without our state (missing or malformed) could come from anyone: the wait is kept.
            if (refusal.state != pending.state) return@done done(AimogeReturnResult.Ignored)
            // Audit 45: a refusal whose removal could not be saved is not finished as done; the wait still stands.
            if (persistPending && !trySave(secrets.copy(pending = null))) {
                return@done done(AimogeReturnResult.Failed(AIMOGE_SAVE_FAILED_MESSAGE))
            }
            memoryPending = null
            return@done done(AimogeReturnResult.Failed(
                if (refusal.cancelled) AIMOGE_APPROVAL_CANCELLED_MESSAGE else AIMOGE_APPROVAL_DENIED_MESSAGE
            ))
        }
        val received = parseAimogeAuthReturn(url) ?: return@done done(AimogeReturnResult.Ignored)
        var secrets = load()
        if (persistPending && unreadable) return@done done(AimogeReturnResult.Failed(AIMOGE_SAVE_FAILED_MESSAGE))
        val pending = (if (persistPending) secrets.pending else memoryPending) ?: return@done done(AimogeReturnResult.Ignored)
        if (pending.state != received.state) return@done done(AimogeReturnResult.Ignored)
        memoryPending = null
        if (persistPending) {
            secrets = secrets.copy(pending = null)
            // The code is never exchanged unless the waiting state is gone (a second delivery must not send it again).
            if (!trySave(secrets)) return@done done(AimogeReturnResult.Failed(AIMOGE_SAVE_FAILED_MESSAGE))
        }
        if (aimogePendingExpired(pending.createdAtMillis, nowMillis())) {
            return@done done(AimogeReturnResult.Failed(AIMOGE_PENDING_EXPIRED_MESSAGE))
        }
        TakenReturn.Exchange(pending, received.code)
    }

    /** Revokes on the server; the local credential is removed whatever the server answers. */
    @com.valoser.futacha.shared.util.OutlivesTheScreen suspend fun revoke(): AimogeRevokeResult {
        val removed: Any = turns.inTurn {
            val secrets = load()
            // Audit 44: a store that could not be read is not "nothing to revoke".
            if (unreadable) return@inTurn AimogeRevokeResult.ServerUnconfirmed(AIMOGE_SAVE_FAILED_MESSAGE)
            val credential = secrets.credential ?: return@inTurn AimogeRevokeResult.Revoked
            if (!trySave(secrets.copy(credential = null))) return@inTurn AimogeRevokeResult.ServerUnconfirmed(AIMOGE_SAVE_FAILED_MESSAGE)
            credential
        }
        // Removed here first; the server is told outside the lock.
        val credential = removed as? AimogeStoredCredential ?: return removed as AimogeRevokeResult
        return try {
            api.revoke(credential.boardSlug, credential.credential)
            AimogeRevokeResult.Revoked
        } catch (_: AimogeAuthException) {
            AimogeRevokeResult.ServerUnconfirmed(AIMOGE_REVOKE_UNCONFIRMED_MESSAGE)
        }
    }

    /** The credential to send with a write, checked on the device only (no request). Null when absent or expired. */
    suspend fun credentialForWrite(): String? = turns.inTurn {
        usableCredential(loadDroppingRejected())?.credential
    }

    /**
     * Drops the stored credential when it is still [credential] (a newer approval is kept). The credential is unusable
     * from now on either way; false means the store still holds it (its removal is retried on the next use).
     */
    suspend fun forgetCredential(credential: String): Boolean = turns.inTurn {
        rejected += credential
        val secrets = load()
        if (secrets.credential?.credential != credential) return@inTurn !unreadable
        val removed = trySave(secrets.copy(credential = null))
        // A failed save did not update the status: the settings page must still stop showing "approved".
        if (!removed) refreshStatus(secrets)
        removed
    }

    /** The credential and its id for a write (the record keeps the id to notice a new approval); None when absent or expired. */
    suspend fun writeIdentity(): AimogeStored<AimogeWriteIdentity> = turns.inTurn {
        stored(usableCredential(loadDroppingRejected())?.let { AimogeWriteIdentity(it.credential, it.credentialId) })
    }

    /** The delete key, only once the person agreed to send it (J7); None otherwise. */
    suspend fun consentedDeleteKey(): AimogeStored<String> = turns.inTurn {
        val secrets = load()
        stored(secrets.deleteKey?.takeIf { it.isNotEmpty() && secrets.deleteKeyConsentAtMillis != null })
    }

    /** [value] as the load just made found it: with none, whether there is none or it could not be read. */
    private fun <T : Any> stored(value: T?): AimogeStored<T> = when {
        value != null -> AimogeStored.Held(value)
        unreadable -> AimogeStored.NotRead
        else -> AimogeStored.None
    }

    /** Whether a write on [boardUrl] would need an approval first (the banner above the post screen). */
    fun needsApproval(): Boolean = status.value.supported && !status.value.approved

    /** The stored key, or that it could not be read now ([AimogeStoredDeleteKey]). */
    suspend fun deleteKey(): AimogeStoredDeleteKey = turns.inTurn {
        val secrets = load()
        val key = secrets.deleteKey?.takeIf { it.isNotEmpty() }
        when {
            key != null -> AimogeStoredDeleteKey.Held(key)
            unreadable -> AimogeStoredDeleteKey.NotRead
            else -> AimogeStoredDeleteKey.None
        }
    }

    /**
     * Makes and stores a key when none is stored; a stored one stays. False when it cannot be told whether there is one,
     * or the new one could not be saved. The look and the write are one turn, on one read.
     */
    @com.valoser.futacha.shared.util.OutlivesTheScreen suspend fun ensureDeleteKey(): Boolean = turns.inTurn {
        val secrets = load()
        when {
            unreadable -> false
            !secrets.deleteKey.isNullOrEmpty() -> true
            else -> trySave(secrets.copy(deleteKey = newAimogeDeleteKey(), deleteKeyConsentAtMillis = null))
        }
    }

    /** False when the key could not be saved (the store is unreadable or failed). */
    @com.valoser.futacha.shared.util.OutlivesTheScreen suspend fun setDeleteKey(value: String?): Boolean = turns.inTurn {
        val secrets = load()
        val next = value?.takeIf { it.isNotEmpty() }
        // A changed key must be agreed to again (J7): the server ties the key to the account.
        val consent = if (next == secrets.deleteKey) secrets.deleteKeyConsentAtMillis else null
        trySave(secrets.copy(deleteKey = next, deleteKeyConsentAtMillis = consent))
    }

    @com.valoser.futacha.shared.util.OutlivesTheScreen suspend fun setDeleteKeyConsent(agreed: Boolean): Boolean = turns.inTurn {
        val secrets = load()
        trySave(secrets.copy(deleteKeyConsentAtMillis = if (agreed && secrets.deleteKey != null) nowMillis() else null))
    }

    suspend fun holdDraft(draft: AimogeHeldDraft): Boolean = turns.inTurn {
        trySave(load().copy(heldDraft = draft.copy(savedAtMillis = nowMillis())))
    }

    /** The held draft for [boardUrl] and [threadId], or null (also once 24 hours have passed; then it is removed). */
    suspend fun takeHeldDraft(boardUrl: String, threadId: String?): AimogeHeldDraft? = turns.inTurn {
        val secrets = load()
        val held = secrets.heldDraft ?: return@inTurn null
        if (nowMillis() - held.savedAtMillis > AIMOGE_HELD_DRAFT_LIFETIME_MILLIS) {
            trySave(secrets.copy(heldDraft = null))
            return@inTurn null
        }
        if (held.boardUrl != boardUrl || held.threadId != threadId) return@inTurn null
        trySave(secrets.copy(heldDraft = null))
        held
    }

    /** Drops an expired held draft and an expired waiting approval (called at launch). */
    suspend fun discardExpired() = turns.inTurn {
        val secrets = load()
        val now = nowMillis()
        // Audit 90: a draft saved "in the future" (the clock was moved back) is the person's text, so it is kept but
        // re-stamped to now: it then ages out a day later instead of living as long as the clock was moved.
        val draft = secrets.heldDraft
            ?.let { if (it.savedAtMillis > now) it.copy(savedAtMillis = now) else it }
            ?.takeIf { now - it.savedAtMillis <= AIMOGE_HELD_DRAFT_LIFETIME_MILLIS }
        val pending = secrets.pending?.takeIf { !aimogePendingExpired(it.createdAtMillis, now) }
        if (draft != secrets.heldDraft || pending != secrets.pending) trySave(secrets.copy(heldDraft = draft, pending = pending))
    }

    internal suspend fun hasPersistedPending(): Boolean = turns.inTurn { load().pending != null }
    internal fun hasMemoryPending(): Boolean = memoryPending != null
}

/** The app's one [AimogeAuth], set by each host at launch (null on Desktop, where あいもげ is off). */
object AimogeAuthRegistry {
    /**
     * Process-wide on purpose (Phase 14 11-D8): the approval callback Activity, MainActivity, the Application and the
     * repositories share one approval. Set only by this module's installer (and its tests); the app reads it.
     */
    @Volatile var auth: AimogeAuth? = null
        internal set
}

/** Formats the expiry as 「M/d HH:mm」 in the device's zone. */
fun aimogeExpiryText(expiresAtMillis: Long, zone: kotlinx.datetime.TimeZone = kotlinx.datetime.TimeZone.currentSystemDefault()): String {
    val t = kotlin.time.Instant.fromEpochMilliseconds(expiresAtMillis).toLocalDateTime(zone)
    fun two(n: Int) = n.toString().padStart(2, '0')
    return "${t.month.ordinal + 1}/${t.day} ${two(t.hour)}:${two(t.minute)}"
}

/**
 * A part of the stored approval a write needs. What could not be read now is not "none": a failed read of the device's
 * key was told as "approve the app first" to a person who had approved it.
 */
sealed interface AimogeStored<out T> {
    data class Held<T>(val value: T) : AimogeStored<T>
    data object None : AimogeStored<Nothing>
    data object NotRead : AimogeStored<Nothing>
}

/** The value, or leaves through the case that holds. */
internal inline fun <T> AimogeStored<T>.orLeave(none: () -> Nothing, notRead: () -> Nothing): T = when (this) {
    is AimogeStored.Held -> value
    AimogeStored.None -> none()
    AimogeStored.NotRead -> notRead()
}

/** What a write sends as `x-aimg-token`, and the id kept in the request record. Never printed. */
class AimogeWriteIdentity(val credential: String, val credentialId: String) {
    override fun toString(): String = "AimogeWriteIdentity(…)"
}

internal val aimogeStoreScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

/**
 * The turns of one あいもげ secret store's holder: each read-change-write runs on its own queue, one at a time and holding
 * no lock (the store reads and writes Android Keystore / iOS Keychain and a file: never under a lock, and off the main
 * thread even when a screen calls from its own scope; LockIoArchitectureTest). A caller cancelled waits for the turn it
 * started to end, so its next step comes after what that turn wrote, as with the lock before.
 */
internal class AimogeStoreTurns(name: String) {
    private val queue = com.valoser.futacha.shared.util.WorkQueue(name, maxRequests = 64)
    suspend fun <T> inTurn(block: suspend () -> T): T = queue.inTurn(block)
}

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
    },
    /** The key the secrets are encrypted with (tests give one of their own: Robolectric has no Android Keystore). */
    private val keyOf: () -> SecretKey = ::keystoreKey,
) : AimogeSecretStorage {
    private val directory = context.noBackupFilesDir
    private val file = File(directory, fileName)
    // No monitor: each storage is used by one holder, one call at a time on its queue (AimogeStoreTurns), and the
    // disk is never touched under a lock.

    override fun read(): String? {
        // Audit 47: no more than the limit is ever read. A .bak left by AtomicFile is put back first (StoredFile).
        val bytes = when (val stored = readStoredFile(file, FILE_LIMIT_BYTES.toLong())) {
            StoredRead.Missing -> return null
            StoredRead.TooLarge -> error("The secret file is larger than it can be")
            is StoredRead.Unreadable -> throw stored.cause
            is StoredRead.Content -> stored.bytes
        }
        check(bytes.size in 29..FILE_LIMIT_BYTES)
        return Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, keyOf(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            doFinal(bytes.copyOfRange(12, bytes.size)).decodeToString()
        }
    }

    override fun write(value: String) {
        val plain = value.encodeToByteArray()
        check(plain.size <= MAX_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, keyOf()) }
        val written = replaceStoredFile(file, cipher.iv + cipher.doFinal(plain))
        if (written is StoredWrite.Failed) throw java.io.IOException("${file.name}: ${written.stage} failed", written.cause)
    }

    override fun reset() {
        val deleted = (listOf(file) + sharedKeyFiles.map { File(directory, it) }).map(::deleteStoredFile).all { it }
        deleteKeyEntry(ALIAS)
        check(deleted) { "あいもげの認証ファイルを消せませんでした。" }
    }

    internal companion object {
        private const val ALIAS = "futacha.aimoge.secrets.v1"
        private const val MAX_BYTES = 262_144

        /** The largest file a secret of [MAX_BYTES] makes: the 12-byte IV and the 16-byte tag around it. */
        const val FILE_LIMIT_BYTES = MAX_BYTES + 28

        /** Whether a file of [length] bytes may be read (a length past Int's range included). */
        fun fitsOnDisk(length: Long): Boolean = length <= FILE_LIMIT_BYTES

        fun keystoreKey(): SecretKey {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(
                    KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
                )
            }.generateKey()
        }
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
suspend fun openAimogeApprovalPage(context: Context, url: String): Boolean {
    val uri = url.toUri()
    // The browsers are asked for off the main thread: each question to the package manager is a call to the system.
    val target = kotlinx.coroutines.withContext(com.valoser.futacha.shared.util.AppDispatchers.io) {
        val pm = context.packageManager
        val probe = Intent(Intent.ACTION_VIEW, "https://example.com/".toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
        @Suppress("DEPRECATION")
        val browsers = pm.queryIntentActivities(probe, PackageManager.MATCH_ALL)
            .mapNotNull { it.activityInfo?.packageName }
            .filter { it != context.packageName }
            .distinct()
        @Suppress("DEPRECATION")
        val preferred = pm.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        aimogeBrowserPackage(browsers, preferred, context.packageName)
    } ?: return false
    val intent = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(target)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return runCatching { context.startActivity(intent) }.isSuccess
}
