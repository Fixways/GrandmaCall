package com.home.grandmacall.android

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import com.home.grandmacall.shared.Wire
import java.net.Inet4Address
import java.net.InetSocketAddress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

private const val NAME_PREFIX = "Nenek-"

/** Announces the receiver on the local network (mDNS). */
class NsdAdvertiser(context: Context) {
    private val manager = context.applicationContext.getSystemService(NsdManager::class.java)
    private var listener: NsdManager.RegistrationListener? = null

    @Volatile var status: String = "off"
        private set

    @Synchronized
    fun start(shortId: String, port: Int) {
        stop()
        val info = NsdServiceInfo().apply {
            serviceName = NAME_PREFIX + shortId
            serviceType = Wire.SERVICE_TYPE
            this.port = port
        }
        val fresh = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                status = "announced as ${serviceInfo.serviceName}"
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                status = "failed (code $errorCode)"
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
        }
        try {
            manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, fresh)
            listener = fresh
            status = "starting"
        } catch (e: RuntimeException) {
            // Discovery also works through UDP, so a broken mDNS service is not fatal.
            status = "unavailable: ${e.message}"
        }
    }

    @Synchronized
    fun stop() {
        listener?.let {
            try {
                manager.unregisterService(it)
            } catch (e: RuntimeException) {
                // Already gone.
            }
        }
        listener = null
        status = "off"
    }
}

/** Looks for receivers through mDNS. */
class NsdFinder(context: Context) {
    private val app = context.applicationContext
    private val manager = app.getSystemService(NsdManager::class.java)

    /** Reports every address of a matching receiver until cancelled. [shortId] null matches any. */
    suspend fun search(shortId: String?, onFound: (InetSocketAddress) -> Unit): Unit = coroutineScope {
        val names = Channel<NsdServiceInfo>(Channel.UNLIMITED)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                val name = serviceInfo.serviceName.orEmpty()
                if (name.startsWith(NAME_PREFIX) && (shortId == null || name.contains(shortId))) names.trySend(serviceInfo)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
        val lock = app.getSystemService(WifiManager::class.java).createMulticastLock("grandmacall-find")
        lock.setReferenceCounted(false)
        lock.acquire()
        var searching = false
        try {
            resolveAll(names, onFound)
            manager.discoverServices(Wire.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            searching = true
            awaitCancellation()
        } catch (e: IllegalArgumentException) {
            awaitCancellation()
        } catch (e: SecurityException) {
            awaitCancellation()
        } finally {
            lock.release()
            if (searching) {
                try {
                    manager.stopServiceDiscovery(listener)
                } catch (e: RuntimeException) {
                    // Discovery had not started or already stopped.
                }
            }
        }
    }

    // Older Android versions resolve only one service at a time.
    private fun CoroutineScope.resolveAll(names: Channel<NsdServiceInfo>, onFound: (InetSocketAddress) -> Unit) = launch {
        for (found in names) {
            for (attempt in 1..3) {
                val address = resolve(found)
                if (address != null) {
                    onFound(address)
                    break
                }
                delay(300)
            }
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun resolve(found: NsdServiceInfo): InetSocketAddress? = suspendCancellableCoroutine { waiting ->
        fun finish(result: InetSocketAddress?) {
            if (waiting.isActive) waiting.resume(result)
        }
        val listener = object : NsdManager.ResolveListener {
            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                val host = serviceInfo.host as? Inet4Address
                finish(host?.let { InetSocketAddress(it, serviceInfo.port) })
            }

            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = finish(null)
        }
        try {
            manager.resolveService(found, listener)
        } catch (e: RuntimeException) {
            finish(null)
        }
    }
}
