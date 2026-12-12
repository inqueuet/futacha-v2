@file:OptIn(kotlin.time.ExperimentalTime::class)

package com.valoser.futacha.shared.network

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
import kotlinx.coroutines.CancellationException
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
    private val transactionCoordinator =
        PersistentCookieTransactionCoordinator<CookieKey, StoredCookie>("PersistentCookieStorage")
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false; encodeDefaults = true }
    private val mutex = Mutex()
    private val persistMutex = Mutex()
    private val cookies = mutableMapOf<CookieKey, StoredCookie>()
    private var isLoaded = false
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

    /** [mutex] around [block], then publishes [memoryView]. */
    private suspend inline fun <T> locked(crossinline block: suspend () -> T): T = mutex.withLock {
        try {
            block()
        } finally {
            memoryView = cookies.values.toList()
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
                Logger.w("PersistentCookieStorage", "Ignored an unparsable Set-Cookie header for host=${url.host.take(255)}")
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
                        "Rejected cookie with invalid domain for host=${requestUrl.host.take(255)}"
                    )
                    return@locked
                }
                if (!isPersistentCookieNameAllowed(cookie.name) || !isPersistentCookieValueAllowed(cookie.value)) {
                    Logger.w(
                        "PersistentCookieStorage",
                        "Rejected cookie due to invalid size/format for host=${requestUrl.host.take(255)}"
                    )
                    return@locked
                }
                val path = normalizePersistentCookiePath(cookie.path)
                if (!isPersistentCookiePathAllowed(path)) {
                    Logger.w(
                        "PersistentCookieStorage",
                        "Rejected cookie due to invalid path for host=${requestUrl.host.take(255)}"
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
                val existing = targetCookies[key]
                if (existing != null && isRepeatedPersistentCookie(existing, stored)) {
                    // Still retry a snapshot an earlier write failed to persist.
                    if (removedImported || hasUnpersistedSnapshotLocked()) {
                        saveSnapshot = snapshotIfPersistingLocked(transactionId, targetCookies)
                    }
                    return@locked
                }
                targetCookies[key] = stored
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
            ensureLoadedLocked()
            if (hasUnpersistedSnapshotLocked()) createSnapshotLocked(cookies) else null
        }
        snapshot?.let { persistSnapshot(it) }
    }

    suspend fun listCookies(): List<StoredCookie> {
        var saveSnapshot: StoredCookieFile? = null
        val result = locked {
            saveSnapshot = ensureLoadedLocked() ?: saveSnapshot
            if (purgeExpiredLocked(cookies, currentTimeMillis())) {
                saveSnapshot = createSnapshotLocked(cookies)
            }
            cookies.values.sortedWith(compareBy({ it.domain }, { it.name }))
        }
        saveSnapshot?.let { persistSnapshotBestEffort(it, "purging expired cookies") }
        return result
    }

    suspend fun removeCookie(domain: String, path: String, name: String) {
        var saveSnapshot: StoredCookieFile? = null
        withMutationSerialization {
            locked {
                saveSnapshot = ensureLoadedLocked() ?: saveSnapshot
                val transactionId = coroutineContext[CookieTransactionContext]?.id
                val targetCookies = mutableCookiesForTransactionLocked(transactionId)
                targetCookies.remove(CookieKey(domain.lowercase(), normalizePersistentCookiePath(path), name))
                saveSnapshot = snapshotIfPersistingLocked(transactionId, targetCookies)
            }
        }
        saveSnapshot?.let { persistSnapshot(it) }
    }

    suspend fun clearAll() {
        var saveSnapshot: StoredCookieFile? = null
        withMutationSerialization {
            locked {
                saveSnapshot = ensureLoadedLocked() ?: saveSnapshot
                val transactionId = coroutineContext[CookieTransactionContext]?.id
                val targetCookies = mutableCookiesForTransactionLocked(transactionId)
                targetCookies.clear()
                saveSnapshot = snapshotIfPersistingLocked(transactionId, targetCookies)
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
            withContext(NonCancellable) { rollbackTransaction(transactionId) }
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
            if (t is CancellationException) {
                withContext(NonCancellable) {
                    persistTransactionBestEffort(transactionId, "cancelled request")
                }
            } else if (t is Exception) {
                persistTransactionBestEffort(transactionId, "failed request")
            } else {
                rollbackTransaction(transactionId)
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
            Logger.e(
                "PersistentCookieStorage",
                "Failed to persist cookies after $context; retaining in-memory state",
                error
            )
        }
    }

    private suspend fun persistTransaction(transactionId: Long?) {
        var saveSnapshot: StoredCookieFile? = null
        locked {
            saveSnapshot = transactionCoordinator.commit(
                transactionId = transactionId,
                applyChanges = { baseSnapshot, stagedSnapshot ->
                    applyTransactionChangesLocked(
                        baseSnapshot = baseSnapshot,
                        stagedSnapshot = stagedSnapshot
                    )
                },
                createSnapshot = { createSnapshotLocked(cookies) }
            ) ?: if (hasUnpersistedSnapshotLocked()) createSnapshotLocked(cookies) else null
        }
        saveSnapshot?.let { persistSnapshot(it) }
    }

    private suspend fun rollbackTransaction(transactionId: Long?) {
        locked {
            transactionCoordinator.rollback(transactionId)
        }
    }

    private suspend fun ensureLoadedLocked(): StoredCookieFile? {
        if (isLoaded) return null
        if (!fileSystem.exists(storagePath)) {
            isLoaded = true
            return null
        }
        loadPersistentCookieSnapshot(
            fileSystem = fileSystem,
            storagePath = storagePath,
            json = json,
            maxCookieFileBytes = MAX_COOKIE_FILE_BYTES,
            logTag = "PersistentCookieStorage"
        )?.let { loadResult ->
            cookies.clear()
            nextSnapshotRevision = maxOf(nextSnapshotRevision, loadResult.revision)
            persistedSnapshotRevision = maxOf(persistedSnapshotRevision, loadResult.revision)
            loadResult.cookies.forEach { stored ->
                if (!isStoredPersistentCookieAllowed(stored)) return@forEach
                val key = CookieKey(
                    stored.domain.lowercase(),
                    normalizePersistentCookiePath(stored.path),
                    stored.name
                )
                cookies[key] = stored
            }
            enforceCookieCapacityLocked(cookies, currentTimeMillis())
            if (loadResult.restoredFromBackup) {
                Logger.i("PersistentCookieStorage", "Successfully restored from backup")
            }
        }
        val saveSnapshot = if (purgeExpiredLocked(cookies, currentTimeMillis(), force = true)) {
            createSnapshotLocked(cookies)
        } else {
            null
        }
        isLoaded = true
        return saveSnapshot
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
        stagedSnapshot: Map<CookieKey, StoredCookie>
    ) {
        val changedKeys = LinkedHashSet<CookieKey>().apply {
            addAll(baseSnapshot.keys)
            addAll(stagedSnapshot.keys)
        }
        changedKeys.forEach { key ->
            val baseValue = baseSnapshot[key]
            val stagedValue = stagedSnapshot[key]
            if (baseValue == stagedValue) return@forEach
            if (stagedValue == null) {
                // The transaction dropped the cookie (often only an expiry purge of
                // its copy). Keep a value another request stored meanwhile.
                val current = cookies[key]
                if (current == null || current == baseValue) {
                    cookies.remove(key)
                }
            } else {
                cookies[key] = stagedValue
            }
        }
        enforceCookieCapacityLocked(cookies, currentTimeMillis())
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
            Logger.e(
                "PersistentCookieStorage",
                "Failed to persist cookies after $context; retaining in-memory state",
                error
            )
        }
    }

    private suspend fun persistSnapshot(snapshot: StoredCookieFile) {
        val content = encodeSnapshot(snapshot)
        persistMutex.withLock {
            if (!shouldPersistCookieSnapshotRevision(
                    persistedRevision = persistedSnapshotRevision,
                    snapshotRevision = snapshot.revision
                )
            ) {
                return
            }
            persistPersistentCookieSnapshot(
                fileSystem = fileSystem,
                storagePath = storagePath,
                content = content,
                maxCookieFileBytes = MAX_COOKIE_FILE_BYTES,
                logTag = "PersistentCookieStorage"
            )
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
        purgeExpiredLocked(targetCookies, now, force = true)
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
     * oldest cookie that is not the boards' own (2chan.net, nijiurachan.net); theirs go only when nothing else is left.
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
        private val BOARD_COOKIE_DOMAINS = listOf("2chan.net", "nijiurachan.net")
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
