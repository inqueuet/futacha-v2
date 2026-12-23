@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.board.thread

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiImageSearchMethod
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiImageSearchResult
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiImageSearchTarget
import com.valoser.futacha.shared.ui.toshiaki.ToshiakiReverseImageSearchScreen
import com.valoser.futacha.shared.ui.toshiaki.DEFAULT_COMPAT_ASCII2D_ENDPOINT
import com.valoser.futacha.shared.ui.toshiaki.buildCompatImageSearchTargetUrl
import com.valoser.futacha.shared.ui.toshiaki.isCompatImageSearchableMediaUrl
import com.valoser.futacha.shared.ui.toshiaki.searchCompatAscii2d
import com.valoser.futacha.shared.ui.toshiaki.searchCompatImageFileTarget
import com.valoser.futacha.shared.ui.toshiaki.TOSHIAKI_CUSTOM_IMAGE_SEARCH_KEY
import com.valoser.futacha.shared.ui.toshiaki.parseCompatImageSearchTargets
import com.valoser.futacha.shared.ui.toshiaki.toshiakiAscii2dEndpoint
import com.valoser.futacha.shared.ui.toshiaki.toshiakiAscii2dFailureMessage
import com.valoser.futacha.shared.ui.rememberUrlLauncher
import com.valoser.futacha.shared.network.http.FutachaHttp
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import com.valoser.futacha.shared.ui.board.LocalFutachaSharedFeatures
import com.valoser.futacha.shared.ui.board.cookieRepository
import com.valoser.futacha.shared.ui.board.httpClient

internal fun threadImageSearchTargets(imageUrl: String): List<ToshiakiImageSearchTarget> =
    ToshiakiImageSearchTarget.entries.filter { target ->
        isCompatImageSearchableMediaUrl(
            imageUrl,
            allowGif = target != ToshiakiImageSearchTarget.ASCII2D_URL
        )
    }

/** Shared choices and media support decide availability; a mode preference only changes their order. */
internal fun threadImageSearchDialogTargets(
    imageUrl: String,
    selectedTargets: String?,
    preferredTarget: ToshiakiImageSearchTarget?
): List<ToshiakiImageSearchTarget> {
    val supported = threadImageSearchTargets(imageUrl)
    val selected = if (selectedTargets == null) supported
        else parseCompatImageSearchTargets(selectedTargets).filter { it in supported }
    return if (preferredTarget != null && preferredTarget in selected) {
        listOf(preferredTarget) + selected.filter { it != preferredTarget }
    } else selected
}

internal suspend fun searchThreadImage(
    httpClient: FutachaHttp?,
    imageUrl: String,
    target: ToshiakiImageSearchTarget,
    ascii2dEndpoint: String = DEFAULT_COMPAT_ASCII2D_ENDPOINT
): Result<ToshiakiImageSearchResult> {
    if (target !in threadImageSearchTargets(imageUrl)) {
        return Result.failure(IllegalArgumentException("この画像は検索できません"))
    }
    buildCompatImageSearchTargetUrl(target, imageUrl)?.let { url ->
        return Result.success(ToshiakiImageSearchResult.RemoteUrl(target.label, url))
    }
    val client = httpClient
        ?: return Result.failure(IllegalStateException("画像検索の通信機能を利用できません"))
    return try {
        if (target.method == ToshiakiImageSearchMethod.FILE) {
            searchCompatImageFileTarget(client, target, imageUrl)
        } else {
            searchCompatAscii2d(client, ascii2dEndpoint, imageUrl).map {
                ToshiakiImageSearchResult.RemoteUrl(target.label, it)
            }
        }
    } catch (timeout: TimeoutCancellationException) {
        coroutineContext.ensureActive()
        Result.failure(IllegalStateException("画像検索がタイムアウトしました", timeout))
    }
}

@Composable
internal fun ThreadImageSearchDialog(
    imageUrl: String,
    httpClient: FutachaHttp?,
    cookieRepository: CookieRepository?,
    preferredTarget: ToshiakiImageSearchTarget? = null,
    openExternal: ((String) -> Unit)? = null,
    /** 開いてすぐこの検索先で検索する（null は選ぶまで待つ）。 */
    startTarget: ToshiakiImageSearchTarget? = null,
    onDismiss: () -> Unit
) {
    val platformOpenUrl = rememberUrlLauncher()
    val openUrl = openExternal ?: platformOpenUrl
    val features = LocalFutachaSharedFeatures.current
    val selectedTargets = features?.preferences?.get(TOSHIAKI_CUSTOM_IMAGE_SEARCH_KEY)
    val targets = remember(imageUrl, selectedTargets, preferredTarget) {
        threadImageSearchDialogTargets(imageUrl, selectedTargets, preferredTarget)
    }
    var pendingTarget by remember(imageUrl) { mutableStateOf(startTarget) }
    var result by remember(imageUrl) { mutableStateOf<ToshiakiImageSearchResult?>(null) }
    var error by remember(imageUrl) { mutableStateOf<String?>(null) }

    // Leaving this dialog cancels uploads and pending provider requests.
    LaunchedEffect(imageUrl, pendingTarget) {
        val target = pendingTarget ?: return@LaunchedEffect
        val ascii2dEndpoint = toshiakiAscii2dEndpoint(features?.preferences.orEmpty())
        searchThreadImage(httpClient, imageUrl, target, ascii2dEndpoint)
            .onSuccess { result = it }
            .onFailure {
                val message = it.message ?: "画像検索に失敗しました"
                error = if (target == ToshiakiImageSearchTarget.ASCII2D_URL) {
                    toshiakiAscii2dFailureMessage(message, ascii2dEndpoint)
                } else message
            }
        pendingTarget = null
    }

    val searchResult = result
    if (searchResult != null) {
        FutachaAppLockAwareWindow { ToshiakiReverseImageSearchScreen(
            result = searchResult,
            cookieRepository = cookieRepository,
            onClose = { result = null },
            onOpenExternal = openUrl
        ) }
    } else {
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("画像検索") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("検索先を選択してください。URL方式は画像URL、File方式は画像を検索先へ送信します。")
                    if (features != null) {
                        TextButton(onClick = { features.openSettings("image_search") }, enabled = pendingTarget == null) {
                            Text("検索先を設定")
                        }
                    }
                    if (targets.isEmpty()) Text("検索先を設定してください。")
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    if (pendingTarget != null) {
                        Text("${pendingTarget?.label}で検索中…")
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    } else {
                        Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                            targets.forEach { target ->
                                TextButton(
                                    onClick = { error = null; pendingTarget = target },
                                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text(target.label) }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = onDismiss,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)
                ) {
                    Text(if (pendingTarget != null) "キャンセル" else "閉じる")
                }
            }
        ) }
    }
}
