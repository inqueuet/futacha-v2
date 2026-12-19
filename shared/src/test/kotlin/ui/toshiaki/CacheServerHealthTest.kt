package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.util.JvmFileSystem
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The cache server's health check: none while the switch is off; a record speaks only for the server it names, so a
 * change of address is checked at once and the earlier server's record is not used; an answer that comes after the
 * address changed, or the switch went off, is not stored; and the five values are written in one change.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class CacheServerHealthTest {
    private val utc = TimeZone.UTC
    private val now = 1_800_000_000_000L
    private val a = "https://a.example.com"
    private val b = "https://b.example.com"
    private val client: FutachaHttp = java.lang.reflect.Proxy.newProxyInstance(
        FutachaHttp::class.java.classLoader, arrayOf(FutachaHttp::class.java)
    ) { _, _, _ -> error("the test asks through the probe it passes") } as FutachaHttp

    private fun answered(url: String, at: Long = now) = mapOf(
        TOSHIAKI_CACHE_ENABLED_KEY to "ON", TOSHIAKI_CACHE_BASE_URL_KEY to url,
        TOSHIAKI_CACHE_AVAILABLE_KEY to "ON", TOSHIAKI_CACHE_CHECK_TIME_KEY to "$at",
        TOSHIAKI_CACHE_STATUS_DATE_KEY to formatCompatCacheStatusDate(at, utc), TOSHIAKI_CACHE_STATUS_URL_KEY to url,
    )

    @Test
    fun noCheckWhileTheSwitchIsOffWhateverTheRecord() {
        val records = listOf(emptyMap(), answered(a), answered(a) + (TOSHIAKI_CACHE_STATUS_DATE_KEY to "old"),
            answered(a) + (TOSHIAKI_CACHE_STATUS_URL_KEY to b), answered(a) + (TOSHIAKI_CACHE_AVAILABLE_KEY to "OFF"))
        for (record in records) for (off in listOf(null, "OFF", "")) {
            val preferences = if (off == null) record - TOSHIAKI_CACHE_ENABLED_KEY else record + (TOSHIAKI_CACHE_ENABLED_KEY to off)
            assertNull(toshiakiCacheHealthCheckDue(preferences, now, utc), "$preferences")
        }
    }

    @Test
    fun aRecordSpeaksOnlyForTheServerItNames() {
        assertNull(toshiakiCacheHealthCheckDue(answered(a), now, utc), "the same server, answered this hour")
        val changed = answered(a) + (TOSHIAKI_CACHE_BASE_URL_KEY to b)
        assertEquals(b, assertNotNull(toshiakiCacheHealthCheckDue(changed, now, utc)).url, "another server is checked at once")
        assertTrue(toshiakiCacheServerAnswering(answered(a)))
        assertFalse(toshiakiCacheServerAnswering(changed), "the earlier server's record is not this one's")
        assertFalse(toshiakiCacheServerAnswering(answered(a) - TOSHIAKI_CACHE_STATUS_URL_KEY), "a record naming no server")
        assertNotNull(toshiakiCacheHealthCheckDue(answered(a) - TOSHIAKI_CACHE_STATUS_URL_KEY, now, utc))
    }

    /** A slow answer of server A that comes after the address was changed to B is not stored; B's is. */
    @Test
    fun anAnswerAfterTheAddressChangedIsNotStored() = withStore { store ->
        store.savePreferences(mapOf(TOSHIAKI_CACHE_ENABLED_KEY to "ON", TOSHIAKI_CACHE_BASE_URL_KEY to a))
        val checkA = assertNotNull(toshiakiCacheHealthCheckDue(store.preferences.first(), now, utc))
        val release = CompletableDeferred<Unit>()
        val slow = async {
            runToshiakiCacheHealthCheck(store, client, checkA, now) { _, url, at -> release.await(); ToshiakiCacheServerStatus(true, "A $url", at) }
        }
        store.savePreference(TOSHIAKI_CACHE_BASE_URL_KEY, b)
        val checkB = assertNotNull(toshiakiCacheHealthCheckDue(store.preferences.first(), now, utc))
        assertTrue(runToshiakiCacheHealthCheck(store, client, checkB, now) { _, _, at -> ToshiakiCacheServerStatus(false, "B down", at) })
        release.complete(Unit)
        assertFalse(slow.await(), "A's answer is not B's")
        val stored = store.preferences.first()
        assertEquals("OFF", stored[TOSHIAKI_CACHE_AVAILABLE_KEY])
        assertEquals(b, stored[TOSHIAKI_CACHE_STATUS_URL_KEY])
        assertFalse(toshiakiCacheServerAnswering(stored))
    }

    @Test
    fun anAnswerAfterTheSwitchWentOffIsNotStored() = withStore { store ->
        store.savePreferences(mapOf(TOSHIAKI_CACHE_ENABLED_KEY to "ON", TOSHIAKI_CACHE_BASE_URL_KEY to a))
        val check = assertNotNull(toshiakiCacheHealthCheckDue(store.preferences.first(), now, utc))
        val stored = runToshiakiCacheHealthCheck(store, client, check, now) { _, _, at ->
            store.savePreference(TOSHIAKI_CACHE_ENABLED_KEY, "OFF")
            ToshiakiCacheServerStatus(true, "up", at)
        }
        assertFalse(stored)
        assertNull(store.preferences.first()[TOSHIAKI_CACHE_AVAILABLE_KEY])
    }

    /** All five values or none: a write that fails part way leaves the earlier record whole. */
    @Test
    fun theFiveValuesAreOneChange() = withStore { store ->
        store.savePreferences(answered(a))
        val before = store.preferences.first()
        assertFailsWith<IllegalArgumentException> {
            store.savePreferencesIfUnchanged(
                expected = mapOf(TOSHIAKI_CACHE_ENABLED_KEY to "ON"),
                values = mapOf(TOSHIAKI_CACHE_AVAILABLE_KEY to "OFF", TOSHIAKI_CACHE_STATUS_KEY to "x".repeat(1_000_000)),
            )
        }
        assertEquals(before, store.preferences.first())
        val check = ToshiakiCacheHealthCheck(a, a)
        assertTrue(runToshiakiCacheHealthCheck(store, client, check, now + 1) { _, _, at -> ToshiakiCacheServerStatus(false, "down", at) })
        val after = store.preferences.first()
        assertEquals(listOf("OFF", "${now + 1}", a), listOf(after[TOSHIAKI_CACHE_AVAILABLE_KEY], after[TOSHIAKI_CACHE_CHECK_TIME_KEY], after[TOSHIAKI_CACHE_STATUS_URL_KEY]))
        assertTrue(after[TOSHIAKI_CACHE_STATUS_KEY].orEmpty().endsWith("down"))
    }

    private fun withStore(block: suspend kotlinx.coroutines.CoroutineScope.(com.valoser.futacha.shared.state.classicstore.AndroidCompatibilityStore) -> Unit) = runBlocking<Unit> {
        val root = Files.createTempDirectory("futacha-cache-health").toFile()
        try {
            val store = androidCompatibilityStore(JvmFileSystem(root))
            store.initialize()
            block(store)
        } finally { root.deleteRecursively() }
    }
}
