package com.valoser.futacha.shared.network.aimoge

import com.valoser.futacha.shared.network.http.FutachaHttp

/**
 * The app's one あいもげ port (no cookies, no redirects, no replay), made on first use and never closed: it lives as
 * long as the process. OkHttp's pool closes idle connections by itself, and never closing it removes the risk of
 * closing a client (and its TLS sockets) on the main thread (13.3 / 230).
 */
object AimogeSharedClient {
    @Volatile private var factory: () -> FutachaHttp = { createAimogeFutachaHttp(AimogeAppVersion.value) }
    @Volatile private var httpInstance: FutachaHttp? = null

    /**
     * The あいもげ use through the app's port (10-7), made once. On OkHttp it is the use of the root setup with the
     * 30 s request limit as OkHttp's call timeout (one hop: あいもげ redirects are not followed).
     */
    fun http(): FutachaHttp = httpInstance ?: synchronized(this) {
        httpInstance ?: factory().also { httpInstance = it }
    }

    @Volatile private var uploadFactory: () -> FutachaHttp = { createAimogeUploadFutachaHttp(AimogeAppVersion.value) }
    @Volatile private var uploadInstance: FutachaHttp? = null

    /** The port for an attachment's upload only: [http]'s setup without the 30 s call timeout (audit 2026-12-08 S05-01). */
    fun uploadHttp(): FutachaHttp = uploadInstance ?: synchronized(this) {
        uploadInstance ?: uploadFactory().also { uploadInstance = it }
    }

    /** [make] last, so a trailing lambda sets it; [makeUpload] defaults to [make]. */
    internal fun resetForTest(makeUpload: (() -> FutachaHttp)? = null, make: (() -> FutachaHttp)? = null) = synchronized(this) {
        httpInstance = null
        factory = make ?: { createAimogeFutachaHttp(AimogeAppVersion.value) }
        uploadInstance = null
        uploadFactory = makeUpload ?: make ?: { createAimogeUploadFutachaHttp(AimogeAppVersion.value) }
    }
}

/** The あいもげ board list (`/boards`) over the shared port, off the main thread. Screens call this, not HTTP. */
suspend fun loadAimogeBoardsShared(): List<com.valoser.futacha.shared.repo.aimoge.AimogeBoardInfo> =
    kotlinx.coroutines.withContext(com.valoser.futacha.shared.util.AppDispatchers.io) {
        val repository = com.valoser.futacha.shared.repo.aimoge.AimogeBoardRepository.sharedClient()
        try { repository.boards() } finally { repository.close() }
    }

/** The あいもげ events between [from] and [to] (raw JSON) over the shared port, off the main thread. */
suspend fun fetchAimogeEvents(from: String, to: String): String =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        AimogeApi(AimogeSharedClient.http()).events(from, to)
    }
