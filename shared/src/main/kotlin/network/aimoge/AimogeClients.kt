package com.valoser.futacha.shared.network.aimoge

import com.valoser.futacha.shared.network.http.FutachaHttp

/**
 * The app's one あいもげ port (no cookies, no redirects, no replay), made on first use and never closed: it lives as
 * long as the process. OkHttp's pool closes idle connections by itself, and never closing it removes the risk of
 * closing a client (and its TLS sockets) on the main thread (13.3 / 230).
 */
object AimogeSharedClient {
    @Volatile private var factory: () -> FutachaHttp = { createAimogeFutachaHttp(AimogeAppVersion.value) }
    private val httpInstance = java.util.concurrent.atomic.AtomicReference<FutachaHttp?>(null)

    /**
     * The あいもげ use through the app's port (10-7), made once. On OkHttp it is the use of the root setup with the
     * 30 s request limit as OkHttp's call timeout (one hop: あいもげ redirects are not followed).
     */
    fun http(): FutachaHttp = kept(httpInstance) { factory() }

    @Volatile private var uploadFactory: () -> FutachaHttp = { createAimogeUploadFutachaHttp(AimogeAppVersion.value) }
    private val uploadInstance = java.util.concurrent.atomic.AtomicReference<FutachaHttp?>(null)

    /** The port for an attachment's upload only: [http]'s setup without the 30 s call timeout (audit 2026-12-08 S05-01). */
    fun uploadHttp(): FutachaHttp = kept(uploadInstance) { uploadFactory() }

    /**
     * The client [holder] keeps, made by [make] on first use outside any lock (making one sets up TLS, which may read
     * the system's certificates: a caller on the main thread waited for a worker doing it under a monitor). Two first
     * uses at once may each make one; the first kept is the one every caller gets, and the other was never used: OkHttp
     * starts its threads and sockets on the first call, so it holds nothing.
     */
    private inline fun kept(holder: java.util.concurrent.atomic.AtomicReference<FutachaHttp?>, make: () -> FutachaHttp): FutachaHttp {
        while (true) {
            holder.get()?.let { return it }
            val made = make()
            if (holder.compareAndSet(null, made)) return made
        }
    }

    /** [make] last, so a trailing lambda sets it; [makeUpload] defaults to [make]. */
    internal fun resetForTest(makeUpload: (() -> FutachaHttp)? = null, make: (() -> FutachaHttp)? = null) = synchronized(this) {
        httpInstance.set(null)
        factory = make ?: { createAimogeFutachaHttp(AimogeAppVersion.value) }
        uploadInstance.set(null)
        uploadFactory = makeUpload ?: make ?: { createAimogeUploadFutachaHttp(AimogeAppVersion.value) }
    }
}


/** The あいもげ events between [from] and [to] (raw JSON) over the shared port, off the main thread. */
suspend fun fetchAimogeEvents(from: String, to: String): String =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        AimogeApi(AimogeSharedClient.http()).events(from, to)
    }

/** What the site tells of a thread's changing parts, without its posts (raw JSON), off the main thread. */
internal suspend fun fetchAimogeThreadState(slug: String, threadId: String): String =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        // Past any post's number: only the thread's own fields are wanted.
        AimogeApi(AimogeSharedClient.http()).threadState(threadId, after = 100_000, slug = slug)
    }

/** The boards (raw JSON), then a board's rules and its readers, off the main thread. */
internal suspend fun fetchAimogeBoards(): String =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { AimogeApi(AimogeSharedClient.http()).boards() }
internal suspend fun fetchAimogeBoardTerms(slug: String): String =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { AimogeApi(AimogeSharedClient.http()).boardTerms(slug) }
internal suspend fun fetchAimogeOnlineUsers(slug: String): String =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { AimogeApi(AimogeSharedClient.http()).onlineUsers(slug) }

/** How much is written on each board (raw JSON), off the main thread. */
internal suspend fun fetchAimogeBoardStats(): String =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { AimogeApi(AimogeSharedClient.http()).boardStats() }

/** How much room the archive of [slug] takes (raw JSON), off the main thread. */
internal suspend fun fetchAimogeArchiveStorage(slug: String): String =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { AimogeApi(AimogeSharedClient.http()).archiveStorage(slug) }

/** The writer over the shared port for what belongs to no thread (an event's 「興味あり」); it shares the app's one record. */
internal fun aimogeSharedWriter(): AimogeWriteRepository =
    AimogeWriteRepository(AimogeWriteApi(AimogeSharedClient.http()), { AimogeAuthRegistry.auth }, AimogeWriteRegistry.ledger())

/** A page of the あいもげ announcements (raw JSON) over the shared port, off the main thread. */
suspend fun fetchAimogeAnnouncements(limit: Int, offset: Int): String =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        AimogeApi(AimogeSharedClient.http()).announcements(limit, offset)
    }
