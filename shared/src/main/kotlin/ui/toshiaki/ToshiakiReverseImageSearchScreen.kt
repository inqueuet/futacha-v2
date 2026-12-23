@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.valoser.futacha.shared.ui.toshiaki

import com.valoser.futacha.shared.text.REGEX_SPACE
import com.valoser.futacha.shared.network.cookie.WebViewCookieOut
import com.valoser.futacha.shared.network.cookie.WebViewSetCookie
import com.valoser.futacha.shared.ui.FutachaAppLockAwareWindow
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.valoser.futacha.shared.ui.privacy.privacyWindowFilter
import androidx.activity.compose.BackHandler
import com.valoser.futacha.shared.util.runSuspendCatchingPreservingCancellation
import com.valoser.futacha.shared.repository.CookieRepository
import com.valoser.futacha.shared.network.url.Url
import kotlinx.coroutines.launch

internal enum class ToshiakiBrowserNavigation { BACK, FORWARD }

internal data class ToshiakiBrowserNavigationCommand(
    val serial: Long,
    val navigation: ToshiakiBrowserNavigation
)

internal data class ToshiakiBrowserState(
    val currentUrl: String? = null,
    val loading: Boolean = true,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false
)

private val toshiakiReverseSearchAbsoluteHttpUrl = Regex(
    "^https?://[^/?#${REGEX_SPACE}]+(?:[/?#]|$)",
    RegexOption.IGNORE_CASE
)

internal fun isCompatReverseSearchBrowserUrl(value: String?): Boolean {
    val raw = value?.trim().orEmpty()
    if (raw.isEmpty() || raw.length > 8_192 || !toshiakiReverseSearchAbsoluteHttpUrl.containsMatchIn(raw)) {
        return false
    }
    return runCatching {
        val url = Url(raw)
        url.protocol.name.lowercase() in setOf("http", "https") && url.host.isNotBlank()
    }
        .getOrDefault(false)
}

internal fun normalizeCompatReverseSearchLongPressedLink(value: String?): String? =
    value?.trim()?.takeIf(::isCompatReverseSearchBrowserUrl)

internal enum class ToshiakiReverseSearchLinkAction { OPEN_EXTERNAL, COPY_URL }

internal data class ToshiakiReverseSearchLinkMenuItem(
    val label: String,
    val action: ToshiakiReverseSearchLinkAction
)

internal fun toshiakiReverseSearchLinkMenuItems(value: String?): List<ToshiakiReverseSearchLinkMenuItem> =
    if (normalizeCompatReverseSearchLongPressedLink(value) == null) {
        emptyList()
    } else {
        listOf(
            ToshiakiReverseSearchLinkMenuItem(
                "外部ブラウザで開く",
                ToshiakiReverseSearchLinkAction.OPEN_EXTERNAL
            ),
            ToshiakiReverseSearchLinkMenuItem("URLをコピー", ToshiakiReverseSearchLinkAction.COPY_URL)
        )
    }

@Composable
internal fun ToshiakiReverseImageSearchScreen(
    initialUrl: String,
    title: String = "画像検索",
    cookieRepository: CookieRepository? = null,
    onClose: () -> Unit,
    onOpenExternal: (String) -> Unit
) = ToshiakiReverseImageSearchScreenContent(
    initialUrl = initialUrl,
    initialHtml = null,
    baseUrl = null,
    title = title,
    cookieRepository = cookieRepository,
    onClose = onClose,
    onOpenExternal = onOpenExternal
)

@Composable
internal fun ToshiakiReverseImageSearchScreen(
    result: ToshiakiImageSearchResult,
    cookieRepository: CookieRepository? = null,
    onClose: () -> Unit,
    onOpenExternal: (String) -> Unit
) = when (result) {
    is ToshiakiImageSearchResult.RemoteUrl -> ToshiakiReverseImageSearchScreenContent(
        initialUrl = result.url,
        initialHtml = null,
        baseUrl = null,
        title = result.title,
        cookieRepository = cookieRepository,
        onClose = onClose,
        onOpenExternal = onOpenExternal
    )
    is ToshiakiImageSearchResult.InlineHtml -> ToshiakiReverseImageSearchScreenContent(
        initialUrl = null,
        initialHtml = result.html,
        baseUrl = result.baseUrl,
        title = result.title,
        cookieRepository = cookieRepository,
        onClose = onClose,
        onOpenExternal = onOpenExternal
    )
}

@Composable
private fun ToshiakiReverseImageSearchScreenContent(
    initialUrl: String?,
    initialHtml: String?,
    baseUrl: String?,
    title: String,
    cookieRepository: CookieRepository?,
    onClose: () -> Unit,
    onOpenExternal: (String) -> Unit
) {
    val clipboard = com.valoser.futacha.shared.ui.rememberPlainTextClipboard()
    val scope = rememberCoroutineScope()
    val validInitialUrl = initialUrl?.let(::isCompatReverseSearchBrowserUrl) == true
    val validInlineHtml = initialHtml != null && initialHtml.length <= 2 * 1024 * 1024 &&
        isCompatReverseSearchBrowserUrl(baseUrl)
    val initialCurrentUrl = initialUrl ?: baseUrl
    var initialCookies by remember(initialCurrentUrl, cookieRepository) {
        mutableStateOf<List<WebViewSetCookie>?>(if (cookieRepository == null) emptyList() else null)
    }
    var state by remember(initialUrl, initialHtml, baseUrl) {
        mutableStateOf(ToshiakiBrowserState(currentUrl = initialCurrentUrl))
    }
    var serial by remember(initialUrl, initialHtml, baseUrl) { mutableLongStateOf(0L) }
    var command by remember(initialUrl, initialHtml, baseUrl) {
        mutableStateOf<ToshiakiBrowserNavigationCommand?>(null)
    }
    var overflowOpen by remember { mutableStateOf(false) }
    var longPressedLink by remember(initialUrl, initialHtml, baseUrl) { mutableStateOf<String?>(null) }
    LaunchedEffect(initialCurrentUrl, cookieRepository) {
        initialCookies = if (cookieRepository == null || !isCompatReverseSearchBrowserUrl(initialCurrentUrl)) {
            emptyList()
        } else {
            // A cookie refused here (expired, unsafe text) is one the page goes without.
            runSuspendCatchingPreservingCancellation { cookieRepository.webViewCookiesFor(requireNotNull(initialCurrentUrl)) }
                .getOrDefault(emptyList())
                .mapNotNull { (it as? WebViewCookieOut.Accepted)?.cookie }
        }
    }
    fun navigate(action: ToshiakiBrowserNavigation) {
        serial += 1L
        command = ToshiakiBrowserNavigationCommand(serial, action)
    }
    FutachaAppLockAwareWindow { Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            // The back is taken below, in the Dialog's own window: it goes back a page first, as the back arrow
            // does (L50: the window took it and closed the whole screen).
            dismissOnBackPress = false
        )
    ) {
        BackHandler {
            if (state.canGoBack) navigate(ToshiakiBrowserNavigation.BACK) else onClose()
        }
        Column(
            Modifier
                .fillMaxSize()
                // A separate window: the privacy "画面全体" is drawn here too, as on the other media windows (L146).
                // With "画像のみ" the result page is left as it is.
                .privacyWindowFilter()
                .testTag("compat-reverse-search-window")
                .background(LocalCompatibilityPalette.current.background)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .background(LocalCompatibilityPalette.current.chrome),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // The dialog window does not inherit a chrome content colour;
                // without this the black theme drew black text on black (E-8).
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.material3.LocalContentColor provides LocalCompatibilityPalette.current.chromeContent
                ) {
                IconButton(onClick = onClose) {
                    Icon(Icons.Filled.Close, contentDescription = "閉じる")
                }
                Text(title, modifier = Modifier.weight(1f), maxLines = 1)
                IconButton(
                    enabled = state.canGoBack,
                    onClick = { navigate(ToshiakiBrowserNavigation.BACK) }
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "履歴を戻る")
                }
                IconButton(
                    enabled = state.canGoForward,
                    onClick = { navigate(ToshiakiBrowserNavigation.FORWARD) }
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "履歴を進む")
                }
                Box {
                    IconButton(onClick = { overflowOpen = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "メニュー")
                    }
                    DropdownMenu(
                        expanded = overflowOpen,
                        onDismissRequest = { overflowOpen = false },
                        containerColor = toshiakiPopupSurface(LocalCompatibilityPalette.current)
                    ) {
                        DropdownMenuItem(
                            text = { Text("外部ブラウザで開く") },
                            colors = toshiakiMenuItemColors(),
                            onClick = {
                                overflowOpen = false
                                state.currentUrl
                                    ?.takeIf(::isCompatReverseSearchBrowserUrl)
                                    ?.let(onOpenExternal)
                            }
                        )
                    }
                }
                }
            }
            if (state.loading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(3.dp))
            } else {
                Spacer(Modifier.height(3.dp))
            }
            when {
                !validInitialUrl && !validInlineHtml -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("画像検索ページを開けません", color = androidx.compose.material3.MaterialTheme.colorScheme.onBackground)
                    }
                }
                initialCookies == null -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                else -> {
                    ToshiakiReverseImageSearchWebView(
                        initialUrl = initialUrl,
                        initialHtml = initialHtml,
                        baseUrl = baseUrl,
                        initialCookies = initialCookies.orEmpty(),
                        navigationCommand = command,
                        modifier = Modifier.fillMaxSize().testTag("compat-reverse-search-page"),
                        onStateChanged = { state = it },
                        onLinkLongPressed = { value ->
                            longPressedLink = normalizeCompatReverseSearchLongPressedLink(value)
                        },
                        // Not under the app lock: the page and its sound stop while the lock covers the screen.
                        paused = !com.valoser.futacha.shared.ui.LocalFutachaAppUnlocked.current,
                        onCookiesChanged = { url, header ->
                            if (cookieRepository != null && isCompatReverseSearchBrowserUrl(url)) {
                                scope.launch {
                                    // Cookies not kept only mean the site asks again.
                                    val _ = runSuspendCatchingPreservingCancellation { cookieRepository.importWebViewCookies(url, header) }
                                }
                            }
                        }
                    )
                }
            }
        }
    } }
    longPressedLink?.let { url ->
        val linkItems = toshiakiReverseSearchLinkMenuItems(url)
        FutachaAppLockAwareWindow { AlertDialog(
            onDismissRequest = { longPressedLink = null },
            title = { Text("リンク") },
            text = { Text(url, maxLines = 3) },
            confirmButton = {
                Row {
                    linkItems.forEach { item ->
                        TextButton(onClick = {
                            when (item.action) {
                                ToshiakiReverseSearchLinkAction.OPEN_EXTERNAL -> onOpenExternal(url)
                                ToshiakiReverseSearchLinkAction.COPY_URL ->
                                    clipboard.setText(url)
                            }
                            longPressedLink = null
                        }) {
                            Text(item.label)
                        }
                    }
                    TextButton(onClick = { longPressedLink = null }) { Text("キャンセル") }
                }
            },
            dismissButton = {}
        ) }
    }
}

