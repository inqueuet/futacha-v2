package com.valoser.futacha.shared.ui.aimoge


import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.valoser.futacha.shared.network.aimoge.openAimogeApprovalPage

/**
 * Opens the あいもげ approval page. Returns false when it could not be shown. [onReturn] receives the return
 * address on iOS (ASWebAuthenticationSession), or null when cancelled; on Android the return arrives in
 * AimogeAuthCallbackActivity instead and [onReturn] is not called.
 */
interface AimogeApprovalOpener {
    /** Suspends while it asks which browser to use (off the main thread). */
    suspend fun open(url: String, onReturn: (String?) -> Unit): Boolean
}

@Composable
fun rememberAimogeApprovalOpener(): AimogeApprovalOpener {
    val context = LocalContext.current
    return remember(context) {
        object : AimogeApprovalOpener {
            override suspend fun open(url: String, onReturn: (String?) -> Unit): Boolean = openAimogeApprovalPage(context, url)
        }
    }
}
