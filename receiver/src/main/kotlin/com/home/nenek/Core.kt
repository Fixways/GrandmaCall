package com.home.nenek

import android.content.Context
import android.os.SystemClock
import com.home.grandmacall.android.SecureStorageException
import com.home.grandmacall.android.SecureStore
import com.home.grandmacall.android.WifiMonitor
import com.home.grandmacall.shared.CallDesk
import com.home.grandmacall.shared.DeviceIdentity
import com.home.grandmacall.shared.MonotonicClock
import com.home.grandmacall.shared.PairedPeer
import com.home.grandmacall.shared.PairingSession
import com.home.grandmacall.shared.ReceiverServer
import com.home.grandmacall.shared.RingState
import com.home.nenek.alarm.AlarmEngine
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class ListenerState { STOPPED, STARTING, NO_WIFI, NO_LOCAL_NETWORK, STORAGE_ERROR, NETWORK_ERROR, LISTENING }

data class ListenerStatus(
    val state: ListenerState = ListenerState.STOPPED,
    val port: Int = 0,
    val detail: String = "",
    /** Grandma's phone has proved its identity since this listener started. */
    val verifiedSinceStart: Boolean = false,
)

sealed interface PeerState {
    data object None : PeerState
    data object Unreadable : PeerState
    data class Known(val peer: PairedPeer) : PeerState
}

/** Everything that must outlive screens. One instance per process. */
class Core(context: Context) {
    private val app = context.applicationContext
    val clock = MonotonicClock { SystemClock.elapsedRealtime() }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val log = EventLog(app)
    val settings = Settings(app)
    val history = History(app, log)
    val wifi = WifiMonitor(app)
    val secure = SecureStore(app)
    val alarm = AlarmEngine(app, settings, log)
    val desk = CallDesk(alarm, history, settings)

    val listener = MutableStateFlow(ListenerStatus())
    val pairing = MutableStateFlow<PairingSession?>(null)
    val peer = MutableStateFlow<PeerState>(PeerState.None)

    /** Changing this makes the listener rebuild its sockets, for example after a permission change. */
    val restart = MutableStateFlow(0)

    /** Set by the service while its server is running. */
    @Volatile var server: ReceiverServer? = null

    private var cachedIdentity: DeviceIdentity? = null

    /** Loads identity and pairing. Throws [SecureStorageException] rather than inventing a new identity. */
    @Synchronized
    fun identity(): DeviceIdentity {
        cachedIdentity?.let { return it }
        try {
            val identity = secure.identity("Nenek")
            peer.value = secure.peer?.let { PeerState.Known(it) } ?: PeerState.None
            cachedIdentity = identity
            return identity
        } catch (e: SecureStorageException) {
            peer.value = PeerState.Unreadable
            throw e
        }
    }

    val pairedPeer: PairedPeer? get() = (peer.value as? PeerState.Known)?.peer

    fun rebuildListener() = restart.update { it + 1 }

    fun openPairing() {
        pairing.value = PairingSession(clock)
        log.add("Pairing window opened")
    }

    fun closePairing() {
        pairing.value?.cancel()
        pairing.value = null
    }

    fun savePeer(newPeer: PairedPeer) {
        secure.peer = newPeer
        peer.value = PeerState.Known(newPeer)
        pairing.value = null
        log.add("Paired with ${newPeer.name}")
    }

    fun unpair() {
        secure.peer = null
        peer.value = PeerState.None
        settings.lastVerified = 0
        listener.update { it.copy(verifiedSinceStart = false) }
        server?.disconnectAll()
        log.add("Unpaired")
    }

    /** Last resort when Android has lost the key that protects the pairing. */
    fun resetSecureStorage() {
        secure.reset()
        synchronized(this) { cachedIdentity = null }
        peer.value = PeerState.None
        rebuildListener()
        log.add("Secure storage reset")
    }

    /** The person touched the alarm. Silence first, then tell Grandma's phone. */
    fun acknowledge() {
        scope.launch {
            val answered = desk.acknowledge()
            server?.announce(answered, RingState.ACKNOWLEDGED)
            log.add(if (answered.isEmpty()) "Test alarm stopped" else "Alarm acknowledged")
        }
    }

    /**
     * If the process died while ringing, rings again when that was recent. An older alarm is
     * recorded as missed. Returns the missed calls.
     */
    fun recoverInterruptedAlarm(): List<UUID> {
        val interrupted = desk.ringing
        if (alarm.active.value != null) return emptyList()
        alarm.cleanUpAfterCrash()
        if (interrupted.isEmpty()) return emptyList()
        val record = history.find(interrupted.first())
        val age = System.currentTimeMillis() - (record?.receivedAt ?: 0)
        if (age in 0..RESUME_WITHIN_MS && alarm.start(record?.test == true)) {
            log.add("Alarm resumed after the app was interrupted")
            return emptyList()
        }
        val lost = desk.abandon()
        lost.forEach(history::missed)
        log.add("Alarm was interrupted and is recorded as missed")
        return lost
    }

    private companion object {
        const val RESUME_WITHIN_MS = 10 * 60_000L
    }
}
