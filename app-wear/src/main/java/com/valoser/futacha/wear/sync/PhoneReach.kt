package com.valoser.futacha.wear.sync

import android.content.Context
import com.google.android.gms.tasks.Task
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import com.valoser.futacha.shared.watch.WATCH_PHONE_CAPABILITY

/**
 * The calls the watch makes to learn whether the phone app is reachable while the screen is on: the reachability
 * listener, its first lookup, and the connected nodes. One place, so a test can answer them in any order, never, or by
 * throwing.
 */
internal interface PhoneReach {
    fun addListener(listener: CapabilityClient.OnCapabilityChangedListener): Task<Void>
    /** Takes the listener away (one never added: nothing happens). */
    fun stopListening(listener: CapabilityClient.OnCapabilityChangedListener): Task<Boolean>
    /** The phones with the v2 capability that are reachable now. */
    fun reachablePhones(): Task<CapabilityInfo>
    fun connectedNodes(): Task<List<Node>>

    companion object {
        fun of(context: Context): PhoneReach = WearablePhoneReach(context.applicationContext)
    }
}

private class WearablePhoneReach(context: Context) : PhoneReach {
    /** The application's context: a given Activity is never kept past it. */
    private val context: Context = context.applicationContext
    private val capabilities by lazy { Wearable.getCapabilityClient(context) }
    override fun addListener(listener: CapabilityClient.OnCapabilityChangedListener): Task<Void> =
        capabilities.addListener(listener, WATCH_PHONE_CAPABILITY)
    override fun stopListening(listener: CapabilityClient.OnCapabilityChangedListener): Task<Boolean> =
        capabilities.removeListener(listener, WATCH_PHONE_CAPABILITY)
    override fun reachablePhones(): Task<CapabilityInfo> =
        capabilities.getCapability(WATCH_PHONE_CAPABILITY, CapabilityClient.FILTER_REACHABLE)
    override fun connectedNodes(): Task<List<Node>> = Wearable.getNodeClient(context).connectedNodes
}
