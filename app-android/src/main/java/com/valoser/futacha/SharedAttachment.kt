package com.valoser.futacha

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Parcelable

/**
 * What an intent shares with the write screen. [Unreadable] is a share too: one that came without a file that can be read
 * was passed over as if nothing had come, and the picture shared before stayed offered in its place.
 */
internal sealed interface SharedAttachment {
    data object None : SharedAttachment
    data object Unreadable : SharedAttachment
    data class File(val uri: Uri) : SharedAttachment
}

internal fun sharedAttachmentOf(incoming: Intent?): SharedAttachment {
    if (incoming?.action != Intent.ACTION_SEND) return SharedAttachment.None
    val type = incoming.type.orEmpty()
    if (!type.startsWith("image/") && !type.startsWith("video/")) return SharedAttachment.None
    // An extra of another class, or one that cannot be unpacked, throws or gives null by the Android version.
    val uri = runCatching {
        if (Build.VERSION.SDK_INT >= 33) {
            incoming.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            incoming.getParcelableExtra<Parcelable>(Intent.EXTRA_STREAM) as? Uri
        }
    }.getOrNull()
    return if (uri?.scheme == "content") SharedAttachment.File(uri) else SharedAttachment.Unreadable
}
