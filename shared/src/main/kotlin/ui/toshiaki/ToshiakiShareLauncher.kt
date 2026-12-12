package com.valoser.futacha.shared.ui.toshiaki

import android.content.ClipData
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

@Composable
fun rememberCompatShareLauncher(): (
    text: String,
    mimeType: String,
    absoluteFilePath: String?
) -> Unit {
    val context = LocalContext.current
    return remember(context) {
        launcher@{ text, mimeType, absoluteFilePath ->
            // Gemini 12-07 r2 R2-M06: a content URI of the app's own providers is not handed out; a file refused is
            // not shared (it crashed the app before).
            val uri = absoluteFilePath?.let { path ->
                runCatching { futachaShareUriFor(context, path) }.getOrElse {
                    com.valoser.futacha.shared.util.Logger.w("CompatShare", "Refused to share a file: ${it::class.simpleName}")
                    return@launcher
                }
            }
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_TEXT, text)
                uri?.let { uri ->
                    putExtra(Intent.EXTRA_STREAM, uri)
                    clipData = ClipData.newUri(context.contentResolver, "shared media", uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            context.startActivity(Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
