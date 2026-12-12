@file:OptIn(ExperimentalUnsignedTypes::class)

package com.valoser.futacha.shared.network.aimoge

import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString
import kotlin.coroutines.coroutineContext

/** Shown when the server asks for a proof the app cannot make (an unknown algorithm, or far too much work). */
const val AIMOGE_ALTCHA_CHANGED_MESSAGE = "書き込みの確かめの形が変わりました。アプリの更新をお待ちください"

/** The largest `maxnumber` solved (100 times what was seen, so the device is never busy for long). */
const val AIMOGE_ALTCHA_MAX_NUMBER = 10_000_000L

data class AimogeAltchaChallenge(
    val algorithm: String,
    val challenge: String,
    val maxNumber: Long,
    val salt: String,
    val signature: String
)

/** Reads `GET /altcha`; null when a field is missing. `maxnumber` may be a long or a decimal like `1e5`. */
internal fun parseAimogeAltcha(obj: JsonObject): AimogeAltchaChallenge? {
    fun str(key: String) = (obj[key] as? JsonPrimitive)?.contentOrNull
    val max = str("maxnumber")?.let { it.toLongOrNull() ?: it.toDoubleOrNull()?.takeIf { d -> d.isFinite() && d >= 0 }?.toLong() }
    return AimogeAltchaChallenge(
        algorithm = str("algorithm") ?: return null,
        challenge = str("challenge")?.lowercase() ?: return null,
        maxNumber = max ?: return null,
        salt = str("salt") ?: return null,
        signature = str("signature") ?: return null
    )
}

/** Whether [challenge] is a kind the app solves (SHA-256/384/512 within [AIMOGE_ALTCHA_MAX_NUMBER]). */
fun isAimogeAltchaSolvable(challenge: AimogeAltchaChallenge): Boolean =
    aimogeAltchaHasher(challenge.algorithm) != null && challenge.maxNumber in 0..AIMOGE_ALTCHA_MAX_NUMBER

private fun aimogeAltchaHasher(algorithm: String): ((ByteArray) -> String)? = when (algorithm.uppercase()) {
    "SHA-256" -> { b -> b.toByteString().sha256().hex() }
    "SHA-384" -> { b -> sha384(b).toByteString().hex() }
    "SHA-512" -> { b -> b.toByteString().sha512().hex() }
    else -> null
}

/**
 * Finds the number whose hash of `salt + number` is the challenge, the Web client's way, and returns the answer to put
 * in the post body (base64 of the JSON); null when not found or not solvable. Cancellable.
 */
suspend fun solveAimogeAltcha(challenge: AimogeAltchaChallenge): String? {
    val hash = aimogeAltchaHasher(challenge.algorithm) ?: return null
    if (challenge.maxNumber !in 0..AIMOGE_ALTCHA_MAX_NUMBER) return null
    val salt = challenge.salt.encodeToByteArray()
    for (n in 0..challenge.maxNumber) {
        if (n % 2_000L == 0L) coroutineContext.ensureActive()
        if (hash(salt + n.toString().encodeToByteArray()) == challenge.challenge) {
            return aimogeAltchaPayload(challenge, n)
        }
    }
    return null
}

internal fun aimogeAltchaPayload(challenge: AimogeAltchaChallenge, number: Long): String = buildJsonObject {
    put("algorithm", challenge.algorithm)
    put("challenge", challenge.challenge)
    put("number", number)
    put("salt", challenge.salt)
    put("signature", challenge.signature)
}.toString().encodeUtf8().base64()

/** Phase 14 stage 4 (11-S5): the platform's SHA-384 (okio has none; the hand-written one gave the same values). */
internal fun sha384(input: ByteArray): ByteArray = java.security.MessageDigest.getInstance("SHA-384").digest(input)
