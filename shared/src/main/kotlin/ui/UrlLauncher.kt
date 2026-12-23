package com.valoser.futacha.shared.ui

import androidx.core.net.toUri
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.ui.UrlLaunchTarget
import com.valoser.futacha.shared.network.describeFailureForLog
import com.valoser.futacha.shared.network.describeUrlForLog
import com.valoser.futacha.shared.ui.resolveUrlLaunchRequest

@Composable
fun rememberUrlLauncher(customTabs: Boolean = false, allowAnyScheme: Boolean = false): (String) -> Unit {
    val context = LocalContext.current
    return remember(context, customTabs, allowAnyScheme) {
        launch@{ url: String ->
            if (com.valoser.futacha.shared.network.aimoge.handleAimogeInternalLink(url)) return@launch
            try {
                val request = resolveUrlLaunchRequest(url, allowAnyScheme)
                if (request == null) {
                    Logger.w("UrlLauncher", "Ignoring empty URL")
                    Toast.makeText(context, "リンクを開けません", Toast.LENGTH_SHORT).show()
                } else {
                    val parsed = runCatching { request.normalizedUrl.toUri() }.getOrNull()
                    if (parsed == null || parsed.scheme.isNullOrBlank()) {
                        Logger.w("UrlLauncher", "Invalid URL (${describeUrlForLog(request.normalizedUrl)})")
                        Toast.makeText(context, "リンクを開けません", Toast.LENGTH_SHORT).show()
                    } else {
                        val intent = when (request.target) {
                            UrlLaunchTarget.Mail -> Intent(Intent.ACTION_SENDTO, parsed)
                            UrlLaunchTarget.Browser -> Intent(Intent.ACTION_VIEW, parsed).apply {
                                addCategory(Intent.CATEGORY_BROWSABLE)
                                if (customTabs) putExtras(android.os.Bundle().apply {
                                    putBinder("android.support.customtabs.extra.SESSION", null)
                                })
                            }
                        }
                        if (context !is Activity) {
                            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        try {
                            context.startActivity(intent)
                        } catch (e: ActivityNotFoundException) {
                            Logger.w("UrlLauncher", "No activity can handle URL (${describeUrlForLog(request.normalizedUrl)})")
                            Toast.makeText(context, "このリンクは開けません", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            } catch (e: Exception) {
                Logger.e(
                    "UrlLauncher",
                    "Failed to open URL (${describeUrlForLog(url)}), type=${describeFailureForLog(e)}"
                )
                Toast.makeText(context, "リンクを開けません", Toast.LENGTH_SHORT).show()
            }
        }
    }
}

/**
 * Opens a page outside the app, whatever the page is. A type of its own beside the `openUrl` of a link in a post, which
 * shows a thread of a registered board in the app: handed that one, 「URL → ブラウザ」 of としあき(仮)'s thread menu opened the
 * tab the person was already reading, and the browser never came.
 */
class BrowserOpener internal constructor(private val open: (String) -> Unit) {
    operator fun invoke(url: String) = open(url)
}

@Composable
fun rememberBrowserOpener(): BrowserOpener {
    val launch = rememberUrlLauncher()
    return remember(launch) { BrowserOpener(launch) }
}
