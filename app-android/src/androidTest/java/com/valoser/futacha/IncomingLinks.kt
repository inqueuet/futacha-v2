package com.valoser.futacha

/** One address of each kind of link the app takes (the thread's host does not exist: nothing is read from a real board). */
internal val INCOMING_LINKS = mapOf(
    "ai" to "futacha://ai?action=open_board_list",
    "thread" to "https://deep-link-kinds.2chan.net/test/res/101.htm",
    "shortcut" to "futacha://shortcut/new"
)

internal fun PendingPlatformDeepLinks.linkOf(kind: String): String? = when (kind) {
    "ai" -> ai
    "thread" -> thread
    "shortcut" -> shortcut
    else -> throw IllegalArgumentException("Unknown kind of link: $kind")
}
