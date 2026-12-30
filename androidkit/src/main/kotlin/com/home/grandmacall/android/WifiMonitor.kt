package com.home.grandmacall.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.home.grandmacall.shared.Subnet
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.Socket
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The home Wi-Fi as this phone sees it now. */
data class WifiState(val network: Network, val subnet: Subnet) {
    val ip: String get() = subnet.address.hostAddress.orEmpty()

    /**
     * Sockets are tied to the Wi-Fi network itself. Without this, Android sends traffic over mobile
     * data as soon as the router has no internet, and the other phone becomes unreachable.
     */
    fun newSocket(): Socket = network.socketFactory.createSocket()

    fun newDatagramSocket(): DatagramSocket = DatagramSocket().also {
        network.bindSocket(it)
        it.broadcast = true
    }
}

/** Follows Wi-Fi through system callbacks. No polling. Internet access is irrelevant here. */
class WifiMonitor(context: Context) {
    private val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private val known = LinkedHashMap<Network, LinkProperties>()
    private val _state = MutableStateFlow<WifiState?>(null)
    private var registered = false

    val state: StateFlow<WifiState?> = _state.asStateFlow()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = update(network, linkProperties)
        override fun onLost(network: Network) = update(network, null)
    }

    @Synchronized
    fun start() {
        if (registered) return
        registered = true
        readNow()
        // No INTERNET capability in the request, so a router without internet still counts.
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        manager.registerNetworkCallback(request, callback)
    }

    /** Saves the first few milliseconds after a cold start, before the callback arrives. */
    @Suppress("DEPRECATION")
    private fun readNow() {
        for (network in manager.allNetworks) {
            val wifi = manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            if (wifi) manager.getLinkProperties(network)?.let { update(network, it) }
        }
    }

    @Synchronized
    private fun update(network: Network, properties: LinkProperties?) {
        if (properties == null) known.remove(network) else known[network] = properties
        _state.value = known.entries.reversed().firstNotNullOfOrNull { (net, link) ->
            link.linkAddresses
                .firstOrNull { it.address is Inet4Address && !it.address.isLinkLocalAddress && !it.address.isLoopbackAddress }
                ?.let { WifiState(net, Subnet(it.address, it.prefixLength)) }
        }
    }
}
