package com.valoser.futacha.shared.state

import com.valoser.futacha.shared.util.lowerHex
import okio.ByteString.Companion.encodeUtf8

private const val APP_LOCK_PASSWORD_HASH_PREFIX = "sha256-v1"
private const val APP_LOCK_SALT_BYTE_COUNT = 16
internal const val APP_LOCK_PASSWORD_MAX_LENGTH = 256
private const val APP_LOCK_PASSWORD_HASH_MAX_LENGTH = 128
private const val APP_LOCK_SALT_MAX_LENGTH = 64

internal const val APP_LOCK_PASSWORD_MIN_LENGTH = 4

/**
 * Owner 2026-12-07 (external review): stored in place of the hash when a damaged settings file lost it. The lock stays
 * set for everything that asks (snapshots, notifications, the stop screen); its screen asks for the device's screen
 * lock and then a new password instead of the old one. No password matches it.
 */
internal const val APP_LOCK_DEVICE_CREDENTIAL_MARKER = "device-credential-v1:"

internal fun isAppLockDeviceCredentialMarker(hash: String?): Boolean = hash?.trim() == APP_LOCK_DEVICE_CREDENTIAL_MARKER

/** What the stored lock value says. "Cannot be read" is not "not set": a lock whose value was damaged is still a lock. */
internal sealed interface StoredAppLock {
    /** Nothing stored, or the blank a turned-off lock leaves. */
    data object NotSet : StoredAppLock

    /** A value a password can be checked against, or the device-credential marker. */
    data class Set(val value: String) : StoredAppLock

    /** Something is stored that no password can ever match (damaged, or written by a later version). */
    data object Unreadable : StoredAppLock
}

/**
 * The one reading of the stored value: whether the app is locked, whether a password matches and what a damaged file's
 * recovery keeps all go by it. A looser look at "is it set" took a damaged value for no lock (the app opened, and titles
 * were shown outside it) or for a password that never matches (the person was shut out).
 */
internal fun readStoredAppLock(raw: String?): StoredAppLock {
    if (raw.isNullOrBlank()) return StoredAppLock.NotSet
    if (raw.length > APP_LOCK_PASSWORD_HASH_MAX_LENGTH) return StoredAppLock.Unreadable
    val value = raw.trim()
    val usable = value == APP_LOCK_DEVICE_CREDENTIAL_MARKER || parseLegacyAppLockHash(value) != null || parsePbkdf2AppLockHash(value) != null
    return if (usable) StoredAppLock.Set(value) else StoredAppLock.Unreadable
}

/**
 * The lock value every reader of the settings gets: null only when no lock is set. An unreadable one is
 * [APP_LOCK_DEVICE_CREDENTIAL_MARKER], as when a damaged settings file lost it: locked, and opened with the device's
 * screen lock and a new password.
 */
internal fun effectiveAppLockValue(raw: String?): String? = when (val stored = readStoredAppLock(raw)) {
    StoredAppLock.NotSet -> null
    is StoredAppLock.Set -> stored.value
    StoredAppLock.Unreadable -> APP_LOCK_DEVICE_CREDENTIAL_MARKER
}

/** [raw] when a password (or the marker) can be read from it, else null: for picking a hash out of a damaged file. */
internal fun sanitizeAppLockPasswordHash(raw: String?): String? = (readStoredAppLock(raw) as? StoredAppLock.Set)?.value

private class LegacyAppLockHash(val salt: String, val digest: String)

private val legacyDigestPattern = Regex("[0-9a-f]{64}")

private fun parseLegacyAppLockHash(value: String): LegacyAppLockHash? {
    val parts = value.split(':')
    if (parts.size != 3 || parts[0] != APP_LOCK_PASSWORD_HASH_PREFIX) return null
    val (_, salt, digest) = parts
    if (salt.isBlank() || salt.length > APP_LOCK_SALT_MAX_LENGTH || !legacyDigestPattern.matches(digest)) return null
    return LegacyAppLockHash(salt, digest)
}

internal fun buildAppLockPasswordHash(
    password: String,
    salt: String = generateAppLockSalt()
): String {
    require(isValidAppLockPassword(password)) { "App lock password length is invalid" }
    require(salt.isNotBlank() && salt.length <= APP_LOCK_SALT_MAX_LENGTH) { "App lock salt is invalid" }
    val digest = sha256Hex("$salt:$password")
    return "$APP_LOCK_PASSWORD_HASH_PREFIX:$salt:$digest"
}

internal fun verifyAppLockPassword(
    password: String,
    storedHash: String?
): Boolean {
    if (!isValidAppLockPassword(password)) return false
    val sanitized = sanitizeAppLockPasswordHash(storedHash) ?: return false
    if (sanitized == APP_LOCK_DEVICE_CREDENTIAL_MARKER) return false
    if (sanitized.startsWith("$APP_LOCK_PBKDF2_PREFIX:")) return verifyPbkdf2AppLockPassword(password, sanitized)
    val legacy = parseLegacyAppLockHash(sanitized) ?: return false
    return constantTimeEquals(sha256Hex("${legacy.salt}:$password"), legacy.digest)
}

internal fun isLegacyAppLockPasswordHash(storedHash: String?): Boolean =
    sanitizeAppLockPasswordHash(storedHash)?.startsWith("$APP_LOCK_PASSWORD_HASH_PREFIX:") == true

internal fun isValidAppLockPassword(password: String): Boolean {
    return password.length in APP_LOCK_PASSWORD_MIN_LENGTH..APP_LOCK_PASSWORD_MAX_LENGTH
}

private fun generateAppLockSalt(): String {
    return generateAppLockRandomBytes(APP_LOCK_SALT_BYTE_COUNT).toHexLowercase()
}

private fun constantTimeEquals(left: String, right: String): Boolean {
    if (left.length != right.length) return false
    var diff = 0
    left.indices.forEach { index ->
        diff = diff or (left[index].code xor right[index].code)
    }
    return diff == 0
}

private fun sha256Hex(input: String): String = input.encodeUtf8().sha256().hex()

private fun ByteArray.toHexLowercase(): String = lowerHex()
