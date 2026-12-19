package com.valoser.futacha.shared.ui.toshiaki

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.valoser.futacha.shared.util.Logger
import com.valoser.futacha.shared.util.OutcomeOfARequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** What became of a share the person asked for. */
sealed interface ShareOutcome {
    /** The share sheet was started. */
    data object Started : ShareOutcome

    /** The file is one the app never hands out, or no address could be made for it: nothing was shared. */
    data object Refused : ShareOutcome

    /** The system started no share sheet (no app takes it, or it refused to start one): nothing was shared. */
    data object NotStarted : ShareOutcome
}

/**
 * The one way a screen shares text or a file with another app. The file's address is made on the IO thread
 * ([futachaShareUriFor] reads the disk to make the path canonical), and the address goes out with the type the caller
 * gave ([ClipData] built from it: the plain URI clip asked the provider for the type on the caller's thread):
 * a slow cloud folder stopped the screen before. Every share is answered: [share] with a [ShareOutcome] the caller
 * tells, the plain call (a click) by telling the person itself when nothing was shared. Before, a file refused was only
 * logged and the edit screens' messages never showed, and a failure to start was thrown at the click.
 */
class ShareLauncher internal constructor(
    private val context: Context,
    private val scope: CoroutineScope,
) : (String, String, String?) -> Unit {
    @OutcomeOfARequest
    suspend fun share(text: String, mimeType: String, absoluteFilePath: String?): ShareOutcome {
        val uri: Uri? = if (absoluteFilePath == null) null else try {
            futachaShareUriFor(context, absoluteFilePath)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (@Suppress("TooGenericExceptionCaught") refused: Exception) { // a never-shared file or no address
            Logger.w("ShareLauncher", "Refused to share a file: ${refused::class.simpleName}")
            return ShareOutcome.Refused
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_TEXT, text)
            uri?.let { uri ->
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData("shared media", arrayOf(mimeType), ClipData.Item(uri))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        return try {
            context.startActivity(Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            ShareOutcome.Started
        } catch (notFound: ActivityNotFoundException) {
            Logger.w("ShareLauncher", "No share sheet: ${notFound::class.simpleName}")
            ShareOutcome.NotStarted
        } catch (refused: SecurityException) {
            Logger.w("ShareLauncher", "The share sheet was refused: ${refused::class.simpleName}")
            ShareOutcome.NotStarted
        }
    }

    /** A click's share: runs on the screen's scope and tells the person when nothing was shared. */
    override fun invoke(text: String, mimeType: String, absoluteFilePath: String?) {
        scope.launch {
            when (share(text, mimeType, absoluteFilePath)) {
                ShareOutcome.Started -> Unit
                ShareOutcome.Refused -> Toast.makeText(context, "このファイルは共有できません", Toast.LENGTH_SHORT).show()
                ShareOutcome.NotStarted -> Toast.makeText(context, "共有を始められませんでした", Toast.LENGTH_SHORT).show()
            }
        }
    }
}

@Composable
fun rememberCompatShareLauncher(): ShareLauncher {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return remember(context, scope) { ShareLauncher(context, scope) }
}
