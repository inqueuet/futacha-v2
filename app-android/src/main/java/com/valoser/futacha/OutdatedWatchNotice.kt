package com.valoser.futacha

import androidx.core.content.edit
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal const val OUTDATED_WATCH_NOTICE = "時計のfutachaを更新してください（このスマホの版とはつながりません）"

/**
 * An older watch app (no v2 capability) talked to this phone (Phase 9, 9-1). The phone shows a
 * banner in the app (decision A) once per watch: dismissing it remembers that watch's node. Every
 * dismissed node is kept (audit 1), so dismissing a second watch does not bring the first one back.
 */
internal object OutdatedWatchNotice {
    private const val PREFS = "futacha_watch_outdated_notice"
    /** The one node earlier builds kept; read once and folded into [KEY_DISMISSED_NODES]. */
    private const val KEY_DISMISSED_NODE = "dismissedNodeId"
    /** The set audit 1 kept (unordered); read once and folded into [KEY_DISMISSED_ORDER]. */
    private const val KEY_DISMISSED_NODES = "dismissedNodeIds"
    /** Dismissed nodes, oldest first, one per line, so the bound drops the oldest (audit 2). */
    private const val KEY_DISMISSED_ORDER = "dismissedNodeOrder"
    /** Every outdated watch not yet dismissed, oldest first; the banner shows the first one. */
    private val pendingNodes = MutableStateFlow<List<String>>(emptyList())
    private val pendingNode = MutableStateFlow<String?>(null)

    fun observe(): StateFlow<String?> = pendingNode.asStateFlow()

    fun report(context: Context, nodeId: String) {
        val dismissed = dismissedNodes(context)
        if (shouldShowOutdatedWatchNotice(nodeId, dismissed)) {
            synchronized(this) {
                pendingNodes.value = withPendingWatchNode(pendingNodes.value, nodeId)
                pendingNode.value = pendingNodes.value.firstOrNull()
            }
        }
    }

    /**
     * Dismisses [shownNodeId], the watch the banner showed when it was tapped (audit 4): checked under the lock, so a
     * double tap, or a tap that races the next watch taking the banner, never dismisses a watch that was not seen.
     */
    fun dismiss(context: Context, shownNodeId: String) {
        val nodeId = synchronized(this) {
            if (!outdatedWatchDismissApplies(pendingNode.value, shownNodeId)) return
            pendingNodes.value = pendingNodes.value.filter { it != shownNodeId }
            pendingNode.value = pendingNodes.value.firstOrNull()
            shownNodeId
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            putString(KEY_DISMISSED_ORDER, withDismissedWatchNode(dismissedNodes(context), nodeId).joinToString("\n"))
            remove(KEY_DISMISSED_NODES)
            remove(KEY_DISMISSED_NODE)
        }
    }

    private fun dismissedNodes(context: Context): List<String> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return dismissedWatchNodes(
            prefs.getString(KEY_DISMISSED_ORDER, null),
            prefs.getStringSet(KEY_DISMISSED_NODES, null),
            prefs.getString(KEY_DISMISSED_NODE, null)
        )
    }
}

/** A dismiss acts only on the watch the banner still shows. */
internal fun outdatedWatchDismissApplies(currentNodeId: String?, shownNodeId: String): Boolean =
    currentNodeId != null && currentNodeId == shownNodeId

internal fun shouldShowOutdatedWatchNotice(nodeId: String, dismissedNodeIds: Collection<String>): Boolean =
    nodeId.isNotBlank() && nodeId !in dismissedNodeIds

/**
 * Oldest first: the earlier builds' nodes (the single legacy node, then the unordered set, whose order is
 * unknown) come before the ordered list. A copy: SharedPreferences sets must not be changed.
 */
internal fun dismissedWatchNodes(ordered: String?, legacySet: Set<String>?, legacyNodeId: String?): List<String> {
    val order = ordered?.split('\n')?.filter { it.isNotBlank() }.orEmpty()
    val older = buildList {
        legacyNodeId?.takeIf { it.isNotBlank() }?.let(::add)
        legacySet?.sorted()?.let(::addAll)
    }
    return (older.filter { it !in order } + order).distinct()
}

/** Bounded so a long life of replaced watches cannot grow the preference without end; the oldest goes first. */
internal fun withDismissedWatchNode(dismissed: List<String>, nodeId: String, max: Int = 16): List<String> =
    dismissed.filter { it != nodeId }.takeLast(max - 1) + nodeId

/**
 * Pending outdated watches, oldest first (follow-up to audit 2): a second watch no longer replaces the
 * first one's banner; dismissing one shows the next. Small and bounded; the oldest goes when full.
 */
internal fun withPendingWatchNode(pending: List<String>, nodeId: String, max: Int = 4): List<String> =
    if (nodeId.isBlank() || nodeId in pending) pending else (pending + nodeId).takeLast(max)
