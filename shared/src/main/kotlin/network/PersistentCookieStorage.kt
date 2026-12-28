@file:OptIn(kotlin.time.ExperimentalTime::class)
@file:MustUseReturnValues

package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.util.cleanUpAfter
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.util.AppDispatchers
import com.valoser.futacha.shared.util.FileSystem
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.hasEpochIntervalElapsed
import com.valoser.futacha.shared.network.http.CookieStore
import com.valoser.futacha.shared.network.cookie.Cookie
import com.valoser.futacha.shared.network.cookie.CookieEncoding
import com.valoser.futacha.shared.network.url.Url
import com.valoser.futacha.shared.network.cookie.parseServerSetCookieHeader
import com.valoser.futacha.shared.network.cookie.GMTDate
import com.valoser.futacha.shared.util.CopiedDecode
import com.valoser.futacha.shared.util.CopiedFile
import com.valoser.futacha.shared.util.CopiedRead
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlin.time.Clock

private fun currentTimeMillis(): Long = Clock.System.now().toEpochMilliseconds()

@Serializable
data class StoredCookie(
    val name: String,
    val value: String,
    val domain: String,
    val path: String,
    val hostOnly: Boolean = false,
    val expiresAtMillis: Long? = null,
    val secure: Boolean = false,
    val httpOnly: Boolean = false,
    val extensions: Map<String, String> = emptyMap(),
    val createdAtMillis: Long = currentTimeMillis(),
    /** Imported backups have no host/path metadata; a real server cookie replaces that fallback. */
    val importedWithoutScope: Boolean = false
)

@Serializable
internal data class StoredCookieFile(
    val version: Int = 1,
    val revision: Long = 0L,
    val cookies: List<StoredCookie>
)

private class CookieTransactionContext(val id: Long) : CoroutineContext.Element {
    override val key: CoroutineContext.Key<CookieTransactionContext> = Key

    companion object Key : CoroutineContext.Key<CookieTransactionContext>
}

/**
 * The cookie transaction ([PersistentCookieStorage.commitOnSuccess] and friends) the calling coroutine runs in, or
 * null. 10-4: the Ktor facade over OkHttp passes it to the OkHttp thread with the request.
 */
suspend fun currentCookieTransaction(): Long? = coroutineContext[CookieTransactionContext]?.id

/**
 * Persistent cookie storage for `.2chan.net` (shared across subdomains).
 * - Saves cookies to disk as JSON.
 * - Filters expired cookies on load/get.
 * - Provides transaction helpers to persist only when a request succeeds.
 */
class PersistentCookieStorage(
    private val fileSystem: FileSystem,
    private val storagePath: String = "private/cookies/cookies.json"
) : CookieStore {
    /** Per transaction, the keys whose only change is a value from [updateHeldValues] (applied while unchanged). */
    private val heldOnlyChanges = HashMap<Long, MutableSet<CookieKey>>()
    private val transactionCoordinator =
        PersistentCookieTransactionCoordinator<CookieKey, StoredCookie>("PersistentCookieStorage")
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false; encodeDefaults = true }
    private val mutex = Mutex()
    private val persistMutex = Mutex()
    private val cookies = mutableMapOf<CookieKey, StoredCookie>()
    /** Set under [mutex] once the file's cookies are in [cookies]; read outside it to skip the file read. */
    @Volatile private var isLoaded = false

    /**
     * The file, kept as two copies by [CopiedFile]: every write puts the same cookies in both, so a damaged file can never
     * bring back a cookie deleted before (the backup used to hold the cookies from before each write).
     */
    private val file = CopiedFile(
        fileSystem, storagePath, MAX_COOKIE_FILE_BYTES, "PersistentCookieStorage",
        decode = { text ->
            when (val read = decodePersistentCookieSnapshotOrNull(json, text, storagePath, isBackup = false, logTag = "PersistentCookieStorage")) {
                null -> CopiedDecode.Bad
                else -> if (read.version > PERSISTENT_COOKIE_FILE_VERSION) {
                    CopiedDecode.Newer(read.version)
                } else {
                    CopiedDecode.Ok(StoredCookieFile(version = read.version, revision = read.revision, cookies = read.cookies))
                }
            }
        },
        encode = { snapshot -> encodeSnapshot(snapshot) },
    )

    /** The one read of the file shared by the callers that need it; null again after a failed read (tried again). */
    private val readingLock = Any()
    @Volatile private var reading: CompletableDeferred<Result<CopiedRead<StoredCookieFile>>>? = null

    /** For the tests only: called with whether the read went through, after it and before [mutex] is taken. */
    internal var afterReadForTest: (suspend (read: Boolean) -> Unit)? = null

    /** The read handed to [ensureLoadedLocked] by [locked] (read under [mutex] only). */
    private var fileRead: Result<CopiedRead<StoredCookieFile>>? = null

    /**
     * While the file could not be read: the deletions made meanwhile ([reset]), applied to its cookies when it is read
     * (what was added meanwhile is in [cookies] and wins over the file's).
     */
    private val resetsWhileUnread = ArrayList<(CookieKey) -> Boolean>()
    private var nextSnapshotRevision = 0L
    private var persistedSnapshotRevision = 0L
    // FIX: パフォーマンス最適化 - 期限切れCookieの削除頻度を制限
    private var lastPurgeTimeMillis = 0L
    private val purgeIntervalMillis = 5 * 60 * 1000L // 5分間隔

    /**
     * The committed cookies as of the last locked section, for [snapshotFor]'s synchronous read (a cookie staged
     * inside an unfinished transaction is not in it). Empty until the file was first loaded by a suspend call.
     */
    @Volatile
    private var memoryView: List<StoredCookie> = emptyList()

    /**
     * [mutex] around [block], then publishes [memoryView]. Until the file was read, it is read first, outside [mutex]
     * (no file work under the lock), and handed to [ensureLoadedLocked].
     */
    private suspend inline fun <T> locked(crossinline block: suspend () -> T): T {
        val read = if (isLoaded) null else readFileOnce()
        read?.let { afterReadForTest?.invoke(it.isSuccess) }
        return mutex.withLock {
            fileRead = read
            try {
                block()
            } finally {
                fileRead = null
                memoryView = cookies.values.toList()
            }
        }
    }

    /**
     * The file's read, shared by every caller that comes before it is loaded: one read however many wait. A cancelled
     * reader ends its own call only; the others waiting on it read again.
     */
    private suspend fun readFileOnce(): Result<CopiedRead<StoredCookieFile>> {
        while (true) {
            val (mine, shared) = synchronized(readingLock) {
                reading?.let { false to it } ?: (true to CompletableDeferred<Result<CopiedRead<StoredCookieFile>>>().also { reading = it })
            }
            if (mine) {
                val read = try {
                    withContext(AppDispatchers.io) { file.read() }
                } catch (cancelled: CancellationException) {
                    synchronized(readingLock) { if (reading === shared) reading = null }
                    shared.complete(Result.failure(cancelled))
                    throw cancelled
                }
                if (read.isFailure) synchronized(readingLock) { if (reading === shared) reading = null }
                shared.complete(read)
                return read
            }
            val read = shared.await()
            if (read.exceptionOrNull() !is CancellationException) return read
            currentCoroutineContext().ensureActive()
        }
    }

    private suspend inline fun <T> withMutationSerialization(
        crossinline block: suspend () -> T
    ): T {
        return block()
    }

    /** Stores a parsed cookie for [requestUrl] (the Ktor HttpCookies bridge used it until 10-9; tests and imports now). */
    suspend fun addCookie(requestUrl: Url, cookie: Cookie) {
        storeCookie(requestUrl, cookie, false)?.let { persistSnapshotBestEffort(it, "storing a received cookie") }
    }

    suspend fun addImportedCookie(requestUrl: Url, cookie: Cookie) {
        storeCookie(requestUrl, cookie, true)?.let { persistSnapshotBestEffort(it, "storing a received cookie") }
    }

    /**
     * [CookieStore.save]: parses each header as the Ktor client does today (`parseServerSetCookieHeader`; the
     * OkHttp parser of 10-4 must give the same [StoredCookie], see SetCookieParsePinTest) and stores it in
     * [transaction], or in the coroutine context's transaction when that is null.
     */
    override suspend fun save(requestUrl: String, setCookieHeaders: List<String>, transaction: Long?) {
        val url = Url(requestUrl)
        // Every header of the response is stored first and the file written once (audit 28), not once per header.
        var latest: StoredCookieFile? = null
        setCookieHeaders.forEach { header ->
            val cookie = try {
                parseServerSetCookieHeader(header)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w("PersistentCookieStorage", "Ignored an unparsable Set-Cookie header for host=${url.host.cutText(255)}")
                return@forEach
            }
            storeCookie(url, cookie, false, transaction)?.let { latest = it }
        }
        latest?.let { persistSnapshotBestEffort(it, "storing a received cookie") }
    }

    private suspend fun storeCookie(
        requestUrl: Url,
        cookie: Cookie,
        importedWithoutScope: Boolean,
        explicitTransaction: Long? = null,
    ): StoredCookieFile? {
        var saveSnapshot: StoredCookieFile? = null
        withMutationSerialization {
            locked {
                saveSnapshot = ensureLoadedLocked() ?: saveSnapshot
                val transactionId = explicitTransaction ?: coroutineContext[CookieTransactionContext]?.id
                val targetCookies = mutableCookiesForTransactionLocked(transactionId)
                val now = currentTimeMillis()
                val domain = resolvePersistentCookieDomain(cookie.domain, requestUrl.host)
                if (domain == null) {
                    Logger.w(
                        "PersistentCookieStorage",
                        "Rejected cookie with invalid domain for host=${requestUrl.host.cutText(255)}"
                    )
                    return@locked
                }
                if (!isPersistentCookieNameAllowed(cookie.name) || !isPersistentCookieValueAllowed(cookie.value)) {
                    Logger.w(
                        "PersistentCookieStorage",
                        "Rejected cookie due to invalid size/format for host=${requestUrl.host.cutText(255)}"
                    )
                    return@locked
                }
                val path = normalizePersistentCookiePath(cookie.path)
                if (!isPersistentCookiePathAllowed(path)) {
                    Logger.w(
                        "PersistentCookieStorage",
                        "Rejected cookie due to invalid path for host=${requestUrl.host.cutText(255)}"
                    )
                    return@locked
                }
                // A server response supplies the actual scope, including expiry/deletion. Drop only the backup's
                // scope-less fallback, never another real host/path cookie with the same name (M39).
                var removedImported = false
                if (!importedWithoutScope) {
                    val superseded = targetCookies.filterValues { stored ->
                        stored.importedWithoutScope && stored.name == cookie.name &&
                            persistentCookieDomainMatches(requestUrl.host.lowercase(), stored.domain, stored.hostOnly)
                    }.keys.toList()
                    superseded.forEach { targetCookies.remove(it); removedImported = true }
                }
                if (shouldDeletePersistentCookie(cookie, now)) {
                    // A deletion is a received change too: one received after an older value wins over it at a commit.
                    transactionCoordinator.received(transactionId, CookieKey(domain, path, cookie.name))
                    if (removeCookieLocked(targetCookies, domain, path, cookie.name) || removedImported) {
                        saveSnapshot = snapshotIfPersistingLocked(transactionId, targetCookies)
                    }
                    return@locked
                }
                val expiresAt = resolvePersistentCookieExpiresAt(cookie, now)
                val key = CookieKey(domain, path, cookie.name)
                val stored = StoredCookie(
                    name = cookie.name,
                    value = cookie.value,
                    domain = domain,
                    path = path,
                    hostOnly = cookie.domain.isNullOrBlank(),
                    expiresAtMillis = expiresAt,
                    secure = cookie.secure,
                    httpOnly = cookie.httpOnly,
                    extensions = cookie.extensions.mapNotNull { (key, value) ->
                        value?.let { key to it }
                    }.toMap(),
                    createdAtMillis = now,
                    importedWithoutScope = importedWithoutScope
                )
                transactionCoordinator.received(transactionId, key)
                val existing = targetCookies[key]
                if (existing != null && isRepeatedPersistentCookie(existing, stored)) {
                    // Still retry a snapshot an earlier write failed to persist.
                    if (removedImported || hasUnpersistedSnapshotLocked()) {
                        saveSnapshot = snapshotIfPersistingLocked(transactionId, targetCookies)
                    }
                    return@locked
                }
                targetCookies[key] = stored
                // A server's cookie in the same transaction is applied as a server's, not only while unchanged.
                transactionId?.let { heldOnlyChanges[it]?.remove(key) }
                enforceCookieCapacityLocked(targetCookies, now)
                saveSnapshot = snapshotIfPersistingLocked(transactionId, targetCookies)
            }
        }
        // The caller writes it, so the headers of one response are written together.
        return saveSnapshot
    }

    /** The cookies to send to [requestUrl], as Ktor cookies (for the bridge and the repository). */
    suspend fun get(requestUrl: Url): List<Cookie> {
        val now = currentTimeMillis()
        return matching(requestUrl, now).map { stored ->
            Cookie(
                name = stored.name,
                value = stored.value,
                encoding = CookieEncoding.RAW,
                maxAge = stored.expiresAtMillis?.let { persistentCookieMaxAgeSeconds(it, now) },
                expires = stored.expiresAtMillis?.let { GMTDate(it) },
                domain = stored.domain,
                path = stored.path,
                secure = stored.secure,
                httpOnly = stored.httpOnly,
                extensions = stored.extensions
            )
        }
    }

    override suspend fun cookiesFor(url: String): List<StoredCookie> = matching(Url(url), currentTimeMillis())

    /**
     * 10-4: [cookiesFor] inside an explicit cookie [transaction] (the OkHttp hop interceptor has no coroutine
     * context to carry it); null reads the caller's context as before.
     */
    override suspend fun cookiesFor(url: String, transaction: Long?): List<StoredCookie> =
        matching(Url(url), currentTimeMillis(), transaction)

    override fun snapshotFor(url: String): List<StoredCookie> {
        val requestUrl = Url(url)
        val now = currentTimeMillis()
        return memoryView.filter { matches(it, requestUrl, now) }
    }

    private fun matches(stored: StoredCookie, requestUrl: Url, now: Long): Boolean =
        !isExpiredAt(now, stored) &&
            persistentCookieDomainMatches(requestUrl.host.lowercase(), stored.domain, stored.hostOnly) &&
            pathMatches(normalizePersistentCookiePath(requestUrl.encodedPath), stored.path) &&
            (!stored.secure || requestUrl.isSecure())

    private suspend fun matching(requestUrl: Url, now: Long, explicitTransaction: Long? = null): List<StoredCookie> {
        var saveSnapshot: StoredCookieFile? = null
        val result = locked {
            saveSnapshot = ensureLoadedLocked() ?: saveSnapshot
            val transactionId = explicitTransaction ?: coroutineContext[CookieTransactionContext]?.id
            val sourceCookies = mutableCookiesForTransactionLocked(transactionId)
            if (purgeExpiredLocked(sourceCookies, now)) {
                saveSnapshot = snapshotIfPersistingLocked(transactionId, sourceCookies)
            }
            sourceCookies.values.filter { matches(it, requestUrl, now) }
        }
        saveSnapshot?.let { persistSnapshotBestEffort(it, "purging expired cookies") }
        return result
    }

    /**
     * Gives cookies the jar holds for [requestUrl] the new values [decide] picks from them, reading and changing in one
     * locked step, so a delete or a clear that came first leaves nothing to change and nothing comes back. A pick that
     * is not one of the cookies [decide] was given changes nothing (it cannot add a cookie). Inside a transaction the
     * change is applied at its commit only while the jar still holds the very cookie the transaction began with: a
     * delete, a clear or a newer cookie since then wins (a WebView's value is no reason to bring a cookie back, while a
     * server's new Set-Cookie in a transaction is applied as before). The number of cookies changed.
     */
    suspend fun updateHeldValues(requestUrl: Url, decide: (List<StoredCookie>) -> Map<StoredCookie, String>): Int {
        var saveSnapshot: StoredCookieFile? = null
        var changed = 0
        withMutationSerialization {
            locked {
                saveSnapshot = ensureLoadedLocked() ?: saveSnapshot
                val transactionId = coroutineContext[CookieTransactionContext]?.id
                val targetCookies = mutableCookiesForTransactionLocked(transactionId)
                val now = currentTimeMillis()
                val held = targetCookies.entries.filter { (_, stored) -> matches(stored, requestUrl, now) }
                val picks = decide(held.map { it.value })
                held.forEach { (key, stored) ->
                    val value = picks.entries.firstOrNull { it.key === stored }?.value ?: return@forEach
                    if (value == stored.value || !isPersistentCookieValueAllowed(value)) return@forEach
                    targetCookies[key] = stored.copy(value = value)
                    if (!transactionCoordinator.shouldPersistImmediately(transactionId)) {
                        heldOnlyChanges.getOrPut(checkNotNull(transactionId)) { HashSet() } += key
                    } else {
                        // Straight into the jar: later than a server's value a transaction still holds.
                        transactionCoordinator.received(null, key)
                    }
                    changed++
                }
                if (changed > 0) saveSnapshot = snapshotIfPersistingLocked(transactionId, targetCookies) ?: saveSnapshot
            }
        }
        saveSnapshot?.let { persistSnapshotBestEffort(it, "updating cookies a WebView changed") }
        return changed
    }

    /**
     * Checks whether there is at least one valid (non-expired, domain/path/secure matching) cookie
     * for the given URL. If [preferredNames] is provided, only those cookie names will be considered.
     */
    suspend fun hasValidCookieFor(requestUrl: Url, preferredNames: Set<String> = emptySet()): Boolean {
        val now = currentTimeMillis()
        var saveSnapshot: StoredCookieFile? = null
        val result = locked {
            saveSnapshot = ensureLoadedLocked() ?: saveSnapshot
            val transactionId = coroutineContext[CookieTransactionContext]?.id
            val sourceCookies = mutableCookiesForTransactionLocked(transactionId)
            if (purgeExpiredLocked(sourceCookies, now)) {
                saveSnapshot = snapshotIfPersistingLocked(transactionId, sourceCookies)
            }
            val host = requestUrl.host.lowercase()
            val path = normalizePersistentCookiePath(requestUrl.encodedPath)
            val isSecure = requestUrl.isSecure()
            val candidates = sourceCookies.values.filter { stored ->
                !isExpiredAt(now, stored) &&
                persistentCookieDomainMatches(host, stored.domain, stored.hostOnly) &&
                    pathMatches(path, stored.path) &&
                    (!stored.secure || isSecure)
            }
            if (preferredNames.isNotEmpty()) {
                candidates.any { it.name in preferredNames }
            } else {
                candidates.isNotEmpty()
            }
        }
        saveSnapshot?.let { persistSnapshotBestEffort(it, "purging expired cookies") }
        return result
    }

    fun close() {
        // no-op
    }

    /** Explicit local imports need a durable result; received network cookies remain best effort. */
    suspend fun flushPendingChanges() {
        val snapshot = locked {
            ensureLoadedLocked() ?: if (hasUnpersistedSnapshotLocked()) createSnapshotLocked(cookies) else null
        }
        snapshot?.let { persistSnapshot(it) }
    }

    /**
     * Every cookie of the jar, for the person to see. Fails while the file cannot be read: the list would lack its
     * cookies, and "no cookies" would be untrue.
     */
    suspend fun listCookies(): List<StoredCookie> = cookieList(requireRead = true)

    /**
     * The cookies a request would carry, for the code that picks or sets them: while the file cannot be read, the ones
     * of this run (as [get] gives), as a request does.
     */
    suspend fun requestCookies(): List<StoredCookie> = cookieList(requireRead = false)

    private suspend fun cookieList(requireRead: Boolean): List<StoredCookie> {
        var saveSnapshot: StoredCookieFile? = null
        val result = locked {
            saveSnapshot = ensureLoadedLocked() ?: saveSnapshot
            if (requireRead && !isLoaded) throw fileRead?.exceptionOrNull() ?: IllegalStateException("The cookie file could not be read yet")
            if (purgeExpiredLocked(cookies, currentTimeMillis())) {
                saveSnapshot = createSnapshotLocked(cookies)
            }
            cookies.values.sortedWith(compareBy({ it.domain }, { it.name }))
        }
        saveSnapshot?.let { persistSnapshotBestEffort(it, "purging expired cookies") }
        return result
    }

    /** Deletes one cookie at once, from the jar and from every open transaction (see [reset]). */
    suspend fun removeCookie(domain: String, path: String, name: String) {
        val key = CookieKey(domain.lowercase(), normalizePersistentCookiePath(path), name)
        reset { it == key }
    }

    /** Deletes every cookie at once, from the jar and from every open transaction (see [reset]). */
    suspend fun clearAll() = reset { true }

    /**
     * A reset is the person's (or a caller's) decision about the cookies as they are now, so it applies at once, inside
     * a transaction or not: the jar and its file lose the [matches] keys, and every open transaction forgets them too,
     * so no transaction begun before can bring one back at its commit. A server's cookie that comes after it is kept.
     */
    private suspend fun reset(matches: (CookieKey) -> Boolean) {
        var saveSnapshot: StoredCookieFile? = null
        withMutationSerialization {
            locked {
                saveSnapshot = ensureLoadedLocked() ?: saveSnapshot
                cookies.keys.removeAll(matches)
                if (!isLoaded) resetsWhileUnread += matches
                transactionCoordinator.erase(matches)
                heldOnlyChanges.values.forEach { it.removeAll(matches) }
                saveSnapshot = createSnapshotLocked(cookies)
            }
        }
        saveSnapshot?.let { persistSnapshot(it) }
    }

    /**
     * Run [block] while staging cookie changes; commit to disk only if it succeeds.
     */
    suspend fun <T> commitOnSuccess(block: suspend () -> T): T {
        val inheritedTransactionId = coroutineContext[CookieTransactionContext]?.id
        if (inheritedTransactionId != null) {
            return block()
        }
        var saveSnapshot: StoredCookieFile? = null
        val transactionId = locked {
            saveSnapshot = ensureLoadedLocked()
            transactionCoordinator.begin(cookies)
        }
        return try {
            saveSnapshot?.let { persistSnapshotBestEffort(it, "loading cookies") }
            val result = withContext(CookieTransactionContext(transactionId)) { block() }
            persistTransactionBestEffort(transactionId, "successful request")
            result
        } catch (t: Throwable) {
            cleanUpAfter(t) { rollbackTransaction(transactionId) }
            throw t
        }
    }

    /**
     * Run [block] while staging cookie changes; persist staged cookies even when the
     * block fails or is cancelled. Staged cookies only come from responses the
     * server already sent: a post the server accepted just before the user left
     * the screen must still keep its posttime/ptmt cookies.
     */
    suspend fun <T> commitEvenOnFailure(block: suspend () -> T): T {
        val inheritedTransactionId = coroutineContext[CookieTransactionContext]?.id
        if (inheritedTransactionId != null) {
            return block()
        }
        var saveSnapshot: StoredCookieFile? = null
        val transactionId = locked {
            saveSnapshot = ensureLoadedLocked()
            transactionCoordinator.begin(cookies)
        }
        try {
            saveSnapshot?.let { persistSnapshotBestEffort(it, "loading cookies") }
            val result = withContext(CookieTransactionContext(transactionId)) {
                block()
            }
            persistTransactionBestEffort(transactionId, "completed request")
            return result
        } catch (t: Throwable) {
            cleanUpAfter(t) {
                when (t) {
                    is CancellationException -> persistTransactionBestEffort(transactionId, "cancelled request")
                    is Exception -> persistTransactionBestEffort(transactionId, "failed request")
                    else -> rollbackTransaction(transactionId)
                }
            }
            throw t
        }
    }

    private suspend fun persistTransactionBestEffort(transactionId: Long?, context: String) {
        try {
            persistTransaction(transactionId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // The remote operation has already completed. Converting a cookie
            // disk failure into an operation failure can cause callers to retry
            // non-idempotent votes, deletions, or posts. Keep the committed
            // in-memory cookie state and let a later mutation retry persistence.
            Logger.secretFailure("PersistentCookieStorage", "Persisting the cookies after $context (kept in memory)", error)
        }
    }

    private suspend fun persistTransaction(transactionId: Long?) {
        var saveSnapshot: StoredCookieFile? = null
        locked<Unit> {
            saveSnapshot = transactionCoordinator.commit(
                transactionId = transactionId,
                applyChanges = { baseSnapshot, stagedSnapshot, received ->
                    applyTransactionChangesLocked(
                        baseSnapshot = baseSnapshot,
                        stagedSnapshot = stagedSnapshot,
                        heldOnly = transactionId?.let(heldOnlyChanges::get).orEmpty(),
                        received = received,
                    )
                },
                createSnapshot = { createSnapshotLocked(cookies) }
            ) ?: if (hasUnpersistedSnapshotLocked()) createSnapshotLocked(cookies) else null
            transactionId?.let(heldOnlyChanges::remove)
        }
        saveSnapshot?.let { persistSnapshot(it) }
    }

    private suspend fun rollbackTransaction(transactionId: Long?) {
        locked<Unit> {
            transactionCoordinator.rollback(transactionId)
            transactionId?.let(heldOnlyChanges::remove)
        }
    }

    /**
     * Puts the file's cookies in [cookies] once ([locked] read it): a failed read leaves the jar unloaded, so nothing is
     * written over the file (see [persistSnapshot]) and the next use reads again; the changes made meanwhile are kept
     * and laid over the file's cookies when it is read. A file set aside (damaged, or of a newer version) starts empty.
     */
    private fun ensureLoadedLocked(): StoredCookieFile? {
        if (isLoaded) return null
        val read = fileRead?.getOrElse { failure ->
            if (failure !is CancellationException) Logger.secretFailure("PersistentCookieStorage", "Reading the cookie file (kept in memory until it can be read)", failure, warning = true)
            return null
        } ?: return null
        val meanwhile = cookies.toMap()
        val hadChanges = meanwhile.isNotEmpty() || resetsWhileUnread.isNotEmpty()
        cookies.clear()
        when (read) {
            CopiedRead.Missing, is CopiedRead.SetAside -> Unit
            is CopiedRead.Read -> {
                val loadResult = read.value
                nextSnapshotRevision = maxOf(nextSnapshotRevision, loadResult.revision)
                persistedSnapshotRevision = maxOf(persistedSnapshotRevision, loadResult.revision)
                loadResult.cookies.forEach { stored ->
                    if (!isStoredPersistentCookieAllowed(stored)) return@forEach
                    val key = CookieKey(
                        stored.domain.lowercase(),
                        normalizePersistentCookiePath(stored.path),
                        stored.name
                    )
                    if (resetsWhileUnread.none { it(key) }) cookies[key] = stored
                }
            }
        }
        cookies.putAll(meanwhile)
        resetsWhileUnread.clear()
        enforceCookieCapacityLocked(cookies, currentTimeMillis())
        isLoaded = true
        synchronized(readingLock) { reading = null } // the read's cookies are in the jar now
        val purged = purgeExpiredLocked(cookies, currentTimeMillis(), force = true)
        return if (purged || hadChanges || read is CopiedRead.SetAside) createSnapshotLocked(cookies) else null
    }

    private fun mutableCookiesForTransactionLocked(transactionId: Long?): MutableMap<CookieKey, StoredCookie> {
        return transactionCoordinator.mutableSnapshotFor(transactionId) ?: cookies
    }

    private fun snapshotIfPersistingLocked(
        transactionId: Long?,
        sourceCookies: Map<CookieKey, StoredCookie>
    ): StoredCookieFile? {
        return if (transactionCoordinator.shouldPersistImmediately(transactionId)) {
            createSnapshotLocked(sourceCookies)
        } else {
            null
        }
    }

    private fun applyTransactionChangesLocked(
        baseSnapshot: Map<CookieKey, StoredCookie>,
        stagedSnapshot: Map<CookieKey, StoredCookie>,
        heldOnly: Set<CookieKey>,
        received: Map<CookieKey, ReceivedOrder>,
    ): Boolean {
        var changed = false
        val changedKeys = LinkedHashSet<CookieKey>().apply {
            addAll(baseSnapshot.keys)
            addAll(stagedSnapshot.keys)
            addAll(received.keys)
        }
        changedKeys.forEach { key ->
            val baseValue = baseSnapshot[key]
            val stagedValue = stagedSnapshot[key]
            when (received[key] ?: ReceivedOrder.NotReceived) {
                // A change the jar received after this one stays (an older Set-Cookie of a long request, applied last).
                ReceivedOrder.Earlier -> return@forEach
                // Received after all the jar holds: applied, a deletion too, whatever another commit put there before.
                ReceivedOrder.Latest -> {
                    if (cookies[key] != stagedValue) {
                        if (stagedValue == null) cookies.remove(key) else cookies[key] = stagedValue
                        changed = true
                    }
                    return@forEach
                }
                ReceivedOrder.NotReceived -> if (baseValue == stagedValue) return@forEach
            }
            if (stagedValue == null) {
                // The transaction dropped the cookie (often only an expiry purge of
                // its copy). Keep a value another request stored meanwhile.
                val current = cookies[key]
                if (current == null || current == baseValue) {
                    if (cookies.remove(key) != null) changed = true
                }
            } else if (key in heldOnly && (baseValue == null || cookies[key] !== baseValue)) {
                // Only a new value for the cookie the transaction began with (updateHeldValues): it went or changed
                // meanwhile, and the later state wins.
                return@forEach
            } else {
                if (cookies[key] != stagedValue) changed = true
                cookies[key] = stagedValue
            }
        }
        enforceCookieCapacityLocked(cookies, currentTimeMillis())
        return changed
    }

    /** A snapshot was created but its write failed (the in-memory state is kept for a retry). */
    private fun hasUnpersistedSnapshotLocked(): Boolean = nextSnapshotRevision > persistedSnapshotRevision

    private fun createSnapshotLocked(sourceCookies: Map<CookieKey, StoredCookie>): StoredCookieFile {
        nextSnapshotRevision += 1L
        return StoredCookieFile(
            revision = nextSnapshotRevision,
            cookies = sourceCookies.values.toList()
        )
    }

    private suspend fun encodeSnapshot(snapshot: StoredCookieFile): String {
        return withContext(AppDispatchers.parsing) {
            json.encodeToString(snapshot)
        }
    }

    /**
     * Cookie file writes triggered while serving a request must not fail that
     * request: the in-memory jar stays authoritative and the next mutation
     * retries the write (see [hasUnpersistedSnapshotLocked]).
     */
    private suspend fun persistSnapshotBestEffort(snapshot: StoredCookieFile, context: String) {
        try {
            persistSnapshot(snapshot)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.secretFailure("PersistentCookieStorage", "Persisting the cookies after $context (kept in memory)", error)
        }
    }

    /**
     * Writes [snapshot] unless a newer one was written. [persistMutex] only orders the writers of this file (a write
     * waits for the one before it); no reader of the cookies waits on it.
     */
    private suspend fun persistSnapshot(snapshot: StoredCookieFile) {
        persistMutex.withLock {
            if (!shouldPersistCookieSnapshotRevision(
                    persistedRevision = persistedSnapshotRevision,
                    snapshotRevision = snapshot.revision
                )
            ) {
                return
            }
            // Unread: what is written would lack the file's cookies (the next use reads it, then writes).
            if (!isLoaded) throw IllegalStateException("The cookie file could not be read yet; the change is kept in memory")
            file.write(snapshot).getOrElse { error ->
                Logger.secretFailure("PersistentCookieStorage", "Writing the cookie file", error)
                throw error
            }
            persistedSnapshotRevision = snapshot.revision
        }
    }

    private fun purgeExpiredLocked(
        targetCookies: MutableMap<CookieKey, StoredCookie>,
        now: Long,
        force: Boolean = false
    ): Boolean {
        // FIX: パフォーマンス最適化 - 一定間隔でのみパージを実行
        // 毎回のget()で全Cookie走査するのは非効率なため、5分に1回に制限
        val isGlobalCookieMap = targetCookies === cookies
        if (!force && isGlobalCookieMap &&
            !hasEpochIntervalElapsed(now, lastPurgeTimeMillis, purgeIntervalMillis)
        ) {
            return false
        }
        if (isGlobalCookieMap) {
            lastPurgeTimeMillis = now
        }

        val expiredKeys = targetCookies.filterValues { stored ->
            val expires = stored.expiresAtMillis ?: return@filterValues false
            expires <= now
        }.keys
        if (expiredKeys.isNotEmpty()) {
            expiredKeys.forEach { targetCookies.remove(it) }
            return true
        }
        return false
    }

    private fun isExpiredAt(now: Long, cookie: StoredCookie): Boolean {
        val expires = cookie.expiresAtMillis ?: return false
        return expires <= now
    }

    private fun enforceCookieCapacityLocked(targetCookies: MutableMap<CookieKey, StoredCookie>, now: Long) {
        // Only to make room: whether any went is told by the caller's own snapshot.
        val _ = purgeExpiredLocked(targetCookies, now, force = true)
        while (targetCookies.size > MAX_COOKIES_TOTAL) {
            evictOldestCookieLocked(targetCookies)
        }
        val groupedByDomain = targetCookies.values.groupBy { it.domain.lowercase() }
        groupedByDomain.forEach { (domain, domainCookies) ->
            val overflow = domainCookies.size - MAX_COOKIES_PER_DOMAIN
            if (overflow <= 0) return@forEach
            domainCookies
                .sortedBy { it.createdAtMillis }
                .take(overflow)
                .forEach { cookie ->
                    targetCookies.remove(CookieKey(domain, normalizePersistentCookiePath(cookie.path), cookie.name))
                }
        }
    }

    /**
     * P12-17: the reverse image search pours every site's cookies into this jar, so a full jar first lets go of the
     * oldest cookie that is not the boards' own (2chan.net, nijiurachan.net, ふたボード); theirs go only when nothing else is left.
     */
    private fun evictOldestCookieLocked(targetCookies: MutableMap<CookieKey, StoredCookie>) {
        val oldest = (targetCookies.entries.filterNot { isBoardCookieDomain(it.key.domain) }.ifEmpty { targetCookies.entries })
            .minByOrNull { it.value.createdAtMillis }?.key ?: return
        targetCookies.remove(oldest)
    }

    private fun isBoardCookieDomain(domain: String): Boolean {
        val host = domain.trimStart('.').lowercase()
        return BOARD_COOKIE_DOMAINS.any { host == it || host.endsWith(".$it") }
    }

    private fun pathMatches(requestPath: String, cookiePath: String): Boolean {
        if (requestPath == cookiePath) return true
        if (!requestPath.startsWith(cookiePath)) return false
        if (cookiePath.endsWith("/")) return true
        val boundaryIndex = cookiePath.length
        return requestPath.getOrNull(boundaryIndex) == '/'
    }

    private fun Url.isSecure(): Boolean = protocol.name.equals("https", ignoreCase = true)

    private fun removeCookieLocked(
        targetCookies: MutableMap<CookieKey, StoredCookie>,
        domain: String,
        path: String,
        name: String
    ): Boolean {
        return targetCookies.remove(CookieKey(domain, path, name)) != null
    }

    private data class CookieKey(
        val domain: String,
        val path: String,
        val name: String
    )

    companion object {
        private const val MAX_COOKIES_TOTAL = 256
        private const val MAX_COOKIES_PER_DOMAIN = 64
        private const val MAX_COOKIE_FILE_BYTES = 1_048_576L // 1 MiB
        private val BOARD_COOKIE_DOMAINS = listOf("2chan.net", "nijiurachan.net", com.valoser.futacha.shared.site.FUTABOARD_HOST)
    }
}

internal fun persistentCookieMaxAgeSeconds(expiresAtMillis: Long, nowMillis: Long): Int {
    if (expiresAtMillis <= nowMillis) return 0
    val maxRepresentableMillis = Int.MAX_VALUE.toLong() * 1_000L
    val remainingMillis = if (nowMillis >= 0L) {
        (expiresAtMillis - nowMillis).coerceAtMost(maxRepresentableMillis)
    } else {
        val threshold = Long.MAX_VALUE + nowMillis
        if (expiresAtMillis > threshold) maxRepresentableMillis
        else (expiresAtMillis - nowMillis).coerceAtMost(maxRepresentableMillis)
    }
    return (remainingMillis / 1_000L).toInt().coerceAtLeast(0)
}
