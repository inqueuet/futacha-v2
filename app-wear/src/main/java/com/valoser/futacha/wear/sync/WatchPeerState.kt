package com.valoser.futacha.wear.sync

import com.valoser.futacha.shared.watch.WATCH_PROTOCOL_VERSION

/** The phone as the watch sees it (Phase 9, 9-1). */
enum class WatchPeerState {
    /** A reachable phone declares futacha_phone_v2. */
    Connected,
    /** A phone is connected and sent a snapshot without a protocol version: its futacha is older. */
    PhoneOutdated,
    /** A phone is connected but has no v2 futacha: not installed, or older (they look the same). */
    PhoneMissingOrOutdated,
    /** No phone is connected. */
    Disconnected
}

/** A freshly installed app can take a while to show its capability; wait this long before saying so. */
const val WATCH_PEER_CAPABILITY_GRACE_MILLIS = 30_000L

/**
 * [missingCapabilitySinceElapsedMillis] is when a node was first seen without the v2 capability
 * (null when that is not the case). [phoneProtocolVersion] comes from the last snapshot DataItem;
 * null when none was seen. [phoneProtocolVersionReceivedElapsedMillis] is when that DataItem arrived.
 */
fun resolveWatchPeerState(
    hasConnectedNode: Boolean,
    hasV2PhoneNode: Boolean,
    phoneProtocolVersion: Int?,
    missingCapabilitySinceElapsedMillis: Long?,
    nowElapsedMillis: Long,
    graceMillis: Long = WATCH_PEER_CAPABILITY_GRACE_MILLIS,
    phoneProtocolVersionReceivedElapsedMillis: Long? = null
): WatchPeerState {
    if (hasV2PhoneNode) return WatchPeerState.Connected
    if (!hasConnectedNode) return WatchPeerState.Disconnected
    // The version may come from a snapshot DataItem persisted before the phone was updated, so it
    // only says "outdated" once the capability has also been missing for the grace period (audit 1).
    val since = missingCapabilitySinceElapsedMillis ?: return WatchPeerState.Connected
    return if (nowElapsedMillis - since >= graceMillis) {
        // Only a snapshot that arrived after the node was seen without the capability says which phone it
        // is; an older one may be from before the phone was updated or replaced (audit 2).
        val versionIsFresh = phoneProtocolVersionReceivedElapsedMillis != null &&
            phoneProtocolVersionReceivedElapsedMillis >= since
        if (versionIsFresh && phoneProtocolVersion != null && phoneProtocolVersion < WATCH_PROTOCOL_VERSION) {
            WatchPeerState.PhoneOutdated
        } else {
            WatchPeerState.PhoneMissingOrOutdated
        }
    } else {
        // Still within the grace period: requests fail as "未接続" but no update notice yet.
        WatchPeerState.Connected
    }
}

/** Requests are not sent to a phone that cannot read them (decision C). */
fun WatchPeerState.blocksCommands(): Boolean =
    this == WatchPeerState.PhoneOutdated || this == WatchPeerState.PhoneMissingOrOutdated
