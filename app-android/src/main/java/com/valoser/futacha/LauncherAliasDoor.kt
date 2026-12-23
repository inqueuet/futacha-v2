package com.valoser.futacha

import android.content.Intent

/**
 * How MainActivity takes an intent, by the component it was sent to. MainActivity is not exported: only the app itself
 * sends to it, and shares and links from other apps come through ExternalIntentActivity (which drops them while the
 * data is stopped, passes on only the grants it received, and forwards to the app's own task). The launcher aliases
 * must be exported for the launcher, and an explicit intent to an alias skips its MAIN/LAUNCHER filter: before, any app
 * could send a share or a link through `.MainActivityAliasCurrent` straight into MainActivity, into its own task (a
 * second MainActivity) and past the stop rule. An intent through an alias is now only ever a plain launch.
 */
internal sealed interface AliasEntry {
    /** Sent to MainActivity itself: read as sent. */
    data object OwnDoor : AliasEntry
    /** Through a launcher alias, as the root of a task: a plain launch; its action, data, extras and grants are dropped. */
    data object PlainLaunch : AliasEntry
    /** Through a launcher alias into another app's task: no MainActivity stays there; the app's own task comes forward. */
    data object ToOwnTask : AliasEntry
}

/** [sentTo] is the class name the intent was sent to; null (unknown) counts as an alias, the safe side. */
internal fun aliasEntryOf(sentTo: String?, ownClass: String, isTaskRoot: Boolean): AliasEntry = when {
    sentTo == ownClass -> AliasEntry.OwnDoor
    isTaskRoot -> AliasEntry.PlainLaunch
    else -> AliasEntry.ToOwnTask
}

/** The plain launch an intent through an alias becomes: the same component and launch flags, nothing it carried. */
internal fun Intent.asPlainLaunch(): Intent = Intent(Intent.ACTION_MAIN)
    .addCategory(Intent.CATEGORY_LAUNCHER)
    .setComponent(component)
    .setFlags(flags and ALIAS_DROPPED_FLAGS.inv())

private const val ALIAS_DROPPED_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
