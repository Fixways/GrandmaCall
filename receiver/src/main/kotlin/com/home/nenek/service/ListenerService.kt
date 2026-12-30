package com.home.nenek.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import com.home.grandmacall.android.LocalNetworkAccess
import com.home.grandmacall.android.NsdAdvertiser
import com.home.grandmacall.android.SecureStorageException
import com.home.grandmacall.android.SecureStore
import com.home.grandmacall.android.WifiState
import com.home.grandmacall.shared.DiscoveryResponder
import com.home.grandmacall.shared.PairedPeer
import com.home.grandmacall.shared.Ports
import com.home.grandmacall.shared.ReceiverServer
import com.home.nenek.Core
import com.home.nenek.ListenerState
import com.home.nenek.ListenerStatus
import com.home.nenek.alarm.AlarmNotifications
import com.home.nenek.core
import java.io.IOException
import java.net.InetAddress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Keeps the receiver reachable. The type is connectedDevice: it talks to another device over the
 * local network, may start after a reboot and has no daily time limit.
 */
class ListenerService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var core: Core
    private lateinit var advertiser: NsdAdvertiser
    private lateinit var connectionLock: PowerManager.WakeLock
    private var listening: Job? = null

    override fun onCreate() {
        super.onCreate()
        core = applicationContext.core
        advertiser = NsdAdvertiser(this)
        connectionLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nenek:connection").apply { setReferenceCounted(false) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android ends the app if this call is late, so it comes before everything else.
        if (!enterForeground()) {
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_ACKNOWLEDGE -> core.acknowledge()
            ACTION_ALARM_SWIPED -> core.alarm.notificationSwiped()
        }
        if (!core.settings.now.listening) {
            stopSelf()
            return START_NOT_STICKY
        }
        Watchdog.schedule(this)
        if (listening == null) {
            core.log.add("Listener service started")
            listening = scope.launch { listen() }
        }
        return START_STICKY
    }

    private fun enterForeground(): Boolean = try {
        startForeground(
            AlarmNotifications.LISTENER_ID,
            AlarmNotifications.listening(this, describe(core.listener.value)),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        true
    } catch (e: RuntimeException) {
        // ForegroundServiceStartNotAllowedException or a missing permission.
        core.log.add("Android refused the background service: ${e.message}")
        false
    }

    private suspend fun listen() {
        core.listener.value = ListenerStatus(ListenerState.STARTING)
        core.wifi.start()
        scope.launch {
            core.listener.collectLatest {
                AlarmNotifications.manager(this@ListenerService)
                    .notify(AlarmNotifications.LISTENER_ID, AlarmNotifications.listening(this@ListenerService, describe(it)))
            }
        }
        core.recoverInterruptedAlarm().firstOrNull()?.let { missed ->
            AlarmNotifications.showMissed(this, core.history.find(missed)?.receivedAt ?: System.currentTimeMillis())
        }
        // Every Wi-Fi or address change, and every rebuild request, starts serve() again from scratch.
        combine(core.wifi.state, core.restart) { wifi, _ -> wifi }.collectLatest { wifi -> serve(wifi) }
    }

    private suspend fun serve(wifi: WifiState?) {
        if (!LocalNetworkAccess.granted(this)) return report(ListenerState.NO_LOCAL_NETWORK)
        if (wifi == null) return report(ListenerState.NO_WIFI)
        while (true) {
            try {
                serveOn(wifi)
            } catch (e: SecureStorageException) {
                report(ListenerState.STORAGE_ERROR, e.message.orEmpty())
            } catch (e: IOException) {
                report(ListenerState.NETWORK_ERROR, e.message.orEmpty())
                core.log.add("Listener problem: ${e.message}")
            }
            delay(RETRY_MS)
        }
    }

    /** Runs until Wi-Fi changes. Throws if the sockets cannot be opened. */
    private suspend fun serveOn(wifi: WifiState): Nothing = withContext(Dispatchers.IO) {
        val identity = core.identity()
        val onHomeNetwork: (InetAddress) -> Boolean = wifi.subnet::contains
        val server = ReceiverServer(
            identity = identity,
            deviceName = SecureStore.phoneName(),
            desk = core.desk,
            peer = { core.pairedPeer },
            pairing = { core.pairing.value },
            events = events,
            clock = core.clock,
            allowAddress = onHomeNetwork,
        )
        var responder: DiscoveryResponder? = null
        try {
            server.start(Ports.tcp(wifi.subnet.address))
            responder = openResponder(wifi, server, onHomeNetwork)
            core.server = server
            advertiser.start(identity.fingerprint.hex().take(16), server.port)
            core.listener.value = ListenerStatus(ListenerState.LISTENING, server.port)
            core.log.add("Listening on ${wifi.ip}:${server.port}")
            awaitCancellation()
        } finally {
            withContext(NonCancellable) {
                advertiser.stop()
                if (core.server === server) core.server = null
                responder?.stop()
                server.stop()
            }
        }
    }

    // Calls to the last known address work without this, so a failure is logged and not fatal.
    private fun openResponder(wifi: WifiState, server: ReceiverServer, allow: (InetAddress) -> Boolean): DiscoveryResponder? = try {
        val socket = Ports.udp { wifi.network.bindSocket(it) }
        DiscoveryResponder(socket, { core.pairedPeer?.discoveryKey }, { server.port }, allow).apply { start() }
    } catch (e: IOException) {
        core.log.add("UDP discovery is off: ${e.message}")
        null
    }

    private fun report(state: ListenerState, detail: String = "") {
        core.listener.value = ListenerStatus(state, detail = detail)
        core.log.add("Listener: ${state.name} $detail")
    }

    private val events = object : ReceiverServer.Events {
        // Android may be about to sleep again. Stay awake long enough to answer and ring.
        override fun connectionOpened() = connectionLock.acquire(15_000)

        override fun peerVerified(address: InetAddress) {
            core.settings.lastVerified = System.currentTimeMillis()
            core.listener.update { it.copy(verifiedSinceStart = true) }
        }

        override fun paired(peer: PairedPeer) = core.savePeer(peer)

        override fun refused(address: InetAddress, reason: String) = core.log.add("Refused ${address.hostAddress}: $reason")

        override fun listenerFailed(error: IOException) {
            core.log.add("Listening socket closed: ${error.message}")
            core.rebuildListener()
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // The service continues. If this phone kills it anyway, the watchdog brings it back.
        core.log.add("App removed from recents, still listening")
        Watchdog.schedule(this, soon = true)
    }

    override fun onDestroy() {
        scope.cancel()
        advertiser.stop()
        core.listener.value = ListenerStatus(ListenerState.STOPPED)
        if (connectionLock.isHeld) connectionLock.release()
        if (core.settings.now.listening) Watchdog.schedule(this, soon = true)
        core.log.add("Listener service stopped")
        super.onDestroy()
    }

    companion object {
        const val ACTION_ACKNOWLEDGE = "com.home.nenek.ACKNOWLEDGE"
        const val ACTION_ALARM_SWIPED = "com.home.nenek.ALARM_SWIPED"
        private const val RETRY_MS = 5_000L

        /** Returns false if Android did not allow the start. */
        fun start(context: Context): Boolean = try {
            context.startForegroundService(Intent(context, ListenerService::class.java))
            true
        } catch (e: RuntimeException) {
            context.core.log.add("Could not start the listener: ${e.message}")
            false
        }

        fun stop(context: Context) {
            Watchdog.cancel(context)
            context.stopService(Intent(context, ListenerService::class.java))
        }

        fun describe(status: ListenerStatus): String = when (status.state) {
            ListenerState.LISTENING -> "Listening for Grandma's call"
            ListenerState.STARTING -> "Starting"
            ListenerState.STOPPED -> "Not listening"
            ListenerState.NO_WIFI -> "Wi-Fi is disconnected. Calls cannot arrive."
            ListenerState.NO_LOCAL_NETWORK -> "Local network permission is missing. Open Setup."
            ListenerState.STORAGE_ERROR -> "The saved pairing cannot be read. Open the app."
            ListenerState.NETWORK_ERROR -> "Network problem, trying again"
        }
    }
}
