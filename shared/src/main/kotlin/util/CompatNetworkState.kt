package com.valoser.futacha.shared.util


import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.valoser.futacha.shared.util.CompatUnmeteredNetworkState

/**
 * Whether the default network is usable and not metered, as the system's default-network callback reports it
 * (Phase 14 stage 4, 11-S8: in place of a one-second cache in unsynchronized globals). The historical name in the
 * callers is "Wi-Fi", but Ethernet and a network the user marked unmetered count too, as before.
 */
internal class CompatUnmeteredNetworkState(initial: Boolean) {
    private val mutable = MutableStateFlow(initial)
    val state: StateFlow<Boolean> = mutable.asStateFlow()

    /** The default network's capabilities changed (or it became the default). */
    fun onCapabilities(hasInternet: Boolean, notMetered: Boolean) {
        mutable.value = hasInternet && notMetered
    }

    /** The default network went away: nothing unmetered until the next one. */
    fun onLost() {
        mutable.value = false
    }
}

/** The process's one default-network listener (registered on the first question, kept for the process). */
private object CompatNetworkMonitor {
    @Volatile private var registered: CompatUnmeteredNetworkState? = null

    fun stateOrNull(): CompatUnmeteredNetworkState? = registered

    fun stateFor(context: Context): CompatUnmeteredNetworkState? {
        registered?.let { return it }
        synchronized(this) {
            registered?.let { return it }
            val manager = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return null
            val state = CompatUnmeteredNetworkState(readUnmetered(manager))
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    state.onCapabilities(
                        hasInternet = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                        notMetered = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
                    )
                }

                override fun onLost(network: Network) = state.onLost()
            }
            // The system allows a limited number of callbacks per app; when it refuses, each question reads the
            // network directly instead (the state is not kept).
            val accepted = runCatching { manager.registerDefaultNetworkCallback(callback) }.isSuccess
            if (!accepted) return null
            registered = state
            return state
        }
    }

    fun readUnmetered(manager: ConnectivityManager): Boolean {
        val capabilities = manager.activeNetwork?.let(manager::getNetworkCapabilities) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }
}

/** The unmetered state as a flow, or null when there is no context or the system refused the listener. */
internal fun compatUnmeteredNetworkState(platformContext: Context?): StateFlow<Boolean>? =
    (platformContext?.let(CompatNetworkMonitor::stateFor) ?: CompatNetworkMonitor.stateOrNull())?.state

internal fun isCompatWifiConnected(platformContext: Context?): Boolean {
    compatUnmeteredNetworkState(platformContext)?.let { return it.value }
    val manager = platformContext?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
    return CompatNetworkMonitor.readUnmetered(manager)
}
