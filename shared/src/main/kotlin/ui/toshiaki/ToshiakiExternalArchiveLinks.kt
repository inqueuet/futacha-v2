@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.network.httpActionResultIsUnknown
import com.valoser.futacha.shared.network.provesTheActionWasNotSent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import com.valoser.futacha.shared.network.BodyStatuses
import com.valoser.futacha.shared.util.cutText
import com.valoser.futacha.shared.network.http.*
import com.valoser.futacha.shared.network.readBoundedHttpResponseText
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.network.http.FutachaHttp
import com.valoser.futacha.shared.network.http.HttpHeaders
import com.valoser.futacha.shared.network.url.Parameters
import com.valoser.futacha.shared.network.url.encodeURLParameter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private const val TOSHIAKI_EXTERNAL_ARCHIVE_RESPONSE_MAX_BYTES = 2 * 1024 * 1024
private val toshiakiMayBoardUrlRegex = Regex("^https?://may\\.2chan\\.net/b/", RegexOption.IGNORE_CASE)
private val toshiakiImgBoardUrlRegex = Regex("^https?://img\\.2chan\\.net/b/", RegexOption.IGNORE_CASE)
private val toshiakiMayHostRegex = Regex("^https?://may\\.2chan\\.net", RegexOption.IGNORE_CASE)
private val toshiakiFutapoThreadRegex = Regex(
    "^https?://(may|img)\\.2chan\\.net/b/res/([0-9]+)\\.htm(?:[?#].*)?$",
    RegexOption.IGNORE_CASE
)

/** URL builders reproduced from the reference app's external archive actions. */
internal fun buildCompatFtbucketUrl(threadUrl: String): String =
    "https://dev2.ftbucket.info/scdev2/scrapshot.php?rooturl=${threadUrl.encodeURLParameter()}"

internal fun buildCompatForestUrl(threadUrl: String): String? {
    if (!toshiakiMayBoardUrlRegex.containsMatchIn(threadUrl)) {
        return null
    }
    return threadUrl.replaceFirst(
        toshiakiMayHostRegex,
        "https://futabaforest.net"
    )
}

internal fun buildCompatFutapoUrl(threadUrl: String): String? {
    val match = toshiakiFutapoThreadRegex.find(threadUrl) ?: return null
    val board = "${match.groupValues[1].lowercase()}_b"
    return "https://kako.futakuro.com/futa/$board/${match.groupValues[2]}/"
}

/** The registrations under way, and the threads this process registered with the page it was told: by thread. */
private val tsumanneUnderWay = java.util.concurrent.ConcurrentHashMap<String, CompletableDeferred<Result<String>?>>()
private val tsumanneRegistered = java.util.concurrent.ConcurrentHashMap<String, String>()

private fun tsumanneKey(threadUrl: String): String = threadUrl.substringAfter("://").substringBefore('#').substringBefore('?').lowercase()

/**
 * Registers a thread in つまんね。 and returns its board landing page. A registration is not idempotent there, so a thread
 * is registered by one call at a time, from whichever screen or mode: a second press waits for the first one's answer,
 * and a thread this process registered is not sent again while the site's index does not list it yet. Once the sending
 * began, leaving the screen does not cut it: its answer decides whether another press may send.
 */
internal suspend fun registerCompatTsumanne(
    client: FutachaHttp,
    threadUrl: String,
    title: String
): Result<String> {
    val key = tsumanneKey(threadUrl)
    while (true) {
        val mine = CompletableDeferred<Result<String>?>()
        val other = tsumanneUnderWay.putIfAbsent(key, mine)
        if (other != null) {
            // Null: that one was given up before it sent anything, so this one takes its place.
            other.await()?.let { return it }
            continue
        }
        var answer: Result<String>? = null
        try {
            answer = tsumanneRegistered[key]?.let { Result.success(it) } ?: registerOnTsumanne(client, threadUrl, title, key)
            return answer
        } finally {
            val _ = tsumanneUnderWay.remove(key, mine)
            val _ = mine.complete(answer)
        }
    }
}

/** A registration that was sent, or may have been, whose answer is not known: never told as "could not register". */
internal class TsumanneRegistrationUnknownException(cause: Throwable? = null) : com.valoser.futacha.shared.network.NetworkException(
    "つまんね。への登録を送りましたが、結果を確認できませんでした。少し待ってから、つまんね。で登録されているか確認してください。", null, cause,
)

private suspend fun registerOnTsumanne(
    client: FutachaHttp,
    threadUrl: String,
    title: String,
    key: String
): Result<String> = runSuspendCatchingPreservingCancellation {
    val baseUrl = when {
        toshiakiMayBoardUrlRegex.containsMatchIn(threadUrl) ->
            "https://tsumanne.net/my/"
        toshiakiImgBoardUrlRegex.containsMatchIn(threadUrl) ->
            "https://tsumanne.net/si/"
        else -> error("つまんね。ではmayかimg以外のスレは登録できません")
    }

    // The reference app first checks the JSON index. A direct registration
    // POST is not idempotent on tsumanne.net and can create duplicates.
    // Streamed so the bounded reader applies before the body is buffered.
    val lookupBody = client.get(
        // D.Server.Cache.Json.Display in reference app resolves to "w".
        urlWithQuery("${baseUrl}indexes.php", "w" to threadUrl, "sbmt" to "URL", "format" to "json"),
        listOf(HttpHeaders.Referrer to baseUrl),
    ) { lookupResponse ->
        val text = readBoundedHttpResponseText(
            lookupResponse, BodyStatuses.AnyStatus("its status is checked after the read"),
            TOSHIAKI_EXTERNAL_ARCHIVE_RESPONSE_MAX_BYTES
        )
        check(lookupResponse.isSuccess) {
            "つまんね。の登録確認に失敗しました（HTTP ${lookupResponse.status}）"
        }
        text
    }
    val lookupJson = runCatching { Json.parseToJsonElement(lookupBody).jsonObject }
        .getOrElse { error("つまんね。の応答を解釈できませんでした") }
    when (lookupJson["success"]?.jsonPrimitive?.booleanOrNull) {
        true -> {
            val path = lookupJson["path"]?.jsonPrimitive?.contentOrNull
                ?: lookupJson["logs"]?.jsonArray
                    ?.firstOrNull()
                    ?.jsonObject
                    ?.get("path")
                    ?.jsonPrimitive
                    ?.contentOrNull
            if (!path.isNullOrBlank()) {
                return@runSuspendCatchingPreservingCancellation "https://tsumanne.net/${path.trimStart('/')}"
            }
            // The current service reports an unregistered URL as
            // success:true with an empty logs array; continue to POST.
        }
        false -> Unit // Not registered yet; continue with the reference POST.
        null -> error("つまんね。の応答を解釈できませんでした")
    }

    withContext(NonCancellable) {
    val responseBody = try { client.execute(HttpRequestSpec(
        HttpMethodName.POST,
        "${baseUrl}input.php",
        headers = listOf(HttpHeaders.Referrer to baseUrl),
        body = HttpBodySpec.Form(listOf(
            "url" to threadUrl,
            "category" to title.lineSequence().firstOrNull()?.trim().orEmpty().cutText(50),
            "sbmt" to "追加",
        )),
    )) { response ->
        // A gateway's 5xx can come after the site took it: not known, like an answer that never came.
        if (httpActionResultIsUnknown(response.status)) throw TsumanneRegistrationUnknownException()
        if (!response.isSuccess) Result.failure(IllegalStateException("スレ登録失敗（HTTP ${response.status}）"))
        else Result.success(readBoundedHttpResponseText(
            response, BodyStatuses.SuccessOnly,
            TOSHIAKI_EXTERNAL_ARCHIVE_RESPONSE_MAX_BYTES
        ))
    } } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // whatever ended it, the site may have it
        // It never left: told as it is. Else the site may have it, and a second registration is a duplicate.
        if (failure is TsumanneRegistrationUnknownException || provesTheActionWasNotSent(failure)) throw failure
        throw TsumanneRegistrationUnknownException(failure)
    }.getOrThrow()
    check(
        !responseBody.contains("<b>Warning</b>", ignoreCase = true) &&
            !responseBody.contains("Undefined array key", ignoreCase = true)
    ) { "つまんね。への登録に失敗しました" }
    tsumanneRegistered[key] = baseUrl
    }
    baseUrl
}
