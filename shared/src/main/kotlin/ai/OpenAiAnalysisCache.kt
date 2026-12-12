package com.valoser.futacha.shared.ai

import kotlin.time.Clock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okio.ByteString.Companion.encodeUtf8

internal fun aiDigest(value: String): String = value.encodeUtf8().sha256().hex()

@Serializable
internal data class AiCachedResult(val createdAt: Long, val value: JsonElement)

/**
 * Where the analysis results are kept (Phase 14 stage 4, 11-S10: a Room table on Android, in place of one JSON file
 * rewritten whole after every change). Results carry no source text or keys.
 */
internal interface AiAnalysisCacheBackend {
    suspend fun get(key: String): AiCachedResult?
    /** Stores [entry] under [key] and keeps the newest [maxEntries]. */
    suspend fun put(key: String, entry: AiCachedResult, maxEntries: Int)
    suspend fun remove(key: String)
    /** The results of the old JSON file, added once; keys already stored keep their value. */
    suspend fun importIfAbsent(entries: Map<String, AiCachedResult>)
}

/** The process-local backend: where the platform has no table (tests, and a table that failed to open). */
internal class InMemoryAiAnalysisCacheBackend : AiAnalysisCacheBackend {
    private val entries = linkedMapOf<String, AiCachedResult>()
    override suspend fun get(key: String) = entries[key]
    override suspend fun put(key: String, entry: AiCachedResult, maxEntries: Int) {
        entries.remove(key)
        entries[key] = entry
        while (entries.size > maxEntries) entries.remove(entries.keys.first())
    }
    override suspend fun remove(key: String) { entries.remove(key) }
    override suspend fun importIfAbsent(entries: Map<String, AiCachedResult>) {
        entries.forEach { (key, value) -> if (key !in this.entries) this.entries[key] = value }
    }

    /** Everything stored, as text (tests check no source text or key is in it). */
    internal fun dump(): String = entries.toString()
}

/**
 * All access is serialized by AiConnectionStore.analysisMutex. A result lives a day. The old JSON file
 * ([AiConnectionStorage.readLegacyCache]) is taken into the backend on the first use and then deleted; a run cut off
 * between the two takes it in again, which changes nothing (keys already there are kept).
 */
internal class OpenAiAnalysisCache(
    private val storage: AiConnectionStorage,
    backendFactory: () -> AiAnalysisCacheBackend? = storage::analysisCacheBackend,
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    // Made on the first analysis, not when the connection store is (the store is made at start-up).
    private val backend: AiAnalysisCacheBackend by lazy { backendFactory() ?: InMemoryAiAnalysisCacheBackend() }
    private var imported = false

    private suspend fun ensureImported() {
        if (imported) return
        imported = true
        try {
            storage.readLegacyCache()?.takeIf { it.length <= LEGACY_MAX_CHARS }?.let { text ->
                val legacy = runCatching { Json.decodeFromString<Map<String, AiCachedResult>>(text) }.getOrNull()
                if (legacy != null) backend.importIfAbsent(legacy.filterValues { fresh(it) })
            }
            storage.deleteLegacyCache()
        } catch (_: Exception) { /* Cache loss is recoverable; credentials are separate. */ }
    }

    private fun fresh(entry: AiCachedResult) = nowMillis() - entry.createdAt in 0..LIFETIME_MILLIS

    suspend fun get(key: String): JsonElement? {
        ensureImported()
        val entry = runCatching { backend.get(key) }.getOrNull() ?: return null
        if (!fresh(entry)) {
            // An old entry that could not be removed is only skipped again next time.
            val _ = runCatching { backend.remove(key) }
            return null
        }
        return entry.value
    }

    suspend fun put(key: String, value: JsonElement) {
        ensureImported()
        // A full disk keeps the result out of the cache only; the analysis itself succeeded.
        val _ = runCatching { backend.put(key, AiCachedResult(nowMillis(), value), MAX_ENTRIES) }
    }

    /** Each put is written at once now; kept for the callers' finally blocks. */
    fun flush() = Unit

    internal companion object {
        const val MAX_ENTRIES = 4096
        const val LIFETIME_MILLIS = 86_400_000L
        const val LEGACY_MAX_CHARS = 4_000_000
    }
}
