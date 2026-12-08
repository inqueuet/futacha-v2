package com.valoser.futacha.shared.state

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.sync.withLock

/**
 * `pbkdf2-v1:<iterations>:<salt hex32>:<hash hex64>` — PBKDF2-HMAC-SHA256 over the
 * UTF-8 bytes of the password, salt = the 16 decoded salt bytes, 32-byte output.
 *
 * PBKDF2 is written over [Mac] instead of `SecretKeyFactory("PBKDF2WithHmacSHA256")`
 * because providers differ in how they turn the `char[]` password into bytes
 * (old Android providers used only the low 8 bits); here the bytes are always UTF-8.
 */
internal const val APP_LOCK_PBKDF2_PREFIX = "pbkdf2-v1"
internal const val APP_LOCK_PBKDF2_MIN_ITERATIONS = 100_000
internal const val APP_LOCK_PBKDF2_MAX_ITERATIONS = 2_000_000
private const val APP_LOCK_PBKDF2_SALT_BYTES = 16
private const val APP_LOCK_PBKDF2_HASH_BYTES = 32

private val hexPattern = Regex("[0-9a-f]+")

internal data class AppLockPbkdf2Hash(val iterations: Int, val salt: ByteArray, val hash: ByteArray)

internal fun parsePbkdf2AppLockHash(raw: String): AppLockPbkdf2Hash? {
    val parts = raw.split(':')
    if (parts.size != 4 || parts[0] != APP_LOCK_PBKDF2_PREFIX) return null
    val iterationsText = parts[1]
    if (iterationsText.isEmpty() || iterationsText.length > 7 || iterationsText.any { it !in '0'..'9' }) return null
    if (iterationsText.length > 1 && iterationsText[0] == '0') return null
    val iterations = iterationsText.toInt()
    if (iterations !in APP_LOCK_PBKDF2_MIN_ITERATIONS..APP_LOCK_PBKDF2_MAX_ITERATIONS) return null
    val salt = parts[2].decodeLowerHex(APP_LOCK_PBKDF2_SALT_BYTES) ?: return null
    val hash = parts[3].decodeLowerHex(APP_LOCK_PBKDF2_HASH_BYTES) ?: return null
    return AppLockPbkdf2Hash(iterations, salt, hash)
}

internal fun buildPbkdf2AppLockPasswordHash(
    password: String,
    iterations: Int,
    salt: ByteArray = generateAppLockRandomBytes(APP_LOCK_PBKDF2_SALT_BYTES)
): String {
    require(isValidAppLockPassword(password)) { "App lock password length is invalid" }
    require(iterations in APP_LOCK_PBKDF2_MIN_ITERATIONS..APP_LOCK_PBKDF2_MAX_ITERATIONS) { "Iterations out of range" }
    require(salt.size == APP_LOCK_PBKDF2_SALT_BYTES) { "App lock salt is invalid" }
    val hash = pbkdf2HmacSha256(password.encodeToByteArray(), salt, iterations)
    return "$APP_LOCK_PBKDF2_PREFIX:$iterations:${salt.toLowerHex()}:${hash.toLowerHex()}"
}

internal fun verifyPbkdf2AppLockPassword(password: String, storedHash: String): Boolean {
    if (!isValidAppLockPassword(password)) return false
    val parsed = parsePbkdf2AppLockHash(storedHash) ?: return false
    val actual = pbkdf2HmacSha256(password.encodeToByteArray(), parsed.salt, parsed.iterations)
    return MessageDigest.isEqual(actual, parsed.hash)
}

/** RFC 8018 PBKDF2 with HMAC-SHA256, one 32-byte block. */
internal fun pbkdf2HmacSha256(password: ByteArray, salt: ByteArray, iterations: Int): ByteArray {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(password, "HmacSHA256"))
    mac.update(salt)
    mac.update(byteArrayOf(0, 0, 0, 1))
    var block = mac.doFinal()
    val result = block.copyOf()
    repeat(iterations - 1) {
        block = mac.doFinal(block)
        for (index in result.indices) result[index] = (result[index].toInt() xor block[index].toInt()).toByte()
    }
    return result
}

private fun String.decodeLowerHex(byteCount: Int): ByteArray? {
    if (length != byteCount * 2 || !hexPattern.matches(this)) return null
    return ByteArray(byteCount) { index -> substring(index * 2, index * 2 + 2).toInt(16).toByte() }
}

private fun ByteArray.toLowerHex(): String = joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

private const val APP_LOCK_PBKDF2_TARGET_MILLIS = 200L
private const val APP_LOCK_PBKDF2_PROBE_ITERATIONS = 20_000

/** Iterations that take about [APP_LOCK_PBKDF2_TARGET_MILLIS] given a probe of [probeIterations] in [probeNanos]. */
internal fun appLockPbkdf2IterationsFor(probeIterations: Int, probeNanos: Long): Int {
    if (probeNanos <= 0L) return APP_LOCK_PBKDF2_MAX_ITERATIONS
    val scaled = probeIterations.toDouble() * APP_LOCK_PBKDF2_TARGET_MILLIS * 1_000_000.0 / probeNanos
    val rounded = (scaled / 1_000.0).toLong() * 1_000L
    return rounded.coerceIn(APP_LOCK_PBKDF2_MIN_ITERATIONS.toLong(), APP_LOCK_PBKDF2_MAX_ITERATIONS.toLong()).toInt()
}

@Volatile
private var measuredAppLockPbkdf2Iterations: Int? = null
private val appLockPbkdf2MeasureMutex = kotlinx.coroutines.sync.Mutex()

/** Measured once per process on [kotlinx.coroutines.Dispatchers.Default]. */
internal suspend fun appLockPbkdf2Iterations(): Int {
    measuredAppLockPbkdf2Iterations?.let { return it }
    return appLockPbkdf2MeasureMutex.withLock {
        measuredAppLockPbkdf2Iterations ?: kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val password = "probe".encodeToByteArray()
            val salt = ByteArray(16)
            // The first run warms up the JIT and the provider lookup.
            pbkdf2HmacSha256(password, salt, APP_LOCK_PBKDF2_PROBE_ITERATIONS / 4)
            val start = System.nanoTime()
            pbkdf2HmacSha256(password, salt, APP_LOCK_PBKDF2_PROBE_ITERATIONS)
            appLockPbkdf2IterationsFor(APP_LOCK_PBKDF2_PROBE_ITERATIONS, System.nanoTime() - start)
        }.also { measuredAppLockPbkdf2Iterations = it }
    }
}

/** Builds a new-format hash off the main thread with this device's iteration count. */
internal suspend fun buildAppLockPasswordHashMeasured(password: String): String {
    val iterations = appLockPbkdf2Iterations()
    return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        buildPbkdf2AppLockPasswordHash(password, iterations)
    }
}
