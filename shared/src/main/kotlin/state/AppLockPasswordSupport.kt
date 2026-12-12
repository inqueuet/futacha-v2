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

internal fun sanitizeAppLockPasswordHash(raw: String?): String? {
    if (raw == null || raw.length > APP_LOCK_PASSWORD_HASH_MAX_LENGTH) return null
    val trimmed = raw.trim()
    if (trimmed.isBlank()) return null
    if (trimmed == APP_LOCK_DEVICE_CREDENTIAL_MARKER) return trimmed
    return trimmed.takeIf {
        (it.startsWith("$APP_LOCK_PASSWORD_HASH_PREFIX:") && it.count { character -> character == ':' } == 2) ||
            parsePbkdf2AppLockHash(it) != null
    }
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
    val parts = sanitized.split(':')
    if (parts.size != 3 || parts[0] != APP_LOCK_PASSWORD_HASH_PREFIX) return false
    val salt = parts[1]
    val expectedDigest = parts[2]
    if (salt.isBlank() || salt.length > APP_LOCK_SALT_MAX_LENGTH || expectedDigest.length != 64) return false
    val actualDigest = sha256Hex("$salt:$password")
    return constantTimeEquals(actualDigest, expectedDigest)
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
