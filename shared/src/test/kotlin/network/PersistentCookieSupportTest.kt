package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.network.cookie.Cookie
import com.valoser.futacha.shared.network.cookie.GMTDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PersistentCookieSupportTest {
    @Test
    fun domainHelpers_resolveAcceptsSameHostAndParentDomain() {
        assertEquals(
            "dec.2chan.net",
            resolvePersistentCookieDomain(null, "dec.2chan.net")
        )
        assertEquals(
            "2chan.net",
            resolvePersistentCookieDomain(".2chan.net", "dec.2chan.net")
        )
        assertEquals(
            "may.2chan.net",
            resolvePersistentCookieDomain("may.2chan.net", "may.2chan.net")
        )
        assertEquals(
            "google.com",
            resolvePersistentCookieDomain(".google.com", "lens.google.com")
        )
        assertEquals(
            "yandex.com",
            resolvePersistentCookieDomain(".yandex.com", "images.yandex.com")
        )
    }

    @Test
    fun domainHelpers_rejectPublicSuffixMismatchesAndInvalidHosts() {
        assertNull(resolvePersistentCookieDomain(".com", "dec.2chan.net"))
        assertNull(resolvePersistentCookieDomain("img.2chan.net", "dec.2chan.net"))
        assertNull(resolvePersistentCookieDomain("example.com", "sub.example.com"))
        assertNull(resolvePersistentCookieDomain("bad domain", "dec.2chan.net"))
        assertNull(resolvePersistentCookieDomain(".2chan.net", ""))
        assertNull(resolvePersistentCookieDomain("co.uk", "board.co.uk"))
        assertEquals("board.co.uk", resolvePersistentCookieDomain(null, "board.co.uk"))
    }

    @Test
    fun domainHelpers_matchAllowedDomainsAndIpAddresses() {
        assertTrue(persistentCookieDomainMatches("dec.2chan.net", "2chan.net"))
        assertTrue(persistentCookieDomainMatches("dec.2chan.net", ".2chan.net"))
        assertTrue(persistentCookieDomainMatches("dec.2chan.net", "dec.2chan.net", hostOnly = true))
        assertFalse(persistentCookieDomainMatches("sub.dec.2chan.net", "dec.2chan.net", hostOnly = true))
        assertFalse(persistentCookieDomainMatches("example.net", "2chan.net"))

        assertTrue(isPersistentCookieDomainAllowed("2chan.net"))
        assertTrue(isPersistentCookieDomainAllowed("192.168.0.1"))
        assertFalse(isPersistentCookieDomainAllowed("localhost"))
        assertFalse(isPersistentCookieDomainAllowed(".2chan.net"))
        assertFalse(isPersistentCookieDomainAllowed("bad domain"))

        assertTrue(isLikelyPersistentCookieIpAddress("192.168.0.1"))
        assertFalse(isLikelyPersistentCookieIpAddress("999.168.0.1"))
        assertFalse(isLikelyPersistentCookieIpAddress("2chan.net"))
    }

    @Test
    fun pathHelper_normalizesBlankAndRelativePaths() {
        assertEquals("/", normalizePersistentCookiePath(null))
        assertEquals("/", normalizePersistentCookiePath(" "))
        assertEquals("/b", normalizePersistentCookiePath("b"))
        assertEquals("/b/res", normalizePersistentCookiePath("/b/res"))
        assertTrue(isPersistentCookiePathAllowed("/b/res"))
        assertFalse(isPersistentCookiePathAllowed("/" + "x".repeat(2_048)))
        assertFalse(isPersistentCookiePathAllowed("/b\nres"))
    }

    @Test
    /**
     * The delete decision and the expiry agree for every pairing of Max-Age and Expires (RFC 6265 5.3: Max-Age decides
     * alone): a positive Max-Age with an Expires already past deleted a cookie the expiry kept.
     */
    fun expirationHelpers_deleteAgreesWithTheExpiryForEveryPairing() {
        val now = 1_000_000L
        for (maxAge in listOf(null, -1, 0, 5)) for (expires in listOf(null, now - 1, now, now + 60_000)) {
            val cookie = Cookie(name = "a", value = "1", maxAge = maxAge, expires = expires?.let(::GMTDate))
            val expiresAt = resolvePersistentCookieExpiresAt(cookie, now)
            val expected = (maxAge != null && maxAge <= 0) || (maxAge == null && expiresAt != null && expiresAt <= now)
            assertEquals(expected, shouldDeletePersistentCookie(cookie, now), "Max-Age=$maxAge Expires=$expires")
        }
        assertFalse(shouldDeletePersistentCookie(Cookie(name = "a", value = "1", maxAge = 86_400, expires = GMTDate(now - 3_600_000)), now))
    }

    @Test
    fun expirationHelpers_resolveAndDeleteFromMaxAgeAndExpires() {
        val now = 1_000L

        assertTrue(
            shouldDeletePersistentCookie(
                Cookie(name = "a", value = "1", maxAge = 0),
                now
            )
        )
        assertTrue(
            shouldDeletePersistentCookie(
                Cookie(name = "a", value = "1", expires = GMTDate(now)),
                now
            )
        )
        assertTrue(
            shouldDeletePersistentCookie(
                Cookie(name = "a", value = "1", maxAge = -1),
                now
            )
        )
        assertFalse(
            shouldDeletePersistentCookie(
                Cookie(name = "a", value = "1"),
                now
            )
        )
        assertEquals(
            6_000L,
            resolvePersistentCookieExpiresAt(
                Cookie(name = "a", value = "1", maxAge = 5),
                now
            )
        )
        assertEquals(
            Long.MAX_VALUE,
            resolvePersistentCookieExpiresAt(
                Cookie(name = "a", value = "1", maxAge = Int.MAX_VALUE),
                Long.MAX_VALUE - 1L
            )
        )
        assertNull(
            resolvePersistentCookieExpiresAt(
                Cookie(name = "a", value = "1", maxAge = -1),
                now
            )
        )
        assertEquals(
            9_000L,
            resolvePersistentCookieExpiresAt(
                Cookie(name = "a", value = "1", expires = GMTDate(9_000L)),
                now
            )
        )
    }

    @Test
    fun validationHelpers_rejectInvalidNameValueAndStoredCookie() {
        assertTrue(isPersistentCookieNameAllowed("cxyl"))
        assertFalse(isPersistentCookieNameAllowed(""))
        assertFalse(isPersistentCookieNameAllowed("bad name"))

        assertTrue(isPersistentCookieValueAllowed("abc123"))
        assertFalse(isPersistentCookieValueAllowed("bad\nvalue"))
        // SEC-01: only tab and visible ASCII, what OkHttp accepts in a request header.
        assertTrue(isPersistentCookieValueAllowed("a\tb ~!"))
        assertFalse(isPersistentCookieValueAllowed("a\u0001b"))
        assertFalse(isPersistentCookieValueAllowed("a\u007fb"))
        assertFalse(isPersistentCookieValueAllowed("\u00e9"))

        assertTrue(
            isStoredPersistentCookieAllowed(
                StoredCookie(
                    name = "cxyl",
                    value = "abc",
                    domain = "2chan.net",
                    path = "/"
                )
            )
        )
        assertFalse(
            isStoredPersistentCookieAllowed(
                StoredCookie(
                    name = "bad name",
                    value = "abc",
                    domain = "2chan.net",
                    path = "/"
                )
            )
        )
        assertFalse(
            isStoredPersistentCookieAllowed(
                StoredCookie(
                    name = "cxyl",
                    value = "abc",
                    domain = "localhost",
                    path = "/"
                )
            )
        )
    }

    // The two copies of the cookie file (the backup read when the primary is broken, a damaged file never written over
    // a good copy) are CopiedFile's, tested in CopiedFileTest and PersistentCookieFileFaultTest. The backup no longer
    // keeps the content from before each write: that brought deleted cookies back.

    @Test
    fun snapshotHelpers_revisionGateRejectsOlderOrSameRevision() {
        assertFalse(
            shouldPersistCookieSnapshotRevision(
                persistedRevision = 2L,
                snapshotRevision = 1L
            )
        )
        assertFalse(
            shouldPersistCookieSnapshotRevision(
                persistedRevision = 2L,
                snapshotRevision = 2L
            )
        )
        assertTrue(
            shouldPersistCookieSnapshotRevision(
                persistedRevision = 2L,
                snapshotRevision = 3L
            )
        )
    }

    @Test
    fun snapshotHelpers_normalizesCorruptNearOverflowRevision() {
        assertEquals(0L, normalizePersistentCookieSnapshotRevision(Long.MAX_VALUE))
        assertEquals(0L, normalizePersistentCookieSnapshotRevision(-1L))
        assertEquals(42L, normalizePersistentCookieSnapshotRevision(42L))
    }

    @Test
    fun transactionCoordinator_commitAndRollbackFollowTransactionState() = kotlinx.coroutines.runBlocking {
        val coordinator = PersistentCookieTransactionCoordinator<String, String>("PersistentCookieSupportTest")
        val snapshot = linkedMapOf("a" to "1")
        val transactionId = coordinator.begin(snapshot)

        assertFalse(coordinator.shouldPersistImmediately(transactionId))
        assertTrue(coordinator.shouldPersistImmediately(null))

        coordinator.mutableSnapshotFor(transactionId)?.put("a", "2")
        coordinator.rollback(transactionId = transactionId)

        assertNull(coordinator.snapshotFor(transactionId))

        val committedId = coordinator.begin(snapshot)
        coordinator.mutableSnapshotFor(committedId)?.put("b", "2")
        coordinator.mutableSnapshotFor(committedId)?.remove("a")
        val applied = linkedMapOf("a" to "1", "external" to "3")
        val commitPayload = coordinator.commit(
            transactionId = committedId,
            applyChanges = { baseSnapshot, stagedSnapshot, _ ->
                (baseSnapshot.keys + stagedSnapshot.keys).forEach { key ->
                    val stagedValue = stagedSnapshot[key]
                    if (baseSnapshot[key] == stagedValue) return@forEach
                    if (stagedValue == null) {
                        applied.remove(key)
                    } else {
                        applied[key] = stagedValue
                    }
                }
                true
            },
            createSnapshot = { "committed" }
        )

        assertEquals("committed", commitPayload)
        assertEquals(linkedMapOf("external" to "3", "b" to "2"), applied)
        assertTrue(coordinator.shouldPersistImmediately(null))
    }

    @Test
    fun transactionCoordinator_supportsMultipleActiveTransactions() {
        val coordinator = PersistentCookieTransactionCoordinator<String, String>("PersistentCookieSupportTest")
        val snapshot = linkedMapOf("a" to "1")
        val firstId = coordinator.begin(snapshot)
        val secondId = coordinator.begin(snapshot)

        coordinator.mutableSnapshotFor(firstId)?.put("first", "2")
        coordinator.mutableSnapshotFor(secondId)?.put("second", "3")

        assertFalse(coordinator.shouldPersistImmediately(firstId))
        assertFalse(coordinator.shouldPersistImmediately(secondId))
        assertEquals("2", coordinator.snapshotFor(firstId)?.get("first"))
        assertEquals("3", coordinator.snapshotFor(secondId)?.get("second"))

        coordinator.rollback(firstId)
        assertNull(coordinator.snapshotFor(firstId))
        assertEquals("3", coordinator.snapshotFor(secondId)?.get("second"))
    }
}
